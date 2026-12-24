/* Tests of the voice library. Plain C, no framework: a failed CHECK prints its line and the run fails. */
#include "internal.h"

#include <math.h>
#include <pthread.h>
#include <opus.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static int failures;
#define CHECK(x) do { if (!(x)) { failures++; printf("%s:%d: %s\n", __func__, __LINE__, #x); } } while (0)

static uint32_t seed = 1;
static double rnd(void) { seed = seed * 1664525u + 1013904223u; return (seed >> 8) / 16777216.0; }

/* ---- packets */
static void every_frame_survives_three_lost_packets(void) {
    ov_settings s = ov_defaults(OV_WIFI);
    ov_packer p;
    ov_packer_init(&p, &s, 5);
    p.seq = 65500;                                                  /* wraps on the way */
    int seen[200] = {0};
    for (int i = 0; i < 200; i++) {
        uint8_t frame[60], out[OV_MAX_PACKET], stream = 0;
        memset(frame, i, sizeof frame);
        int n = ov_pack(&p, frame, sizeof frame, out);
        CHECK(n > 0 && n <= OV_MAX_PACKET);
        if (i % 4 != 3) continue;                                   /* only every fourth packet arrives */
        ov_frame f[OV_MAX_FRAMES];
        int k = ov_unpack(out, n, &stream, f);
        CHECK(k == 4 && stream == 5);
        while (k-- > 0) {
            int which = (uint16_t)(f[k].seq - 65500);
            CHECK(which < 200 && f[k].len == 60 && f[k].data[0] == (uint8_t)which);
            seen[which]++;
        }
    }
    for (int i = 0; i < 200; i++) CHECK(seen[i] == 1);
}

static void silence_is_announced_and_then_free(void) {
    ov_settings s = ov_defaults(OV_WIFI);
    ov_packer p;
    ov_packer_init(&p, &s, 0);
    uint8_t frame[60] = {1}, out[OV_MAX_PACKET], stream;
    CHECK(ov_pack(&p, NULL, 0, out) == 0);
    CHECK(ov_pack(&p, frame, 60, out) == OV_HEADER + 61);           /* nothing older to copy yet */
    int packets = 0, last = 0;
    for (int i = 0; i < 20; i++) {
        int n = ov_pack(&p, NULL, 0, out);
        if (n) packets++, last = n;
    }
    ov_frame f[OV_MAX_FRAMES];
    CHECK(packets == 4);                                            /* the last word gets its 3 copies */
    CHECK(ov_unpack(out, last, &stream, f) == 4 && f[0].len == 0);
    CHECK(ov_pack(&p, frame, 60, out) == OV_HEADER + 61);           /* old words are not repeated in a new sentence */
    CHECK(p.seq == 23);                                             /* numbers kept following the clock */
}

static void two_frames_a_packet(void) {
    ov_settings s = ov_defaults(OV_BLE);
    s.pack = 2;
    ov_packer p;
    ov_packer_init(&p, &s, 0);
    uint8_t frame[40] = {1}, out[OV_MAX_PACKET], stream;
    ov_frame f[OV_MAX_FRAMES];
    CHECK(ov_pack(&p, frame, 40, out) == 0);
    int n = ov_pack(&p, frame, 40, out);
    CHECK(n == OV_HEADER + 82 && ov_unpack(out, n, &stream, f) == 2 && f[0].seq == 1 && f[1].seq == 0);
    CHECK(ov_pack(&p, frame, 40, out) == 0);
    n = ov_pack(&p, NULL, 0, out);                                  /* stopped in the middle of a packet */
    CHECK(ov_unpack(out, n, &stream, f) == 2 && f[0].len == 0 && f[1].len == 40);
}

static void big_frames_leave_copies_out(void) {
    ov_settings s = ov_defaults(OV_WIFI);
    ov_packer p;
    ov_packer_init(&p, &s, 0);
    uint8_t frame[200] = {1}, out[OV_MAX_PACKET], stream;
    ov_frame f[OV_MAX_FRAMES];
    int n = 0;
    for (int i = 0; i < 5; i++) n = ov_pack(&p, frame, 200, out);
    CHECK(n <= OV_MAX_PACKET && ov_unpack(out, n, &stream, f) == 2 && f[0].seq == 4);
}

static void garbage_is_refused(void) {
    uint8_t stream;
    ov_frame f[OV_MAX_FRAMES];
    CHECK(ov_unpack((uint8_t[]){0, 0, 1}, 3, &stream, f) == 0);             /* no frame */
    CHECK(ov_unpack((uint8_t[]){0x10, 0, 1, 1, 9}, 5, &stream, f) == 0);    /* a later format */
    CHECK(ov_unpack((uint8_t[]){0, 0, 1, 5, 9}, 5, &stream, f) == 0);       /* longer than the packet */
    CHECK(ov_unpack((uint8_t[12]){0}, 12, &stream, f) == 0);                /* nine frames */
    CHECK(ov_unpack((uint8_t[]){0x0f, 0, 1, 1, 9}, 5, &stream, f) == 1 && stream == 15);
}

/* ---- send queue */
static void old_audio_is_not_sent(void) {
    ov_settings s = ov_defaults(OV_BLE);                            /* 150 ms */
    ov_queue *q = ov_queue_new(&s);
    uint8_t out[OV_MAX_SEALED];
    for (uint8_t i = 0; i < 10; i++) ov_queue_put(q, &i, 1, i * 20);
    CHECK(ov_queue_take(q, out, 250) == 1 && out[0] == 5);          /* 0-4 waited longer than 150 ms */
    CHECK(ov_queue_dropped(q) == 5);
    CHECK(ov_queue_take(q, out, 250) == 1 && out[0] == 6);
    CHECK(ov_queue_take(q, out, 5500) == 0);                        /* a 5 s stall leaves no backlog */
    for (int i = 0; i < 100; i++) ov_queue_put(q, (uint8_t[]){(uint8_t)i}, 1, 6000);
    CHECK(ov_queue_take(q, out, 6000) == 1 && out[0] == 68);        /* full: the oldest went first */
    ov_queue_put(q, out, OV_MAX_SEALED + 1, 6000);
    ov_queue_free(q);
}

/* ---- delay buffer: a talk of n frames and its end; trip(i) = ms on the way, or < 0 = lost */
typedef struct { int played, lost, grown, shrunk, out_of_order, silences; double delay; } result;
static ov_jitter jb;
static result run(const ov_settings *s, int n, double (*trip)(int), double drift) {
    result r = {0};
    static double at[200000];
    static bool put[200000];
    int64_t last = -1;
    double busy = 0;
    uint8_t one = 1;
    ov_jitter_init(&jb, s);
    n++;                                                            /* the last one says that the talking stopped */
    for (int i = 0; i < n; i++) {
        double d = trip(i);
        at[i] = d < 0 ? 1e18 : i * 20 * (1 + drift) + d;
        put[i] = false;
    }
    for (int from = 0; busy < n * 20.0 * (1 + drift) + 500;) {
        double now = busy;
        while (from < n && put[from]) from++;
        for (int i = from; i < n && i < from + 300; i++)
            if (!put[i] && at[i] <= now) {
                put[i] = true;
                ov_jitter_put(&jb, (uint16_t)i, &one, i < n - 1, at[i]);
            } else if (!put[i] && at[i] > 1e17 && i * 20 + 4000 < now) {
                put[i] = true;                                      /* never comes: stop looking */
            }
        ov_step a = ov_jitter_next(&jb, now);
        r.lost += a.skipped;
        if (a.action == OV_WAIT) { busy += fmin(a.ms, 5); r.silences++; continue; }
        if (a.action == OV_GROW) { busy += 10; r.grown++; continue; }
        if (a.action == OV_LOST) r.lost++;
        if (a.action == OV_PLAY) {
            r.played++;
            if (a.seq <= last) r.out_of_order++;
            last = a.seq;
            r.delay = now - (double)(a.seq - 65536) * 20 * (1 + drift);
            if (a.shrink) { ov_jitter_shrunk(&jb, now); r.shrunk++; busy -= 5; }
        }
        busy += 20;
    }
    return r;
}

static double steady(int i) { (void)i; return 30; }
static double jittery(int i) { (void)i; return 30 + 40 * rnd(); }
static double one_lost(int i) { return i == 50 ? -1 : 30; }
static double outage(int i) { return i >= 100 && i < 300 ? -1 : 30; }
static double slower_link(int i) { return i < 200 ? 30 : 330; }
static double stall(int i) { return i >= 100 && i < 106 ? 30 + (106 - i) * 20 : 30; }    /* Bluetooth repeats: 6 frames come at once */
static double swapped(int i) { return i % 10 == 4 ? 55 : 30; }

static void delay_buffer(void) {
    ov_settings s = ov_defaults(OV_WIFI);
    result r = run(&s, 1000, steady, 0);
    CHECK(r.played == 1000 && r.lost == 0 && r.grown == 0 && r.shrunk == 0);
    CHECK(fabs(r.delay - 70) < 1);                                  /* 30 on the way + 40 in the buffer */
    r = run(&s, 3000, jittery, 0);
    CHECK(r.played >= 2990 && r.out_of_order == 0 && r.delay < 110);
    r = run(&s, 1000, swapped, 0);
    CHECK(r.played == 1000 && r.out_of_order == 0);
    r = run(&s, 1000, one_lost, 0);
    CHECK(r.played == 999 && r.lost == 1);
    r = run(&s, 1000, outage, 0);                                   /* 4 s without anything */
    CHECK(r.played == 800 && r.lost == 15 && fabs(r.delay - 70) < 17);
    r = run(&s, 1000, stall, 0);                                    /* waited for, then back to the usual delay */
    CHECK(r.lost <= 1 && r.played >= 999 && r.grown > 0 && fabs(r.delay - 70) < 17);
    s.wait = 0;
    r = run(&s, 1000, stall, 0);
    CHECK(r.lost >= 2);                                             /* what waiting is for */
    s.wait = 140;
    r = run(&s, 1000, slower_link, 0);                              /* the link gets 300 ms slower and stays so */
    CHECK(r.played >= 960 && r.delay < 330 + 40 + 17);
    r = run(&s, 90000, steady, 100e-6);                             /* 30 minutes, the phones' clocks 100 ppm apart */
    CHECK(r.played == 90000 && r.lost == 0 && fabs(r.delay - 70) < 17);
    r = run(&s, 90000, steady, -100e-6);
    CHECK(r.played == 90000 && r.lost == 0 && fabs(r.delay - 70) < 17);
}

static void frame_numbers_survive_a_long_pause(void) {
    ov_settings s = ov_defaults(OV_WIFI);
    uint8_t one = 1;
    ov_jitter_init(&jb, &s);
    ov_jitter_put(&jb, 7, &one, 1, 30);
    CHECK(ov_jitter_next(&jb, 70).action == OV_PLAY);
    for (int i = 0; i < 20; i++) ov_jitter_next(&jb, 110 + i * 20);
    int later = 7 + 50 * 60 * 40;                                   /* 40 minutes: the 16-bit number wrapped almost twice */
    double now = 30 + 40 * 60000.0;
    ov_jitter_put(&jb, (uint16_t)later, &one, 1, now);
    ov_step r = ov_jitter_next(&jb, now + 60);
    CHECK(r.action == OV_PLAY && r.seq == 65536 + later);
}

/* ---- sound */
static void tone(int16_t *x, int from, int n, double hz, double level) {
    for (int i = 0; i < n; i++) x[i] = (int16_t)(level * sin(2 * 3.14159265358979 * hz * (from + i) / OV_RATE));
}
static double loudness(const int16_t *x, int n) {
    double e = 0;
    for (int i = 0; i < n; i++) e += (double)x[i] * x[i];
    return sqrt(e / n);
}

static void one_speaker_is_untouched(void) {
    ov_settings s = ov_defaults(OV_WIFI);
    ov_tx *tx = ov_tx_new(&s, 1);
    ov_rx *rx = ov_rx_new(&s);
    int err;
    OpusDecoder *dec = opus_decoder_create(OV_RATE, 1, &err);
    opus_decoder_ctl(dec, OPUS_SET_COMPLEXITY(5));
    enum { N = 100 };
    static int16_t want[N * OV_FRAME], got[(N + 10) * OV_FRAME];
    for (int i = 0; i < N + 10; i++) {
        int16_t x[OV_FRAME];
        uint8_t out[OV_MAX_PACKET], stream;
        tone(x, i * OV_FRAME, OV_FRAME, 300, 12000);
        int n = ov_tx_push(tx, x, out);
        ov_frame f[OV_MAX_FRAMES];
        if (i < N && ov_unpack(out, n, &stream, f) > 0) CHECK(opus_decode(dec, f[0].data, f[0].len, want + i * OV_FRAME, OV_FRAME, 0) == OV_FRAME);
        ov_rx_packet(rx, 3, out, n, i * 20);
        ov_rx_pull(rx, got + i * OV_FRAME, OV_FRAME, i * 20);
    }
    CHECK(memcmp(want, got + 2 * OV_FRAME, (N - 1) * OV_FRAME * sizeof *want) == 0);     /* 40 ms later, bit for bit */
    CHECK(ov_rx_stats(rx).lost == 0 && ov_rx_stats(rx).dropped == 0);
    opus_decoder_destroy(dec);
    ov_tx_free(tx);
    ov_rx_free(rx);
}

static void many_speakers(void) {
    ov_settings s = ov_defaults(OV_WIFI);
    ov_rx *rx = ov_rx_new(&s);
    ov_tx *tx[9];
    for (int k = 0; k < 9; k++) tx[k] = ov_tx_new(&s, 1);
    int16_t y[OV_FRAME], worst = 0;
    double sum = 0;
    for (int i = 0; i < 100; i++) {
        for (int k = 0; k < 9; k++) {                               /* nine shout, eight fit */
            int16_t x[OV_FRAME];
            uint8_t out[OV_MAX_PACKET];
            tone(x, i * OV_FRAME, OV_FRAME, 200 + 90 * k, 20000);
            int n = ov_tx_push(tx[k], x, out);
            ov_rx_packet(rx, (uint16_t)(k + 1), out, n, i * 20);
        }
        ov_rx_pull(rx, y, OV_FRAME, i * 20);
        if (i > 20) sum += loudness(y, OV_FRAME);
        for (int n = 0; n < OV_FRAME; n++) worst = abs(y[n]) > worst ? (int16_t)abs(y[n]) : worst;
    }
    CHECK(worst > 25000 && sum / 79 > 5000);                        /* loud, and turned down rather than cut off */
    CHECK(ov_rx_stats(rx).dropped == 100 && ov_rx_stats(rx).lost == 0);
    for (int k = 0; k < 9; k++) ov_tx_free(tx[k]);
    ov_rx_free(rx);
}

static void push_to_talk(void) {
    ov_settings s = ov_defaults(OV_WIFI);
    ov_tx *tx = ov_tx_new(&s, 1);
    ov_rx *rx = ov_rx_new(&s);
    double quiet = 0, loud = 0;
    int packets = 0;
    for (int i = 0; i < 400; i++) {
        int16_t x[OV_FRAME], y[OV_FRAME];
        uint8_t out[OV_MAX_PACKET];
        bool talking = i % 200 < 50;                                /* 1 s of speech, 3 s of nothing, twice */
        tone(x, i * OV_FRAME, OV_FRAME, 300, 12000);
        int n = ov_tx_push(tx, talking ? x : NULL, out);
        if (n) packets++, ov_rx_packet(rx, 3, out, n, i * 20);
        ov_rx_pull(rx, y, OV_FRAME, i * 20);
        if (i % 200 > 60) quiet += loudness(y, OV_FRAME);
        if (i % 200 > 10 && i % 200 < 45) loud += loudness(y, OV_FRAME);
    }
    CHECK(packets == 2 * 54 && ov_rx_stats(rx).lost == 0);
    CHECK(quiet == 0 && loud / 68 > 7000);
    ov_tx_free(tx);
    ov_rx_free(rx);
}

static void squeezing_keeps_the_tone(void) {
    int16_t x[OV_FRAME];
    tone(x, 0, OV_FRAME, 200, 10000);                               /* repeats every 80 samples */
    int n = ov_squeeze(x, OV_FRAME);
    CHECK(n == OV_FRAME - 80 || n == OV_FRAME - 160);
    int16_t y[OV_FRAME];
    tone(y, 0, OV_FRAME, 200, 10000);
    for (int i = 0; i < n; i++) CHECK(abs(x[i] - y[i]) < 30);
    for (int i = 0; i < OV_FRAME; i++) x[i] = (int16_t)(20000 * (rnd() - 0.5));
    CHECK(ov_squeeze(x, OV_FRAME) == OV_FRAME);                     /* noise has no clean cut */
    CHECK(ov_squeeze(x, 100) == 100);
}

static void random_packets_do_no_harm(void) {
    ov_settings s = ov_defaults(OV_WIFI);
    ov_rx *rx = ov_rx_new(&s);
    int16_t y[777];
    for (int i = 0; i < 20000; i++) {
        uint8_t p[OV_MAX_PACKET + 1];
        int n = (int)(rnd() * (OV_MAX_PACKET + 2));
        for (int k = 0; k < n && k < (int)sizeof p; k++) p[k] = (uint8_t)(rnd() * 256);
        if (rnd() < 0.8) p[0] &= 1;
        if (rnd() < 0.5) p[1] = 0, p[3] = (uint8_t)(n > 4 ? n - 4 : 0);     /* often a valid shape around noise */
        ov_rx_packet(rx, (uint16_t)(rnd() * 12), p, n, i * 5 + rnd() * 300);
        if (i % 4 == 0) ov_rx_pull(rx, y, (int)(rnd() * 777), i * 5 + (rnd() < 0.01 ? rnd() * 1e6 : 0));
    }
    CHECK(ov_rx_stats(rx).dropped > 0 && ov_rx_stats(rx).played > 0);
    ov_rx_free(rx);
}

/* The network and audio threads at the same time (run under ThreadSanitizer in CI). */
static ov_rx *shared;
static void *network(void *arg) {
    ov_settings s = ov_defaults(OV_WIFI);
    ov_tx *tx = ov_tx_new(&s, 1);
    for (int i = 0; i < 3000; i++) {
        int16_t x[OV_FRAME];
        uint8_t out[OV_MAX_PACKET];
        tone(x, i * OV_FRAME, OV_FRAME, 300, 12000);
        int n = ov_tx_push(tx, x, out);
        ov_rx_packet(shared, 1, out, n, i * 20);
    }
    ov_tx_free(tx);
    return arg;
}
static void two_threads(void) {
    ov_settings s = ov_defaults(OV_WIFI);
    shared = ov_rx_new(&s);
    pthread_t t;
    pthread_create(&t, NULL, network, NULL);
    int16_t y[160];
    for (int i = 0; i < 6000; i++) {
        ov_rx_pull(shared, y, 160, i * 10);
        (void)ov_rx_stats(shared);
    }
    pthread_join(t, NULL);
    ov_rx_free(shared);
}

int main(void) {
    every_frame_survives_three_lost_packets();
    silence_is_announced_and_then_free();
    two_frames_a_packet();
    big_frames_leave_copies_out();
    garbage_is_refused();
    old_audio_is_not_sent();
    delay_buffer();
    frame_numbers_survive_a_long_pause();
    one_speaker_is_untouched();
    many_speakers();
    push_to_talk();
    squeezing_keeps_the_tone();
    random_packets_do_no_harm();
    two_threads();
    printf(failures ? "%d checks FAILED\n" : "all voice tests passed\n", failures);
    return failures != 0;
}
