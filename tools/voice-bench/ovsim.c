/* Lets the ride simulator drive the engine's own voice code (voice/). Built by engine.py.
 * made[p]: when packet p was complete; arrived[p]: when it reached the listener (inf = lost); order: packets by arrival. */
#include <math.h>
#include <string.h>
#include "internal.h"

enum { BLOCK_MS = 10 };     /* audio callback */

/* Frame decisions only, no sound: lost[f] and delay[f] (made -> played, ms) for every 20 ms frame. */
void ovs_link(const ov_settings *s, const double *made, const double *arrived, const int *order, int packets, uint8_t *lost, double *delay, int *stretched) {
    static _Thread_local ov_jitter j;
    static _Thread_local ov_packer p;
    int frames = packets * s->pack, a = 0;
    ov_jitter_init(&j, s);
    ov_packer_init(&p, s, 1);
    memset(lost, 1, (size_t)frames);
    stretched[0] = stretched[1] = 0;
    double t = made[0] - BLOCK_MS, end = made[packets - 1] + 1000, busy = t;     /* busy: decided up to here */
    for (; t < end; t += BLOCK_MS) {
        for (; a < packets && arrived[order[a]] <= t; a++) {
            /* what packet order[a] carries: its own frames, then the copies that fit */
            int newest = (order[a] + 1) * s->pack - 1, n = s->pack + s->copies;
            uint8_t out[OV_MAX_PACKET], one = 1, stream;
            ov_frame f[OV_MAX_FRAMES];
            int size = 0;
            ov_packer_init(&p, s, 1);
            p.seq = (uint16_t)(newest - n + 1);
            for (int k = newest - n + 1; k <= newest; k++) {
                int got = ov_pack(&p, &one, k >= 0, out);
                if (got) size = got;
            }
            int m = ov_unpack(out, size, &stream, f);
            for (int k = m - 1; k >= 0; k--)
                if (newest - k >= 0) ov_jitter_put(&j, f[k].seq, f[k].data, f[k].len, arrived[order[a]]);
        }
        while (busy < t + BLOCK_MS) {
            ov_step r = ov_jitter_next(&j, busy);
            if (r.action == OV_WAIT) { busy = fmin(busy + r.ms, t + BLOCK_MS); continue; }
            if (r.action == OV_GROW) { busy += 10; stretched[0]++; continue; }
            if (r.action == OV_PLAY) {
                int f = (int)(r.seq - 65536);
                if (f >= 0 && f < frames) {
                    lost[f] = 0;
                    delay[f] = busy - (made[f / s->pack] - (s->pack - 1 - f % s->pack) * OV_FRAME_MS);
                }
                if (r.shrink) { ov_jitter_shrunk(&j, busy); stretched[1]++; busy -= 5; }
            }
            busy += OV_FRAME_MS;
        }
    }
}

#ifndef OV_NO_AUDIO
/* The whole path: pcm in, what the listener hears out. out starts `lead` ms after made[0] - 20 and has the length of pcm. */
int ovs_call(const ov_settings *s, const int16_t *pcm, int samples, const double *made, const double *arrived, const int *order, int packets, double lead, int16_t *out, ov_stats *stats) {
    static _Thread_local uint8_t data[4096][OV_MAX_PACKET];
    static _Thread_local int size[4096];
    ov_tx *tx = ov_tx_new(s, 1);
    ov_rx *rx = ov_rx_new(s);
    if (!tx || !rx || packets > 4096) return 1;
    for (int f = 0; f < packets * s->pack; f++) {
        int16_t x[OV_FRAME] = {0};
        int at = f * OV_FRAME, n = samples - at < OV_FRAME ? samples - at : OV_FRAME;
        if (n > 0) memcpy(x, pcm + at, (size_t)n * sizeof *x);
        uint8_t packet[OV_MAX_PACKET];
        int got = ov_tx_push(tx, x, packet);
        if (got) { memcpy(data[f / s->pack], packet, (size_t)got); size[f / s->pack] = got; }
    }
    double start = made[0] - (double)OV_FRAME_MS * s->pack;
    int a = 0, skip = (int)(lead * 16);
    for (int k = -(BLOCK_MS * 16); k < skip + samples; k += BLOCK_MS * 16) {
        double t = start + k / 16.0;
        for (; a < packets && arrived[order[a]] <= t; a++) ov_rx_packet(rx, 2, data[order[a]], size[order[a]], arrived[order[a]]);
        int16_t y[BLOCK_MS * 16];
        ov_rx_pull(rx, y, BLOCK_MS * 16, t);
        for (int i = 0; i < BLOCK_MS * 16; i++)
            if (k + i >= skip && k + i - skip < samples) out[k + i - skip] = y[i];
    }
    *stats = ov_rx_stats(rx);
    ov_tx_free(tx);
    ov_rx_free(rx);
    return 0;
}
#endif
