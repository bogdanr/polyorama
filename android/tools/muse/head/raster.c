// Depth buffer for the head variants: orthographic, z toward the viewer. gcc -O2 -shared -fPIC
#include <math.h>
void raster(const float *v, const int *t, int nt, float *z, int w, int h, int *id, int base) {
  for (int k = 0; k < nt; k++) {
    const float *a = v + 3 * t[3 * k], *b = v + 3 * t[3 * k + 1], *c = v + 3 * t[3 * k + 2];
    float d = (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0]);
    if (fabsf(d) < 1e-9f) continue;
    int x0 = (int)floorf(fminf(a[0], fminf(b[0], c[0]))), x1 = (int)ceilf(fmaxf(a[0], fmaxf(b[0], c[0])));
    int y0 = (int)floorf(fminf(a[1], fminf(b[1], c[1]))), y1 = (int)ceilf(fmaxf(a[1], fmaxf(b[1], c[1])));
    if (x0 < 0) x0 = 0; if (y0 < 0) y0 = 0; if (x1 > w - 1) x1 = w - 1; if (y1 > h - 1) y1 = h - 1;
    for (int y = y0; y <= y1; y++) for (int x = x0; x <= x1; x++) {
      float px = x + .5f, py = y + .5f;
      float u = ((b[0] - px) * (c[1] - py) - (b[1] - py) * (c[0] - px)) / d;
      float s = ((c[0] - px) * (a[1] - py) - (c[1] - py) * (a[0] - px)) / d;
      float r = 1 - u - s;
      if (u < -1e-4f || s < -1e-4f || r < -1e-4f) continue;
      float q = u * a[2] + s * b[2] + r * c[2];
      if (q > z[y * w + x]) { z[y * w + x] = q; if (id) id[y * w + x] = base + k; }
    }
  }
}
