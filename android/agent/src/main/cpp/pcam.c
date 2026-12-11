/* The projector's built-in UVC camera over V4L2 (HY450 "HD camera", YUYV 640x480), for the camera
 * keystone and autofocus (plan 2026-11-04-polyorama-camera-keystone-focus-v1, CK6). Kept streaming
 * between grabs so a pattern costs only its settle frames + the averaged ones (~33 ms each).
 * Ported from the spike's camgrab.c. Luma only (the Y of YUYV). */
#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <fcntl.h>
#include <unistd.h>
#include <errno.h>
#include <poll.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <linux/videodev2.h>

#define NBUF 4
typedef struct { int fd, w, h, on; unsigned nb; void *mem[NBUF]; size_t len[NBUF]; } Cam;

static int xioctl(int fd, unsigned long r, void *a) { int e; do e = ioctl(fd, r, a); while (e == -1 && errno == EINTR); return e; }

JNIEXPORT jlong JNICALL Java_io_github_bogdanr_polyorama_agent_camkey_ProjectorCamera_nOpen(JNIEnv *e, jclass c, jstring path) {
  const char *p = (*e)->GetStringUTFChars(e, path, 0);
  int fd = open(p, O_RDWR | O_NONBLOCK);
  (*e)->ReleaseStringUTFChars(e, path, p);
  if (fd < 0) return -errno;
  Cam *k = calloc(1, sizeof(Cam));
  k->fd = fd;
  return (jlong)(uintptr_t)k; /* unsigned: a 32-bit pointer above 2 GB must stay positive */
}

JNIEXPORT jstring JNICALL Java_io_github_bogdanr_polyorama_agent_camkey_ProjectorCamera_nInfo(JNIEnv *e, jclass c, jlong h) {
  Cam *k = (Cam *)(uintptr_t)h;
  char out[4096]; size_t n = 0;
  struct v4l2_capability cap = {0};
  if (!xioctl(k->fd, VIDIOC_QUERYCAP, &cap)) n += snprintf(out + n, sizeof out - n, "card %s driver %s bus %s\n", cap.card, cap.driver, cap.bus_info);
  struct v4l2_queryctrl q = {0}; q.id = V4L2_CTRL_FLAG_NEXT_CTRL;
  while (n < sizeof out - 200 && !xioctl(k->fd, VIDIOC_QUERYCTRL, &q)) {
    if (!(q.flags & V4L2_CTRL_FLAG_DISABLED) && q.type != V4L2_CTRL_TYPE_CTRL_CLASS) {
      struct v4l2_control v = { .id = q.id }; xioctl(k->fd, VIDIOC_G_CTRL, &v);
      n += snprintf(out + n, sizeof out - n, "ctrl %08x %s min %d max %d def %d now %d\n", q.id, q.name, q.minimum, q.maximum, q.default_value, v.value);
    }
    q.id |= V4L2_CTRL_FLAG_NEXT_CTRL;
  }
  return (*e)->NewStringUTF(e, out);
}

/* 0 = set, else -errno. */
JNIEXPORT jint JNICALL Java_io_github_bogdanr_polyorama_agent_camkey_ProjectorCamera_nSetCtrl(JNIEnv *e, jclass c, jlong h, jint id, jint val) {
  Cam *k = (Cam *)(uintptr_t)h;
  struct v4l2_control v = { .id = (unsigned)id, .value = val };
  return xioctl(k->fd, VIDIOC_S_CTRL, &v) ? -errno : 0;
}

/* Starts streaming; returns (w << 16) | h, or -errno. */
JNIEXPORT jint JNICALL Java_io_github_bogdanr_polyorama_agent_camkey_ProjectorCamera_nStart(JNIEnv *e, jclass c, jlong h, jint w, jint hh) {
  Cam *k = (Cam *)(uintptr_t)h;
  if (k->on) return (k->w << 16) | k->h;
  struct v4l2_format f = {0}; f.type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
  f.fmt.pix.width = w; f.fmt.pix.height = hh; f.fmt.pix.pixelformat = V4L2_PIX_FMT_YUYV; f.fmt.pix.field = V4L2_FIELD_ANY;
  if (xioctl(k->fd, VIDIOC_S_FMT, &f)) return -errno;
  if (f.fmt.pix.pixelformat != V4L2_PIX_FMT_YUYV) return -EINVAL;
  k->w = f.fmt.pix.width; k->h = f.fmt.pix.height;
  struct v4l2_requestbuffers rb = { .count = NBUF, .type = V4L2_BUF_TYPE_VIDEO_CAPTURE, .memory = V4L2_MEMORY_MMAP };
  if (xioctl(k->fd, VIDIOC_REQBUFS, &rb)) return -errno;
  k->nb = rb.count > NBUF ? NBUF : rb.count;
  for (unsigned i = 0; i < k->nb; i++) {
    struct v4l2_buffer b = { .type = rb.type, .memory = V4L2_MEMORY_MMAP, .index = i };
    if (xioctl(k->fd, VIDIOC_QUERYBUF, &b)) return -errno;
    k->len[i] = b.length;
    k->mem[i] = mmap(0, b.length, PROT_READ | PROT_WRITE, MAP_SHARED, k->fd, b.m.offset);
    if (k->mem[i] == MAP_FAILED) { k->mem[i] = 0; return -errno; }
    if (xioctl(k->fd, VIDIOC_QBUF, &b)) return -errno;
  }
  int t = V4L2_BUF_TYPE_VIDEO_CAPTURE;
  if (xioctl(k->fd, VIDIOC_STREAMON, &t)) return -errno;
  k->on = 1;
  return (k->w << 16) | k->h;
}

static int dq(Cam *k, struct v4l2_buffer *b, int timeout_ms) {
  struct pollfd p = { .fd = k->fd, .events = POLLIN };
  for (;;) {
    int r = poll(&p, 1, timeout_ms);
    if (r == 0) return -ETIMEDOUT;
    if (r < 0) { if (errno == EINTR) continue; return -errno; }
    memset(b, 0, sizeof *b); b->type = V4L2_BUF_TYPE_VIDEO_CAPTURE; b->memory = V4L2_MEMORY_MMAP;
    if (!xioctl(k->fd, VIDIOC_DQBUF, b)) return 0;
    if (errno != EAGAIN) return -errno;
  }
}

/* Drops [skip] frames, then averages the luma of [n] frames into out (w*h floats, 0..255).
 * means (optional, skip+n floats): each frame's mean luma, to see when the picture settled.
 * Returns 0 or -errno. */
JNIEXPORT jint JNICALL Java_io_github_bogdanr_polyorama_agent_camkey_ProjectorCamera_nGrab(JNIEnv *e, jclass c, jlong h, jint skip, jint n, jfloatArray out, jfloatArray means) {
  Cam *k = (Cam *)(uintptr_t)h;
  if (!k->on || n < 1) return -EINVAL;
  int px = k->w * k->h;
  if ((*e)->GetArrayLength(e, out) < px) return -EINVAL;
  int nm = means ? (*e)->GetArrayLength(e, means) : 0;
  unsigned *acc = calloc((size_t)px, sizeof(unsigned));
  float *m = nm ? calloc((size_t)nm, sizeof(float)) : 0;
  int rc = 0;
  for (int f = 0; f < skip + n; f++) {
    struct v4l2_buffer b;
    if ((rc = dq(k, &b, 1000))) break;
    const unsigned char *p = k->mem[b.index];
    if (f < nm) { unsigned long s = 0; for (int i = 0; i < px; i += 16) s += p[2 * i]; m[f] = (float)s / (float)((px + 15) / 16); }
    if (f >= skip) for (int i = 0; i < px; i++) acc[i] += p[2 * i];
    if (xioctl(k->fd, VIDIOC_QBUF, &b)) { rc = -errno; break; }
  }
  if (!rc) {
    float *o = (*e)->GetFloatArrayElements(e, out, 0);
    for (int i = 0; i < px; i++) o[i] = (float)acc[i] / (float)n;
    (*e)->ReleaseFloatArrayElements(e, out, o, 0);
    if (nm) (*e)->SetFloatArrayRegion(e, means, 0, nm, m);
  }
  free(acc); free(m);
  return rc;
}

/* The next frame as it comes (autofocus streams while the lens moves, plan focus-v2 FX8): its luma into out
 * (w*h floats) and its capture time into ts[0] (ns, CLOCK_MONOTONIC like System.nanoTime: the driver's
 * buffer timestamp, so a frame that waited in the queue still says when it was taken). 0 or -errno. */
JNIEXPORT jint JNICALL Java_io_github_bogdanr_polyorama_agent_camkey_ProjectorCamera_nNext(JNIEnv *e, jclass c, jlong h, jfloatArray out, jlongArray ts) {
  Cam *k = (Cam *)(uintptr_t)h;
  if (!k->on) return -EINVAL;
  int px = k->w * k->h;
  if ((*e)->GetArrayLength(e, out) < px || (*e)->GetArrayLength(e, ts) < 1) return -EINVAL;
  struct v4l2_buffer b;
  int rc = dq(k, &b, 1000);
  if (rc) return rc;
  const unsigned char *p = k->mem[b.index];
  float *o = (*e)->GetFloatArrayElements(e, out, 0);
  for (int i = 0; i < px; i++) o[i] = (float)p[2 * i];
  (*e)->ReleaseFloatArrayElements(e, out, o, 0);
  jlong t = (jlong)b.timestamp.tv_sec * 1000000000LL + (jlong)b.timestamp.tv_usec * 1000LL;
  (*e)->SetLongArrayRegion(e, ts, 0, 1, &t);
  return xioctl(k->fd, VIDIOC_QBUF, &b) ? -errno : 0;
}

/* The next frame in colour for the live view (camera-aware CH6): its YUYV into out (w*h*2 bytes), turned 180°
 * when [turn] (the camera sits upside down in the case: an upright projector needs it, a ceiling one doesn't). Turning a YUYV row around: macropixels in reverse order, the two
 * lumas of each swapped, the shared U and V kept. 0 or -errno. */
JNIEXPORT jint JNICALL Java_io_github_bogdanr_polyorama_agent_camkey_ProjectorCamera_nRaw(JNIEnv *e, jclass c, jlong h, jbyteArray out, jboolean turn) {
  Cam *k = (Cam *)(uintptr_t)h;
  if (!k->on) return -EINVAL;
  int w = k->w, hh = k->h;
  if ((*e)->GetArrayLength(e, out) < w * hh * 2) return -EINVAL;
  struct v4l2_buffer b;
  int rc = dq(k, &b, 1000);
  if (rc) return rc;
  const unsigned char *p = k->mem[b.index];
  jbyte *o = (*e)->GetByteArrayElements(e, out, 0);
  int mp = w / 2;
  if (!turn) memcpy(o, p, (size_t)w * hh * 2);
  else for (int r = 0; r < hh; r++) {
    const unsigned char *src = p + (size_t)(hh - 1 - r) * w * 2;
    unsigned char *dst = (unsigned char *)o + (size_t)r * w * 2;
    for (int m = 0; m < mp; m++) {
      const unsigned char *s = src + (size_t)(mp - 1 - m) * 4;
      unsigned char *d = dst + (size_t)m * 4;
      d[0] = s[2]; d[1] = s[1]; d[2] = s[0]; d[3] = s[3];
    }
  }
  (*e)->ReleaseByteArrayElements(e, out, o, 0);
  return xioctl(k->fd, VIDIOC_QBUF, &b) ? -errno : 0;
}

/* The next frame as NV12 for the H.264 encoder (the NVR stream, CH6): out = w*h luma, then w*h/2 of
 * interleaved U,V (one pair per 2x2 block, from its first row); turned 180° when [turn]. 0 or -errno. */
JNIEXPORT jint JNICALL Java_io_github_bogdanr_polyorama_agent_camkey_ProjectorCamera_nNv12(JNIEnv *e, jclass c, jlong h, jbyteArray out, jboolean turn) {
  Cam *k = (Cam *)(uintptr_t)h;
  if (!k->on) return -EINVAL;
  int w = k->w, hh = k->h;
  if ((*e)->GetArrayLength(e, out) < w * hh * 3 / 2) return -EINVAL;
  struct v4l2_buffer b;
  int rc = dq(k, &b, 1000);
  if (rc) return rc;
  const unsigned char *p = k->mem[b.index];
  jbyte *o = (*e)->GetByteArrayElements(e, out, 0);
  unsigned char *y = (unsigned char *)o, *uv = y + (size_t)w * hh;
  for (int r = 0; r < hh; r++) {
    const unsigned char *src = p + (size_t)(turn ? hh - 1 - r : r) * w * 2;
    unsigned char *d = y + (size_t)r * w;
    if (turn) for (int x = 0; x < w; x++) d[x] = src[(w - 1 - x) * 2];
    else for (int x = 0; x < w; x++) d[x] = src[x * 2];
  }
  int mp = w / 2;
  for (int r2 = 0; r2 < hh / 2; r2++) {
    const unsigned char *src = p + (size_t)(turn ? hh - 1 - 2 * r2 : 2 * r2) * w * 2;
    unsigned char *d = uv + (size_t)r2 * w;
    for (int m = 0; m < mp; m++) {
      const unsigned char *s = src + (size_t)(turn ? mp - 1 - m : m) * 4;
      d[2 * m] = s[1]; d[2 * m + 1] = s[3];
    }
  }
  (*e)->ReleaseByteArrayElements(e, out, o, 0);
  return xioctl(k->fd, VIDIOC_QBUF, &b) ? -errno : 0;
}

/* Hands back every frame already waiting (taken before the pattern changed): returns how many. */
JNIEXPORT jint JNICALL Java_io_github_bogdanr_polyorama_agent_camkey_ProjectorCamera_nFlush(JNIEnv *e, jclass c, jlong h) {
  Cam *k = (Cam *)(uintptr_t)h;
  if (!k->on) return 0;
  int n = 0;
  struct v4l2_buffer b;
  while (n < 16 && !dq(k, &b, 0)) { xioctl(k->fd, VIDIOC_QBUF, &b); n++; }
  return n;
}

JNIEXPORT void JNICALL Java_io_github_bogdanr_polyorama_agent_camkey_ProjectorCamera_nClose(JNIEnv *e, jclass c, jlong h) {
  Cam *k = (Cam *)(uintptr_t)h;
  if (!k) return;
  if (k->on) { int t = V4L2_BUF_TYPE_VIDEO_CAPTURE; xioctl(k->fd, VIDIOC_STREAMOFF, &t); }
  for (unsigned i = 0; i < k->nb; i++) if (k->mem[i]) munmap(k->mem[i], k->len[i]);
  close(k->fd);
  free(k);
}
