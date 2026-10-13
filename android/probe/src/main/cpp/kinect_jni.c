/*
 * Kinect v1 bridge for the HY300 probe (io.github.bogdanr.polyorama.probe.Kinect).
 *
 * Two ways to reach the device, both without root:
 *  - "direct": libusb enumerates the bus itself. Works on this firmware because ueventd
 *    makes /dev/bus/usb/* world-writable (0666) and SELinux is Permissive.
 *  - "fd": Kotlin opens each Kinect subdevice through UsbManager (permission dialog) and
 *    hands the file descriptors over; libfreenect wraps them (HY300 PATCH in
 *    usb_libusb10.c). This is the portable Android way.
 *
 * One device, one libfreenect context, one event thread. The latest depth and video
 * frames are copied out of the callbacks so Kotlin can fetch them at any time.
 */
#include <jni.h>
#include <android/log.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <sys/resource.h>
#include <libusb.h>
#include <libfreenect.h>

#define TAG "hy300-kinect"

/* Added to libfreenect by the HY300 patch. */
void freenect_android_set_usb_fds(int camera_fd, int motor_fd, int audio_fd);

static pthread_mutex_t ctl = PTHREAD_MUTEX_INITIALIZER;   /* open/close/start/stop */
static pthread_mutex_t frames = PTHREAD_MUTEX_INITIALIZER; /* frame buffers + counters */
static pthread_mutex_t logmu = PTHREAD_MUTEX_INITIALIZER;

static libusb_context *usb;
static freenect_context *fctx;
static freenect_device *fdev;
static pthread_t ev_thread;
static volatile int ev_running;
static int ev_started;
static const char *open_mode = "closed";
static long ev_errors;
static int cam_open; /* 0 when opened motor-only (camera=0) */

static int depth_on, video_kind; /* video_kind: 0 none, 1 RGB, 2 IR */

typedef struct {
    uint8_t *buf;
    int w, h, bpp, bytes;
    long count;
    double t_first, t_last;
    uint32_t ts;
} stream_t;
static stream_t depth_s, video_s;

/* ---- log ring, readable over HTTP ---- */
static char logbuf[16384];
static size_t loglen;

static double now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000.0 + t.tv_nsec / 1e6;
}

static void logv(const char *fmt, va_list ap) {
    char line[512];
    int n = snprintf(line, sizeof line, "[%.0f] ", now_ms());
    vsnprintf(line + n, sizeof line - n, fmt, ap);
    size_t len = strlen(line);
    if (len && line[len - 1] != '\n' && len < sizeof line - 1) { line[len++] = '\n'; line[len] = 0; }
    __android_log_write(ANDROID_LOG_INFO, TAG, line);
    pthread_mutex_lock(&logmu);
    if (loglen + len >= sizeof logbuf) { /* drop the oldest half */
        size_t keep = loglen / 2;
        memmove(logbuf, logbuf + loglen - keep, keep);
        loglen = keep;
    }
    memcpy(logbuf + loglen, line, len);
    loglen += len;
    logbuf[loglen] = 0;
    pthread_mutex_unlock(&logmu);
}

static void logf_(const char *fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    logv(fmt, ap);
    va_end(ap);
}

static void fn_log(freenect_context *c, freenect_loglevel level, const char *msg) {
    (void)c;
    logf_("freenect[%d] %s", (int)level, msg);
}

/* ---- streams ---- */
static void stream_alloc(stream_t *s, int w, int h, int bpp, int bytes) {
    pthread_mutex_lock(&frames);
    free(s->buf);
    memset(s, 0, sizeof *s);
    s->buf = calloc(1, bytes);
    s->w = w; s->h = h; s->bpp = bpp; s->bytes = bytes;
    pthread_mutex_unlock(&frames);
}

static void stream_push(stream_t *s, const void *data, uint32_t ts) {
    double t = now_ms();
    pthread_mutex_lock(&frames);
    if (s->buf) memcpy(s->buf, data, s->bytes);
    if (s->count == 0) s->t_first = t;
    s->t_last = t;
    s->ts = ts;
    s->count++;
    pthread_mutex_unlock(&frames);
}

static void depth_cb(freenect_device *d, void *data, uint32_t ts) { (void)d; stream_push(&depth_s, data, ts); }
static void video_cb(freenect_device *d, void *data, uint32_t ts) { (void)d; stream_push(&video_s, data, ts); }

static void *ev_loop(void *arg) {
    (void)arg;
    /* Iso completions must be reaped quickly or packets are lost (urgent-audio priority,
     * allowed for an app's own threads). */
    int pr = setpriority(PRIO_PROCESS, (id_t)gettid(), -16);
    logf_("event thread up (nice -16: %s)", pr == 0 ? "ok" : "refused");
    while (ev_running) {
        struct timeval tv = { 0, 100000 };
        int r = freenect_process_events_timeout(fctx, &tv);
        if (r < 0 && r != LIBUSB_ERROR_INTERRUPTED) {
            if (ev_errors++ < 20) logf_("process_events: %s", libusb_error_name(r));
            usleep(50000);
        }
    }
    logf_("event thread down");
    return NULL;
}

static jstring js(JNIEnv *env, const char *fmt, ...) {
    char out[2048];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(out, sizeof out, fmt, ap);
    va_end(ap);
    return (*env)->NewStringUTF(env, out);
}

/* Tears everything down; caller holds ctl. */
static void close_locked(void) {
    if (fdev) {
        if (depth_on) freenect_stop_depth(fdev);
        if (video_kind) freenect_stop_video(fdev);
    }
    depth_on = 0;
    video_kind = 0;
    if (ev_started) {
        ev_running = 0;
        pthread_join(ev_thread, NULL);
        ev_started = 0;
    }
    if (fdev) { freenect_close_device(fdev); fdev = NULL; }
    if (fctx) { freenect_shutdown(fctx); fctx = NULL; }
    if (usb) { libusb_exit(usb); usb = NULL; }
    freenect_android_set_usb_fds(-1, -1, -1);
    open_mode = "closed";
    cam_open = 0;
}

/* ---- JNI ---- */

/* Lists the bus as libusb sees it with discovery on, and whether each node opens. */
JNIEXPORT jstring JNICALL
Java_io_github_bogdanr_polyorama_probe_Kinect_nativeUsbList(JNIEnv *env, jclass cls) {
    (void)cls;
    char out[4096];
    size_t n = 0;
    libusb_context *c = NULL;
    int r = libusb_init_context(&c, NULL, 0);
    if (r < 0) return js(env, "libusb_init (direct): %s\n", libusb_error_name(r));
    libusb_device **list;
    ssize_t cnt = libusb_get_device_list(c, &list);
    n += snprintf(out + n, sizeof out - n, "libusb %s, direct enumeration: %zd devices\n",
                  libusb_get_version()->describe, cnt);
    for (ssize_t i = 0; i < cnt && n < sizeof out - 200; i++) {
        struct libusb_device_descriptor d;
        libusb_get_device_descriptor(list[i], &d);
        libusb_device_handle *h = NULL;
        int o = libusb_open(list[i], &h);
        if (h) libusb_close(h);
        n += snprintf(out + n, sizeof out - n, "  bus %03d dev %03d  %04x:%04x  speed=%d  open=%s\n",
                      libusb_get_bus_number(list[i]), libusb_get_device_address(list[i]),
                      d.idVendor, d.idProduct, libusb_get_device_speed(list[i]),
                      o == 0 ? "ok" : libusb_error_name(o));
    }
    if (cnt >= 0) libusb_free_device_list(list, 1);
    libusb_exit(c);
    return (*env)->NewStringUTF(env, out);
}

/* camFd < 0: direct mode. Otherwise fd mode with UsbManager descriptors (-1 = absent).
 * camera=false (direct only): open just the motor, i.e. tilt, LED and accelerometer. */
JNIEXPORT jstring JNICALL
Java_io_github_bogdanr_polyorama_probe_Kinect_nativeOpen(JNIEnv *env, jclass cls, jint camFd, jint motorFd, jint audioFd,
                                       jboolean motor, jboolean camera) {
    (void)cls;
    pthread_mutex_lock(&ctl);
    if (fctx) {
        pthread_mutex_unlock(&ctl);
        return js(env, "already open (%s)\n", open_mode);
    }
    int fdmode = camFd >= 0;
    struct libusb_init_option opt = { .option = LIBUSB_OPTION_NO_DEVICE_DISCOVERY };
    int r = libusb_init_context(&usb, fdmode ? &opt : NULL, fdmode ? 1 : 0);
    if (r < 0) {
        usb = NULL;
        pthread_mutex_unlock(&ctl);
        return js(env, "ERROR libusb_init: %s\n", libusb_error_name(r));
    }
    freenect_android_set_usb_fds(fdmode ? camFd : -1, motorFd, audioFd);
    if (freenect_init(&fctx, usb) < 0) {
        fctx = NULL;
        close_locked();
        pthread_mutex_unlock(&ctl);
        return js(env, "ERROR freenect_init\n");
    }
    freenect_set_log_level(fctx, FREENECT_LOG_NOTICE);
    freenect_set_log_callback(fctx, fn_log);
    if (fdmode) camera = JNI_TRUE;
    freenect_select_subdevices(fctx, (freenect_device_flags)((camera ? FREENECT_DEVICE_CAMERA : 0) |
                                                            (motor ? FREENECT_DEVICE_MOTOR : 0)));
    if (!fdmode) {
        int n = freenect_num_devices(fctx);
        logf_("direct mode: %d Kinect camera(s) on the bus", n);
        if (n <= 0) {
            close_locked();
            pthread_mutex_unlock(&ctl);
            return js(env, "ERROR no Kinect camera found (direct enumeration: %d)\n", n);
        }
    }
    r = freenect_open_device(fctx, &fdev, 0);
    if (r < 0) {
        fdev = NULL;
        close_locked();
        pthread_mutex_unlock(&ctl);
        return js(env, "ERROR freenect_open_device: %d (see /kinect/log)\n", r);
    }
    open_mode = fdmode ? "fd" : camera ? "direct" : "direct (motor only)";
    cam_open = camera ? 1 : 0;
    ev_errors = 0;
    ev_running = 1;
    ev_started = pthread_create(&ev_thread, NULL, ev_loop, NULL) == 0;
    logf_("opened in %s mode, motor=%d", open_mode, (int)motor);
    pthread_mutex_unlock(&ctl);
    return js(env, "opened (%s mode)\n", open_mode);
}

/* video: 0 none, 1 RGB, 2 IR (8 bit). The sensor gives either RGB or IR, never both. */
JNIEXPORT jstring JNICALL
Java_io_github_bogdanr_polyorama_probe_Kinect_nativeStart(JNIEnv *env, jclass cls, jboolean depth, jint video) {
    (void)cls;
    pthread_mutex_lock(&ctl);
    if (!fdev) { pthread_mutex_unlock(&ctl); return js(env, "ERROR not open\n"); }
    if (!cam_open) { pthread_mutex_unlock(&ctl); return js(env, "ERROR opened motor-only (camera=0)\n"); }
    if (depth_on) { freenect_stop_depth(fdev); depth_on = 0; }
    if (video_kind) { freenect_stop_video(fdev); video_kind = 0; }
    char msg[512];
    size_t n = 0;
    if (depth) {
        freenect_frame_mode m = freenect_find_depth_mode(FREENECT_RESOLUTION_MEDIUM, FREENECT_DEPTH_MM);
        int r = m.is_valid ? freenect_set_depth_mode(fdev, m) : -1;
        if (r == 0) {
            stream_alloc(&depth_s, m.width, m.height, 2, m.bytes);
            freenect_set_depth_callback(fdev, depth_cb);
            r = freenect_start_depth(fdev);
        }
        depth_on = r == 0;
        n += snprintf(msg + n, sizeof msg - n, "depth %dx%d mm: %s\n", m.width, m.height, r == 0 ? "started" : "FAILED");
    }
    if (video == 1 || video == 2) {
        freenect_frame_mode m = freenect_find_video_mode(FREENECT_RESOLUTION_MEDIUM,
                                                         video == 1 ? FREENECT_VIDEO_RGB : FREENECT_VIDEO_IR_8BIT);
        int r = m.is_valid ? freenect_set_video_mode(fdev, m) : -1;
        if (r == 0) {
            stream_alloc(&video_s, m.width, m.height, video == 1 ? 3 : 1, m.bytes);
            freenect_set_video_callback(fdev, video_cb);
            r = freenect_start_video(fdev);
        }
        video_kind = r == 0 ? video : 0;
        n += snprintf(msg + n, sizeof msg - n, "video %s %dx%d: %s\n", video == 1 ? "RGB" : "IR",
                      m.width, m.height, r == 0 ? "started" : "FAILED");
    }
    if (n == 0) snprintf(msg, sizeof msg, "streams stopped\n");
    logf_("%s", msg);
    pthread_mutex_unlock(&ctl);
    return (*env)->NewStringUTF(env, msg);
}

JNIEXPORT jstring JNICALL
Java_io_github_bogdanr_polyorama_probe_Kinect_nativeClose(JNIEnv *env, jclass cls) {
    (void)cls;
    pthread_mutex_lock(&ctl);
    int was = fctx != NULL;
    close_locked();
    pthread_mutex_unlock(&ctl);
    return js(env, was ? "closed\n" : "was not open\n");
}

static void stream_line(char *out, size_t cap, const char *name, stream_t *s, double t) {
    double span = s->t_last - s->t_first;
    snprintf(out, cap, "%s: %dx%d frames=%ld avg_fps=%.1f last_frame_age_ms=%.0f\n", name, s->w, s->h,
             s->count, s->count > 1 && span > 0 ? (s->count - 1) * 1000.0 / span : 0.0,
             s->count ? t - s->t_last : -1.0);
}

JNIEXPORT jstring JNICALL
Java_io_github_bogdanr_polyorama_probe_Kinect_nativeStats(JNIEnv *env, jclass cls) {
    (void)cls;
    char d[256] = "depth: off\n", v[256] = "video: off\n";
    double t = now_ms();
    pthread_mutex_lock(&frames);
    if (depth_on) stream_line(d, sizeof d, "depth", &depth_s, t);
    if (video_kind) stream_line(v, sizeof v, video_kind == 1 ? "video RGB" : "video IR", &video_s, t);
    pthread_mutex_unlock(&frames);
    return js(env, "mode: %s\nevent errors: %ld\n%s%s", open_mode, ev_errors, d, v);
}

static double stream_fps(stream_t *s) {
    double span = s->t_last - s->t_first;
    return s->count > 1 && span > 0 ? (s->count - 1) * 1000.0 / span : 0.0;
}

/* [open, camOpen, depthOn, depthCount, depthFps, depthAgeMs, videoKind, videoCount, videoFps, videoAgeMs,
 *  eventErrors] for the JSON state (no text parsing on the Kotlin side). */
JNIEXPORT jdoubleArray JNICALL
Java_io_github_bogdanr_polyorama_probe_Kinect_nativeNumbers(JNIEnv *env, jclass cls) {
    (void)cls;
    double t = now_ms();
    pthread_mutex_lock(&frames);
    jdouble v[11] = { fctx != NULL, cam_open, depth_on, (double)depth_s.count, depth_on ? stream_fps(&depth_s) : 0,
                      depth_on && depth_s.count ? t - depth_s.t_last : -1, video_kind, (double)video_s.count,
                      video_kind ? stream_fps(&video_s) : 0, video_kind && video_s.count ? t - video_s.t_last : -1,
                      (double)ev_errors };
    pthread_mutex_unlock(&frames);
    jdoubleArray a = (*env)->NewDoubleArray(env, 11);
    (*env)->SetDoubleArrayRegion(env, a, 0, 11, v);
    return a;
}

/* [ok, tiltDeg, motorStatus, ax, ay, az] (m/s^2), or ok=0 when not open / the read failed. */
JNIEXPORT jdoubleArray JNICALL
Java_io_github_bogdanr_polyorama_probe_Kinect_nativeAccel(JNIEnv *env, jclass cls) {
    (void)cls;
    jdouble v[6] = { 0 };
    pthread_mutex_lock(&ctl);
    if (fdev && freenect_update_tilt_state(fdev) >= 0) { /* returns the bytes read (10) */
        freenect_raw_tilt_state *st = freenect_get_tilt_state(fdev);
        double x = 0, y = 0, z = 0;
        freenect_get_mks_accel(st, &x, &y, &z);
        v[0] = 1; v[1] = freenect_get_tilt_degs(st); v[2] = (int)freenect_get_tilt_status(st);
        v[3] = x; v[4] = y; v[5] = z;
    }
    pthread_mutex_unlock(&ctl);
    jdoubleArray a = (*env)->NewDoubleArray(env, 6);
    (*env)->SetDoubleArrayRegion(env, a, 0, 6, v);
    return a;
}

/* [depthW, depthH, videoW, videoH, videoBytesPerPixel, videoKind] */
JNIEXPORT jintArray JNICALL
Java_io_github_bogdanr_polyorama_probe_Kinect_nativeDims(JNIEnv *env, jclass cls) {
    (void)cls;
    pthread_mutex_lock(&frames);
    jint v[6] = { depth_on ? depth_s.w : 0, depth_on ? depth_s.h : 0, video_kind ? video_s.w : 0,
                  video_kind ? video_s.h : 0, video_s.bpp, video_kind };
    pthread_mutex_unlock(&frames);
    jintArray a = (*env)->NewIntArray(env, 6);
    (*env)->SetIntArrayRegion(env, a, 0, 6, v);
    return a;
}

/* Copies the latest depth frame (mm, 0 = no data). Returns the frame count, 0 if none yet. */
JNIEXPORT jlong JNICALL
Java_io_github_bogdanr_polyorama_probe_Kinect_nativeDepth(JNIEnv *env, jclass cls, jshortArray out) {
    (void)cls;
    jlong count = 0;
    pthread_mutex_lock(&frames);
    jsize len = (*env)->GetArrayLength(env, out);
    if (depth_on && depth_s.buf && depth_s.count && len * 2 >= depth_s.w * depth_s.h * 2) {
        (*env)->SetShortArrayRegion(env, out, 0, depth_s.w * depth_s.h, (const jshort *)depth_s.buf);
        count = depth_s.count;
    }
    pthread_mutex_unlock(&frames);
    return count;
}

JNIEXPORT jlong JNICALL
Java_io_github_bogdanr_polyorama_probe_Kinect_nativeVideo(JNIEnv *env, jclass cls, jbyteArray out) {
    (void)cls;
    jlong count = 0;
    pthread_mutex_lock(&frames);
    jsize len = (*env)->GetArrayLength(env, out);
    int need = video_s.w * video_s.h * video_s.bpp;
    if (video_kind && video_s.buf && video_s.count && len >= need) {
        (*env)->SetByteArrayRegion(env, out, 0, need, (const jbyte *)video_s.buf);
        count = video_s.count;
    }
    pthread_mutex_unlock(&frames);
    return count;
}

JNIEXPORT jstring JNICALL
Java_io_github_bogdanr_polyorama_probe_Kinect_nativeTilt(JNIEnv *env, jclass cls, jdouble degs) {
    (void)cls;
    pthread_mutex_lock(&ctl);
    int r = fdev ? freenect_set_tilt_degs(fdev, degs) : -99;
    pthread_mutex_unlock(&ctl);
    return js(env, r == 0 ? "tilt -> %.0f deg\n" : "ERROR tilt %.0f: %d\n", degs, r);
}

JNIEXPORT jstring JNICALL
Java_io_github_bogdanr_polyorama_probe_Kinect_nativeLed(JNIEnv *env, jclass cls, jint led) {
    (void)cls;
    pthread_mutex_lock(&ctl);
    int r = fdev ? freenect_set_led(fdev, (freenect_led_options)led) : -99;
    pthread_mutex_unlock(&ctl);
    return js(env, r == 0 ? "led -> %d\n" : "ERROR led %d: %d\n", led, r);
}

/* Accelerometer and tilt motor state: how the sensor is mounted. */
JNIEXPORT jstring JNICALL
Java_io_github_bogdanr_polyorama_probe_Kinect_nativeTiltState(JNIEnv *env, jclass cls) {
    (void)cls;
    pthread_mutex_lock(&ctl);
    if (!fdev) { pthread_mutex_unlock(&ctl); return js(env, "ERROR not open\n"); }
    int r = freenect_update_tilt_state(fdev);
    freenect_raw_tilt_state *st = freenect_get_tilt_state(fdev);
    double x = 0, y = 0, z = 0;
    freenect_get_mks_accel(st, &x, &y, &z);
    double deg = freenect_get_tilt_degs(st);
    int status = (int)freenect_get_tilt_status(st);
    pthread_mutex_unlock(&ctl);
    return js(env, "update=%d tilt_deg=%.1f motor_status=%d accel_m_s2=(%.2f, %.2f, %.2f)\n", r, deg, status, x, y, z);
}

JNIEXPORT jstring JNICALL
Java_io_github_bogdanr_polyorama_probe_Kinect_nativeLog(JNIEnv *env, jclass cls) {
    (void)cls;
    pthread_mutex_lock(&logmu);
    jstring s = (*env)->NewStringUTF(env, loglen ? logbuf : "(empty)\n");
    pthread_mutex_unlock(&logmu);
    return s;
}
