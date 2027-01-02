#include "autolock.h"

#include <string.h>

void autolock_init(autolock_t *a) {
    memset(a, 0, sizeof(*a));
    a->soon_at = a->last_probe = -1;
}

static int enabled(const config_t *c) {
    return c->opt_autolock_screenoff || c->opt_autolock_timeout;
}

void autolock_hint_power(autolock_t *a, const config_t *c, long t) {
    if (enabled(c) && a->initialized) a->soon_at = t + AUTOLOCK_POWER_DELAY_MS;
}

static long next_probe_at(const autolock_t *a, const config_t *c) {
    long due = a->last_probe + AUTOLOCK_PROBE_MS;
    if (a->soon_at >= 0 && a->soon_at < due) due = a->soon_at;
    if (a->initialized && !a->prev_awake && c->opt_autolock_timeout && !a->locked_this_sleep) {
        long tdue = a->asleep_since + (long)c->autolock_timeout_min * 60000L;
        /* A failed probe at the deadline must still consume its slot. */
        if (tdue > a->last_probe && tdue < due) due = tdue;
    }
    return due;
}

int autolock_probe_due(const autolock_t *a, const config_t *c, long t) {
    return enabled(c) && (a->last_probe < 0 || t >= next_probe_at(a, c));
}

int autolock_poll_timeout(const autolock_t *a, const config_t *c, long t, int base_ms) {
    if (!enabled(c)) return base_ms;
    if (a->last_probe < 0) return 0;
    long left = next_probe_at(a, c) - t;
    if (left < 0) left = 0;
    return left < base_ms ? (int)left : base_ms;
}

int autolock_step(autolock_t *a, const config_t *c, int awake, long t_start, long t_end) {
    int res = AUTOLOCK_NONE;
    if (a->soon_at >= 0 && (t_start >= a->soon_at || awake == 0)) a->soon_at = -1;
    a->last_probe = t_end; /* Failed probes still consume a scheduled slot. */
    if (awake < 0) return AUTOLOCK_NONE;
    if (!a->initialized) {
        a->initialized = 1;
        a->prev_awake = awake;
        if (!awake) a->asleep_since = t_end;
        return AUTOLOCK_NONE;
    }
    if (a->prev_awake && !awake) { /* just went to sleep */
        a->asleep_since = t_end;
        a->locked_this_sleep = 0;
        if (c->opt_autolock_screenoff) {
            res = AUTOLOCK_SCREENOFF;
            a->locked_this_sleep = 1;
        }
    }
    if (!a->prev_awake && c->opt_autolock_timeout && !a->locked_this_sleep &&
        (t_end - a->asleep_since) >= (long)c->autolock_timeout_min * 60000L) {
        res = AUTOLOCK_TIMEOUT;
        a->locked_this_sleep = 1;
    }
    if (awake) a->asleep_since = 0;
    a->prev_awake = awake;
    return res;
}
