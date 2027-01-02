#ifndef LOCKEM_AUTOLOCK_H
#define LOCKEM_AUTOLOCK_H

/* Auto-lock bookkeeping for the main loop, factored out of lockemd.c so it can be
   unit-tested: when to probe the screen state (probing spawns `dumpsys power`,
   ~100+ ms, so it is rate-limited off the key-event path) and whether a probe
   result means "lock now". Times are CLOCK_BOOTTIME ms (including suspend). */

#include "defs.h"

#define AUTOLOCK_PROBE_MS 15000
#define AUTOLOCK_POWER_DELAY_MS 500

enum { AUTOLOCK_NONE = 0, AUTOLOCK_SCREENOFF, AUTOLOCK_TIMEOUT };

typedef struct {
    int initialized;
    int prev_awake;
    long asleep_since;
    int locked_this_sleep;
    long soon_at;    /* -1 = no pending Power release */
    long last_probe; /* -1 = never probed */
} autolock_t;

void autolock_init(autolock_t *a);
void autolock_hint_power(autolock_t *a, const config_t *c, long t);

/* 1 if auto-lock is enabled and a screen probe is due at time t. */
int autolock_probe_due(const autolock_t *a, const config_t *c, long t);

/* poll() timeout: base_ms, shortened so the loop wakes when the next probe is due. */
int autolock_poll_timeout(const autolock_t *a, const config_t *c, long t, int base_ms);

/* Record a probe result (1 awake, 0 asleep/dozing, -1 unknown) with its start and end times.
   Returns AUTOLOCK_SCREENOFF or AUTOLOCK_TIMEOUT if the caller should lock now, else AUTOLOCK_NONE.
 */
int autolock_step(autolock_t *a, const config_t *c, int awake, long t_start, long t_end);

#endif
