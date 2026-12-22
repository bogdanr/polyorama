/* Host test of the synth engine (pse.c + AMY), offline mode.
 *   run.sh            correctness: piano and drums make sound, scheduling is sample-accurate
 *   run.sh bench      how many piano voices one core sustains (also built for the unit by bench.sh)
 *   (unit) live [s] [vel 0.05-1, default 0.25]   AAudio output: burst, buffer, latency, xruns while a quiet arpeggio plays
 */
#include "pse.h"
#include "amy.h"
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <pthread.h>
#include <stdatomic.h>

static int fails;
#define CHECK(c, ...) do { if (!(c)) { fails++; printf("FAIL: " __VA_ARGS__); printf("\n"); } } while (0)

static double now_s(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec + t.tv_nsec * 1e-9;
}

static double rms(const int16_t *b, int frames) {
    double s = 0;
    for (int i = 0; i < frames * 2; i++) s += (double)b[i] * b[i];
    return sqrt(s / (frames * 2)) / 32768.0;
}

static int16_t buf[48000 * 2 * 4];

static void start(int oscs, int voices, int defaults) {
    pse_config c = pse_default_config();
    c.output = PSE_OUT_NONE;
    c.max_oscs = oscs;
    c.max_voices = voices;
    c.default_synths = defaults;
    if (pse_start(&c) != 0) { printf("start failed: %s\n", pse_last_error()); exit(2); }
}

static int test(void) {
    start(512, 64, 1);
    /* Silence first. */
    pse_render(buf, 4800);
    CHECK(rms(buf, 4800) < 1e-4, "not silent at start (%g)", rms(buf, 4800));

    /* Timing: a note scheduled at t+500 ms must start within one block of that. */
    pse_send("i1iv8K256Z");
    pse_render(buf, 4800);
    uint64_t t = pse_clock_ms();
    pse_send_at(t + 500, "i1n72l1Z");
    pse_render(buf, 48000);
    int onset = -1;
    for (int i = 0; i < 48000; i++)
        if (abs(buf[i * 2]) > 200) { onset = i; break; }
    double onset_ms = onset * 1000.0 / AMY_SAMPLE_RATE;
    printf("scheduled onset at %.2f ms (want 500, block %d frames = %.2f ms)\n", onset_ms,
           AMY_BLOCK_SIZE, AMY_BLOCK_SIZE * 1000.0 / AMY_SAMPLE_RATE);
    CHECK(onset >= 0 && fabs(onset_ms - 500) < 2.0 * AMY_BLOCK_SIZE * 1000.0 / AMY_SAMPLE_RATE,
          "onset %.2f ms off", onset_ms);
    pse_send("i1n72l0Z");
    pse_render(buf, 48000);

    /* Piano chord, 1 s. */
    t = pse_clock_ms();
    pse_send_at(t + 100, "i1n60l0.8Z");
    pse_send("i1n64l0.8Z");
    pse_send("i1n67l0.8Z");
    pse_render(buf, 48000);
    double r = rms(buf, 48000);
    printf("piano chord rms %.4f\n", r);
    CHECK(r > 0.005, "piano is silent");
    pse_send("i1n60l0Z");
    pse_send("i1n64l0Z");
    pse_send("i1n67l0Z");

    /* Drums over MIDI channel 10 (default synths): note-on 36 kick. */
    uint8_t on[3] = {0x99, 36, 120}, off[3] = {0x89, 36, 0};
    pse_midi_in(on, 3);
    pse_render(buf, 9600);
    pse_midi_in(off, 3);
    r = rms(buf, 9600);
    printf("midi drum rms %.4f\n", r);
    CHECK(r > 0.005, "MIDI drum is silent");

    /* Tap returns the newest mono samples. */
    static float tapv[4096];
    int64_t end;
    int n = pse_tap_read(tapv, 4096, &end);
    CHECK(n == 4096 && end > 0, "tap read %d end %lld", n, (long long)end);

    /* A game screen closing: piano on synth 4, notes with scheduled offs, then the panic
     * (RESET_ALL_NOTES | RESET_SEQUENCER); again and again. all_notes_off() crashed on oscs
     * mapped to a voice but never allocated (p1 2026-10-29, SIGSEGV on the audio thread). */
    for (int k = 0; k < 6; k++) {
        pse_send("i4iv8K256Z");
        t = pse_clock_ms();
        pse_send("i4n81l1Z");
        pse_send_at(t + 25, "i4n88l0.8Z");
        pse_send_at(t + 90, "i4n81l0Z");
        pse_send_at(t + 400, "i4n88l0Z");
        pse_render(buf, 4800 * (k % 3));
        pse_send("S196608Z");
        pse_render(buf, 9600);
    }
    printf("panic after game sounds: ok\n");

    pse_stats_t s;
    pse_stats(&s);
    printf("rate %d block %d load avg %.3f max %.3f blocks %llu drops %u\n", s.sample_rate,
           s.block_frames, s.render_load_avg, s.render_load_max, (unsigned long long)s.blocks,
           s.queue_drops);
    pse_stop();
    printf(fails ? "%d FAILED\n" : "all ok\n", fails);
    return fails ? 1 : 0;
}

/* Instrument bus capture must not leak onto the wall, and live monitoring remains separate. */
static int stems_test(void) {
    start(512,64,0);
    pse_send("i20iv6K0y4Zi20v0F10000,0,0,0,0,0,0A5,1,20,0.8,100,0Zi20n60l0.8Z");
    pse_render(buf,4800);
    CHECK(rms(buf,4800)>0.001,"instrument synth is silent");
    pse_bus_capture(1);
    pse_render(buf,9600); /* drain the old stereo block and output HPF tail */
    pse_render(buf,4800);
    CHECK(rms(buf,4800)<0.0001,"captured instrument leaked to stereo (%g)",rms(buf,4800));
    float stem[2048]; int64_t cursor=-1;
    int n=pse_bus_read(4,stem,2048,&cursor); double energy=0;
    for(int i=0;i<n;i++)energy+=stem[i]*stem[i];
    CHECK(n==2048 && energy>0.001,"post-effects stem is silent (%d, %g)",n,energy);
    CHECK(pse_bus_read(3,stem,2048,&cursor)==0,"other app bus was captured");
    pse_send("i24iv3K7y8Zi24n72l0.8Z"); pse_render(buf,4800);
    CHECK(rms(buf,4800)>0.001,"direct live path was muted by room capture");
    pse_bus_capture(0); pse_stop();
    /* The room's output renders the synth: what is pulled, in blocks of any size, is sample for sample what the
     * engine makes on its own output, and nothing is lost when it goes back and forth. */
    { enum { N = 48000 }; static float want[2][N], got[2][N], ws[N], gs[4][N];
      for (int turn = 0; turn < 2; turn++) {
        start(512,64,0); pse_bus_capture(1);
        pse_send("i24iv3K7y8Zi25iv1K258y4Z");
        for (int k = 0; k < 8; k++) { char m[48]; snprintf(m, sizeof m, "i24n%dl0.8Zi25n36l0.9Z", 60 + k); pse_send_at(50 + 110 * k, m); }
        if (turn == 0) {
            int64_t c = 0;
            for (int at = 0; at < N; at += 480) {
                pse_render(buf, 480);
                for (int i = 0; i < 480; i++) { want[0][at+i] = buf[2*i] / 32768.f; want[1][at+i] = buf[2*i+1] / 32768.f; }
                int have = pse_bus_read(4, ws + at, 480, &c);   /* the ring runs up to a block ahead of the output */
                CHECK(have == 480, "the stem's ring is behind the output (%d)", have);
            }
        } else {
            static const int sizes[] = { 128, 37, 960, 1, 500, 128, 128 };
            CHECK(pse_pull(got[0], got[1], (float *[]){gs[0],gs[1],gs[2],gs[3]}, 64) == -1, "pulled without being told to");
            pse_external(1);
            int at = 0, k = 0, live = 0;
            while (at < N) {
                int n = sizes[k++ % 7]; if (n > N - at) n = N - at;
                live |= pse_pull(got[0] + at, got[1] + at, (float *[]){gs[0]+at,gs[1]+at,gs[2]+at,gs[3]+at}, n);
                at += n;
                CHECK(pse_rendered_frames() == at, "the clock says %lld at %d", (long long)pse_rendered_frames(), at);
            }
            CHECK(live == 15, "captured buses %d", live);
            CHECK(memcmp(want, got, sizeof want) == 0, "the pulled mix is not the rendered one");
            CHECK(memcmp(ws, gs[0], sizeof ws) == 0, "the pulled stem is not the bus");
            double e = 0; for (int i = 0; i < N; i++) e += gs[0][i] * gs[0][i] + got[0][i] * got[0][i];
            CHECK(e > 0.01, "nothing was played (%g)", e);
            pse_external(0); CHECK(!pse_external_on(), "still external");
            pse_send("i24n72l0.8Z"); pse_render(buf, 4800); CHECK(rms(buf, 4800) > 0.001, "silent after it was given back");
        }
        pse_bus_capture(0); pse_stop();
      }
      pse_external(1); start(512,64,0); pse_external(0); pse_render(buf, 480); }
    pse_stop();
    start(512,64,0);
    pse_send("i20iv1K258y4Zi20n36l0.9Z"); pse_render(buf,9600);
    CHECK(rms(buf,9600)>0.001,"dedicated drum instrument is silent");
    pse_stop();
    printf("instrument stems/live/drums: %s\n",fails ? "FAILED" : "ok");
    return fails ? 1 : 0;
}

/* Actual AMY mono retuning must preserve the gate and perform a gradual pitch change. */
extern uint16_t *voice_to_base_osc;
static int glide_test(void) {
    start(512,64,0);
    pse_send("i25iv1K0y9if8Zi25v0F10000,0,0,0,0,0,0A5,1,20,0.8,100,0Zi25m0Zi25n48l0.6Z");
    pse_render(buf,4800);
    uint16_t voices[64];CHECK(instrument_get_num_voices(25,voices)==1,"mono voice count");
    uint16_t osc=voice_to_base_osc[voices[0]];
    uint32_t gate=synth[osc]->note_on_clock;
    float before=msynth[osc+3]->last_logfreq;
    pse_send("i25m200Zi25n72Z");pse_render(buf,2400);
    float midway=msynth[osc+3]->last_logfreq;
    CHECK(synth[osc]->note_on_clock==gate,"legato retriggered the envelope");
    CHECK(synth[osc]->midi_note==72,"legato did not retune the voice");
    CHECK(midway>before+0.02f && midway<before+1.95f,"glide jumped or did not move (%f -> %f)",before,midway);
    pse_render(buf,48000);
    CHECK(msynth[osc+3]->last_logfreq>midway+0.3f,"glide did not continue toward target");
    pse_send("i25n48Z");pse_render(buf,128);
    CHECK(synth[osc]->note_on_clock==gate,"return to held note retriggered");
    pse_send("i25l0Zi25n67l0.7Z");pse_render(buf,128);
    CHECK(synth[osc]->note_on_clock>gate,"mono retrigger did not restart envelope");
    pse_send("i25l0Z");pse_render(buf,24000);
    CHECK(synth[osc]->midi_note==67,"note-off changed the release pitch");
    CHECK(rms(buf,24000)<0.02,"mono release stuck");
    pse_stop();printf("instrument mono/legato/glide: %s\n",fails ? "FAILED" : "ok");return fails ? 1 : 0;
}

/* Sustained polyphony: N piano notes held, measure render time per second of audio. */
static int bench(void) {
    int counts[] = {1, 4, 8, 12, 16, 24};
    printf("voices  realtime_x  load_%%  (piano, patch 256, %d Hz, block %d)\n", AMY_SAMPLE_RATE, AMY_BLOCK_SIZE);
    for (unsigned k = 0; k < sizeof counts / sizeof counts[0]; k++) {
        int v = counts[k];
        start(v * 25 + 16, v + 2, 0);
        char m[64];
        snprintf(m, sizeof m, "i1iv%dK256Z", v);
        pse_send(m);
        pse_render(buf, 4800);
        for (int i = 0; i < v; i++) {
            snprintf(m, sizeof m, "i1n%dl0.7Z", 36 + i * 3);
            pse_send(m);
        }
        pse_render(buf, 4800);
        double t0 = now_s();
        int secs = 4;
        for (int s = 0; s < secs; s++) pse_render(buf, 48000);
        double dt = now_s() - t0;
        printf("%6d  %10.1f  %6.1f\n", v, secs / dt, 100.0 * dt / secs);
        pse_stop();
    }
    /* Juno pad (patch 0) for comparison. */
    start(128, 16, 0);
    pse_send("i2iv8K0Z");
    pse_render(buf, 4800);
    for (int i = 0; i < 8; i++) {
        char m[32];
        snprintf(m, sizeof m, "i2n%dl0.7Z", 48 + i * 2);
        pse_send(m);
    }
    double t0 = now_s();
    for (int s = 0; s < 4; s++) pse_render(buf, 48000);
    double dt = now_s() - t0;
    printf("juno x8 %10.1f  %6.1f\n", 4 / dt, 100.0 * dt / 4);
    pse_stop();
    return 0;
}

#ifdef __ANDROID__
#include <unistd.h>
/* Live AAudio: a quiet piano arpeggio for `secs`, then the stream numbers (unit only). */
static int live(int secs, float vel) {
    pse_config c = pse_default_config();
    c.output = PSE_OUT_AAUDIO;
    if (pse_start(&c) != 0) { printf("aaudio start failed: %s\n", pse_last_error()); return 2; }
    pse_send("i1iv8K256Z");
    usleep(300 * 1000);
    int notes[] = {60, 64, 67, 72};
    for (int i = 0; i < secs * 4; i++) {
        char m[48];
        snprintf(m, sizeof m, "i1n%dl%.2fZ", notes[i % 4], vel);
        pse_send(m);
        usleep(250 * 1000);
        snprintf(m, sizeof m, "i1n%dl0Z", notes[i % 4]);
        pse_send(m);
    }
    usleep(500 * 1000);
    pse_stats_t s;
    pse_stats(&s);
    printf("live: burst %d buffer %d cap %d perf %d (12=low-latency) share %d (0=exclusive)\n",
           s.burst_frames, s.buffer_frames, s.buffer_capacity, s.perf_mode, s.sharing_mode);
    printf("live: latency %.1f ms xruns %d load avg %.3f max %.3f blocks %llu deferred %u drops %u\n",
           s.latency_ms, s.xruns, s.render_load_avg, s.render_load_max,
           (unsigned long long)s.blocks, s.queue_deferred, s.queue_drops);
    pse_stop();
    return 0;
}
#endif

/* Render exported core arrangements through real AMY, with no audible output. */
static int score_test(const char *path) {
    FILE *file=fopen(path,"r");if(!file)return 2;
    start(512,64,0);
    long long at=0,last=0,frames=0;char wire[2048];
    int pending=fscanf(file,"%lld %2047s",&at,wire)==2;
    double sum=0,peak=0;long clipped=0;
    while(pending || frames<last*48+48000) {
        while(pending && at<=(frames+128)*1000/48000) {
            pse_send_at(at,wire);if(at>last)last=at;
            pending=fscanf(file,"%lld %2047s",&at,wire)==2;
        }
        pse_render(buf,128);
        for(int i=0;i<256;i++){double v=buf[i]/32768.0;sum+=v*v;if(fabs(v)>peak)peak=fabs(v);if(fabs(v)>=.999)clipped++;}
        frames+=128;
    }
    pse_stats_t stats;pse_stats(&stats);
    double level=sqrt(sum/(frames*2));
    printf("score %s: rms %.4f peak %.4f clipped %ld drops %u oom %u\n",path,level,peak,clipped,stats.queue_drops,stats.amy_oom);
    CHECK(level>.005 && level<.35,"demo level outside useful range");
    CHECK(clipped<frames/1000 && !stats.queue_drops && !stats.amy_oom,"demo clips or exhausts engine");
    fclose(file);pse_stop();return fails?1:0;
}

/* Silent rendered PCM, no device audio: ensure controls change actual sample sound. */
static double drum_energy(int shaped, int filtered, int pitch) {
    start(128,8,0);pse_send("i20iv1K258y4if11Z");
    for(int osc=0;osc<32;osc++){char wire[160];
        if(shaped){snprintf(wire,sizeof(wire),"i20v%dA5,1,5,0,0,0Z",osc);pse_send(wire);}
        if(shaped==2){snprintf(wire,sizeof(wire),"i20v%dA0,1,0,1,0,0Z",osc);pse_send(wire);}
        if(filtered){snprintf(wire,sizeof(wire),"i20v%dG1F100R0.7Z",osc);pse_send(wire);}
        if(filtered==2){snprintf(wire,sizeof(wire),"i20v%dG0Z",osc);pse_send(wire);}
    }
    pse_render(buf,4800);char note[64];snprintf(note,sizeof(note),"i20n%dl0.7Z",pitch);pse_send(note);
    pse_render(buf,48000);double result=pitch==49?rms(buf+4800*2,43200):rms(buf,48000);pse_stats_t stats;pse_stats(&stats);
    CHECK(!stats.queue_drops && !stats.amy_oom,"drum shape overflows engine");pse_stop();return result;
}
static int hit_shape_test(void){
    double original=drum_energy(0,0,49),short_hit=drum_energy(1,0,49);
    double bright=drum_energy(0,0,42),dark=drum_energy(0,1,42);
    double restored=drum_energy(2,0,49),unfiltered=drum_energy(0,2,42);
    CHECK(fabs(restored-original)<1e-6 && fabs(unfiltered-bright)<1e-6,"Original does not restore sample sound: %g/%g %g/%g",original,restored,bright,unfiltered);
    CHECK(original>1e-5 && short_hit<original*.05,"drum decay ineffective: %g -> %g",original,short_hit);
    CHECK(bright>1e-5 && dark<bright*.5,"drum filter ineffective: %g -> %g",bright,dark);
    printf("drum shaping: tail %.6f -> %.6f, filter %.6f -> %.6f\n",original,short_hit,bright,dark);return fails?1:0;
}
/* A visual reader may stall arbitrarily; the audio producer never waits for it. */
static _Atomic int reader_stop;
static void *slow_light_reader(void *unused) {
    (void)unused;float values[4*3*65];
    while(!atomic_load(&reader_stop)) {
        pse_light_read(values,4*3*65);
        struct timespec pause={0,2000000};nanosleep(&pause,NULL);
    }
    return NULL;
}
static int light_reader_test(void) {
    static int16_t reference[9600*2];pthread_t reader;
    for(int pass=0;pass<2;pass++) {
        start(512,64,0);pse_light_enable(1);atomic_store(&reader_stop,0);
        if(pass)pthread_create(&reader,NULL,slow_light_reader,NULL);
        pse_send("i20iv1K0y4Zi20n60l0.8Z");
        for(int i=0;i<40;i++) {
            pse_render(buf,9600);
            if(i==0){if(!pass)memcpy(reference,buf,sizeof reference);else CHECK(memcmp(reference,buf,sizeof reference)==0,"concurrent visual reader changed PCM");}
        }
        CHECK(pse_clock_ms()>=8000,"slow visual reader stalled audio clock");
        if(pass){atomic_store(&reader_stop,1);pthread_join(reader,NULL);}
        pse_light_enable(0);pse_stop();
    }
    printf("slow visual reader: %s\n",fails?"FAILED":"independent audio clock and sample-identical PCM");return fails?1:0;
}
/* Passive observations must be sample-identical, never redirect/mute routing, and observe live buses. */
static int light_test(void) {
    static int16_t reference[9600*2];float light[4*3*65];
    for(int pass=0;pass<2;pass++) {
        start(512,64,0);pse_light_enable(pass);
        pse_send("i20iv1K0y4Zi20v0F10000,0,0,0,0,0,0A5,1,20,0.8,100,0Zi20n60l0.8Z");
        pse_render(buf,9600);
        if(!pass)memcpy(reference,buf,sizeof reference);
        else {
            CHECK(memcmp(reference,buf,sizeof reference)==0,"light observation changed rendered PCM");
            CHECK(pse_light_read(light,4*3*65)==4*3*65,"light snapshot unavailable");
            CHECK(light[0]>0 && light[65]>0 && light[130]>0,"missing source/filter/output stage");
            CHECK(pse_light_read(light,10)==0,"short light buffer was accepted");
            CHECK(rms(buf,9600)>.001,"light analysis redirected local audio");
            pse_bus_capture(1);pse_render(buf,9600);pse_render(buf,9600);
            CHECK(rms(buf,9600)<.0001,"light analysis undid room routing");
            CHECK(pse_light_read(light,4*3*65)>0 && light[130]>0,"routing hides observation");
            pse_bus_capture(0);pse_send("i20n60l0Zi24iv1K7y8Zi24n72l0.8Z");pse_render(buf,9600);
            CHECK(pse_light_read(light,4*3*65)>0 && light[130]>0,"live voices missing from observation");
        }
        pse_light_enable(0);pse_stop();
    }
    printf("passive light observation: %s\n",fails?"FAILED":"sample-identical PCM, independent routing and live voices");return fails?1:0;
}
static int output_mute_test(void) {
    float light[4*3*65], stem[512], tap[512];int64_t cursor=-1;
    start(512,64,0);pse_light_enable(1);pse_bus_capture(0);
    pse_send("i20iv1K0y4Zi20v0F10000,0,0,0,0,0,0A5,1,20,0.8,100,0Zi20n60l0.8Z");
    pse_render(buf,2400);pse_output_mute(1);uint64_t before=pse_clock_ms();pse_render(buf,4800);
    CHECK(pse_output_muted() && rms(buf,4800)==0,"diagnostic mute leaks mixed PCM");
    CHECK(pse_clock_ms()>before,"mute stopped synthesis clock");
    pse_tap_read(tap,512,NULL);double energy=0;for(int i=0;i<512;i++)energy+=tap[i]*tap[i];
    CHECK(energy>0,"mute destroyed analysis tap");
    pse_bus_capture(1);pse_render(buf,1024);
    int n=pse_bus_read(4,stem,512,&cursor);energy=0;for(int i=0;i<n;i++)energy+=stem[i]*stem[i];
    CHECK(n>0 && energy==0,"diagnostic mute leaks routed stems");
    pse_light_read(light,4*3*65);CHECK(light[0]>0,"mute destroyed visual source observation");
    CHECK(pse_light_silence_ms()<50,"output gate hid live energy from idle tracking");
    pse_output_mute(0);pse_bus_capture(0);pse_render(buf,4800);
    CHECK(rms(buf,4800)>0,"unmute did not restore output");pse_light_enable(0);pse_stop();
    printf("diagnostic output gate: %s\n",fails?"FAILED":"silent PCM/stems, live synthesis and observations");return fails?1:0;
}
/* Host/device diagnostic: report callback costs; no output, no acceptance threshold. */
static int compare_double(const void *a,const void *b) {double x=*(const double*)a,y=*(const double*)b;return (x>y)-(x<y);}
static int light_bench(void) {
    static double costs[8000];
    for(int enabled=0;enabled<2;enabled++) {
        start(512,64,0);pse_light_enable(enabled);
        pse_send("i20iv4K4y4Zi20n48l0.7Zi20n55l0.7Zi20n60l0.7Zi20n64l0.7Z");pse_render(buf,4800);
        double begin=now_s();
        for(int i=0;i<8000;i++){double t=now_s();pse_render(buf,AMY_BLOCK_SIZE);costs[i]=(now_s()-t)*1e6;}
        double elapsed=now_s()-begin;qsort(costs,8000,sizeof(double),compare_double);
        printf("{\"analysis\":%d,\"block_frames\":%d,\"total_ms\":%.3f,\"median_us\":%.3f,\"p95_us\":%.3f,\"p99_us\":%.3f,\"max_us\":%.3f}\n",enabled,AMY_BLOCK_SIZE,elapsed*1000,costs[4000],costs[7600],costs[7920],costs[7999]);
        pse_light_enable(0);pse_stop();
    }return 0;
}
static int light_fixture(void) {
    float values[4*3*65];start(512,64,0);pse_light_enable(1);
    pse_send("i21iv1K4y5Zi21v0F6000,0,0,0,0,0,0A5,1,20,0.8,100,0Zi21n48l0.8Z");pse_render(buf,9600);
    if(pse_light_read(values,4*3*65)!=4*3*65)return 1;
    printf("{\"source\":\"native_enveloped\",\"stages\":[");
    for(int p=0;p<4;p++){printf("%s[",p?",":"");for(int stage=0;stage<3;stage++){
        int base=(p*3+stage)*65;printf("%s{\"rms\":%.6f,\"wave\":[",stage?",":"",values[base]);
        for(int i=0;i<64;i++)printf("%s%.6f",i?",":"",values[base+1+i]);printf("]}");
    }printf("]");}printf("]}\n");pse_stop();return 0;
}
int main(int argc, char **argv) {
    if(argc>1 && !strcmp(argv[1],"light-bench"))return light_bench();
    if(argc>1 && !strcmp(argv[1],"light-fixture"))return light_fixture();
    if (argc > 2 && !strcmp(argv[1], "score")) return score_test(argv[2]);
    if (argc > 1 && !strcmp(argv[1], "bench")) return bench();
#ifdef __ANDROID__
    if (argc > 1 && !strcmp(argv[1], "live")) {
        float vel = argc > 3 ? (float)atof(argv[3]) : 0.25f;
        if (vel < 0.05f) vel = 0.05f;
        if (vel > 1.0f) vel = 1.0f;
        return live(argc > 2 ? atoi(argv[2]) : 5, vel);
    }
#endif
    int r=test();r|=output_mute_test();r|=light_test();r|=light_reader_test();r|=stems_test();r|=hit_shape_test();return glide_test() || r;
}
