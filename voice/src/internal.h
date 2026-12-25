/* Shared by the library, its tests and the ride simulator. Not part of the public API. */
#ifndef OV_INTERNAL_H
#define OV_INTERNAL_H

#include "offline_voice.h"

/* ---- packet.c: the voice payload (docs/wire-protocol.md, section 9) */
enum { OV_HEADER = 3, OV_MAX_FRAMES = 8, OV_MAX_CODED = 255 };

typedef struct {
    ov_settings s;
    uint8_t stream;
    uint16_t seq;            /* of the next frame */
    int fresh;               /* frames not sent yet */
    int have;                /* frames kept since the talking started */
    int tail;                /* frames still to send after the talking stopped */
    struct { uint8_t len, data[OV_MAX_CODED]; } kept[OV_MAX_FRAMES];
} ov_packer;

void ov_packer_init(ov_packer *p, const ov_settings *s, uint8_t stream);
/* Adds the next 20 ms (len 0 = not talking). Returns the size of the packet written to out, or 0. */
int ov_pack(ov_packer *p, const uint8_t *frame, int len, uint8_t *out);

typedef struct { uint16_t seq; int len; const uint8_t *data; } ov_frame;
/* Frames of a payload, newest first. Returns how many, or 0 if it is malformed or a later version. */
int ov_unpack(const uint8_t *data, int len, uint8_t *stream, ov_frame out[OV_MAX_FRAMES]);

/* ---- jitter.c: decides what each 20 ms of one speaker should be */
enum { OV_SLOTS = 64, OV_WINDOW = 100 };

typedef enum {
    OV_WAIT,                 /* silence for ms */
    OV_PLAY,                 /* decode data */
    OV_LOST,                 /* conceal 20 ms */
    OV_GROW,                 /* conceal 10 ms and stay on the same frame: the delay grows */
    OV_END,                  /* the speaker stopped talking */
} ov_action;

typedef struct {
    ov_action action;
    double ms;               /* OV_WAIT */
    int64_t seq;
    const uint8_t *data;
    int len;
    int skipped;             /* frames given up on before this answer, on top of OV_LOST itself */
    bool shrink;             /* OV_PLAY: play it a little shorter if the sound allows, then call ov_jitter_shrunk */
} ov_step;

typedef struct {
    ov_settings s;
    bool started, idle;
    int64_t next;            /* the next frame to play */
    double base;             /* the fastest recent trip, plus the unknown offset between the two clocks */
    double target;           /* wanted delay on top of base */
    double shrunk;           /* when the delay was last squeezed */
    int missing, late;       /* in a row */
    double trips[OV_WINDOW];
    int ntrips, arrivals;
    struct { int64_t seq; bool fresh; uint8_t len, data[OV_MAX_CODED]; } slot[OV_SLOTS];
} ov_jitter;

void ov_jitter_init(ov_jitter *j, const ov_settings *s);
void ov_jitter_put(ov_jitter *j, uint16_t seq, const uint8_t *data, int len, double now);
/* now: when the first sample of the answer will be heard. */
ov_step ov_jitter_next(ov_jitter *j, double now);
void ov_jitter_shrunk(ov_jitter *j, double now);

/* ---- audio.c */
/* Cuts 2.5-10 ms out of x at a point where the sound repeats. Returns the new length, or n if there is no clean cut. */
int ov_squeeze(int16_t *x, int n);

#endif
