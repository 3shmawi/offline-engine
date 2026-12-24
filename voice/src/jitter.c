#include "internal.h"

#include <math.h>
#include <string.h>

/* Delay buffer. A frame is due at: its number x 20 ms + base + target.
 *   base    follows the fastest recent trip, so it also absorbs the offset and drift between the two phones' clocks.
 *   target  is how much later than that most frames arrive (percentile), kept between lo and hi.
 * The real delay moves towards the target in small steps: conceal 10 ms to grow, cut a few ms to shrink. */

enum {
    GROWTH = 10,        /* ms that OV_GROW adds */
    UNDER = 5,          /* ms the delay may be below the target before it is stretched */
    OVER = 15,          /* ms it may be above before it is squeezed: few and slow corrections sound better than many */
    GIVE_UP = 15,       /* missing frames in a row (300 ms) that end a talk */
    ALL_LATE = 25,      /* late frames in a row (500 ms) that mean the link itself became slower */
    SHRINK_EVERY = 250, /* ms */
};
static const double CREEP = 0.16;   /* ms that base may rise every 4 arrivals: 2 ms a second */

void ov_jitter_init(ov_jitter *j, const ov_settings *s) {
    memset(j, 0, sizeof *j);
    j->s = *s;
    j->idle = true;
    j->target = s->start;
    j->shrunk = -1e9;
    for (int i = 0; i < OV_SLOTS; i++) j->slot[i].seq = -1;
}

static void learn(ov_jitter *j, double trip) {
    j->trips[j->arrivals++ % OV_WINDOW] = trip;
    if (j->ntrips < OV_WINDOW) j->ntrips++;
    j->base = fmin(j->base, trip);
    if (j->arrivals % 4 != 0 || j->ntrips < 6) return;
    double t[OV_WINDOW];
    int n = j->ntrips;
    for (int i = 0; i < n; i++) {   /* insertion sort: 100 values, 12 times a second */
        double v = j->trips[i];
        int k = i;
        for (; k > 0 && t[k - 1] > v; k--) t[k] = t[k - 1];
        t[k] = v;
    }
    j->base = fmin(j->base + CREEP, t[0]);
    double x = (double)j->s.percentile / 100 * (n - 1);
    int k = (int)x;
    double want = t[k] + (x - k) * (t[k + 1 < n ? k + 1 : k] - t[k]) - j->base;
    j->target = fmin(fmax(want, j->s.lo), j->s.hi);
}

static void restart(ov_jitter *j, int64_t seq, double trip) {
    for (int i = 0; i < OV_SLOTS; i++) j->slot[i].seq = -1;
    j->started = j->idle = true;
    j->next = seq;
    j->base = trip;
    j->ntrips = j->late = j->missing = 0;
}

void ov_jitter_put(ov_jitter *j, uint16_t seq16, const uint8_t *data, int len, double now) {
    int64_t seq;
    if (j->started) {               /* the 16-bit number wraps every 22 minutes: take the value closest to what the clock says */
        int64_t about = llround((now - j->base) / OV_FRAME_MS);
        seq = about + (int16_t)(uint16_t)(seq16 - (uint16_t)about);
    } else {
        seq = 65536 + seq16;
    }
    double trip = now - (double)seq * OV_FRAME_MS;
    if (!j->started) restart(j, seq, trip);
    int i = (int)(seq & (OV_SLOTS - 1));
    if (j->slot[i].seq == seq) return;                  /* another copy */

    double due = (double)seq * OV_FRAME_MS + j->base + j->target;
    if (seq < j->next || (j->idle && now > due + OV_FRAME_MS)) {
        if (++j->late >= ALL_LATE) restart(j, seq, trip);
    } else {
        j->late = 0;
    }
    if (seq <= j->next - OV_SLOTS) return;              /* too old to learn from */
    learn(j, trip);
    if (seq >= j->next + OV_SLOTS) j->next = seq - OV_SLOTS + 1;
    j->slot[i].seq = seq;
    j->slot[i].fresh = seq >= j->next;
    j->slot[i].len = (uint8_t)len;
    memcpy(j->slot[i].data, data, (size_t)len);
}

static bool waiting(const ov_jitter *j, int64_t seq) {
    int i = (int)(seq & (OV_SLOTS - 1));
    return j->slot[i].seq == seq && j->slot[i].fresh;
}

/* Links deliver in order, or nearly: once a newer frame is here, the missing one is lost rather than late. */
static bool newer_waiting(const ov_jitter *j) {
    for (int64_t s = j->next + 1; s < j->next + OV_SLOTS; s++)
        if (waiting(j, s)) return true;
    return false;
}

ov_step ov_jitter_next(ov_jitter *j, double now) {
    int skipped = 0;
    for (;;) {
        ov_step r = {.action = OV_WAIT, .ms = OV_FRAME_MS, .seq = j->next, .skipped = skipped};
        if (j->idle) {
            int64_t s = j->next;
            while (s < j->next + OV_SLOTS && !waiting(j, s)) s++;
            if (!j->started || s == j->next + OV_SLOTS) return r;
            double early = (double)s * OV_FRAME_MS + j->base + j->target - now;
            if (j->slot[s & (OV_SLOTS - 1)].len == 0 || early < -OV_FRAME_MS) {     /* nothing to hear, or too late */
                j->next = s + 1;
                continue;
            }
            if (early > 0.05) {
                r.ms = early;
                return r;
            }
            j->next = r.seq = s;
            j->idle = false;
            j->missing = 0;
        }
        double over = now - (double)j->next * OV_FRAME_MS - j->base - j->target;    /* ms of delay above the target */
        if (waiting(j, j->next)) {
            int i = (int)(j->next & (OV_SLOTS - 1));
            if (j->slot[i].len > 0 && over < -UNDER) {
                r.action = OV_GROW;
                return r;
            }
            j->slot[i].fresh = false;
            j->next++;
            j->missing = 0;
            if (j->slot[i].len == 0) {
                j->idle = true;
                r.action = OV_END;
                return r;
            }
            r.action = OV_PLAY;
            r.data = j->slot[i].data;
            r.len = j->slot[i].len;
            r.shrink = over > OVER && now - j->shrunk >= SHRINK_EVERY;
            return r;
        }
        double delay = over + j->target;
        if (over < -UNDER || (delay + GROWTH <= j->s.wait && !newer_waiting(j))) {      /* it may still come */
            r.action = OV_GROW;
            return r;
        }
        j->next++;
        if (++j->missing >= GIVE_UP) j->idle = true;
        if (over > OV_FRAME_MS) {                       /* skipping it brings the delay back down */
            skipped++;
            continue;
        }
        r.action = OV_LOST;
        return r;
    }
}

void ov_jitter_shrunk(ov_jitter *j, double now) { j->shrunk = now; }
