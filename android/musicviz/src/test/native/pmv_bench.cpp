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
 *
 * Curation (plan music-curation-v3 MV3):
 * PMV_PCM=<file>: raw float32 stereo interleaved 48 kHz instead of the synthetic beat. Every preset
 *   hears it from the start; it loops at the end.
 * PMV_REALTIME=1: frames are paced to 30 fps on the wall clock, and audio is fed by elapsed time
 *   (what the app does). projectM's own clock is real time, so this is how motion and beat
 *   detection match the walls; without it a fast unit runs the music slow relative to the preset.
 * PMV_STATS=<dir> (not with PMV_PIPELINE; no glFinish, like the app). Per preset, <dir>/<name>.csv has one line per frame (see
 *   STATS_HEADER: luma percentiles, black/lit/bright/muddy/vivid shares, chroma, colourfulness,
 *   edge and pixel-noise energy, change from the previous frame, flick = share of the 160x90
 *   copy whose luma moved by more than 0.2 since the previous frame, flup = the part that got
 *   brighter: large-area flicker and flashes) from a 4x4-box 160x90 copy of each frame (async);
 *   <dir>/<name>.rgb is a 32x18 RGB thumbnail (top row first) of every 5th frame.
 * PMV_STILLS=<dir> + PMV_STILLS_AT=<f1,f2,...>: w x h PPM stills <dir>/<name>@<f>.ppm.
 * PMV_SECONDS=<s>: with PMV_REALTIME, a preset ends after s seconds of wall clock (or at
 *   frames_per_preset, whichever comes first), so a slow unit still plays all of the test music.
 * PMV_STILLS_T=<s1,s2,...>: stills at the first frame at or after each time (seconds), named
 *   <name>@<tenths of a second>.ppm; for slow units where frame numbers drift from time.
 */
#include <EGL/egl.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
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
#include <thread>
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


// PMV_PCM, interleaved stereo, mapped read-only: the units have ~1 GB RAM and the file is ~44 MB,
// so it stays in the page cache (reclaimable) instead of a heap copy.
static const float *g_pcm = nullptr;
static long g_pcm_frames = 0;

static bool load_pcm(const char *path) {
    int fd = open(path, O_RDONLY);
    if (fd < 0) return false;
    struct stat st;
    if (fstat(fd, &st) != 0 || st.st_size < 8) { close(fd); return false; }
    void *m = mmap(nullptr, (size_t)st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (m == MAP_FAILED) return false;
    g_pcm = (const float *)m;
    g_pcm_frames = (long)(st.st_size / (2 * sizeof(float)));
    return true;
}

// Stereo frames [from, from + n) of the PMV_PCM file (looping) into buf.
static void pcm_slice(std::vector<float> &buf, long from, int n) {
    buf.resize((size_t)n * 2);
    for (int i = 0; i < n; i++) {
        long k = (from + i) % g_pcm_frames;
        buf[i * 2] = g_pcm[k * 2];
        buf[i * 2 + 1] = g_pcm[k * 2 + 1];
    }
}

static std::vector<int> parse_frames(const char *s) {
    std::vector<int> out;
    if (!s) return out;
    std::stringstream ss(s);
    std::string tok;
    while (std::getline(ss, tok, ',')) if (!tok.empty()) out.push_back(atoi(tok.c_str()));
    return out;
}

static std::string base_name(const std::string &p) {
    size_t k = p.find_last_of('/');
    std::string b = k == std::string::npos ? p : p.substr(k + 1);
    if (b.size() > 5 && b.compare(b.size() - 5, 5, ".milk") == 0) b = b.substr(0, b.size() - 5);
    return b;
}

static void write_ppm(const std::string &path, const std::vector<uint8_t> &img, int w, int h) {
    FILE *o = fopen(path.c_str(), "wb");
    if (!o) return;
    fprintf(o, "P6 %d %d 255\n", w, h);
    for (int y = h - 1; y >= 0; y--) // GL rows are bottom-up
        for (int x = 0; x < w; x++) fwrite(&img[((size_t)y * w + x) * 4], 1, 3, o);
    fclose(o);
}

static const char *STATS_HEADER =
    "f,t_ms,ms,luma,p05,p50,p95,black,lit,bright,white,muddy,vivid,chroma,colorful,edge,hf,diff,cdiff,flick,flup";

// Per-frame look of one frame, measured on its 160x90 copy (an exact 4x4 box average made on the GPU
// by halving blits, read back asynchronously) plus hf, a pixel-level noise term from a full-size
// read every HF_EVERY frames (-1 on other frames).
static double hf_of(const std::vector<uint8_t> &img, int w, int h) {
    double hf = 0; // full-res neighbour differences (green channel, every 2nd row): static/noise
    long hn = 0;
    for (int y = 0; y < h; y += 2) {
        const uint8_t *row = &img[((size_t)y * w) * 4];
        for (int x = 0; x + 1 < w; x++) { hf += std::abs((int)row[(x + 1) * 4 + 1] - (int)row[x * 4 + 1]); hn++; }
    }
    return hf / (255.0 * std::max(1L, hn));
}

struct FrameStats {
    std::vector<float> small, prev;
    static constexpr int SW = 160, SH = 90;
    // rgba: SW x SH RGBA bytes
    std::string line(const uint8_t *rgba, double hf) {
        small.resize(SW * SH * 3);
        for (int i = 0; i < SW * SH; i++)
            for (int k = 0; k < 3; k++) small[(size_t)i * 3 + k] = rgba[(size_t)i * 4 + k] / 255.f;
        const int n = SW * SH;
        std::vector<float> L(n);
        int hist[256] = {0};
        double lsum = 0;
        int black = 0, lit = 0, bright = 0, white = 0, muddy = 0, vivid = 0;
        double chroma_lit = 0, srg = 0, syb = 0, srg2 = 0, syb2 = 0;
        for (int i = 0; i < n; i++) {
            const float *c = &small[(size_t)i * 3];
            float l = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2];
            L[i] = l;
            lsum += l;
            hist[std::min(255, (int)(l * 255.f + 0.5f))]++;
            float mx = std::max(c[0], std::max(c[1], c[2])), mn = std::min(c[0], std::min(c[1], c[2]));
            float ch = mx - mn;
            if (l < 0.03f) black++;
            if (l > 0.5f) bright++;
            if (l > 0.9f) white++;
            if (l > 0.10f) {
                lit++;
                chroma_lit += ch;
                double rg = c[0] - c[1], yb = 0.5 * (c[0] + c[1]) - c[2];
                srg += rg; syb += yb; srg2 += rg * rg; syb2 += yb * yb;
                if (l < 0.5f && ch < 0.12f) muddy++;
            }
            if (l > 0.2f && ch > 0.35f) vivid++;
        }
        auto pct = [&](double q) {
            int target = (int)(q * n), acc = 0;
            for (int i = 0; i < 256; i++) { acc += hist[i]; if (acc > target) return i / 255.0; }
            return 1.0;
        };
        double colorful = 0, chroma = 0;
        if (lit > 0) {
            double mrg = srg / lit, myb = syb / lit;
            double vrg = std::max(0.0, srg2 / lit - mrg * mrg), vyb = std::max(0.0, syb2 / lit - myb * myb);
            colorful = std::sqrt(vrg + vyb) + 0.3 * std::sqrt(mrg * mrg + myb * myb);
            chroma = chroma_lit / lit;
        }
        double edge = 0;
        for (int y = 0; y < SH - 1; y++)
            for (int x = 0; x < SW - 1; x++) {
                int i = y * SW + x;
                edge += std::fabs(L[i + 1] - L[i]) + std::fabs(L[i + SW] - L[i]);
            }
        edge /= (double)(SW - 1) * (SH - 1);
        double diff = -1, cdiff = -1, flick = -1, flup = -1;
        if (prev.size() == small.size()) {
            diff = cdiff = flick = flup = 0;
            for (int i = 0; i < n; i++) {
                const float *a = &small[(size_t)i * 3], *b = &prev[(size_t)i * 3];
                float la = 0.2126f * a[0] + 0.7152f * a[1] + 0.0722f * a[2];
                float lb = 0.2126f * b[0] + 0.7152f * b[1] + 0.0722f * b[2];
                diff += std::fabs(la - lb);
                if (std::fabs(la - lb) > 0.2f) { flick += 1; if (la > lb) flup += 1; }
                cdiff += (std::fabs(a[0] - b[0]) + std::fabs(a[1] - b[1]) + std::fabs(a[2] - b[2])) / 3.0;
            }
            diff /= n; cdiff /= n; flick /= n; flup /= n;
        }
        prev = small;
        char buf[480];
        snprintf(buf, sizeof buf, "%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.5f,%.5f,%.5f,%.5f,%.4f,%.4f",
                 lsum / n, pct(0.05), pct(0.5), pct(0.95), black / (double)n, lit / (double)n, bright / (double)n,
                 white / (double)n, muddy / (double)n, vivid / (double)n, chroma, colorful, edge, hf, diff, cdiff, flick, flup);
        return buf;
    }
    // 32x18 RGB, top row first, from the 160x90 copy (5x5 boxes)
    void thumb(FILE *o) const {
        uint8_t t[32 * 18 * 3];
        for (int y = 0; y < 18; y++)
            for (int x = 0; x < 32; x++)
                for (int c = 0; c < 3; c++) {
                    float s = 0;
                    for (int yy = 0; yy < 5; yy++)
                        for (int xx = 0; xx < 5; xx++) s += small[((size_t)(y * 5 + yy) * SW + x * 5 + xx) * 3 + c];
                    t[((17 - y) * 32 + x) * 3 + c] = (uint8_t)std::min(255.f, s / 25.f * 255.f + 0.5f);
                }
        fwrite(t, 1, sizeof t, o);
    }
};

// 160x90 copies of the frame for the stats: halving GL_LINEAR blits (each one an exact 2x2 average),
// read into one of two pixel-pack buffers with a fence, mapped a frame later (no glFinish stall).
struct Downsampler {
    std::vector<GLuint> fbo;
    std::vector<int> fw, fh;
    GLuint pbo[2] = {0, 0};
    GLsync fence[2] = {nullptr, nullptr};
    void add(int cw, int ch) {
        GLuint r, f;
        glGenRenderbuffers(1, &r);
        glBindRenderbuffer(GL_RENDERBUFFER, r);
        glRenderbufferStorage(GL_RENDERBUFFER, GL_RGBA8, cw, ch);
        glGenFramebuffers(1, &f);
        glBindFramebuffer(GL_FRAMEBUFFER, f);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, r);
        fbo.push_back(f); fw.push_back(cw); fh.push_back(ch);
    }
    void init(int w, int h) {
        int cw = w, ch = h;
        while (cw / 2 >= FrameStats::SW && ch / 2 >= FrameStats::SH) { cw /= 2; ch /= 2; add(cw, ch); }
        if (cw != FrameStats::SW || ch != FrameStats::SH) add(FrameStats::SW, FrameStats::SH);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glGenBuffers(2, pbo);
        for (GLuint b : pbo) {
            glBindBuffer(GL_PIXEL_PACK_BUFFER, b);
            glBufferData(GL_PIXEL_PACK_BUFFER, FrameStats::SW * FrameStats::SH * 4, nullptr, GL_STREAM_READ);
        }
        glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
    }
    void kick(int w, int h, int slot) {
        GLuint src = 0;
        int sw = w, sh = h;
        for (size_t i = 0; i < fbo.size(); i++) {
            glBindFramebuffer(GL_READ_FRAMEBUFFER, src);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, fbo[i]);
            glBlitFramebuffer(0, 0, sw, sh, 0, 0, fw[i], fh[i], GL_COLOR_BUFFER_BIT, GL_LINEAR);
            src = fbo[i]; sw = fw[i]; sh = fh[i];
        }
        glBindFramebuffer(GL_READ_FRAMEBUFFER, src);
        glBindBuffer(GL_PIXEL_PACK_BUFFER, pbo[slot]);
        glReadPixels(0, 0, FrameStats::SW, FrameStats::SH, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
        glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        if (fence[slot]) glDeleteSync(fence[slot]);
        fence[slot] = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        glFlush();
    }
    const uint8_t *map(int slot) {
        if (fence[slot]) glClientWaitSync(fence[slot], GL_SYNC_FLUSH_COMMANDS_BIT, 2000000000ull);
        glBindBuffer(GL_PIXEL_PACK_BUFFER, pbo[slot]);
        return (const uint8_t *)glMapBufferRange(GL_PIXEL_PACK_BUFFER, 0, FrameStats::SW * FrameStats::SH * 4, GL_MAP_READ_BIT);
    }
    void unmap() {
        glUnmapBuffer(GL_PIXEL_PACK_BUFFER);
        glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
    }
};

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
    const char *pcmPath = getenv("PMV_PCM");
    if (pcmPath && !load_pcm(pcmPath)) {
        fprintf(stderr, "PMV_PCM: cannot read %s\n", pcmPath);
        return 1;
    }
    const bool realtime = getenv("PMV_REALTIME") && atoi(getenv("PMV_REALTIME")) != 0;
    const char *statsDir = pipeline ? nullptr : getenv("PMV_STATS");
    const char *stillsDir = getenv("PMV_STILLS");
    const std::vector<int> stillsAt = parse_frames(getenv("PMV_STILLS_AT"));
    std::vector<double> stillsT;
    for (int v : parse_frames(getenv("PMV_STILLS_T"))) stillsT.push_back(v);
    const double maxSeconds = getenv("PMV_SECONDS") ? atof(getenv("PMV_SECONDS")) : 0;
    std::vector<uint8_t> full;
    Downsampler ds;
    if (statsDir) ds.init(w, h);
    const int HF_EVERY = 15;
    printf("mode: %s%s%s%s\n", pipeline ? "pipelined (2 frames in flight)" : "glFinish per frame",
           realtime ? ", real time 30 fps" : "", pcmPath ? ", PCM file" : ", synthetic beat", statsDir ? ", stats" : "");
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
        const std::string bn = base_name(p);
        FILE *csv = nullptr, *rgb = nullptr;
        FrameStats fs;
        if (statsDir) {
            csv = fopen((std::string(statsDir) + "/" + bn + ".csv").c_str(), "w");
            rgb = fopen((std::string(statsDir) + "/" + bn + ".rgb").c_str(), "wb");
            if (csv) fprintf(csv, "%s\n", STATS_HEADER);
        }
        const auto preset_start = Clock::now();
        long fed = 0; // stereo frames of PMV_PCM / synthetic audio given to this preset
        struct Pending { int f; double t, ms, hf; } pend = {-1, 0, 0, -1};
        size_t nextStillT = 0; // PMV_STILLS_T
        int ran = frames;      // frames actually drawn (PMV_SECONDS may end the preset early)
        double lastFrameAt = -1;
        // stats of the frame read back one frame ago -> one CSV line (+ thumbnail every 5th frame)
        auto drain = [&](int slot) {
            if (pend.f < 0) return;
            const uint8_t *px160 = ds.map(slot);
            if (px160) {
                std::string st = fs.line(px160, pend.hf);
                ds.unmap();
                fprintf(csv, "%d,%.1f,%.2f,%s\n", pend.f, pend.t, pend.ms, st.c_str());
                if (rgb && pend.f % 5 == 0) fs.thumb(rgb);
                double l = atof(st.c_str()); // mean luma, first field
                luma_sum += l;
                if (prev >= 0 && fabs(l - prev) > 0.2) flashes++;
                prev = l;
            } else {
                ds.unmap();
            }
            pend.f = -1;
        };
        auto prev_start = Clock::now();
        for (int f = 0; f < frames; f++) {
            int n = 1600; // 1/30 s
            if (realtime) { // feed up to the end of this frame's slot by the wall clock
                long target = (long)((ms_since(preset_start) / 1000.0 + 1.0 / 30) * 48000);
                n = (int)std::max(0L, std::min(target - fed, 48000L));
            }
            if (n > 0) {
                if (pcmPath) pcm_slice(pcm, fed, n); else audio(pcm, n, at);
                projectm_pcm_add_float(pm, pcm.data(), n, PROJECTM_STEREO);
                fed += n;
            }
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
            if (csv) { // MV3 stats: no glFinish, like the app; 160x90 copy read a frame later
                const double tNow = ms_since(preset_start) / 1000.0;
                bool still = stillsDir && std::find(stillsAt.begin(), stillsAt.end(), f) != stillsAt.end();
                std::string stillTag = std::to_string(f);
                if (stillsDir && nextStillT < stillsT.size() && tNow >= stillsT[nextStillT]) {
                    still = true;
                    stillTag = std::to_string((int)lround(stillsT[nextStillT] * 10));
                    nextStillT++;
                }
                const bool hfNow = f % HF_EVERY == 0;
                double hf = -1;
                if (still || hfNow) { // full-size read: stalls this frame only
                    full.resize((size_t)w * h * 4);
                    glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, full.data());
                    if (still) write_ppm(std::string(stillsDir) + "/" + bn + "@" + stillTag + ".ppm", full, w, h);
                    if (hfNow) hf = hf_of(full, w, h);
                }
                ds.kick(w, h, f % 2);
                const double now = ms_since(preset_start);
                const double period = lastFrameAt < 0 ? 0 : now - lastFrameAt;
                if (lastFrameAt >= 0) ft.push_back(period);
                lastFrameAt = now;
                drain((f + 1) % 2); // the previous frame's copy
                pend = {f, now, period, hf};
                if (realtime) {
                    double due = (f + 1) * (1000.0 / 30) - ms_since(preset_start);
                    if (due > 0) std::this_thread::sleep_for(std::chrono::microseconds((long)(due * 1000)));
                    if (maxSeconds > 0 && ms_since(preset_start) >= maxSeconds * 1000) { ran = f + 1; break; }
                }
                continue;
            }
            if (pipeline) {
                fences[f % 2] = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
                glFlush();
                continue;
            }
            glFinish();
            ft.push_back(ms_since(tf));
            if (stillsDir && std::find(stillsAt.begin(), stillsAt.end(), f) != stillsAt.end()) {
                full.resize((size_t)w * h * 4);
                glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, full.data());
                write_ppm(std::string(stillsDir) + "/" + bn + "@" + std::to_string(f) + ".ppm", full, w, h);
            }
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
            if (realtime) { // 30 fps on the wall clock, like the app's cap
                double due = (f + 1) * (1000.0 / 30) - ms_since(preset_start);
                if (due > 0) std::this_thread::sleep_for(std::chrono::microseconds((long)(due * 1000)));
            }
        }
        for (auto &fe : fences)
            if (fe) { glClientWaitSync(fe, GL_SYNC_FLUSH_COMMANDS_BIT, 1000000000ull); glDeleteSync(fe); }
        if (csv) drain((ran - 1) % 2);
        const bool stats = csv != nullptr;
        if (csv) fclose(csv);
        if (rgb) fclose(rgb);
        std::vector<double> s = ft;
        std::sort(s.begin(), s.end());
        double mean = 0;
        for (double v : ft) mean += v;
        mean /= ft.size();
        std::string name = p.substr(p.find_last_of('/') == std::string::npos ? 0 : p.find_last_of('/') + 1);
        if (name.size() > 48) name = name.substr(0, 45) + "...";
        double secs = realtime ? ms_since(preset_start) / 1000.0 : frames / 30.0;
        printf("%-48s %8.1f %8.2f %8.2f %8.2f %8.2f %6.3f %8.2f\n", name.c_str(), load, mean,
               s[(size_t)(s.size() * 0.95)], s.back(), cpu_sum / ran, luma_sum / (stats ? ran : (frames + 1) / 2), flashes / secs);
        fflush(stdout);
    }
    projectm_destroy(pm);
    return 0;
}
