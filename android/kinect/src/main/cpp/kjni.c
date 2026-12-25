/*
 * Kinect v1 JNI for io.github.bogdanr.polyorama.kinect.KinectNative (plan kinect-interactive D1/D2/D3).
 *
 * Device access as in the lab (probe): "direct" (libusb enumerates /dev/bus/usb, 0666 on this firmware)
 * or "fd" (UsbManager descriptors, HY300 PATCH in usb_libusb10.c).
 *
 * CPU (D2): depth arrives as raw 11-bit packed frames. The depth callback samples only the 160x120
 * grid the body pipeline needs (libfreenect's raw->mm table, kbody.c) and copies the raw frame only
 * while a viewer asks for images. Colour is raw Bayer, IR raw 10-bit packed; both are converted at
 * viewer size on request. The body pipeline runs on its own thread at the requested rate on the
 * newest grid and publishes one binary record per step (kb_record), which Kotlin waits for.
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
#include <errno.h>
#include <sys/resource.h>
#include <libusb.h>
#include <libfreenect.h>
#include <libfreenect_registration.h>

#include "kball.h"
#include "kbody.h"
#include "kcal.h"

#define TAG "polyorama-kinect"
#define FN(name) Java_io_github_bogdanr_polyorama_kinect_KinectNative_##name

/* Added to libfreenect by the HY300 patch. */
void freenect_android_set_usb_fds(int camera_fd, int motor_fd, int audio_fd);
void freenect_android_set_mic_fd(int fd); /* HY300 PATCH, usb_libusb10.c */
extern volatile double hy300_depth_convert_ms, hy300_video_convert_ms; /* HY300 PATCH, cameras.c */
int freenect_android_depth_hold(freenect_device *dev);            /* HY300 PATCH (sip), cameras.c */
int freenect_android_depth_release(freenect_device *dev, int n);

static pthread_mutex_t ctl = PTHREAD_MUTEX_INITIALIZER;    /* open/close/start/stop, motor */
static pthread_mutex_t frames = PTHREAD_MUTEX_INITIALIZER; /* view buffers + counters */
static pthread_mutex_t logmu = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t gridmu = PTHREAD_MUTEX_INITIALIZER; /* newest grid */
static pthread_cond_t gridcv = PTHREAD_COND_INITIALIZER;
static pthread_mutex_t kbmu = PTHREAD_MUTEX_INITIALIZER;   /* kbody state */
static pthread_mutex_t recmu = PTHREAD_MUTEX_INITIALIZER;  /* newest record */
static pthread_cond_t reccv = PTHREAD_COND_INITIALIZER;

static libusb_context *usb;
static freenect_context *fctx;
static freenect_device *fdev;
static pthread_t ev_thread, body_thread;
static volatile int ev_running, body_running;
static int ev_started, body_started;
static const char *open_mode = "closed";
static long ev_errors;
static int cam_open;
static int depth_on, video_kind; /* video_kind: 0 none, 1 colour (Bayer), 2 IR (10-bit packed) */

static volatile int viewer;      /* copy raw frames for viewers */
static volatile int cal_on;      /* projector calibration capture (kcal.c) */
static volatile double video_mean = -1; /* colour frame mean 0..255, room light (plan lamp-light-gate v1) */
/* The last LIGHT_RING colour frame means (lamp-light-gate v2: a reading averages frames and waits
 * only until they agree, instead of a fixed settle). Under `frames`. */
#define LIGHT_RING 8
static double light_ring[LIGHT_RING];
static long light_n; /* frame means pushed since the colour stream started */
static freenect_registration kreg; /* factory depth->colour registration of the open device */
static int kreg_ok;
static volatile int body_hz;     /* 0 = body pipeline off */
static volatile int ball_on;     /* a ball game is open: kball.c on every body step's frame; the ball's diameter, mm */
static volatile double t_ball;

/* ---- sip (2026-12-04) ----
 * The Kinect sends depth at a fixed 30 fps, and reading it costs the same whatever the body pipeline
 * takes: on p3 under YouTube the :kinect process used a quarter of a core at a 5 Hz body rate, two
 * thirds of it in the kernel's and libusb's USB work and the per-frame grid sampling. Stopping the
 * depth stream between frames is no answer: it turns the IR projector off, and depth then wanders for
 * minutes (nativeStart). So while [sip_hz] is set the stream keeps running on the Kinect, and the
 * host only reads one frame each 1000 / sip_hz ms: after a frame the depth transfers are held (they
 * park as they complete, the bus goes quiet), and shortly before the frame wanted starts SIP_XFERS of
 * them go out again. Event thread only, except sip_hz and the stats. */
static volatile int sip_hz;        /* 0 = read every frame */
static int sip_held;               /* the depth transfers are held (parked as they complete) */
static int sip_trimmed;            /* fewer transfers than the stream's in flight: give them all back at 0 */
static double sip_due;             /* now_ms() to release at */
static double sip_open_at;         /* when they went out, 0 = no window open */
static double sip_lead = 6;        /* ms released before the expected frame start; grows on a miss */
static volatile double sip_window; /* EMA ms from release to the frame */
static volatile long sip_frames, sip_misses;
#define SIP_XFERS 6                /* 6 x 32 packets: 24 ms of queue while sipping (the stream has 96) */
#define SIP_FRAME_MS (1000.0 / 30)
#define SIP_TX_MS 31.0             /* a depth frame's ~242 packets, one per 125 us microframe */

typedef struct {
    uint8_t *buf;
    int w, h, bytes, valid;
    long count;
    double t_first, t_last;
} stream_t;
static stream_t depth_s, video_s;

/* newest sampled grid (always, cheap) */
static uint16_t grid_new[KB_N], grid_work[KB_N];
static uint32_t grid_seq, grid_used;
static int64_t grid_t;
/* body tracking v2: the packed 640x480 frame of that grid, for the full-resolution windows */
static uint8_t packed_new[KB_DEPTH_PACKED_BYTES + KB_PAD], packed_work[KB_DEPTH_PACKED_BYTES + KB_PAD];
static double grid_mono; /* now_ms() at arrival, for the wait stage */

/* newest body record (KBF1 + KBX2) */
#define REC_CAP (KB_REC2_MAX + KBALL_REC_MAX)
static uint8_t rec_buf[REC_CAP];
static int rec_len;
static uint32_t rec_seq;

/* ---- stage timers: exponential moving averages ---- */
static volatile double t_depth_cb, t_video_cb, t_body, ev_cpu_pct, body_cpu_pct, t_frame;
#define EMA(var, x) ((var) = (var) == 0 ? (x) : (var) * 0.9 + (x) * 0.1)

static double now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000.0 + t.tv_nsec / 1e6;
}

static int64_t boot_ms(void) { /* = SystemClock.elapsedRealtime() */
    struct timespec t;
    clock_gettime(CLOCK_BOOTTIME, &t);
    return (int64_t)t.tv_sec * 1000 + t.tv_nsec / 1000000;
}

static double thread_cpu_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_THREAD_CPUTIME_ID, &t);
    return t.tv_sec * 1000.0 + t.tv_nsec / 1e6;
}

/* ---- log ring ---- */
static char logbuf[16384];
static size_t loglen;

static void logf_(const char *fmt, ...) {
    char line[512];
    int n = snprintf(line, sizeof line, "[%.0f] ", now_ms());
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(line + n, sizeof line - n, fmt, ap);
    va_end(ap);
    size_t len = strlen(line);
    if (len && line[len - 1] != '\n' && len < sizeof line - 1) { line[len++] = '\n'; line[len] = 0; }
    __android_log_write(ANDROID_LOG_INFO, TAG, line);
    pthread_mutex_lock(&logmu);
    if (loglen + len >= sizeof logbuf) {
        size_t keep = loglen / 2;
        memmove(logbuf, logbuf + loglen - keep, keep);
        loglen = keep;
    }
    memcpy(logbuf + loglen, line, len);
    loglen += len;
    logbuf[loglen] = 0;
    pthread_mutex_unlock(&logmu);
}

static void fn_log(freenect_context *c, freenect_loglevel level, const char *msg) {
    (void)c;
    logf_("freenect[%d] %s", (int)level, msg);
}

/* ---- streams ---- */
static void stream_alloc(stream_t *s, int w, int h, int bytes) {
    pthread_mutex_lock(&frames);
    free(s->buf);
    memset(s, 0, sizeof *s);
    s->buf = calloc(1, bytes + KB_PAD);
    s->w = w; s->h = h; s->bytes = bytes;
    pthread_mutex_unlock(&frames);
}

static void stream_count(stream_t *s, double t) {
    if (s->count == 0) s->t_first = t;
    s->t_last = t;
    s->count++;
}

static volatile int dr_on;
static void dr_push(const void *data, int64_t t);

static void depth_cb(freenect_device *d, void *data, uint32_t ts) {
    (void)d; (void)ts;
    double t0 = now_ms();
    pthread_mutex_lock(&gridmu);
    kb_sample_depth(data, KB_STEP, grid_new);
    if (body_hz > 0) memcpy(packed_new, data, KB_DEPTH_PACKED_BYTES);
    grid_seq++;
    grid_mono = t0;
    if (cal_on) kc_depth(data, kb_lut());
    grid_t = boot_ms();
    pthread_cond_broadcast(&gridcv);
    pthread_mutex_unlock(&gridmu);
    if (dr_on) dr_push(data, boot_ms());
    pthread_mutex_lock(&frames);
    if (viewer && depth_s.buf) { memcpy(depth_s.buf, data, depth_s.bytes); depth_s.valid = 1; }
    stream_count(&depth_s, t0);
    pthread_mutex_unlock(&frames);
    EMA(t_depth_cb, now_ms() - t0);
    int hz = sip_hz;
    if (hz > 0 && !viewer && !cal_on && !dr_on) {
        if (sip_open_at > 0) {
            double w = t0 - sip_open_at;
            EMA(sip_window, w);
            /* more than one frame time from release to the end of the frame: its start was missed */
            if (w > SIP_FRAME_MS + SIP_TX_MS - 4) { sip_misses++; sip_lead = sip_lead + 4 > 30 ? 30 : sip_lead + 4; }
            else if (sip_lead > 3) sip_lead -= 0.25;
            sip_open_at = 0;
            sip_frames++;
        }
        /* the frame k frames on starts ~SIP_TX_MS before it ends */
        int k = (int)(1000.0 / hz / SIP_FRAME_MS + 0.5);
        if (k < 1) k = 1;
        sip_due = t0 + k * SIP_FRAME_MS - SIP_TX_MS - sip_lead;
        if (freenect_android_depth_hold(d) >= 0) sip_held = 1;
    }
}

static void video_cb(freenect_device *d, void *data, uint32_t ts) {
    (void)d; (void)ts;
    double t0 = now_ms();
    pthread_mutex_lock(&frames);
    if (viewer && video_s.buf) { memcpy(video_s.buf, data, video_s.bytes); video_s.valid = 1; }
    if (cal_on && video_kind == 1) kc_video(data);
    if (video_kind == 1 && video_s.bytes > 0) {
        /* Room light: a sparse mean of the raw Bayer frame (odd stride: every colour site and row). */
        const uint8_t *p = (const uint8_t *)data;
        uint32_t sum = 0, n = 0;
        for (int i = 0; i < video_s.bytes; i += 61) { sum += p[i]; n++; }
        video_mean = n ? (double)sum / n : -1;
        if (n) light_ring[light_n++ % LIGHT_RING] = video_mean;
    }
    stream_count(&video_s, t0);
    pthread_mutex_unlock(&frames);
    EMA(t_video_cb, now_ms() - t0);
}

/* Event thread: releases held depth transfers when the next frame is due (all of them when sipping
 * stopped), and shortens the event wait to that moment. Never blocks on ctl (a stop holds it). */
static void sip_gate(struct timeval *tv) {
    int hz = sip_hz;
    double w = now_ms();
    int all = hz <= 0 || viewer || cal_on || dr_on;
    if (!all && sip_held && w < sip_due) {
        double us = (sip_due - w) * 1000;
        if (us < tv->tv_usec) tv->tv_usec = (long)us;
        return;
    }
    if (!all && !sip_held) return;
    if (pthread_mutex_trylock(&ctl) != 0) { if (tv->tv_usec > 2000) tv->tv_usec = 2000; return; }
    if (fdev && depth_on) {
        freenect_android_depth_release(fdev, all ? 1000 : SIP_XFERS);
        if (!all) sip_open_at = w;
    }
    sip_held = 0;
    sip_trimmed = !all && fdev && depth_on;
    if (all) sip_open_at = 0;
    pthread_mutex_unlock(&ctl);
}

static void *ev_loop(void *arg) {
    (void)arg;
    /* Iso completions must be reaped quickly or packets are lost (13.1: nice -16). */
    int pr = setpriority(PRIO_PROCESS, (id_t)gettid(), -16);
    logf_("event thread up (nice -16: %s)", pr == 0 ? "ok" : "refused");
    double w0 = now_ms(), c0 = thread_cpu_ms();
    while (ev_running) {
        double w = now_ms();
        if (w - w0 >= 2000) {
            double c = thread_cpu_ms();
            ev_cpu_pct = (c - c0) * 100.0 / (w - w0);
            w0 = w; c0 = c;
        }
        struct timeval tv = { 0, 100000 };
        if (sip_held || sip_trimmed) sip_gate(&tv);
        int r = freenect_process_events_timeout(fctx, &tv);
        if (r < 0 && r != LIBUSB_ERROR_INTERRUPTED) {
            if (ev_errors++ < 20) logf_("process_events: %s", libusb_error_name(r));
            usleep(50000);
        }
    }
    logf_("event thread down");
    return NULL;
}

/* Body pipeline: newest grid at body_hz, one record per step. */
static void *body_loop(void *arg) {
    (void)arg;
    double w0 = now_ms(), c0 = thread_cpu_ms(), last = 0;
    kb_result *res = calloc(1, sizeof *res);
    uint8_t *rec = malloc(REC_CAP);
    int balls = 0;
    /* A frame waited 7-20 ms (up to 40) for this thread behind the drawing (p4 2026-11-04, tracking v3):
     * raised like the event thread, a little lower (it is not the USB deadline) */
    int pr = setpriority(PRIO_PROCESS, (id_t)gettid(), -10);
    logf_("body thread up (nice -10: %s)", pr == 0 ? "ok" : "refused");
    while (body_running) {
        double w = now_ms();
        if (w - w0 >= 2000) {
            double c = thread_cpu_ms();
            body_cpu_pct = (c - c0) * 100.0 / (w - w0);
            w0 = w; c0 = c;
        }
        int hz = body_hz;
        if (hz <= 0) { usleep(100000); continue; }
        /* below the camera's 30 fps: paced; at 30 (live) every frame is taken the moment it arrives (the
         * condition wait below), never after a sleep that overshoots on a busy CPU */
        if (hz < 30) {
            double gap = 1000.0 / hz - 2;
            if (w - last < gap) { usleep((useconds_t)((gap - (w - last)) * 1000)); continue; }
        }
        pthread_mutex_lock(&gridmu);
        if (grid_seq == grid_used) {
            struct timespec until;
            clock_gettime(CLOCK_REALTIME, &until);
            until.tv_nsec += 200 * 1000000L;
            if (until.tv_nsec >= 1000000000L) { until.tv_sec++; until.tv_nsec -= 1000000000L; }
            pthread_cond_timedwait(&gridcv, &gridmu, &until);
        }
        int fresh = grid_seq != grid_used;
        if (fresh) {
            memcpy(grid_work, grid_new, sizeof grid_work);
            memcpy(packed_work, packed_new, KB_DEPTH_PACKED_BYTES);
            grid_used = grid_seq;
        }
        int64_t t = grid_t;
        double arrived = grid_mono;
        pthread_mutex_unlock(&gridmu);
        if (!fresh || !body_running) continue;
        last = now_ms();
        pthread_mutex_lock(&kbmu);
        int ok = kb_step_full(grid_work, packed_work, t, res);
        pthread_mutex_unlock(&kbmu);
        double ms = now_ms() - last;
        EMA(t_body, ms);
        if (!ok) { /* learning: publish an empty record with the learning flag */
            memset(res, 0, sizeof *res);
            res->t_ms = t;
            res->learning = 1;
        }
        res->step_ms = (float)t_body;
        res->wait_ms = (float)(last - arrived);
        int n = kb_record2(res, 1, rec, KB_REC2_MAX);
        if (n > 0 && ball_on) {
            kb_ball b[KBALL_MAX];
            double b0 = now_ms();
            if (!balls) kball_reset(); /* the room may have changed since the last game */
            balls = 1;
            kball_size(ball_on / 1000.0f);
            int nb = kball_step(packed_work, b);
            n += kball_record(b, nb, rec + n, KBALL_REC_MAX);
            EMA(t_ball, now_ms() - b0);
        } else if (!ball_on) balls = 0;
        if (n > 0) {
            pthread_mutex_lock(&recmu);
            memcpy(rec_buf, rec, n);
            rec_len = n;
            rec_seq++;
            pthread_cond_broadcast(&reccv);
            pthread_mutex_unlock(&recmu);
        }
    }
    free(res);
    free(rec);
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

static void stop_streams_locked(void) {
    if (fdev) {
        if (depth_on) freenect_stop_depth(fdev);
        if (video_kind) freenect_stop_video(fdev);
    }
    depth_on = 0;
    video_kind = 0;
}

/* Tears everything down; caller holds ctl. */
static void close_locked(void) {
    stop_streams_locked();
    if (body_started) {
        body_running = 0;
        pthread_mutex_lock(&gridmu);
        pthread_cond_broadcast(&gridcv);
        pthread_mutex_unlock(&gridmu);
        pthread_join(body_thread, NULL);
        body_started = 0;
    }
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
    pthread_mutex_lock(&kbmu);
    kb_reset();
    pthread_mutex_unlock(&kbmu);
}

/* ---- JNI: device ---- */

JNIEXPORT jstring JNICALL FN(nativeUsbList)(JNIEnv *env, jclass cls) {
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
        n += snprintf(out + n, sizeof out - n, "  bus %03d dev %03d  %04x:%04x  speed=%d\n",
                      libusb_get_bus_number(list[i]), libusb_get_device_address(list[i]),
                      d.idVendor, d.idProduct, libusb_get_device_speed(list[i]));
    }
    if (cnt >= 0) libusb_free_device_list(list, 1);
    libusb_exit(c);
    return (*env)->NewStringUTF(env, out);
}

/* camFd < 0: direct mode, else fd mode (-1 = absent). camera=false (direct): motor only. */
JNIEXPORT jstring JNICALL FN(nativeOpen)(JNIEnv *env, jclass cls, jint camFd, jint motorFd, jint audioFd,
                                         jboolean motor, jboolean camera) {
    (void)cls;
    pthread_mutex_lock(&ctl);
    if (fctx) { pthread_mutex_unlock(&ctl); return js(env, "already open (%s)\n", open_mode); }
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
        return js(env, "ERROR freenect_open_device: %d (see the Kinect log)\n", r);
    }
    if (camera) {
        /* The factory raw->mm table and depth->colour registration of this device (read at open). */
        if (kreg_ok) { freenect_destroy_registration(&kreg); kreg_ok = 0; }
        kreg = freenect_copy_registration(fdev);
        kreg_ok = kreg.raw_to_mm_shift && kreg.registration_table && kreg.depth_to_rgb_shift;
        if (!kb_has_lut() && kreg.raw_to_mm_shift) kb_set_lut(kreg.raw_to_mm_shift, 2048);
        logf_("raw->mm table: %s, registration: %s", kb_has_lut() ? "loaded" : "MISSING", kreg_ok ? "loaded" : "MISSING");
    }
    open_mode = fdmode ? "fd" : camera ? "direct" : "direct (motor only)";
    cam_open = camera ? 1 : 0;
    ev_errors = 0;
    ev_running = 1;
    ev_started = pthread_create(&ev_thread, NULL, ev_loop, NULL) == 0;
    if (cam_open) {
        body_running = 1;
        body_started = pthread_create(&body_thread, NULL, body_loop, NULL) == 0;
    }
    logf_("opened in %s mode, motor=%d", open_mode, (int)motor);
    pthread_mutex_unlock(&ctl);
    return js(env, "opened (%s mode)\n", open_mode);
}

/* video: 0 none, 1 colour (raw Bayer), 2 IR (raw 10-bit). The sensor gives one of them at a time. */
JNIEXPORT jstring JNICALL FN(nativeStart)(JNIEnv *env, jclass cls, jboolean depth, jint video) {
    (void)cls;
    pthread_mutex_lock(&ctl);
    if (!fdev) { pthread_mutex_unlock(&ctl); return js(env, "ERROR not open\n"); }
    if (!cam_open) { pthread_mutex_unlock(&ctl); return js(env, "ERROR opened motor-only\n"); }
    /* Depth keeps running when only the colour / IR stream changes: stopping it turns the Kinect's IR
     * projector off, and its depth then wanders for a couple of minutes while it warms up again (p1
     * 2026-10-29: the wall's apparent yaw moved 4 deg). Every calibration (colour on) and every NVR
     * camera start used to restart it, so the calibration's scans were taken in that warm-up. */
    int keep_depth = depth && depth_on;
    if (keep_depth) {
        if (video_kind) freenect_stop_video(fdev);
        video_kind = 0;
    } else {
        stop_streams_locked();
    }
    char msg[512];
    size_t n = 0;
    if (keep_depth) {
        n += snprintf(msg + n, sizeof msg - n, "depth: kept running\n");
    } else if (depth) {
        freenect_frame_mode m = freenect_find_depth_mode(FREENECT_RESOLUTION_MEDIUM, FREENECT_DEPTH_11BIT_PACKED);
        int r = m.is_valid ? freenect_set_depth_mode(fdev, m) : -1;
        if (r == 0) {
            stream_alloc(&depth_s, m.width, m.height, m.bytes);
            freenect_set_depth_callback(fdev, depth_cb);
            sip_held = sip_trimmed = 0; /* a new stream submits all its transfers */
            sip_open_at = 0;
            r = freenect_start_depth(fdev);
        }
        depth_on = r == 0;
        n += snprintf(msg + n, sizeof msg - n, "depth %dx%d raw: %s\n", m.width, m.height, r == 0 ? "started" : "FAILED");
    }
    if (video == 1 || video == 2) {
        freenect_frame_mode m = freenect_find_video_mode(FREENECT_RESOLUTION_MEDIUM,
                                                         video == 1 ? FREENECT_VIDEO_BAYER : FREENECT_VIDEO_IR_10BIT_PACKED);
        int r = m.is_valid ? freenect_set_video_mode(fdev, m) : -1;
        if (r == 0) {
            stream_alloc(&video_s, m.width, m.height, m.bytes);
            video_mean = -1;
            pthread_mutex_lock(&frames); light_n = 0; pthread_mutex_unlock(&frames);
            freenect_set_video_callback(fdev, video_cb);
            r = freenect_start_video(fdev);
        }
        video_kind = r == 0 ? video : 0;
        n += snprintf(msg + n, sizeof msg - n, "video %s %dx%d: %s\n", video == 1 ? "colour" : "IR",
                      m.width, m.height, r == 0 ? "started" : "FAILED");
    }
    if (n == 0) snprintf(msg, sizeof msg, "streams stopped\n");
    logf_("%s", msg);
    pthread_mutex_unlock(&ctl);
    return (*env)->NewStringUTF(env, msg);
}

JNIEXPORT jstring JNICALL FN(nativeClose)(JNIEnv *env, jclass cls) {
    (void)cls;
    pthread_mutex_lock(&ctl);
    int was = fctx != NULL;
    close_locked();
    pthread_mutex_unlock(&ctl);
    return js(env, was ? "closed\n" : "was not open\n");
}

static double stream_fps(stream_t *s) {
    double span = s->t_last - s->t_first;
    return s->count > 1 && span > 0 ? (s->count - 1) * 1000.0 / span : 0.0;
}

/* [open, camOpen, depthOn, depthCount, depthFps, depthAgeMs, videoKind, videoCount, videoFps, videoAgeMs,
 *  eventErrors] */
JNIEXPORT jdoubleArray JNICALL FN(nativeNumbers)(JNIEnv *env, jclass cls) {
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

/* libfreenect's CMOS register read (flags.c, linked into this library). */
uint16_t read_cmos_register(freenect_device *dev, uint16_t reg);

/* Room light (plan lamp-light-gate v1/v2): [ok, colour mean 0..255 (of the last LIGHT_AVG frames),
 * exposure us chosen by the auto exposure, colour frames since the stream started, raw global gain
 * (0x2F), raw green1 gain (0x2B), spread of those frames (max - min, 0..255), frames averaged].
 * Only while the colour stream runs. */
#define LIGHT_AVG 4
JNIEXPORT jdoubleArray JNICALL FN(nativeLight)(JNIEnv *env, jclass cls) {
    (void)cls;
    jdouble v[8] = { 0, -1, -1, 0, -1, -1, -1, 0 };
    pthread_mutex_lock(&ctl);
    if (fdev && video_kind == 1) {
        int us = 0;
        if (freenect_get_exposure(fdev, &us) == 0 && us > 0) v[2] = us;
        uint16_t g = read_cmos_register(fdev, 0x002F), g1 = read_cmos_register(fdev, 0x002B);
        if (g != UINT16_MAX) v[4] = g;
        if (g1 != UINT16_MAX) v[5] = g1;
        pthread_mutex_lock(&frames);
        long k = light_n < LIGHT_AVG ? light_n : LIGHT_AVG;
        if (k > 0) {
            double sum = 0, lo = 1e9, hi = -1;
            for (long i = 0; i < k; i++) {
                double m = light_ring[(light_n - 1 - i) % LIGHT_RING];
                sum += m; if (m < lo) lo = m; if (m > hi) hi = m;
            }
            v[1] = sum / k; v[6] = hi - lo; v[7] = (double)k;
        }
        v[3] = (double)video_s.count;
        pthread_mutex_unlock(&frames);
        v[0] = v[1] >= 0 && v[2] > 0;
    }
    pthread_mutex_unlock(&ctl);
    jdoubleArray a = (*env)->NewDoubleArray(env, 8);
    (*env)->SetDoubleArrayRegion(env, a, 0, 8, v);
    return a;
}

/* [eventThreadCpuPct, depthCallbackMs, videoCallbackMs, bodyStepMs, bodyThreadCpuPct, frameConvertMs] */
JNIEXPORT jdoubleArray JNICALL FN(nativeStages)(JNIEnv *env, jclass cls) {
    (void)cls;
    jdouble v[6] = { ev_started ? ev_cpu_pct : 0, t_depth_cb, t_video_cb, t_body,
                     body_started && body_hz > 0 ? body_cpu_pct : 0, t_frame };
    jdoubleArray a = (*env)->NewDoubleArray(env, 6);
    (*env)->SetDoubleArrayRegion(env, a, 0, 6, v);
    return a;
}

/* [ok, tiltDeg, motorStatus, ax, ay, az] (m/s^2) */
JNIEXPORT jdoubleArray JNICALL FN(nativeAccel)(JNIEnv *env, jclass cls) {
    (void)cls;
    jdouble v[6] = { 0 };
    pthread_mutex_lock(&ctl);
    if (fdev && freenect_update_tilt_state(fdev) >= 0) {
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

JNIEXPORT jstring JNICALL FN(nativeTilt)(JNIEnv *env, jclass cls, jdouble degs) {
    (void)cls;
    pthread_mutex_lock(&ctl);
    int r = fdev ? freenect_set_tilt_degs(fdev, degs) : -99;
    pthread_mutex_unlock(&ctl);
    return js(env, r == 0 ? "tilt -> %.0f deg\n" : "ERROR tilt %.0f: %d\n", degs, r);
}

JNIEXPORT jstring JNICALL FN(nativeLed)(JNIEnv *env, jclass cls, jint led) {
    (void)cls;
    pthread_mutex_lock(&ctl);
    int r = fdev ? freenect_set_led(fdev, (freenect_led_options)led) : -99;
    pthread_mutex_unlock(&ctl);
    return js(env, r == 0 ? "led -> %d\n" : "ERROR led %d: %d\n", led, r);
}

JNIEXPORT jstring JNICALL FN(nativeLog)(JNIEnv *env, jclass cls) {
    (void)cls;
    pthread_mutex_lock(&logmu);
    jstring s = (*env)->NewStringUTF(env, loglen ? logbuf : "(empty)\n");
    pthread_mutex_unlock(&logmu);
    return s;
}

/* ---- JNI: viewers ---- */

JNIEXPORT void JNICALL FN(nativeSetViewer)(JNIEnv *env, jclass cls, jboolean on) {
    (void)env; (void)cls;
    viewer = on ? 1 : 0;
    if (!on) {
        pthread_mutex_lock(&frames);
        depth_s.valid = video_s.valid = 0;
        pthread_mutex_unlock(&frames);
    }
}

/* kind 0 depth, 1 colour, 2 IR; step 1/2/4. ARGB into [out]; returns [w, h] packed as w<<16|h, 0 = none. */
JNIEXPORT jint JNICALL FN(nativeFrame)(JNIEnv *env, jclass cls, jint kind, jint step, jintArray out) {
    (void)cls;
    if (step != 1 && step != 2 && step != 4) step = 2;
    if (kind == 1 && step < 2) step = 2;
    jint res = 0;
    double t0 = now_ms();
    pthread_mutex_lock(&frames);
    stream_t *s = kind == 0 ? &depth_s : &video_s;
    int ok = s->buf && s->valid && (kind == 0 ? depth_on : video_kind == kind);
    int w = kind == 2 ? KB_IR_W / step : KB_DEPTH_W / step, h = kind == 2 ? KB_IR_H / step : KB_DEPTH_H / step;
    if (ok && (*env)->GetArrayLength(env, out) >= w * h) {
        jint *px = (*env)->GetPrimitiveArrayCritical(env, out, NULL);
        if (px) {
            if (kind == 0) kb_depth_argb(s->buf, step, (uint32_t *)px);
            else if (kind == 1) kb_bayer_argb(s->buf, step, (uint32_t *)px);
            else kb_ir_argb(s->buf, step, (uint32_t *)px);
            (*env)->ReleasePrimitiveArrayCritical(env, out, px, 0);
            res = (w << 16) | h;
        }
    }
    pthread_mutex_unlock(&frames);
    if (res) EMA(t_frame, now_ms() - t0);
    return res;
}

/* kind 0 depth, 1 colour, 2 IR; step 1/2/4. NV12 into [out] (Y then interleaved U,V, ow*oh*3/2
 * bytes); returns [w, h] packed as w<<16|h, 0 = none. For the hardware H.264 encoder (plan
 * kinect-nvr-camera v4 2.1): no ARGB round trip, one colour pixel per 2x2 Bayer block. */
JNIEXPORT jint JNICALL FN(nativeFrameNv12)(JNIEnv *env, jclass cls, jint kind, jint step, jbyteArray out) {
    (void)cls;
    if (step != 1 && step != 2 && step != 4) step = 2;
    if (kind == 1 && step < 2) step = 2;
    jint res = 0;
    double t0 = now_ms();
    pthread_mutex_lock(&frames);
    stream_t *s = kind == 0 ? &depth_s : &video_s;
    int ok = s->buf && s->valid && (kind == 0 ? depth_on : video_kind == kind);
    int w = kind == 2 ? KB_IR_W / step : KB_DEPTH_W / step, h = kind == 2 ? KB_IR_H / step : KB_DEPTH_H / step;
    int need = w * h * 3 / 2;
    if (ok && (*env)->GetArrayLength(env, out) >= need) {
        jbyte *px = (*env)->GetByteArrayElements(env, out, NULL);
        if (px) {
            if (kind == 0) kb_depth_nv12(s->buf, step, (uint8_t *)px);
            else if (kind == 1) kb_bayer_nv12(s->buf, step, (uint8_t *)px);
            else kb_ir_nv12(s->buf, step, (uint8_t *)px);
            (*env)->ReleaseByteArrayElements(env, out, px, 0);
            res = (w << 16) | h;
        }
    }
    pthread_mutex_unlock(&frames);
    if (res) EMA(t_frame, now_ms() - t0);
    return res;
}

/* ---- JNI: projector calibration capture (kcal.c) ---- */

JNIEXPORT jint JNICALL FN(nativeCalStart)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    cal_on = 0;
    if (kc_reset() != 0) return -1;
    cal_on = 1;
    return kreg_ok ? 0 : -2;
}

JNIEXPORT void JNICALL FN(nativeCalStop)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    cal_on = 0;
    kc_free();
}

JNIEXPORT void JNICALL FN(nativeCalDepth)(JNIEnv *env, jclass cls, jboolean on) {
    (void)env; (void)cls;
    kc_depth_on(on ? 1 : 0);
}

JNIEXPORT jint JNICALL FN(nativeCalDepthFrames)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return kc_depth_frames();
}

JNIEXPORT void JNICALL FN(nativeCalArm)(JNIEnv *env, jclass cls, jint slot, jint frames, jint skip) {
    (void)env; (void)cls;
    kc_arm(slot, frames, skip);
}

JNIEXPORT jint JNICALL FN(nativeCalGot)(JNIEnv *env, jclass cls, jint slot) {
    (void)env; (void)cls;
    return kc_got(slot);
}

JNIEXPORT jfloat JNICALL FN(nativeCalBit)(JNIEnv *env, jclass cls, jint axis, jint bit) {
    (void)env; (void)cls;
    return kc_bit(axis, bit);
}

/* Colour camera auto exposure + white balance on/off (locked while the patterns run). 0 = ok. */
JNIEXPORT jint JNICALL FN(nativeCalAutoExposure)(JNIEnv *env, jclass cls, jboolean on) {
    (void)env; (void)cls;
    pthread_mutex_lock(&ctl);
    int r = -99;
    if (fdev) {
        freenect_flag_value v = on ? FREENECT_ON : FREENECT_OFF;
        r = freenect_set_flag(fdev, FREENECT_AUTO_EXPOSURE, v);
        int r2 = freenect_set_flag(fdev, FREENECT_AUTO_WHITE_BALANCE, v);
        if (r == 0) r = r2;
    }
    pthread_mutex_unlock(&ctl);
    logf_("calibration: colour auto exposure %s: %d", on ? "on" : "off", r);
    return r;
}

/* Correspondences (KC_CELL_FIELDS floats each) into [out]; [stats] = depth valid, mapped, contrast, decoded. */
JNIEXPORT jint JNICALL FN(nativeCalCells)(JNIEnv *env, jclass cls, jint nx, jint ny, jfloat minCon, jint minPx,
                                          jint maxMoveMm, jfloatArray out, jintArray stats) {
    (void)cls;
    if (!kreg_ok) return -2;
    int max = (*env)->GetArrayLength(env, out) / KC_CELL_FIELDS;
    float *buf = malloc((size_t)max * KC_CELL_FIELDS * sizeof(float) + 1);
    if (!buf) return -1;
    int st[4];
    kc_reg reg = { (const int32_t (*)[2])kreg.registration_table, kreg.depth_to_rgb_shift, 10000,
                   kreg.reg_pad_info.start_lines };
    int n = kc_cells(&reg, nx, ny, minCon, minPx, maxMoveMm, 80, buf, max, st);
    (*env)->SetFloatArrayRegion(env, out, 0, n * KC_CELL_FIELDS, buf);
    if ((*env)->GetArrayLength(env, stats) >= 4) (*env)->SetIntArrayRegion(env, stats, 0, 4, st);
    free(buf);
    return n;
}

/* Quick check spots (kc_spots) into [out], KC_SPOT_FIELDS floats each. */
JNIEXPORT jint JNICALL FN(nativeCalSpots)(JNIEnv *env, jclass cls, jfloat minCon, jint minPx, jint maxPx, jfloatArray out) {
    (void)cls;
    int max = (*env)->GetArrayLength(env, out) / KC_SPOT_FIELDS;
    float *buf = malloc((size_t)max * KC_SPOT_FIELDS * sizeof(float) + 1);
    if (!buf) return -1;
    int n = kc_spots(minCon, minPx, maxPx, buf, max);
    if (n > 0) (*env)->SetFloatArrayRegion(env, out, 0, n * KC_SPOT_FIELDS, buf);
    free(buf);
    return n;
}

/* Quick check: spots (KC_SPOT_FIELDS floats each, from nativeCalSpots) -> depth (4 floats each) into [out]. */
JNIEXPORT jint JNICALL FN(nativeCalSpotDepth)(JNIEnv *env, jclass cls, jfloatArray spots, jint n, jfloat radius,
                                              jint maxMoveMm, jfloatArray out) {
    (void)cls;
    if (!kreg_ok) return -2;
    if (n <= 0 || (*env)->GetArrayLength(env, spots) < n * KC_SPOT_FIELDS || (*env)->GetArrayLength(env, out) < n * 4) return 0;
    float *sp = malloc((size_t)n * KC_SPOT_FIELDS * sizeof(float)), *o = malloc((size_t)n * 4 * sizeof(float));
    if (!sp || !o) { free(sp); free(o); return -1; }
    (*env)->GetFloatArrayRegion(env, spots, 0, n * KC_SPOT_FIELDS, sp);
    kc_reg reg = { (const int32_t (*)[2])kreg.registration_table, kreg.depth_to_rgb_shift, 10000,
                   kreg.reg_pad_info.start_lines };
    int r = kc_spot_depth(&reg, sp, n, radius, maxMoveMm, o);
    (*env)->SetFloatArrayRegion(env, out, 0, n * 4, o);
    free(sp); free(o);
    return r;
}

/* ---- JNI: body pipeline ---- */

JNIEXPORT void JNICALL FN(nativeBodyRate)(JNIEnv *env, jclass cls, jint hz) {
    (void)env; (void)cls;
    body_hz = hz < 0 ? 0 : hz > 30 ? 30 : hz;
}

/* Ball-sized things in every body record ("KBL1", kball.h) of [mm] across, 0 = off; returns its cost, ms a frame. */
JNIEXPORT jdouble JNICALL FN(nativeBalls)(JNIEnv *env, jclass cls, jint mm) {
    (void)env; (void)cls;
    ball_on = mm > 0 ? mm : 0;
    return mm > 0 ? t_ball : 0;
}

/* Depth read at [hz] frames a second while the stream runs on (sip above); 0 = every frame. */
JNIEXPORT void JNICALL FN(nativeSip)(JNIEnv *env, jclass cls, jint hz) {
    (void)env; (void)cls;
    sip_hz = hz < 0 ? 0 : hz > 15 ? 15 : hz;
}

/* [sipHz, windowMs (release to frame, EMA), leadMs, frames, misses] */
JNIEXPORT jdoubleArray JNICALL FN(nativeSipStats)(JNIEnv *env, jclass cls) {
    (void)cls;
    jdouble v[5] = { sip_hz, sip_window, sip_lead, (double)sip_frames, (double)sip_misses };
    jdoubleArray a = (*env)->NewDoubleArray(env, 5);
    (*env)->SetDoubleArrayRegion(env, a, 0, 5, v);
    return a;
}

JNIEXPORT void JNICALL FN(nativeSetMount)(JNIEnv *env, jclass cls, jfloat pitch, jfloat mount) {
    (void)env; (void)cls;
    kb_set_mount(pitch, mount);
}

/* Body tracking v2 (plan 2026-10-18-polyorama-kinect-body-tracking-v2, 1.1 / 3.x). */
JNIEXPORT void JNICALL FN(nativeSetRoll)(JNIEnv *env, jclass cls, jfloat roll) {
    (void)env; (void)cls;
    kb_set_roll(roll);
}

JNIEXPORT void JNICALL FN(nativeFineBudget)(JNIEnv *env, jclass cls, jfloat ms) {
    (void)env; (void)cls;
    kb_set_fine_budget(ms);
}

JNIEXPORT void JNICALL FN(nativeFgMode)(JNIEnv *env, jclass cls, jint mode) {
    (void)env; (void)cls;
    kb_set_fg_mode(mode);
}

/* Mount height from the floor plane with pitch and roll (m), < 0 without a clear floor. */
JNIEXPORT jfloat JNICALL FN(nativeFloor2)(JNIEnv *env, jclass cls, jfloat pitch, jfloat roll) {
    (void)env; (void)cls;
    static uint16_t g[KB_N];
    pthread_mutex_lock(&gridmu);
    int have = grid_seq != 0 && depth_on;
    if (have) memcpy(g, grid_new, sizeof g);
    pthread_mutex_unlock(&gridmu);
    return have ? kb_measure_floor2(g, pitch, roll) : -1;
}

/* The empty room's floor plane as applied (plan kinect-tracking-v3 T2.2): state (1 applied, -1 implausible,
 * 0 not yet), pitch, roll, height, rms, pitch correction, cells. */
JNIEXPORT jint JNICALL FN(nativeFloorState)(JNIEnv *env, jclass cls, jfloatArray out) {
    (void)cls;
    float v[6];
    pthread_mutex_lock(&kbmu);
    int st = kb_floor_state(v);
    pthread_mutex_unlock(&kbmu);
    (*env)->SetFloatArrayRegion(env, out, 0, 6, v);
    return st;
}

JNIEXPORT void JNICALL FN(nativeLearn)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    pthread_mutex_lock(&kbmu);
    kb_learn_start();
    pthread_mutex_unlock(&kbmu);
}

JNIEXPORT void JNICALL FN(nativeForget)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    pthread_mutex_lock(&kbmu);
    kb_forget();
    pthread_mutex_unlock(&kbmu);
}

/* [learning, hasBackground] */
JNIEXPORT jint JNICALL FN(nativeBgState)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    static uint16_t tmp[KB_N];
    pthread_mutex_lock(&kbmu);
    int s = (kb_learning() ? 1 : 0) | (kb_get_background(tmp) ? 2 : 0);
    pthread_mutex_unlock(&kbmu);
    return s;
}

JNIEXPORT jboolean JNICALL FN(nativeGetBackground)(JNIEnv *env, jclass cls, jshortArray out) {
    (void)cls;
    static uint16_t tmp[KB_N];
    pthread_mutex_lock(&kbmu);
    int ok = kb_get_background(tmp);
    pthread_mutex_unlock(&kbmu);
    if (ok) (*env)->SetShortArrayRegion(env, out, 0, KB_N, (const jshort *)tmp);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL FN(nativeSetBackground)(JNIEnv *env, jclass cls, jshortArray in) {
    (void)cls;
    static uint16_t tmp[KB_N];
    if (in && (*env)->GetArrayLength(env, in) >= KB_N) (*env)->GetShortArrayRegion(env, in, 0, KB_N, (jshort *)tmp);
    pthread_mutex_lock(&kbmu);
    kb_set_background(in ? tmp : NULL);
    pthread_mutex_unlock(&kbmu);
}

/* Waits up to [timeoutMs] for a record newer than [afterSeq]; copies it into [out].
 * Returns the record length (0 = timeout); the record's own seq is in its header. */
JNIEXPORT jint JNICALL FN(nativeWaitBody)(JNIEnv *env, jclass cls, jbyteArray out, jint afterSeq, jint timeoutMs) {
    (void)cls;
    static uint8_t tmp[REC_CAP];
    struct timespec until;
    clock_gettime(CLOCK_REALTIME, &until);
    until.tv_sec += timeoutMs / 1000;
    until.tv_nsec += (long)(timeoutMs % 1000) * 1000000L;
    if (until.tv_nsec >= 1000000000L) { until.tv_sec++; until.tv_nsec -= 1000000000L; }
    pthread_mutex_lock(&recmu);
    while (rec_seq == (uint32_t)afterSeq || rec_len == 0) {
        if (pthread_cond_timedwait(&reccv, &recmu, &until) == ETIMEDOUT) break;
    }
    int n = (rec_seq != (uint32_t)afterSeq && rec_len > 0) ? rec_len : 0;
    if (n) memcpy(tmp, rec_buf, n);
    pthread_mutex_unlock(&recmu);
    if (n && (*env)->GetArrayLength(env, out) >= n) (*env)->SetByteArrayRegion(env, out, 0, n, (const jbyte *)tmp);
    else n = 0;
    return n;
}

/* Seq of the newest record (the feed's own counter, not the kbody frame counter). */
JNIEXPORT jint JNICALL FN(nativeBodySeq)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    pthread_mutex_lock(&recmu);
    jint s = (jint)rec_seq;
    pthread_mutex_unlock(&recmu);
    return s;
}

/* [validPct, <1, 1-2, 2-3, 3-4, >=4 m] from the newest grid; null without depth. */
JNIEXPORT jintArray JNICALL FN(nativeCoverage)(JNIEnv *env, jclass cls) {
    (void)cls;
    static uint16_t g[KB_N];
    pthread_mutex_lock(&gridmu);
    int have = grid_seq != 0 && depth_on;
    if (have) memcpy(g, grid_new, sizeof g);
    pthread_mutex_unlock(&gridmu);
    if (!have) return NULL;
    jint v[6];
    int valid, bins[5];
    kb_coverage(g, &valid, bins);
    v[0] = valid;
    for (int k = 0; k < 5; k++) v[k + 1] = bins[k];
    jintArray a = (*env)->NewIntArray(env, 6);
    (*env)->SetIntArrayRegion(env, a, 0, 6, v);
    return a;
}

/* Mount height from the floor plane (m), < 0 without a clear floor or without depth. */
JNIEXPORT jfloat JNICALL FN(nativeFloor)(JNIEnv *env, jclass cls, jfloat pitch) {
    (void)env; (void)cls;
    static uint16_t g[KB_N];
    pthread_mutex_lock(&gridmu);
    int have = grid_seq != 0 && depth_on;
    if (have) memcpy(g, grid_new, sizeof g);
    pthread_mutex_unlock(&gridmu);
    return have ? kb_measure_floor(g, pitch) : -1;
}

/* Copies the newest 160x120 mm grid (dev recorder, plan 1.5). Returns the grid seq, 0 = none. */
JNIEXPORT jint JNICALL FN(nativeGrid)(JNIEnv *env, jclass cls, jshortArray out) {
    (void)cls;
    static uint16_t g[KB_N];
    pthread_mutex_lock(&gridmu);
    jint seq = depth_on ? (jint)grid_seq : 0;
    if (seq) memcpy(g, grid_new, sizeof g);
    pthread_mutex_unlock(&gridmu);
    if (seq) (*env)->SetShortArrayRegion(env, out, 0, KB_N, (const jshort *)g);
    return seq;
}

/* ==== Raw depth recorder (plan stick-fight SF7, dev only) ====
 * Every packed 640x480 depth frame, deflated, into one file for kreplay on the host: the body
 * pipeline (grid + full-resolution windows) runs there on exactly what the unit saw. "KDR1" header:
 * magic, version u32, pitch, mount, roll f32, lut 2048 x u16, has_bg u32, background KB_N x u16;
 * then per frame: "KDF1", seq u32, t_ms i64 (CLOCK_BOOTTIME), zlen u32, zlib bytes. A ring of
 * DR_SLOTS frames decouples the depth callback from DR_THREADS writers (deflate level 1 is ~60 ms a
 * frame on an A53; the eMMC takes ~4.5 MB/s, too slow for raw frames); a full ring drops (counted, as a
 * gap in seq). Frames may land out of order: the reader sorts by seq. [every] 2 keeps every other frame. */
#include <zlib.h>
#define DR_SLOTS 8
#define DR_THREADS 2
#define DR_MAGIC 0x3152444bu  /* "KDR1" */
#define DR_FRAME 0x3146444bu  /* "KDF1" */
static pthread_mutex_t drmu = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t drcv = PTHREAD_COND_INITIALIZER;
static pthread_mutex_t drfmu = PTHREAD_MUTEX_INITIALIZER; /* the file */
static uint8_t *dr_buf[DR_SLOTS];
static int64_t dr_t[DR_SLOTS];
static uint32_t dr_s[DR_SLOTS];
static int dr_head, dr_count;
static int dr_started, dr_every = 1, dr_live;
static uint32_t dr_offered;
static int64_t dr_until;
static long dr_frames, dr_dropped, dr_bytes;
static double dr_zms, dr_wms; /* deflate / write ms per frame (sums) */
static uint32_t dr_seq;
static FILE *dr_f;
static pthread_t dr_thread[DR_THREADS];

/* Depth callback side: copies the frame into a free slot (never waits). */
static void dr_push(const void *data, int64_t t) {
    pthread_mutex_lock(&drmu);
    if (dr_on && t > dr_until) dr_on = 0;
    if (dr_on && (dr_offered++ % (uint32_t)dr_every) == 0) {
        ++dr_seq;
        if (dr_count == DR_SLOTS) dr_dropped++;
        else {
            int k = (dr_head + dr_count) % DR_SLOTS;
            memcpy(dr_buf[k], data, KB_DEPTH_PACKED_BYTES);
            dr_t[k] = t;
            dr_s[k] = dr_seq;
            dr_count++;
        }
    }
    pthread_cond_broadcast(&drcv);
    pthread_mutex_unlock(&drmu);
}

static void *dr_loop(void *arg) {
    (void)arg;
    setpriority(PRIO_PROCESS, (id_t)gettid(), 10); /* the body pipeline and the game come first */
    uLongf cap = compressBound(KB_DEPTH_PACKED_BYTES);
    uint8_t *z = malloc(cap), *raw = malloc(KB_DEPTH_PACKED_BYTES);
    for (;;) {
        pthread_mutex_lock(&drmu);
        while (dr_count == 0 && dr_on) {
            struct timespec until;
            clock_gettime(CLOCK_REALTIME, &until);
            until.tv_nsec += 200 * 1000000L;
            if (until.tv_nsec >= 1000000000L) { until.tv_sec++; until.tv_nsec -= 1000000000L; }
            pthread_cond_timedwait(&drcv, &drmu, &until);
            if (boot_ms() > dr_until) dr_on = 0;
        }
        if (dr_count == 0) { pthread_mutex_unlock(&drmu); break; }
        int k = dr_head;
        memcpy(raw, dr_buf[k], KB_DEPTH_PACKED_BYTES);
        int64_t t = dr_t[k];
        uint32_t s = dr_s[k];
        dr_head = (dr_head + 1) % DR_SLOTS;
        dr_count--;
        pthread_mutex_unlock(&drmu);
        uLongf zl = cap;
        double t0 = now_ms();
        if (compress2(z, &zl, raw, KB_DEPTH_PACKED_BYTES, 1) != Z_OK) continue;
        double t1 = now_ms();
        uint32_t hdr[2] = { DR_FRAME, s }, zl32 = (uint32_t)zl;
        pthread_mutex_lock(&drfmu);
        int ok = fwrite(hdr, 4, 2, dr_f) == 2 && fwrite(&t, 8, 1, dr_f) == 1 &&
                 fwrite(&zl32, 4, 1, dr_f) == 1 && fwrite(z, 1, zl, dr_f) == zl;
        pthread_mutex_unlock(&drfmu);
        pthread_mutex_lock(&drmu);
        if (ok) { dr_frames++; dr_bytes += 20 + (long)zl; dr_zms += t1 - t0; dr_wms += now_ms() - t1; }
        else dr_on = 0; /* disk full: stop, keep what we have */
        pthread_mutex_unlock(&drmu);
    }
    free(z); free(raw);
    pthread_mutex_lock(&drmu);
    int last = --dr_live == 0;
    if (last) { for (int i = 0; i < DR_SLOTS; i++) { free(dr_buf[i]); dr_buf[i] = NULL; } fclose(dr_f); dr_f = NULL; }
    pthread_mutex_unlock(&drmu);
    if (last) logf_("depth recorder: %ld frames, %ld dropped, %ld bytes", dr_frames, dr_dropped, dr_bytes);
    return NULL;
}

static void dr_join(void) {
    for (int i = 0; i < DR_THREADS; i++) if (dr_started & (1 << i)) pthread_join(dr_thread[i], NULL);
    dr_started = 0;
}

/* Starts recording [seconds] (1..300) of every [every]th frame into [path]; null or seconds <= 0 stops.
 * Returns a status line. */
JNIEXPORT jstring JNICALL FN(nativeDepthRec)(JNIEnv *env, jclass cls, jstring jpath, jint seconds, jint every,
                                             jfloat pitch, jfloat mount, jfloat roll) {
    (void)cls;
    if (seconds <= 0 || jpath == NULL) {
        pthread_mutex_lock(&drmu);
        dr_on = 0;
        pthread_cond_broadcast(&drcv);
        pthread_mutex_unlock(&drmu);
        dr_join();
        return js(env, "stopped: %ld frames, %ld dropped, %ld bytes", dr_frames, dr_dropped, dr_bytes);
    }
    if (dr_started) {
        pthread_mutex_lock(&drmu);
        int on = dr_on;
        pthread_mutex_unlock(&drmu);
        if (on) return js(env, "busy");
        dr_join();
    }
    if (!kb_has_lut()) return js(env, "error: no raw->mm table yet (open the Kinect first)");
    const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
    dr_f = fopen(path, "wb");
    (*env)->ReleaseStringUTFChars(env, jpath, path);
    if (!dr_f) return js(env, "error: open: %s", strerror(errno));
    static uint16_t bgcopy[KB_N];
    pthread_mutex_lock(&kbmu);
    uint32_t has_bg = (uint32_t)kb_get_background(bgcopy);
    pthread_mutex_unlock(&kbmu);
    uint32_t head[2] = { DR_MAGIC, 1 };
    float f3[3] = { pitch, mount, roll };
    fwrite(head, 4, 2, dr_f);
    fwrite(f3, 4, 3, dr_f);
    fwrite(kb_lut(), 2, 2048, dr_f);
    fwrite(&has_bg, 4, 1, dr_f);
    fwrite(bgcopy, 2, KB_N, dr_f);
    pthread_mutex_lock(&drmu);
    for (int i = 0; i < DR_SLOTS; i++) dr_buf[i] = malloc(KB_DEPTH_PACKED_BYTES);
    dr_head = dr_count = 0;
    dr_frames = dr_dropped = 0;
    dr_zms = dr_wms = 0;
    dr_bytes = 28 + 4096 + 4 + KB_N * 2;
    dr_seq = dr_offered = 0;
    dr_every = every < 1 ? 1 : every > 4 ? 4 : every;
    dr_live = DR_THREADS;
    dr_until = boot_ms() + (int64_t)(seconds > 300 ? 300 : seconds) * 1000;
    dr_on = 1;
    pthread_mutex_unlock(&drmu);
    for (int i = 0; i < DR_THREADS; i++) {
        if (pthread_create(&dr_thread[i], NULL, dr_loop, NULL) == 0) dr_started |= 1 << i;
        else { pthread_mutex_lock(&drmu); dr_live--; pthread_mutex_unlock(&drmu); }
    }
    if (!dr_started) { pthread_mutex_lock(&drmu); dr_on = 0; pthread_mutex_unlock(&drmu); fclose(dr_f); dr_f = NULL;
                       return js(env, "error: thread"); }
    logf_("depth recorder: %d s, every %d", seconds, dr_every);
    return js(env, "recording %d s, every %d frame(s)", seconds, dr_every);
}

/* [on, frames, dropped, bytes, deflate us/frame, write us/frame] */
JNIEXPORT jlongArray JNICALL FN(nativeDepthRecState)(JNIEnv *env, jclass cls) {
    (void)cls;
    jlong v[6];
    pthread_mutex_lock(&drmu);
    v[0] = dr_on || dr_count > 0; v[1] = dr_frames; v[2] = dr_dropped; v[3] = dr_bytes;
    v[4] = dr_frames ? (jlong)(dr_zms * 1000 / dr_frames) : 0; v[5] = dr_frames ? (jlong)(dr_wms * 1000 / dr_frames) : 0;
    pthread_mutex_unlock(&drmu);
    jlongArray a = (*env)->NewLongArray(env, 6);
    (*env)->SetLongArrayRegion(env, a, 0, 6, v);
    return a;
}

/* ==== Microphones (plan kinect-microphone K1/K2) ====
 * A second libfreenect context that opens only the audio subdevice, so it never disturbs the camera
 * and motor session above. On a 1414 the audio part boots into its bootloader (045e:02ad); opening it
 * uploads audios.bin (the user's own copy, handed in from Kotlin; never shipped) and waits for the
 * device to come back with the audio firmware (two interfaces). Then 4 mics at 16 kHz, 32-bit, plus a
 * 16-bit beam-formed/echo-cancelled channel. Only levels and a coarse direction leave this file. */
#include <math.h>
#include <libfreenect_audio.h>
#include "kaudio.h"

static pthread_mutex_t amu = PTHREAD_MUTEX_INITIALIZER;   /* audio open/close */
static pthread_mutex_t astat = PTHREAD_MUTEX_INITIALIZER; /* audio stats */
static libusb_context *ausb;
static freenect_context *actx;
static freenect_device *adev;
static pthread_t a_thread;
static volatile int a_running;
static int a_started, a_streaming;
static volatile int a_dead;              /* stream stopped delivering (device gone / re-enumerated) */
#define A_STALL_MS 2000                  /* no block for this long = dead stream */
static unsigned char *a_fw;

/* Mic x positions (m), leftmost..rightmost, as seen from the Kinect's front. */
static const double MIC_X[4] = { -0.113, 0.036, 0.076, 0.113 };
#define A_RATE 16000.0
#define A_MAXLAG 12   /* outer pair 0.226 m = 10.5 samples at 16 kHz */
#define A_WIN 4000    /* samples per stats window (0.25 s) */

static double a_sq[5], a_peak;           /* running window: mic1..4, cancelled */
static long a_n;                          /* samples in window */
static double a_xc[2 * A_MAXLAG + 1];     /* mic1 x mic4 cross-correlation in window */
static double a_db[5], a_peak_db = -120, a_dir = NAN, a_dir_conf;
static long a_total, a_blocks;
static double a_t0, a_rate;
static double a_hist[64];                 /* last 16 s of overall level, 4 per second */
static int a_hist_n;

static double dbfs(double ms) { return ms > 1e-14 ? 10 * log10(ms) : -120; }

/* kaudio front end (plan kinect-sound D1): fed under astat by audio_in, onsets come back from the
 * Kotlin aubio thread (ka_onset), events go out through nativeAudioEvents. */
static ka_t *aka;

/* Dev recorder (plan kinect-sound 0.4): raw 4-mic capture, int16 (top 16 bits of the int32 mics),
 * interleaved, for host replay. Only through the dev route; never stored on the unit. */
static int16_t *arec_buf;
static long arec_cap, arec_n;

static void audio_in(freenect_device *d, int n, int32_t *m1, int32_t *m2, int32_t *m3, int32_t *m4,
                     int16_t *canc, void *unk) {
    (void)d; (void)unk;
    int32_t *m[4] = { m1, m2, m3, m4 };
    const double s32 = 1.0 / 2147483648.0;
    pthread_mutex_lock(&astat);
    for (int i = 0; i < n; i++) {
        for (int c = 0; c < 4; c++) {
            double v = m[c][i] * s32;
            a_sq[c] += v * v;
            double av = fabs(v);
            if (av > a_peak) a_peak = av;
        }
        double cv = canc[i] / 32768.0;
        a_sq[4] += cv * cv;
    }
    if (aka) ka_push_i32(aka, (const int32_t *const *)m, n);
    if (arec_buf) {
        for (int i = 0; i < n && arec_n < arec_cap; i++, arec_n++)
            for (int c = 0; c < 4; c++) arec_buf[arec_n * 4 + c] = (int16_t)(m[c][i] >> 16);
    }
    /* cross-correlation mic1 x mic4 inside this block (lags that stay inside it) */
    for (int l = -A_MAXLAG; l <= A_MAXLAG; l++) {
        double s = 0;
        for (int i = A_MAXLAG; i < n - A_MAXLAG; i++) s += (double)m1[i] * s32 * ((double)m4[i + l] * s32);
        a_xc[l + A_MAXLAG] += s;
    }
    a_n += n;
    a_total += n;
    a_blocks++;
    if (a_n >= A_WIN) {
        for (int c = 0; c < 5; c++) { a_db[c] = dbfs(a_sq[c] / a_n); a_sq[c] = 0; }
        a_peak_db = a_peak > 0 ? 20 * log10(a_peak) : -120;
        a_peak = 0;
        /* direction only when there is something to hear */
        double mean = (a_db[0] + a_db[1] + a_db[2] + a_db[3]) / 4;
        int best = 0;
        double bv = -1e300, sum = 0;
        for (int k = 0; k <= 2 * A_MAXLAG; k++) {
            sum += fabs(a_xc[k]);
            if (a_xc[k] > bv) { bv = a_xc[k]; best = k; }
        }
        double conf = sum > 0 ? bv / (sum / (2 * A_MAXLAG + 1)) : 0;
        if (mean > -60 && conf > 1.5 && best > 0 && best < 2 * A_MAXLAG) {
            /* parabolic refinement of the peak lag */
            double y0 = a_xc[best - 1], y1 = a_xc[best], y2 = a_xc[best + 1];
            double den = y0 - 2 * y1 + y2;
            double lag = best - A_MAXLAG + (den != 0 ? 0.5 * (y0 - y2) / den : 0);
            double s = lag / A_RATE * 343.0 / (MIC_X[3] - MIC_X[0]);
            if (s > 1) s = 1;
            if (s < -1) s = -1;
            /* m4[i + lag] matches m1[i]: lag > 0 means the sound reached mic1 (left) first */
            a_dir = -asin(s) * 180 / M_PI;
            a_dir_conf = conf;
        } else {
            a_dir = NAN;
            a_dir_conf = conf;
        }
        memset(a_xc, 0, sizeof a_xc);
        a_n = 0;
        if (a_hist_n < 64) a_hist[a_hist_n++] = mean;
        else { memmove(a_hist, a_hist + 1, 63 * sizeof(double)); a_hist[63] = mean; }
        double t = now_ms();
        if (a_t0 > 0 && t > a_t0) a_rate = a_total * 1000.0 / (t - a_t0);
    }
    pthread_mutex_unlock(&astat);
}

static void *a_loop(void *arg) {
    (void)arg;
    setpriority(PRIO_PROCESS, (id_t)gettid(), -10);
    logf_("audio event thread up");
    long seen = -1;
    double since = now_ms();
    while (a_running) {
        struct timeval tv = { 0, 100000 };
        int r = freenect_process_events_timeout(actx, &tv);
        if (r < 0 && r != LIBUSB_ERROR_INTERRUPTED) usleep(50000);
        /* A stream that stops delivering is dead for good: on 2026-10-17 (cold start) the audio part
         * re-enumerated a second time right after a successful open, libfreenect then logged "USB
         * audio marked dead" every 150 ms forever and the stats still said streaming. Stop here. */
        pthread_mutex_lock(&astat);
        long b = a_blocks;
        pthread_mutex_unlock(&astat);
        double t = now_ms();
        if (b != seen) { seen = b; since = t; }
        else if (t - since > A_STALL_MS) {
            logf_("audio: no data for %.0f ms (%ld blocks; device gone or re-enumerated), stream dead", t - since, b);
            a_dead = 1;
            break;
        }
    }
    logf_("audio event thread down");
    return NULL;
}

static void audio_close_locked(void) {
    if (adev && a_streaming) freenect_stop_audio(adev);
    a_streaming = 0;
    if (a_started) { a_running = 0; pthread_join(a_thread, NULL); a_started = 0; }
    if (adev) { freenect_close_device(adev); adev = NULL; }
    if (actx) { freenect_shutdown(actx); actx = NULL; }
    if (ausb) { libusb_exit(ausb); ausb = NULL; }
    freenect_android_set_mic_fd(-1);
    free(a_fw);
    a_fw = NULL;
    pthread_mutex_lock(&astat);
    if (aka) { ka_free(aka); aka = NULL; }
    free(arec_buf); arec_buf = NULL; arec_cap = arec_n = 0;
    pthread_mutex_unlock(&astat);
}

/* fw: audios.bin bytes or null (then only an already-booted audio part opens). micFd >= 0: the audio
 * part's UsbManager fd (Android 14): one attempt, no rescans; "REENUMERATE ..." = the part went away
 * (firmware uploaded, or it dropped right after the open) and the app must open its new fd. */
#define MIC_REENUMERATING -1000 /* FN_ANDROID_MIC_REENUMERATING, usb_libusb10.c */
JNIEXPORT jstring JNICALL FN(nativeAudioOpen)(JNIEnv *env, jclass cls, jbyteArray fw, jint micFd) {
    (void)cls;
    pthread_mutex_lock(&amu);
    if (actx && !a_dead) { pthread_mutex_unlock(&amu); return js(env, "audio already open\n"); }
    if (actx) { logf_("audio: reopening a dead stream"); audio_close_locked(); }
    double t0 = now_ms();
    int r = -1, attempt = 0, pass;
    /* A pass opens and starts the stream, then waits for the first samples. After a firmware upload
     * the audio part may re-enumerate once more right after the open (seen on a cold start,
     * 2026-10-17): no data arrives, so the pass closes everything and tries again. */
    for (pass = 0; pass < 3; pass++) {
        if (pass) { logf_("audio: stream died right after the open, reopening (pass %d)", pass + 1); usleep(1500000); }
        /* Attempt 0 may upload the firmware; the audio part then re-enumerates, which a libusb context
         * on Android never notices (no netlink), so later attempts use a fresh context (rescan). */
        for (attempt = 0; attempt < 6; attempt++) {
            if (attempt) usleep(1500000);
            struct libusb_init_option nodisc = { .option = LIBUSB_OPTION_NO_DEVICE_DISCOVERY };
            r = libusb_init_context(&ausb, micFd >= 0 ? &nodisc : NULL, micFd >= 0 ? 1 : 0);
            if (r < 0) { ausb = NULL; continue; }
            freenect_android_set_mic_fd(micFd);
            if (freenect_init(&actx, ausb) < 0) { actx = NULL; audio_close_locked(); r = -1; continue; }
            freenect_set_log_level(actx, attempt ? FREENECT_LOG_NOTICE : FREENECT_LOG_INFO);
            freenect_set_log_callback(actx, fn_log);
            freenect_select_subdevices(actx, FREENECT_DEVICE_AUDIO);
            if (fw) {
                jsize n = (*env)->GetArrayLength(env, fw);
                a_fw = malloc(n);
                (*env)->GetByteArrayRegion(env, fw, 0, n, (jbyte *)a_fw);
                freenect_set_fw_address_nui(actx, a_fw, (unsigned)n);
            }
            r = freenect_open_device(actx, &adev, 0);
            if (r >= 0) break;
            adev = NULL;
            audio_close_locked();
            logf_("audio: open attempt %d: %d", attempt, r);
            if (micFd >= 0) break; /* fd mode: a rescan sees nothing new, the app brings the next fd */
            if (!fw && attempt == 0) break; /* bootloader without firmware: nothing will change */
        }
        if (micFd >= 0 && r == MIC_REENUMERATING) {
            pthread_mutex_unlock(&amu);
            return js(env, "REENUMERATE audio firmware uploaded in %.0f ms\n", now_ms() - t0);
        }
        if (r < 0) {
            pthread_mutex_unlock(&amu);
            return js(env, "ERROR audio open: %d after %.0f ms, %d attempts (see the Kinect log)\n", r, now_ms() - t0, attempt);
        }
        logf_("audio: open after %d attempt(s), %.0f ms", attempt + 1, now_ms() - t0);
        pthread_mutex_lock(&astat);
        memset(a_sq, 0, sizeof a_sq); memset(a_xc, 0, sizeof a_xc);
        a_n = a_total = a_blocks = 0; a_peak = 0; a_rate = 0; a_hist_n = 0; a_dir = NAN;
        for (int c = 0; c < 5; c++) a_db[c] = -120;
        a_t0 = now_ms();
        if (!aka) aka = ka_new((int)A_RATE, MIC_X);
        else ka_reset(aka);
        pthread_mutex_unlock(&astat);
        freenect_set_audio_in_callback(adev, audio_in);
        r = freenect_start_audio(adev);
        a_streaming = r == 0;
        a_dead = 0;
        a_running = 1;
        a_started = pthread_create(&a_thread, NULL, a_loop, NULL) == 0;
        if (!a_streaming || !a_started) break;
        /* Healthy = samples still arriving 1.0-1.5 s after the start (the extra re-enumeration came
         * ~0.7 s after the open, after a few good transfers). Up to 3 s. */
        long prev = -1;
        int healthy = 0;
        for (int i = 0; i < 6 && !a_dead && !healthy; i++) {
            usleep(500000);
            pthread_mutex_lock(&astat);
            long b = a_blocks;
            pthread_mutex_unlock(&astat);
            healthy = i >= 2 && b > 0 && b > prev;
            prev = b;
        }
        if (healthy && !a_dead) break;
        audio_close_locked();
        r = -2;
        if (micFd >= 0) { /* the fd is gone with the part: the app reopens with the new one */
            pthread_mutex_unlock(&amu);
            return js(env, "REENUMERATE no data after the open (%.0f ms)\n", now_ms() - t0);
        }
    }
    pthread_mutex_unlock(&amu);
    if (r == -2) return js(env, "ERROR audio open: no data after %d passes, %.0f ms (see the Kinect log)\n", pass, now_ms() - t0);
    return js(env, "audio open in %.0f ms (pass %d), start_audio=%d\n", now_ms() - t0, pass + 1, r);
}

JNIEXPORT jstring JNICALL FN(nativeAudioClose)(JNIEnv *env, jclass cls) {
    (void)cls;
    pthread_mutex_lock(&amu);
    int was = actx != NULL;
    audio_close_locked();
    pthread_mutex_unlock(&amu);
    return js(env, was ? "audio closed\n" : "audio not open\n");
}

/* [streaming, samples/s, mic1..4 dBFS, cancelled dBFS, peak dBFS, direction deg (NaN = none),
 *  direction confidence, blocks, history count, history...] */
JNIEXPORT jdoubleArray JNICALL FN(nativeAudioStats)(JNIEnv *env, jclass cls) {
    (void)cls;
    double v[13 + 64];
    pthread_mutex_lock(&astat);
    v[0] = a_streaming && actx && !a_dead ? 1 : 0;
    v[1] = a_rate;
    for (int c = 0; c < 5; c++) v[2 + c] = a_db[c];
    v[7] = a_peak_db;
    v[8] = a_dir;
    v[9] = a_dir_conf;
    v[10] = (double)a_blocks;
    v[11] = a_hist_n;
    v[12] = 0;
    for (int i = 0; i < a_hist_n; i++) v[13 + i] = a_hist[i];
    pthread_mutex_unlock(&astat);
    int n = 13 + a_hist_n;
    jdoubleArray a = (*env)->NewDoubleArray(env, n);
    (*env)->SetDoubleArrayRegion(env, a, 0, n, v);
    return a;
}

/* Mono mix for the aubio onset thread. out: float[]; start[0] = stream position of out[0].
 * Returns the count (0 when nothing new or audio closed). */
JNIEXPORT jint JNICALL FN(nativeAudioPull)(JNIEnv *env, jclass cls, jfloatArray out, jlongArray start) {
    (void)cls;
    static float buf[KA_RING];
    jsize max = (*env)->GetArrayLength(env, out);
    if (max > KA_RING) max = KA_RING;
    int64_t st = 0;
    int n = 0;
    pthread_mutex_lock(&astat);
    if (aka) n = ka_pull_mono(aka, buf, max, &st);
    pthread_mutex_unlock(&astat);
    if (n > 0) {
        (*env)->SetFloatArrayRegion(env, out, 0, n, buf);
        jlong s = st;
        (*env)->SetLongArrayRegion(env, start, 0, 1, &s);
    }
    return n;
}

JNIEXPORT void JNICALL FN(nativeAudioOnset)(JNIEnv *env, jclass cls, jlong pos, jfloat strength) {
    (void)env; (void)cls;
    pthread_mutex_lock(&astat);
    if (aka) ka_onset(aka, (int64_t)pos, strength);
    pthread_mutex_unlock(&astat);
}

#define KA_EV_FIELDS 12
/* Pending events, KA_EV_FIELDS doubles each: kind, pos, level, peak, above floor, az (NaN),
 * coherence, score, attack ms, decay ms, flatness, flags. Returns the count. */
JNIEXPORT jint JNICALL FN(nativeAudioEvents)(JNIEnv *env, jclass cls, jdoubleArray out) {
    (void)cls;
    ka_event ev[KA_MAXEV];
    int max = (*env)->GetArrayLength(env, out) / KA_EV_FIELDS;
    if (max > KA_MAXEV) max = KA_MAXEV;
    int n = 0;
    pthread_mutex_lock(&astat);
    if (aka) n = ka_events(aka, ev, max);
    pthread_mutex_unlock(&astat);
    double v[KA_MAXEV * KA_EV_FIELDS];
    for (int i = 0; i < n; i++) {
        double *o = v + i * KA_EV_FIELDS;
        o[0] = ev[i].kind; o[1] = (double)ev[i].pos; o[2] = ev[i].level_db; o[3] = ev[i].peak_dbfs;
        o[4] = ev[i].above_floor_db; o[5] = ev[i].az_deg; o[6] = ev[i].coherence; o[7] = ev[i].score;
        o[8] = ev[i].attack_ms; o[9] = ev[i].decay_ms; o[10] = ev[i].flatness; o[11] = ev[i].flags;
    }
    if (n) (*env)->SetDoubleArrayRegion(env, out, 0, n * KA_EV_FIELDS, v);
    return n;
}

/* [open, level dB, floor dB, band dB, flatness, voice, pos, onsets in, rejected, dropped, busy ms] */
JNIEXPORT jdoubleArray JNICALL FN(nativeAudioFrontState)(JNIEnv *env, jclass cls) {
    (void)cls;
    double v[11] = { 0 };
    pthread_mutex_lock(&astat);
    if (aka) {
        ka_state s;
        ka_get_state(aka, &s);
        v[0] = 1; v[1] = s.level_db; v[2] = s.floor_db; v[3] = s.band_db; v[4] = s.flatness;
        v[5] = s.voice; v[6] = (double)s.pos; v[7] = s.onsets_in; v[8] = s.onsets_rejected;
        v[9] = s.dropped; v[10] = s.busy_ms;
    }
    pthread_mutex_unlock(&astat);
    jdoubleArray a = (*env)->NewDoubleArray(env, 11);
    (*env)->SetDoubleArrayRegion(env, a, 0, 11, v);
    return a;
}

/* Dev recorder: start capturing up to seconds (<= 60) of the 4 raw mics. */
JNIEXPORT jstring JNICALL FN(nativeAudioRecStart)(JNIEnv *env, jclass cls, jint seconds) {
    (void)cls;
    if (seconds < 1) seconds = 1;
    if (seconds > 60) seconds = 60;
    pthread_mutex_lock(&astat);
    if (!aka) { pthread_mutex_unlock(&astat); return js(env, "ERROR audio not open\n"); }
    free(arec_buf);
    arec_cap = (long)seconds * (long)A_RATE;
    arec_n = 0;
    arec_buf = malloc((size_t)arec_cap * 4 * sizeof(int16_t));
    if (!arec_buf) arec_cap = 0;
    pthread_mutex_unlock(&astat);
    return js(env, arec_buf ? "recording %d s\n" : "ERROR no memory\n", seconds);
}

/* [recorded samples per mic, capacity]. */
JNIEXPORT jlongArray JNICALL FN(nativeAudioRecState)(JNIEnv *env, jclass cls) {
    (void)cls;
    jlong v[2];
    pthread_mutex_lock(&astat);
    v[0] = arec_buf ? arec_n : 0; v[1] = arec_buf ? arec_cap : 0;
    pthread_mutex_unlock(&astat);
    jlongArray a = (*env)->NewLongArray(env, 2);
    (*env)->SetLongArrayRegion(env, a, 0, 2, v);
    return a;
}

/* Takes the capture as "KAR1" + rate(u32) + channels(u32) + samples(u32) + int16 LE interleaved and
 * frees it; null when nothing was recorded. */
JNIEXPORT jbyteArray JNICALL FN(nativeAudioRecTake)(JNIEnv *env, jclass cls) {
    (void)cls;
    pthread_mutex_lock(&astat);
    int16_t *b = arec_buf;
    long n = arec_n;
    arec_buf = NULL; arec_cap = arec_n = 0;
    pthread_mutex_unlock(&astat);
    if (!b || n == 0) { free(b); return NULL; }
    size_t body = (size_t)n * 4 * sizeof(int16_t);
    jbyteArray a = (*env)->NewByteArray(env, (jsize)(16 + body));
    if (a) {
        uint8_t h[16] = { 'K', 'A', 'R', '1' };
        uint32_t f[3] = { (uint32_t)A_RATE, 4, (uint32_t)n };
        memcpy(h + 4, f, 12); /* armv7 is little-endian */
        (*env)->SetByteArrayRegion(env, a, 0, 16, (jbyte *)h);
        (*env)->SetByteArrayRegion(env, a, 16, (jsize)body, (jbyte *)b);
    }
    free(b);
    return a;
}
