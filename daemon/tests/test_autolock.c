/* Unit tests for the main loop's auto-lock bookkeeping (autolock.c): the
   screen-probe rate limit, the poll timeout that keeps probes on schedule, and
   the screen-off / timeout lock decisions. */
#include "autolock.h"
#include "test.h"

#include <string.h>

static config_t cfg(int screenoff, int timeout, int minutes) {
    config_t c;
    memset(&c, 0, sizeof(c));
    c.opt_autolock_screenoff = screenoff;
    c.opt_autolock_timeout = timeout;
    c.autolock_timeout_min = minutes;
    return c;
}

/* ---- probe scheduling ---- */
static void test_probe_off_when_autolock_disabled(void) {
    config_t c = cfg(0, 0, 0);
    autolock_t a;
    autolock_init(&a);
    CHECK(!autolock_probe_due(&a, &c, 1000));
    CHECK(autolock_poll_timeout(&a, &c, 1000, 5000) == 5000);
}

static void test_first_probe_immediate(void) {
    config_t c = cfg(1, 0, 0);
    autolock_t a;
    autolock_init(&a);
    CHECK(autolock_probe_due(&a, &c, 1000));
    CHECK(autolock_poll_timeout(&a, &c, 1000, 5000) == 0); /* never probed yet */
}

static void test_probe_rate_limited(void) {
    config_t c = cfg(1, 0, 0);
    autolock_t a;
    autolock_init(&a);
    autolock_step(&a, &c, 1, 1000, 1000); /* probe at t=1000 */
    /* key events right after: no dumpsys per key press */
    CHECK(!autolock_probe_due(&a, &c, 1001));
    CHECK(!autolock_probe_due(&a, &c, 1000 + AUTOLOCK_PROBE_MS - 1));
    CHECK(autolock_probe_due(&a, &c, 1000 + AUTOLOCK_PROBE_MS));
}

static void test_poll_timeout_wakes_for_next_probe(void) {
    config_t c = cfg(0, 1, 5);
    autolock_t a;
    autolock_init(&a);
    autolock_step(&a, &c, 1, 1000, 1000);
    CHECK(AUTOLOCK_PROBE_MS == 15000);
    CHECK(autolock_poll_timeout(&a, &c, 3000, 5000) == 5000);
    /* With a longer base timeout the probe takes priority. */
    CHECK(autolock_poll_timeout(&a, &c, 3000, 20000) == AUTOLOCK_PROBE_MS - 2000);
    /* overdue: don't sleep at all, never negative */
    CHECK(autolock_poll_timeout(&a, &c, 1000 + AUTOLOCK_PROBE_MS + 50, 5000) == 0);
    /* base timeout still caps it */
    CHECK(autolock_poll_timeout(&a, &c, 1000, 100) == 100);
}

static void test_power_release(void) {
    config_t c = cfg(1, 0, 0), off = cfg(0, 0, 0);
    autolock_t a;
    autolock_init(&a);
    autolock_hint_power(&a, &c, 0);
    CHECK(a.soon_at == -1);
    autolock_step(&a, &c, 1, 0, 0);
    autolock_hint_power(&a, &off, 1);
    CHECK(a.soon_at == -1);
    autolock_hint_power(&a, &c, 14900);
    CHECK(a.soon_at == 15400 && autolock_probe_due(&a, &c, 15000));
    CHECK(!autolock_step(&a, &c, 1, 15000, 15500));
    CHECK(a.soon_at == 15400 && autolock_poll_timeout(&a, &c, 15500, 1000) == 0);
    CHECK(!autolock_step(&a, &c, 1, 15500, 15700));
    CHECK(a.soon_at == -1 && !autolock_probe_due(&a, &c, 30699));
    autolock_hint_power(&a, &c, 16000);
    autolock_hint_power(&a, &c, 16100);
    CHECK(!autolock_probe_due(&a, &c, 16500));
    CHECK(autolock_poll_timeout(&a, &c, 16500, 1000) == 100);
    CHECK(autolock_probe_due(&a, &c, 16600));
    CHECK(!autolock_step(&a, &c, -1, 16600, 16700) && a.soon_at == -1);
    autolock_hint_power(&a, &c, 31600);
    CHECK(autolock_step(&a, &c, 0, 31700, 31800) == AUTOLOCK_SCREENOFF);
    CHECK(a.soon_at == -1 && a.asleep_since == 31800);
}

static void test_timeout_deadline_and_failure(void) {
    config_t c = cfg(0, 1, 1);
    autolock_t a;
    autolock_init(&a);
    autolock_step(&a, &c, 0, 500, 1000);
    autolock_step(&a, &c, 0, 52000, 53000);
    CHECK(autolock_poll_timeout(&a, &c, 60500, 1000) == 500);
    CHECK(!autolock_probe_due(&a, &c, 60999) && autolock_probe_due(&a, &c, 61000));
    CHECK(!autolock_step(&a, &c, -1, 61000, 61500));
    CHECK(a.asleep_since == 1000 && !autolock_probe_due(&a, &c, 61500));
    CHECK(autolock_poll_timeout(&a, &c, 61500, 30000) == 15000);
    CHECK(autolock_probe_due(&a, &c, 76500));
    CHECK(autolock_step(&a, &c, 0, 76500, 76600) == AUTOLOCK_TIMEOUT);
}

/* ---- lock decisions ---- */
static void test_screenoff_locks_once_per_sleep(void) {
    config_t c = cfg(1, 0, 0);
    autolock_t a;
    autolock_init(&a);
    CHECK(autolock_step(&a, &c, 1, 0, 0) == 0);
    CHECK(autolock_step(&a, &c, 0, 3000, 3000) == AUTOLOCK_SCREENOFF);
    CHECK(autolock_step(&a, &c, 0, 6000, 6000) == 0); /* still asleep: no repeat */
    CHECK(autolock_step(&a, &c, 1, 9000, 9000) == 0);
    CHECK(autolock_step(&a, &c, 0, 12000, 12000) == AUTOLOCK_SCREENOFF); /* next sleep */
}

static void test_screen_off_at_start_is_baseline(void) {
    config_t c = cfg(1, 0, 0);
    autolock_t a;
    autolock_init(&a);
    CHECK(autolock_step(&a, &c, -1, 0, 0) == 0 && !a.initialized);
    CHECK(autolock_step(&a, &c, 0, 0, 0) == 0);
    CHECK(autolock_step(&a, &c, 1, 1000, 1000) == 0);
    autolock_t before = a;
    CHECK(autolock_step(&a, &c, -1, 3000, 3000) == 0);
    CHECK(a.last_probe == 3000);
    CHECK(!autolock_probe_due(&a, &c, 3001));
    CHECK(autolock_probe_due(&a, &c, 3000 + AUTOLOCK_PROBE_MS));
    CHECK(a.prev_awake == before.prev_awake && a.initialized == before.initialized);
    CHECK(a.asleep_since == before.asleep_since && a.locked_this_sleep == before.locked_this_sleep);
    CHECK(autolock_step(&a, &c, 0, 5000, 5000) == AUTOLOCK_SCREENOFF);
}

static void test_wake_after_suspend(void) {
    config_t c = cfg(0, 1, 1);
    autolock_t a;
    autolock_init(&a);
    CHECK(autolock_step(&a, &c, 0, 0, 0) == 0);
    CHECK(autolock_step(&a, &c, -1, 62000, 62000) == 0);
    CHECK(autolock_step(&a, &c, 1, 63000, 63000) == AUTOLOCK_TIMEOUT);
    CHECK(a.asleep_since == 0);
    CHECK(autolock_step(&a, &c, 1, 66000, 66000) == 0);
}

static void test_timeout_locks_after_minutes(void) {
    config_t c = cfg(0, 1, 2);
    autolock_t a;
    autolock_init(&a);
    CHECK(autolock_step(&a, &c, 1, 0, 0) == 0);
    CHECK(autolock_step(&a, &c, 0, 1000, 1000) == 0); /* fell asleep at 1000 */
    CHECK(autolock_step(&a, &c, 0, 1000 + 2 * 60000 - 1, 1000 + 2 * 60000 - 1) == 0);
    CHECK(autolock_step(&a, &c, 0, 1000 + 2 * 60000, 1000 + 2 * 60000) == AUTOLOCK_TIMEOUT);
    CHECK(autolock_step(&a, &c, 0, 1000 + 3 * 60000, 1000 + 3 * 60000) == 0); /* once per sleep */
}

static void test_wake_resets_timeout(void) {
    config_t c = cfg(0, 1, 1);
    autolock_t a;
    autolock_init(&a);
    autolock_step(&a, &c, 1, 0, 0);
    autolock_step(&a, &c, 0, 1000, 1000);
    autolock_step(&a, &c, 1, 50000, 50000); /* woke before the minute was up */
    autolock_step(&a, &c, 0, 60000, 60000); /* asleep again */
    CHECK(autolock_step(&a, &c, 0, 61001, 61001) == 0);
    CHECK(autolock_step(&a, &c, 0, 120000, 120000) == AUTOLOCK_TIMEOUT);
}

static void test_screenoff_suppresses_timeout(void) {
    config_t c = cfg(1, 1, 1);
    autolock_t a;
    autolock_init(&a);
    autolock_step(&a, &c, 1, 0, 0);
    CHECK(autolock_step(&a, &c, 0, 1000, 1000) == AUTOLOCK_SCREENOFF);
    CHECK(autolock_step(&a, &c, 0, 1000 + 60000, 1000 + 60000) ==
          0); /* already locked this sleep */
}

int main(void) {
    RUN(test_probe_off_when_autolock_disabled);
    RUN(test_first_probe_immediate);
    RUN(test_probe_rate_limited);
    RUN(test_poll_timeout_wakes_for_next_probe);
    RUN(test_screenoff_locks_once_per_sleep);
    RUN(test_screen_off_at_start_is_baseline);
    RUN(test_power_release);
    RUN(test_timeout_deadline_and_failure);
    RUN(test_wake_after_suspend);
    RUN(test_timeout_locks_after_minutes);
    RUN(test_wake_resets_timeout);
    RUN(test_screenoff_suppresses_timeout);
    TEST_SUMMARY();
    return TEST_EXIT();
}
