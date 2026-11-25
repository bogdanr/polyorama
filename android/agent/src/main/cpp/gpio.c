/*
 * One GPIO line as an output, through the kernel's GPIO character device (the HY450C's fan switch,
 * FanPin.kt). The kernel does the register update under its own lock, and the pin keeps the level
 * after the handle is closed (measured on p11, 2026-11-24).
 */
#include <jni.h>
#include <errno.h>
#include <fcntl.h>
#include <string.h>
#include <unistd.h>
#include <sys/ioctl.h>
#include <linux/gpio.h>

/* 0 = set, else -errno (-ENODEV: the chip at this path is not the one named by label). */
JNIEXPORT jint JNICALL Java_io_github_bogdanr_polyorama_agent_FanPin_nSet(JNIEnv *e, jclass c, jstring chip, jstring label, jint line, jint value) {
  const char *path = (*e)->GetStringUTFChars(e, chip, 0);
  int fd = open(path, O_RDWR | O_CLOEXEC);
  int err = fd < 0 ? errno : 0;
  (*e)->ReleaseStringUTFChars(e, chip, path);
  if (fd < 0) return -err;
  struct gpiochip_info ci; memset(&ci, 0, sizeof ci);
  const char *want = (*e)->GetStringUTFChars(e, label, 0);
  if (ioctl(fd, GPIO_GET_CHIPINFO_IOCTL, &ci) < 0) err = errno;
  else if (strncmp(ci.label, want, sizeof ci.label) != 0 || (unsigned)line >= ci.lines) err = ENODEV;
  (*e)->ReleaseStringUTFChars(e, label, want);
  if (!err) {
    struct gpiohandle_request r; memset(&r, 0, sizeof r);
    r.lineoffsets[0] = (unsigned)line; r.lines = 1; r.flags = GPIOHANDLE_REQUEST_OUTPUT; r.default_values[0] = value ? 1 : 0;
    strcpy(r.consumer_label, "polyorama-fan");
    if (ioctl(fd, GPIO_GET_LINEHANDLE_IOCTL, &r) < 0) err = errno; else close(r.fd);
  }
  close(fd);
  return -err;
}
