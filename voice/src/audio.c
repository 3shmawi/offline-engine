#include "internal.h"

#include <math.h>
#include <opus.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>

/* ---- talking */
struct ov_tx {
    OpusEncoder *enc;
    ov_packer packer;
};

ov_tx *ov_tx_new(const ov_settings *s, uint8_t stream) {
    ov_tx *tx = calloc(1, sizeof *tx);
    int err = OPUS_OK;
    if (!tx) return NULL;
    tx->enc = opus_encoder_create(OV_RATE, 1, OPUS_APPLICATION_VOIP, &err);
    if (err != OPUS_OK) {
        free(tx);
        return NULL;
    }
    opus_encoder_ctl(tx->enc, OPUS_SET_BITRATE(s->bitrate));
    opus_encoder_ctl(tx->enc, OPUS_SET_VBR(0));     /* equal sizes: encrypted packets give nothing away about the speech */
    ov_packer_init(&tx->packer, s, stream);
    return tx;
}

void ov_tx_free(ov_tx *tx) {
    if (!tx) return;
    opus_encoder_destroy(tx->enc);
    free(tx);
}

int ov_tx_push(ov_tx *tx, const int16_t *pcm, uint8_t *out) {
    uint8_t coded[OV_MAX_CODED];
    int len = pcm ? opus_encode(tx->enc, pcm, OV_FRAME, coded, sizeof coded) : 0;
    return ov_pack(&tx->packer, coded, len > 0 ? len : 0, out);
}

/* ---- listening */
enum { INBOX = 64 };

typedef struct {
    bool used;
    uint16_t id;
    uint8_t stream;
    double heard;                   /* when the last packet came */
    ov_jitter jitter;
    OpusDecoder *dec;
    int16_t pcm[OV_FRAME];
    int pos, len;                   /* decoded and not played yet: pcm[pos..len) */
} speaker;

struct ov_rx {
    ov_settings s;
    speaker sp[OV_MAX_SPEAKERS];
    /* From the network thread to the audio thread: one writer, one reader, no lock. */
    struct { uint16_t sender; int len; double at; uint8_t data[OV_MAX_PACKET]; } inbox[INBOX];
    _Atomic uint32_t put, taken;
    _Atomic uint32_t played, lost, grown, shrunk, dropped;
    double clock;                   /* smoothed: audio callbacks come in bursts */
    bool running;
    float gain;
};

static void count(_Atomic uint32_t *c) { atomic_fetch_add_explicit(c, 1, memory_order_relaxed); }

ov_rx *ov_rx_new(const ov_settings *s) {
    ov_rx *rx = calloc(1, sizeof *rx);
    if (!rx) return NULL;
    rx->s = *s;
    rx->gain = 1;
    for (int i = 0; i < OV_MAX_SPEAKERS; i++) {
        int err = OPUS_OK;
        rx->sp[i].dec = opus_decoder_create(OV_RATE, 1, &err);
        if (err != OPUS_OK) {
            ov_rx_free(rx);
            return NULL;
        }
        opus_decoder_ctl(rx->sp[i].dec, OPUS_SET_COMPLEXITY(5));    /* 5 = neural concealment, if libopus was built with it */
    }
    return rx;
}

void ov_rx_free(ov_rx *rx) {
    if (!rx) return;
    for (int i = 0; i < OV_MAX_SPEAKERS; i++)
        if (rx->sp[i].dec) opus_decoder_destroy(rx->sp[i].dec);
    free(rx);
}

void ov_rx_packet(ov_rx *rx, uint16_t sender, const uint8_t *data, int len, double now) {
    uint32_t put = atomic_load_explicit(&rx->put, memory_order_relaxed);
    if (len <= 0 || len > OV_MAX_PACKET || put - atomic_load_explicit(&rx->taken, memory_order_acquire) == INBOX) {
        count(&rx->dropped);
        return;
    }
    rx->inbox[put % INBOX].sender = sender;
    rx->inbox[put % INBOX].len = len;
    rx->inbox[put % INBOX].at = now;
    memcpy(rx->inbox[put % INBOX].data, data, (size_t)len);
    atomic_store_explicit(&rx->put, put + 1, memory_order_release);
}

static speaker *find(ov_rx *rx, uint16_t id, uint8_t stream, double now) {
    speaker *free_one = NULL;
    for (int i = 0; i < OV_MAX_SPEAKERS; i++) {
        speaker *p = &rx->sp[i];
        if (p->used && p->id == id) {
            if (p->stream == stream) return p;
            free_one = p;                                           /* the sender started again */
            break;
        }
        bool quiet = !p->used || (p->jitter.idle && now - p->heard > 1000);
        if (quiet && (!free_one || !p->used || (free_one->used && p->heard < free_one->heard))) free_one = p;
    }
    if (free_one) {
        free_one->used = true;
        free_one->id = id;
        free_one->stream = stream;
        free_one->pos = free_one->len = 0;
        opus_decoder_ctl(free_one->dec, OPUS_RESET_STATE);
        ov_jitter_init(&free_one->jitter, &rx->s);
    }
    return free_one;
}

static void take_inbox(ov_rx *rx) {
    uint32_t taken = atomic_load_explicit(&rx->taken, memory_order_relaxed);
    for (; taken != atomic_load_explicit(&rx->put, memory_order_acquire); taken++) {
        int i = taken % INBOX;
        ov_frame f[OV_MAX_FRAMES];
        uint8_t stream;
        int n = ov_unpack(rx->inbox[i].data, rx->inbox[i].len, &stream, f);
        speaker *p = n > 0 ? find(rx, rx->inbox[i].sender, stream, rx->inbox[i].at) : NULL;
        if (!p) count(&rx->dropped);
        else p->heard = rx->inbox[i].at;
        for (int k = n - 1; p && k >= 0; k--) ov_jitter_put(&p->jitter, f[k].seq, f[k].data, f[k].len, rx->inbox[i].at);
        atomic_store_explicit(&rx->taken, taken + 1, memory_order_release);
    }
}

int ov_squeeze(int16_t *x, int n) {
    enum { FADE = 160, MIN = 40, MAX = 160 };                       /* pitch periods of 100-400 Hz */
    if (n < MAX + FADE) return n;
    double best = -1, energy = 1;
    int cut = 0;
    for (int i = 0; i < FADE; i++) energy += (double)x[i] * x[i];
    for (int lag = MIN; lag <= MAX; lag++) {
        double dot = 0, e = 1;
        for (int i = 0; i < FADE; i++) {
            dot += (double)x[i] * x[lag + i];
            e += (double)x[lag + i] * x[lag + i];
        }
        double c = dot / sqrt(e * energy);
        if (c > best) {
            best = c;
            cut = lag;
        }
    }
    if (best < 0.6 && energy > FADE * 200.0 * 200.0) return n;      /* loud and not repeating: the cut would be heard */
    for (int i = 0; i < FADE; i++) x[i] = (int16_t)((x[i] * (FADE - i) + x[cut + i] * i) / FADE);
    memmove(x + FADE, x + cut + FADE, (size_t)(n - cut - FADE) * sizeof *x);
    return n - cut;
}

/* Decodes or conceals the next piece of one speaker. Returns samples of silence to play first, or 0. */
static int refill(ov_rx *rx, speaker *p, double now) {
    ov_step r = ov_jitter_next(&p->jitter, now);
    atomic_fetch_add_explicit(&rx->lost, (uint32_t)r.skipped, memory_order_relaxed);
    if (r.action == OV_WAIT) {
        int n = (int)(r.ms * (OV_RATE / 1000));
        return n > 0 ? n : 1;
    }
    p->pos = 0;
    p->len = r.action == OV_PLAY ? opus_decode(p->dec, r.data, r.len, p->pcm, OV_FRAME, 0) : -1;
    if (p->len > 0) {
        count(&rx->played);
        if (r.shrink) {
            int n = ov_squeeze(p->pcm, p->len);
            if (n < p->len) {
                ov_jitter_shrunk(&p->jitter, now);
                count(&rx->shrunk);
            }
            p->len = n;
        }
        return 0;
    }
    if (r.action != OV_END) count(r.action == OV_GROW ? &rx->grown : &rx->lost);
    int n = r.action == OV_GROW ? OV_FRAME / 2 : OV_FRAME;
    p->len = opus_decode(p->dec, NULL, 0, p->pcm, n, 0);
    if (p->len != n) {
        memset(p->pcm, 0, sizeof p->pcm);
        p->len = n;
    }
    if (r.action == OV_END)
        for (int i = 0; i < n; i++) p->pcm[i] = (int16_t)(p->pcm[i] * (n - i) / n);
    return 0;
}

void ov_rx_pull(ov_rx *rx, int16_t *out, int n, double now) {
    if (!rx->running || fabs(now - rx->clock) > 100) rx->clock = now;
    rx->running = true;
    rx->clock += (now - rx->clock) * 0.02;
    take_inbox(rx);
    while (n > 0) {
        float mix[OV_FRAME] = {0};
        int c = n < OV_FRAME ? n : OV_FRAME;
        for (int s = 0; s < OV_MAX_SPEAKERS; s++) {
            speaker *p = &rx->sp[s];
            for (int i = 0; p->used && i < c;) {
                if (p->pos == p->len) {
                    i += refill(rx, p, rx->clock + (double)i / (OV_RATE / 1000));
                    continue;
                }
                int m = p->len - p->pos < c - i ? p->len - p->pos : c - i;
                for (int k = 0; k < m; k++) mix[i + k] += p->pcm[p->pos + k];
                p->pos += m;
                i += m;
            }
        }
        /* Limiter: turns the mix down at once when voices add up, and back up over about 200 ms. */
        float peak = 0;
        for (int i = 0; i < c; i++) peak = fmaxf(peak, fabsf(mix[i]));
        float from = rx->gain, to = fminf(from + (1 - from) * (float)c / (0.2f * OV_RATE), peak > 32767 ? 32767 / peak : 1);
        for (int i = 0; i < c; i++) {
            float g = i < 32 ? from + (to - from) * (float)i / 32 : to;
            out[i] = (int16_t)lrintf(fmaxf(-32768, fminf(32767, mix[i] * g)));
        }
        rx->gain = to;
        out += c;
        n -= c;
        rx->clock += (double)c / (OV_RATE / 1000);
    }
}

ov_stats ov_rx_stats(const ov_rx *rx) {
    return (ov_stats){.played = atomic_load_explicit(&rx->played, memory_order_relaxed),
                      .lost = atomic_load_explicit(&rx->lost, memory_order_relaxed),
                      .grown = atomic_load_explicit(&rx->grown, memory_order_relaxed),
                      .shrunk = atomic_load_explicit(&rx->shrunk, memory_order_relaxed),
                      .dropped = atomic_load_explicit(&rx->dropped, memory_order_relaxed)};
}
