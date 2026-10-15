/* Polyorama audio features: see afx.h. Thin layer over vendored aubio 0.4.9 (GPL-3.0). */
#include "afx.h"

#include <aubio.h>
#include <math.h>
#include <stdlib.h>
#include <string.h>

struct afx {
    int rate, hop;
    unsigned feat;
    fvec_t *in, *o_onset, *o_tempo, *o_pitch, *o_notes;
    aubio_onset_t *onset;
    aubio_tempo_t *tempo;
    aubio_pitch_t *pitch;
    aubio_notes_t *notes;
    int fill;            /* samples in `in` */
    int64_t pos;         /* samples consumed (whole hops + fill) */
    int64_t hops_pos;    /* samples handed to aubio */
    uint_t last_beat;    /* aubio_tempo_get_last() at the previous hop */
    int64_t sound_pos;   /* end of the last hop above the silence gate */
    afx_state st;
    uint32_t dropped;
    /* constructor args, for afx_reset */
    int win;
    char method[32];
    float thr, silence;
};

static void destroy_parts(afx_t *a) {
    if (a->onset) del_aubio_onset(a->onset);
    if (a->tempo) del_aubio_tempo(a->tempo);
    if (a->pitch) del_aubio_pitch(a->pitch);
    if (a->notes) del_aubio_notes(a->notes);
    if (a->in) del_fvec(a->in);
    if (a->o_onset) del_fvec(a->o_onset);
    if (a->o_tempo) del_fvec(a->o_tempo);
    if (a->o_pitch) del_fvec(a->o_pitch);
    if (a->o_notes) del_fvec(a->o_notes);
    a->onset = NULL; a->tempo = NULL; a->pitch = NULL; a->notes = NULL;
    a->in = a->o_onset = a->o_tempo = a->o_pitch = a->o_notes = NULL;
}

static int build_parts(afx_t *a) {
    uint_t w = (uint_t)a->win, h = (uint_t)a->hop, r = (uint_t)a->rate;
    a->in = new_fvec(h);
    if (!a->in) return -1;
    if (a->feat & AFX_ONSET) {
        a->onset = new_aubio_onset(a->method, w, h, r);
        a->o_onset = new_fvec(1);
        if (!a->onset || !a->o_onset) return -1;
        if (a->thr > 0) aubio_onset_set_threshold(a->onset, a->thr);
        aubio_onset_set_silence(a->onset, a->silence);
        aubio_onset_set_minioi_ms(a->onset, 40);
    }
    if (a->feat & AFX_TEMPO) {
        a->tempo = new_aubio_tempo("default", w, h, r);
        a->o_tempo = new_fvec(2);
        if (!a->tempo || !a->o_tempo) return -1;
        aubio_tempo_set_silence(a->tempo, a->silence);
    }
    if (a->feat & AFX_PITCH) {
        a->pitch = new_aubio_pitch("yinfast", w, h, r);
        a->o_pitch = new_fvec(1);
        if (!a->pitch || !a->o_pitch) return -1;
        aubio_pitch_set_unit(a->pitch, "Hz");
        aubio_pitch_set_silence(a->pitch, a->silence);
    }
    if (a->feat & AFX_NOTES) {
        a->notes = new_aubio_notes("default", w, h, r);
        a->o_notes = new_fvec(3);
        if (!a->notes || !a->o_notes) return -1;
        aubio_notes_set_silence(a->notes, a->silence);
        aubio_notes_set_minioi_ms(a->notes, 40);
    }
    return 0;
}

afx_t *afx_new(int sample_rate, int hop, int win, unsigned features, const char *onset_method,
               float onset_threshold, float silence_db) {
    if (sample_rate <= 0 || hop <= 0 || win < hop) return NULL;
    afx_t *a = calloc(1, sizeof *a);
    if (!a) return NULL;
    a->rate = sample_rate;
    a->hop = hop;
    a->win = win;
    a->feat = features;
    strncpy(a->method, onset_method && *onset_method ? onset_method : "specflux", sizeof a->method - 1);
    a->thr = onset_threshold;
    a->silence = silence_db < 0 ? silence_db : -70.f;
    if (build_parts(a) != 0) {
        destroy_parts(a);
        free(a);
        return NULL;
    }
    a->st.level_db = -INFINITY;
    return a;
}

void afx_free(afx_t *a) {
    if (!a) return;
    destroy_parts(a);
    free(a);
}

void afx_reset(afx_t *a) {
    destroy_parts(a);
    a->fill = 0;
    a->pos = a->hops_pos = 0;
    a->dropped = 0;
    a->last_beat = 0;
    a->sound_pos = 0;
    memset(&a->st, 0, sizeof a->st);
    a->st.level_db = -INFINITY;
    build_parts(a);
}

/* aubio reports positions as uint_t sample counts since creation; rebuild a 64-bit position
 * wrap-safely from the stream position we track. */
static int64_t widen(int64_t now, uint_t last) {
    return now - (int64_t)(uint32_t)((uint32_t)now - (uint32_t)last);
}

static void emit(afx_t *a, afx_event *out, int max, int *n, int kind, int64_t pos, float x, float y) {
    if (*n >= max) {
        a->dropped++;
        return;
    }
    out[*n].kind = kind;
    out[*n].pos = pos;
    out[*n].a = x;
    out[*n].b = y;
    (*n)++;
}

static void run_hop(afx_t *a, afx_event *out, int max, int *n) {
    a->hops_pos += a->hop;
    int64_t now = a->hops_pos;
    if (a->onset) {
        aubio_onset_do(a->onset, a->in, a->o_onset);
        if (a->o_onset->data[0] > 0)
            emit(a, out, max, n, AFX_EV_ONSET, widen(now, aubio_onset_get_last(a->onset)),
                 aubio_onset_get_descriptor(a->onset), 0);
    }
    if (a->tempo) {
        aubio_tempo_do(a->tempo, a->in, a->o_tempo);
        a->st.bpm = aubio_tempo_get_bpm(a->tempo);
        a->st.bpm_confidence = aubio_tempo_get_confidence(a->tempo);
        /* aubio's own beat flag (o_tempo[0] > 0) misses beats: it is cleared when the predicted
         * hop itself is silent (the gap right before a short hit) and is 0 when the beat falls
         * exactly on a hop boundary. get_last() is updated on every predicted beat, so use it,
         * and gate on 2 s of real silence instead. */
        uint_t last = aubio_tempo_get_last(a->tempo);
        if (aubio_silence_detection(a->in, a->silence) == 0) a->sound_pos = now;
        if (last != a->last_beat) {
            a->last_beat = last;
            if (now - a->sound_pos < 2 * a->rate)
                emit(a, out, max, n, AFX_EV_BEAT, widen(now, last), a->st.bpm, a->st.bpm_confidence);
        }
    }
    if (a->pitch) {
        aubio_pitch_do(a->pitch, a->in, a->o_pitch);
        a->st.pitch_hz = a->o_pitch->data[0];
        a->st.pitch_confidence = aubio_pitch_get_confidence(a->pitch);
    }
    if (a->notes) {
        aubio_notes_do(a->notes, a->in, a->o_notes);
        /* output: [0] new note (midi) or 0, [1] velocity, [2] note that ended or 0 */
        if (a->o_notes->data[2] > 0) emit(a, out, max, n, AFX_EV_NOTE_OFF, now, a->o_notes->data[2], 0);
        if (a->o_notes->data[0] > 0)
            emit(a, out, max, n, AFX_EV_NOTE_ON, now, a->o_notes->data[0], a->o_notes->data[1]);
    }
    if (a->feat & AFX_LEVEL) a->st.level_db = aubio_db_spl(a->in);
}

int afx_process(afx_t *a, const float *mono, int n, afx_event *out, int max) {
    int ne = 0;
    for (int i = 0; i < n;) {
        int take = a->hop - a->fill;
        if (take > n - i) take = n - i;
        memcpy(a->in->data + a->fill, mono + i, sizeof(float) * (size_t)take);
        a->fill += take;
        i += take;
        if (a->fill == a->hop) {
            run_hop(a, out, max, &ne);
            a->fill = 0;
        }
    }
    a->pos += n;
    return ne;
}

void afx_get_state(const afx_t *a, afx_state *s) {
    *s = a->st;
    s->pos = a->pos;
}

uint32_t afx_dropped(const afx_t *a) { return a->dropped; }
