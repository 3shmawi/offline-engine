#include "internal.h"

#include <stdlib.h>
#include <string.h>

ov_settings ov_defaults(ov_link link) {
    switch (link) {
    case OV_WIFI:
        return (ov_settings){.bitrate = 24000, .pack = 1, .copies = 3, .lo = 40, .start = 40, .hi = 100, .percentile = 97, .wait = 140, .stale_ms = 150};
    case OV_BLE:
        return (ov_settings){.bitrate = 16000, .pack = 1, .copies = 0, .lo = 60, .start = 80, .hi = 110, .percentile = 97, .wait = 140, .stale_ms = 150};
    default:
        return (ov_settings){.bitrate = 16000, .pack = 1, .copies = 0, .lo = 60, .start = 80, .hi = 110, .percentile = 97, .wait = 140, .stale_ms = 150};
    }
}

void ov_packer_init(ov_packer *p, const ov_settings *s, uint8_t stream) {
    memset(p, 0, sizeof *p);
    p->s = *s;
    if (p->s.pack < 1) p->s.pack = 1;
    if (p->s.pack > OV_MAX_FRAMES) p->s.pack = OV_MAX_FRAMES;
    if (p->s.copies < 0) p->s.copies = 0;
    if (p->s.copies > OV_MAX_FRAMES - p->s.pack) p->s.copies = OV_MAX_FRAMES - p->s.pack;
    p->stream = stream & 15;
}

int ov_pack(ov_packer *p, const uint8_t *frame, int len, uint8_t *out) {
    uint16_t seq = p->seq++;
    if (len < 0 || len > OV_MAX_CODED) len = 0;
    if (len > 0) {
        p->tail = p->s.pack + p->s.copies;      /* enough for every copy, and for the news that the talking stopped */
    } else if (p->tail == 0) {
        p->fresh = p->have = 0;
        return 0;
    } else {
        p->tail--;
    }
    p->kept[seq % OV_MAX_FRAMES].len = (uint8_t)len;
    if (len > 0) memcpy(p->kept[seq % OV_MAX_FRAMES].data, frame, (size_t)len);
    if (p->have < OV_MAX_FRAMES) p->have++;
    if (++p->fresh < p->s.pack) return 0;

    int n = p->fresh + p->s.copies, size = OV_HEADER;
    if (n > p->have) n = p->have;
    p->fresh = 0;
    out[0] = p->stream;                         /* high 4 bits: format 0 */
    out[1] = (uint8_t)(seq >> 8);
    out[2] = (uint8_t)seq;
    for (int k = 0; k < n; k++) {               /* newest first, so the oldest copies are the ones left out */
        int i = (uint16_t)(seq - k) % OV_MAX_FRAMES, l = p->kept[i].len;
        if (size + 1 + l > OV_MAX_PACKET) break;
        out[size++] = (uint8_t)l;
        memcpy(out + size, p->kept[i].data, (size_t)l);
        size += l;
    }
    return size;
}

int ov_unpack(const uint8_t *data, int len, uint8_t *stream, ov_frame out[OV_MAX_FRAMES]) {
    if (len <= OV_HEADER || len > OV_MAX_PACKET || data[0] >> 4 != 0) return 0;
    uint16_t seq = (uint16_t)(data[1] << 8 | data[2]);
    int n = 0;
    for (int i = OV_HEADER; i < len; n++) {
        int l = data[i++];
        if (n == OV_MAX_FRAMES || l > len - i) return 0;
        out[n] = (ov_frame){.seq = (uint16_t)(seq - n), .len = l, .data = data + i};
        i += l;
    }
    *stream = data[0] & 15;
    return n;
}

/* ---- send queue */
enum { QUEUE = 32 };
struct ov_queue {
    double stale_ms;
    int head, n;
    uint32_t dropped;
    struct { double at; int len; uint8_t data[OV_MAX_SEALED]; } item[QUEUE];
};

ov_queue *ov_queue_new(const ov_settings *s) {
    ov_queue *q = calloc(1, sizeof *q);
    if (q) q->stale_ms = s->stale_ms;
    return q;
}

void ov_queue_free(ov_queue *q) { free(q); }

static void drop_oldest(ov_queue *q) {
    q->head = (q->head + 1) % QUEUE;
    q->n--;
}

void ov_queue_put(ov_queue *q, const uint8_t *data, int len, double now) {
    if (len <= 0 || len > OV_MAX_SEALED) {
        q->dropped++;
        return;
    }
    if (q->n == QUEUE) {
        drop_oldest(q);
        q->dropped++;
    }
    int i = (q->head + q->n++) % QUEUE;
    q->item[i].at = now;
    q->item[i].len = len;
    memcpy(q->item[i].data, data, (size_t)len);
}

int ov_queue_take(ov_queue *q, uint8_t *out, double now) {
    while (q->n > 0 && now - q->item[q->head].at > q->stale_ms) {
        drop_oldest(q);
        q->dropped++;
    }
    if (q->n == 0) return 0;
    int len = q->item[q->head].len;
    memcpy(out, q->item[q->head].data, (size_t)len);
    drop_oldest(q);
    return len;
}

uint32_t ov_queue_dropped(const ov_queue *q) { return q->dropped; }
