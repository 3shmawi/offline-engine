/* offline-voice: the voice path between the microphone and speaker code of each platform and the room (ADR 0005).
 *
 *   microphone -> ov_tx -> ov_queue -> Room.sendVoice ... RoomListener.onVoice -> ov_rx -> speaker
 *
 * Portable C11 + libopus. Mono, 16 kHz, 20 ms frames. Times are milliseconds on one monotonic clock per phone.
 * Nothing here locks, and only the *_new functions allocate, so ov_tx_push and ov_rx_pull may run on an audio thread. */
#ifndef OFFLINE_VOICE_H
#define OFFLINE_VOICE_H

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

enum {
    OV_RATE = 16000,
    OV_FRAME = 320,          /* samples in 20 ms */
    OV_FRAME_MS = 20,
    OV_MAX_PACKET = 480,     /* voice payload: the 512-byte Bluetooth link MTU minus the 32-byte frame overhead */
    OV_MAX_SEALED = 512,     /* the same payload inside a sealed frame */
    OV_MAX_SPEAKERS = 8,
};

/* The link the phone uses. BLE_2M is for two iPhones: an app cannot ask iOS for the longer-range 1M PHY. */
typedef enum { OV_WIFI, OV_BLE, OV_BLE_2M } ov_link;

typedef struct {
    int bitrate;             /* bits per second */
    int pack;                /* new 20 ms frames in each packet */
    int copies;              /* older frames repeated in each packet, so a lost packet arrives with a later one */
    float lo, start, hi;     /* delay buffer in ms: least, at the start, most */
    float percentile;        /* share of frames the buffer waits for */
    float wait;              /* a late frame is waited for until the delay is this long, unless a newer one is here already */
    float stale_ms;          /* audio older than this is dropped instead of sent */
} ov_settings;

/* Settings found by tools/voice-bench/tune.py. Simulation, not device evidence. */
ov_settings ov_defaults(ov_link link);

/* ---- Talking: one per phone. Call every 20 ms, also while not talking, so frame numbers keep following real time. */
typedef struct ov_tx ov_tx;
/* stream: any number that differs from the last session of this sender (only the low 4 bits are sent). */
ov_tx *ov_tx_new(const ov_settings *s, uint8_t stream);
void ov_tx_free(ov_tx *tx);
/* pcm: OV_FRAME samples, or NULL while not talking. out: OV_MAX_PACKET bytes. Returns the packet size, 0 = nothing to send. */
int ov_tx_push(ov_tx *tx, const int16_t *pcm, uint8_t *out);

/* ---- Waiting to be sent: one per link, on the member and on the host. Holds sealed frames; one thread. */
typedef struct ov_queue ov_queue;
ov_queue *ov_queue_new(const ov_settings *s);
void ov_queue_free(ov_queue *q);
void ov_queue_put(ov_queue *q, const uint8_t *data, int len, double now);
/* The oldest frame still worth sending, or 0. out: OV_MAX_SEALED bytes. */
int ov_queue_take(ov_queue *q, uint8_t *out, double now);
uint32_t ov_queue_dropped(const ov_queue *q);

/* ---- Listening: one per phone, for all speakers. */
typedef struct ov_rx ov_rx;
typedef struct {
    uint32_t played, lost;   /* frames */
    uint32_t grown, shrunk;  /* times the delay was stretched or squeezed */
    uint32_t dropped;        /* packets that were malformed or did not fit */
} ov_stats;
ov_rx *ov_rx_new(const ov_settings *s);
void ov_rx_free(ov_rx *rx);
/* One network thread. */
void ov_rx_packet(ov_rx *rx, uint16_t sender, const uint8_t *data, int len, double now);
/* The audio thread. Fills n samples, all speakers mixed. now: when the first of them will be heard. */
void ov_rx_pull(ov_rx *rx, int16_t *out, int n, double now);
/* Any thread. */
ov_stats ov_rx_stats(const ov_rx *rx);

#ifdef __cplusplus
}
#endif
#endif
