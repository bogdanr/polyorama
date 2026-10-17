/*
 * Headless projectM benchmark for the unit (EGL pbuffer, no window, no app):
 *   pmv_bench <width> <height> <frames_per_preset> <meshX> <meshY> [preset.milk ...]
 * With no presets it measures projectM's built-in idle preset. Audio is synthetic (kick on the
 * beat at 120 BPM + bass + hiss) so beat-reactive presets do their thing.
 *
 * Per preset it prints: load ms, mean/p95/max frame ms (glFinish'ed, so GPU time counts), cpu_ms
 * (mean time until projectm_opengl_render_frame returns: equations + driver submission; a real
 * app overlaps it with the GPU, so the fps limit is about max(cpu, gpu), not their sum), the
 * mean luminance (0 = black preset) and flashes/s (frames where the mean luminance jumps by
 * more than 0.2: the "max 3 full-screen flashes per second" rule from the plan).
 *
 * PMV_PIPELINE=1: no glFinish per frame; up to 2 frames in flight (fences), like a real
 *   swap-chain, so CPU equations of frame N+1 overlap the GPU work of frame N. mean/p95/max are
 *   then the frame-to-frame period (what the screen gets); luma/flash are not measured.
 * PMV_DUMP=<dir>: writes frame 60 (PMV_DUMP_AT=<n>) of every preset as <dir>/<preset>.ppm.
 * PMV_SCALE=<0.1..1>: presets render at w*scale x h*scale and the final copy upscales into the
 *   w x h surface (HY300 PATCH 0002, what Visualizer does), so w h stay the screen size.
 * PMV_RESIZE_AT=<frame>: each preset starts at the full w x h window size and switches to the
 *   PMV_SCALE size at that frame (what Visualizer does when its quality changes at run time).
 * PMV_SCALE2=<s>: with PMV_RESIZE_AT, start at PMV_SCALE and switch to this scale instead (a
 *   quality step between two reduced sizes, e.g. 0.5 -> 0.375).
 * PMV_SMOOTH=1: presets after the first are loaded with a soft transition (as the app's playlist).
 */
#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <projectM-4/projectM.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <sstream>
#include <string>
#include <vector>

using Clock = std::chrono::steady_clock;

static double ms_since(Clock::time_point t) {
    return std::chrono::duration<double, std::milli>(Clock::now() - t).count();
}

static bool egl_up(int w, int h) {
    EGLDisplay d = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (!eglInitialize(d, nullptr, nullptr)) return false;
    const EGLint ca[] = {EGL_RENDERABLE_TYPE, 0x40 /* EGL_OPENGL_ES3_BIT */, EGL_SURFACE_TYPE,
                         EGL_PBUFFER_BIT, EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8,
                         EGL_ALPHA_SIZE, 8, EGL_NONE};
    EGLConfig c;
    EGLint n = 0;
    if (!eglChooseConfig(d, ca, &c, 1, &n) || n < 1) return false;
    const EGLint sa[] = {EGL_WIDTH, w, EGL_HEIGHT, h, EGL_NONE};
    EGLSurface s = eglCreatePbufferSurface(d, c, sa);
    const EGLint xa[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    EGLContext x = eglCreateContext(d, c, EGL_NO_CONTEXT, xa);
    if (s == EGL_NO_SURFACE || x == EGL_NO_CONTEXT) return false;
    return eglMakeCurrent(d, s, s, x);
}

static void audio(std::vector<float> &buf, int frames, long &t) {
    buf.resize(frames * 2);
    const double sr = 48000, beat = 0.5;
    for (int i = 0; i < frames; i++, t++) {
        double s = t / sr, ph = fmod(s, beat);
        double kick = ph < 0.12 ? sin(2 * M_PI * (60 + 90 * exp(-ph * 40)) * ph) * exp(-ph * 25) : 0;
        double bass = 0.3 * sin(2 * M_PI * 55 * s) * (0.6 + 0.4 * sin(2 * M_PI * 0.25 * s));
        double hiss = 0.05 * ((rand() / (double)RAND_MAX) * 2 - 1);
        float v = (float)std::max(-1.0, std::min(1.0, 0.8 * kick + bass + hiss));
        buf[i * 2] = buf[i * 2 + 1] = v;
    }
}

int main(int argc, char **argv) {
    if (argc < 6) {
        fprintf(stderr, "usage: %s w h frames meshX meshY [preset.milk ...]\n", argv[0]);
        return 2;
    }
    int w = atoi(argv[1]), h = atoi(argv[2]), frames = atoi(argv[3]);
    int mx = atoi(argv[4]), my = atoi(argv[5]);
    if (!egl_up(w, h)) {
        fprintf(stderr, "EGL/GLES3 setup failed\n");
        return 1;
    }
    printf("GL: %s | %s\n", glGetString(GL_RENDERER), glGetString(GL_VERSION));
    auto t0 = Clock::now();
    projectm_handle pm = projectm_create();
    if (!pm) {
        fprintf(stderr, "projectm_create failed\n");
        return 1;
    }
    printf("create %.1f ms\n", ms_since(t0));
    const double scale = getenv("PMV_SCALE") ? atof(getenv("PMV_SCALE")) : 1.0;
    const int iw = std::max(16, (int)lround(w * std::min(1.0, std::max(0.1, scale))));
    const int ih = std::max(16, (int)lround(h * std::min(1.0, std::max(0.1, scale))));
    const int resizeAt = getenv("PMV_RESIZE_AT") ? atoi(getenv("PMV_RESIZE_AT")) : -1;
    const double s2 = getenv("PMV_SCALE2") ? atof(getenv("PMV_SCALE2")) : 0;
    // start size (sw x sh) and size after the resize (iw2 x ih2)
    const int sw = s2 > 0 ? iw : w, sh = s2 > 0 ? ih : h;
    const int iw2 = s2 > 0 ? std::max(16, (int)lround(w * s2)) : iw;
    const int ih2 = s2 > 0 ? std::max(16, (int)lround(h * s2)) : ih;
    projectm_set_window_size(pm, resizeAt >= 0 ? sw : iw, resizeAt >= 0 ? sh : ih);
    projectm_hy300_set_output(pm, 0, w, h);
    printf("render %dx%d -> output %dx%d\n", iw, ih, w, h);
    projectm_set_mesh_size(pm, mx, my);
    projectm_set_fps(pm, 30);
    projectm_set_preset_locked(pm, true);
    projectm_set_hard_cut_enabled(pm, false);

    std::vector<std::string> presets;
    for (int i = 6; i < argc; i++) presets.push_back(argv[i]);
    if (presets.empty()) presets.push_back("idle://");

    std::vector<float> pcm;
    std::vector<uint8_t> px(16 * 16 * 4);
    long at = 0;
    const bool pipeline = getenv("PMV_PIPELINE") && atoi(getenv("PMV_PIPELINE")) != 0;
    const char *dump = getenv("PMV_DUMP");
    const int dumpAt = getenv("PMV_DUMP_AT") ? atoi(getenv("PMV_DUMP_AT")) : 60;
    printf("mode: %s\n", pipeline ? "pipelined (2 frames in flight)" : "glFinish per frame");
    printf("%-48s %8s %8s %8s %8s %8s %6s %8s\n", "preset", "load_ms", "mean_ms", "p95_ms", "max_ms", "cpu_ms", "luma", "flash/s");
    for (auto &p : presets) {
        if (resizeAt >= 0) projectm_set_window_size(pm, sw, sh);
        const bool smooth = getenv("PMV_SMOOTH") && &p != &presets.front();
        auto tl = Clock::now();
        projectm_load_preset_file(pm, p.c_str(), smooth);
        double load = ms_since(tl);
        std::vector<double> ft;
        double cpu_sum = 0;
        double luma_sum = 0, prev = -1;
        int flashes = 0;
        GLsync fences[2] = {nullptr, nullptr};
        auto prev_start = Clock::now();
        for (int f = 0; f < frames; f++) {
            audio(pcm, 1600, at); // 1/30 s
            projectm_pcm_add_float(pm, pcm.data(), 1600, PROJECTM_STEREO);
            if (pipeline && fences[f % 2]) { // wait for frame f-2 before queueing frame f
                glClientWaitSync(fences[f % 2], GL_SYNC_FLUSH_COMMANDS_BIT, 1000000000ull);
                glDeleteSync(fences[f % 2]);
                fences[f % 2] = nullptr;
            }
            if (f == resizeAt) projectm_set_window_size(pm, iw2, ih2);
            auto tf = Clock::now();
            if (pipeline && f > 0) ft.push_back(std::chrono::duration<double, std::milli>(tf - prev_start).count());
            prev_start = tf;
            projectm_opengl_render_frame(pm);
            cpu_sum += ms_since(tf);
            // projectM leaves its own FBO bound for reading; read what the screen gets.
            glBindFramebuffer(GL_READ_FRAMEBUFFER, 0);
            if (dump && f == dumpAt) {
                std::vector<uint8_t> img((size_t)w * h * 4);
                glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, img.data());
                std::string base = p.substr(p.find_last_of('/') == std::string::npos ? 0 : p.find_last_of('/') + 1);
                FILE *o = fopen((std::string(dump) + "/" + base + ".ppm").c_str(), "wb");
                if (o) {
                    fprintf(o, "P6 %d %d 255\n", w, h);
                    for (int y = h - 1; y >= 0; y--)
                        for (int x = 0; x < w; x++) fwrite(&img[((size_t)y * w + x) * 4], 1, 3, o);
                    fclose(o);
                }
            }
            if (pipeline) {
                fences[f % 2] = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
                glFlush();
                continue;
            }
            glFinish();
            ft.push_back(ms_since(tf));
            if (f % 2 == 0) { // sample a 16x16 block grid of the frame (cheap readback)
                double l = 0;
                for (int gy = 0; gy < 4; gy++)
                    for (int gx = 0; gx < 4; gx++) {
                        glReadPixels(w * (2 * gx + 1) / 8, h * (2 * gy + 1) / 8, 4, 4, GL_RGBA,
                                     GL_UNSIGNED_BYTE, px.data());
                        for (int k = 0; k < 16; k++)
                            l += (0.2126 * px[k * 4] + 0.7152 * px[k * 4 + 1] + 0.0722 * px[k * 4 + 2]) / 255.0;
                    }
                l /= 256;
                luma_sum += l;
                if (prev >= 0 && fabs(l - prev) > 0.2) flashes++;
                prev = l;
            }
        }
        for (auto &fe : fences)
            if (fe) { glClientWaitSync(fe, GL_SYNC_FLUSH_COMMANDS_BIT, 1000000000ull); glDeleteSync(fe); }
        std::vector<double> s = ft;
        std::sort(s.begin(), s.end());
        double mean = 0;
        for (double v : ft) mean += v;
        mean /= ft.size();
        std::string name = p.substr(p.find_last_of('/') == std::string::npos ? 0 : p.find_last_of('/') + 1);
        if (name.size() > 48) name = name.substr(0, 45) + "...";
        double secs = frames / 30.0;
        printf("%-48s %8.1f %8.2f %8.2f %8.2f %8.2f %6.3f %8.2f\n", name.c_str(), load, mean,
               s[(size_t)(s.size() * 0.95)], s.back(), cpu_sum / frames, luma_sum / ((frames + 1) / 2), flashes / secs);
        fflush(stdout);
    }
    projectm_destroy(pm);
    return 0;
}
