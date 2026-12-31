#include "test.h"
#include "defs.h"
#include "reminders.h"
#include <stdlib.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

static int local_hour(int64_t ts) {
    time_t t = (time_t)ts;
    struct tm tm;
    if (!localtime_r(&t, &tm)) return -1;
    return tm.tm_hour;
}

static void check_daytime_window(int64_t base, int64_t due, int min_days, int max_days) {
    int h = local_hour(due);
    CHECK(h >= 10 && h < 21);
    CHECK(due >= base + (int64_t)min_days * DAY_SECONDS - DAY_SECONDS);
    CHECK(due <= base + (int64_t)max_days * DAY_SECONDS + DAY_SECONDS);
}

static void test_baseline_and_cadence(void) {
    reminders_t r = {0};
    const int64_t base = 1798761600LL; /* 2027-01-01 00:00:00 UTC */
    reminders_changed(&r, 1, 1, base);
    CHECK(r.last_lock_ok == base && r.last_unlock_ok == base);
    CHECK(r.interval_days >= 7 && r.interval_days <= 10);
    check_daytime_window(base, reminders_due_at(&r), 7, 10);
    reminders_changed(&r, 0, 1, base + 1234);
    check_daytime_window(base, reminders_due_at(&r), 7, 10);
    reminders_changed(&r, 1, 0, base + 2345);
    check_daytime_window(base + 1234, reminders_due_at(&r), 7, 10);
    unsigned short_intervals = 0, long_intervals = 0, hours_seen = 0;
    for (int i = 0; i < 128; i++) {
        r.reminder_due = r.retry_count = 1;
        reminders_complete(&r);
        CHECK(r.interval_days >= 21 && r.interval_days <= 30);
        check_daytime_window(base + 1234, r.due_at, 21, 30);
        long_intervals |= 1U << r.interval_days;
        hours_seen |= 1U << local_hour(r.due_at);
        CHECK(!r.reminder_due && !r.retry_count);
        r.mistake = i % 2;
        r.used_hint = !r.mistake;
        reminders_complete(&r);
        CHECK(r.interval_days >= 7 && r.interval_days <= 10 && !r.mistake && !r.used_hint);
        check_daytime_window(base + 1234, r.due_at, 7, 10);
        short_intervals |= 1U << r.interval_days;
    }
    CHECK(short_intervals & (short_intervals - 1));
    CHECK(long_intervals & (long_intervals - 1));
    /* Random daytime scheduling must vary across hours, not always snap to 10:00. */
    CHECK(hours_seen & (hours_seen - 1));
}

static void test_live_refresh(void) {
    reminders_t r = {0};
    const int64_t t0 = 1798761600LL;
    reminders_changed(&r, 1, 1, t0);
    int64_t initial_due = r.due_at;
    /* Using only one combo does not advance min(lock, unlock). */
    CHECK(!reminders_live(&r, 1, 0, t0 + 5 * DAY_SECONDS));
    CHECK(r.due_at == initial_due);
    /* Using the other combo advances the baseline and pushes due_at out 21-30 days. */
    CHECK(reminders_live(&r, 0, 1, t0 + 5 * DAY_SECONDS + 60));
    CHECK(r.interval_days >= 21 && r.interval_days <= 30);
    check_daytime_window(t0 + 5 * DAY_SECONDS, r.due_at, 21, 30);
    /* Requesting a hint before due shortens due_at to the 7-10 day window. */
    int64_t long_due = r.due_at;
    reminders_assisted(&r, 1, t0 + 5 * DAY_SECONDS);
    CHECK(r.interval_days >= 7 && r.interval_days <= 10);
    CHECK(r.due_at < long_due);
    check_daytime_window(t0 + 5 * DAY_SECONDS, r.due_at, 7, 10);
}

static void test_disabled_and_stale_baseline(void) {
    reminders_t r = {0};
    const int64_t now = 1800000000, old = now - 60 * DAY_SECONDS;
    reminders_changed(&r, 1, 1, old);
    r.reminder_due = r.retry_count = r.used_hint = r.mistake = 1;
    reminders_set_disabled(&r, 1, now);
    CHECK(r.disabled && !r.reminder_due && !r.retry_count && !r.used_hint && !r.mistake);
    reminders_reschedule(&r, 1, old);
    CHECK(r.disabled && r.last_lock_ok == old && r.last_unlock_ok == old);
    reminders_complete(&r);
    CHECK(r.disabled);
    CHECK(reminders_live(&r, 1, 1, now) && r.disabled);
    reminders_set_disabled(&r, 0, 0);
    CHECK(r.disabled);
    CHECK(!reminders_save(&r));
    reminders_load(&r, now);
    CHECK(r.disabled);
    reminders_set_disabled(&r, 0, now + 40 * DAY_SECONDS);
    CHECK(!r.disabled && r.last_lock_ok == now && r.last_unlock_ok == now);
    check_daytime_window(now + 40 * DAY_SECONDS, r.due_at, 7, 10);
    int64_t due = r.due_at;
    reminders_set_disabled(&r, 0, now + 41 * DAY_SECONDS);
    CHECK(r.due_at == due);
    r.last_lock_ok = old;
    CHECK(!reminders_live(&r, 1, 0, now + 42 * DAY_SECONDS));
    CHECK(r.due_at == due);
    reminders_changed(&r, 1, 0, now + 42 * DAY_SECONDS);
    check_daytime_window(now + 42 * DAY_SECONDS, r.due_at, 7, 10);
    reminders_reschedule(&r, 1, now + 42 * DAY_SECONDS);
    reminders_assisted(&r, 0, now + 42 * DAY_SECONDS);
    check_daytime_window(now + 42 * DAY_SECONDS, r.due_at, 7, 10);
    r.interval_days = 25;
    due = r.due_at;
    reminders_assisted(&r, 1, due - 60);
    CHECK(r.due_at == due);
    /* A valid candidate that is earlier than the current deadline also loses. */
    r.last_lock_ok = now - DAY_SECONDS;
    r.last_unlock_ok = now;
    r.due_at = now + 31 * DAY_SECONDS;
    CHECK(!reminders_live(&r, 1, 0, now + 60));
    CHECK(r.due_at == now + 31 * DAY_SECONDS);
    remove(REMINDERS_FILE);
}

static void test_delivery_and_gates(void) {
    CHECK(!reminders_eligible(0, 0, 12));
    CHECK(!reminders_eligible(1, 1, 12));
    CHECK(!reminders_eligible(1, 0, 9));
    CHECK(!reminders_eligible(1, 0, 21));
    CHECK(reminders_eligible(1, 0, 10));
    CHECK(reminders_eligible(1, 0, 20));
    const int64_t base = 1798761600LL;
    const int days[] = {1, 3, 7};
    for (int mode = 0; mode < 4; mode++) {
        reminders_t r = {0};
        reminders_changed(&r, 1, 1, base);
        if (mode != 3) reminders_complete(&r);
        for (int i = 0; i < 4; i++) {
            int64_t now = r.due_at;
            if (i == 1 && (mode == 1 || mode == 2)) reminders_assisted(&r, mode == 1, now);
            reminders_delivered(&r, now);
            CHECK(r.reminder_due && r.retry_count == (i + 1) % 4);
            CHECK(r.last_lock_ok == base && r.last_unlock_ok == base);
            if (i < 3) {
                check_daytime_window(now, r.due_at, days[i], days[i]);
                CHECK(r.used_hint == (i && mode == 1) && r.mistake == (i && mode == 2));
            } else {
                CHECK(!r.used_hint && !r.mistake);
                check_daytime_window(now, r.due_at, mode ? 7 : 21, mode ? 10 : 30);
            }
            CHECK(!reminders_save(&r));
            reminders_t copy;
            reminders_load(&copy, now);
            CHECK(copy.reminder_due && copy.due_at == r.due_at &&
                  copy.retry_count == r.retry_count);
            for (int hint = 0; hint <= 1; hint++) {
                copy = r;
                reminders_assisted(&copy, hint, now);
                CHECK(copy.due_at == r.due_at && (hint ? copy.used_hint : copy.mistake));
                if (hint) copy.reminder_due = 0;
                CHECK(!reminders_save(&copy));
                reminders_load(&copy, now);
                CHECK(copy.due_at == r.due_at && copy.reminder_due == !hint);
                CHECK(hint ? copy.used_hint : copy.mistake);
                if (i < 3) {
                    copy.reminder_due = 0;
                    reminders_assisted(&copy, !hint, now);
                    CHECK(copy.due_at == r.due_at);
                }
            }
        }
        for (int hint = 0; hint <= 1; hint++) {
            reminders_t copy = r;
            copy.last_lock_ok = copy.last_unlock_ok = r.due_at - DAY_SECONDS;
            if (hint) reminders_assisted(&copy, 1, copy.last_lock_ok);
            reminders_complete(&copy);
            CHECK(!copy.reminder_due && !copy.used_hint && !copy.retry_count);
            check_daytime_window(copy.last_lock_ok, copy.due_at, hint ? 7 : 21, hint ? 10 : 30);
        }
    }
    remove(REMINDERS_FILE);
}

static void test_persistence(void) {
    reminders_t r, copy;
    const int64_t now = 4200000000LL;
    reminders_load(&r, now);
    CHECK(r.last_lock_ok == now && r.last_unlock_ok == now);
    struct stat st;
    CHECK(!stat(REMINDERS_FILE, &st) && (st.st_mode & 0777) == 0600);
    CHECK(!stat(LOCKEM_DIR, &st) && (st.st_mode & 0777) == 0700);
    r.last_lock_ok = now + 60;
    r.reminder_due = r.mistake = r.used_hint = 1;
    reminders_delivered(&r, now + 60);
    CHECK(!reminders_save(&r));
    CHECK(access(REMINDERS_FILE ".tmp", F_OK) != 0);
    reminders_load(&copy, now + 100);
    CHECK(copy.last_lock_ok == r.last_lock_ok && copy.last_unlock_ok == now);
    CHECK(copy.interval_days == r.interval_days && copy.due_at == r.due_at);
    CHECK(copy.retry_count == 1 && copy.mistake && copy.used_hint && copy.reminder_due);
    remove(REMINDERS_FILE);
}

static void test_clock_and_boot(void) {
    const int64_t now = 1798587000;
    reminders_t r;
    reminders_load(&r, 0);
    CHECK(access(REMINDERS_FILE, F_OK) != 0);
    reminders_load(&r, 1735689599);
    CHECK(access(REMINDERS_FILE, F_OK) != 0);
    reminders_load(&r, now);
    CHECK(r.last_lock_ok == now && r.last_unlock_ok == now);
    check_daytime_window(now, reminders_due_at(&r), 7, 10);
    r.reminder_due = 1;
    r.retry_count = 2;
    CHECK(!reminders_save(&r));
    reminders_load(&r, now + 100);
    CHECK(r.reminder_due && r.retry_count == 2);
    FILE *f;
    reminders_load(&r, 123); /* an unsynced restart must not overwrite the old history */
    reminders_load(&r, now + 102);
    CHECK(r.last_lock_ok == now && r.retry_count == 2);

    /* Corrupt/unsynced old values and future jumps cannot make an immediate
       reminder or permanently freeze the schedule. */
    const char *invalid[] = {"last_lock_ok=1", "last_unlock_ok=4200000000", "due_at=1",
                             "due_at=4200000000"};
    for (size_t i = 0; i < sizeof(invalid) / sizeof(invalid[0]); i++) {
        f = fopen(REMINDERS_FILE, "a");
        if (!f) abort();
        fprintf(f, "%s\n", invalid[i]);
        fclose(f);
        reminders_load(&r, now);
        CHECK(r.last_lock_ok == now && r.last_unlock_ok == now);
        check_daytime_window(now, reminders_due_at(&r), 7, 10);
        CHECK(!r.reminder_due && !r.retry_count);
    }
    remove(REMINDERS_FILE);
}

static void test_state_corpus(void) {
    reminders_t r;
    const int64_t now = 1800000000;
    FILE *f = fopen(REMINDERS_FILE, "w");
    if (!f) abort();
    fputs("last_lock_ok=1799999999\r\nlast_unlock_ok=1800000000\r\ndue_at=1800086400\r\n"
          "interval_days=30\r\nunknown_field=42\ndisabled=0\nused_hint=0\nmistake=0\n",
          f);
    fputs("interval_days=11\ninterval_days=31\nretry_count=3\nretry_count=4\nretry_count=-1\n", f);
    fputs("due_at=9999999999999999999999\ndue_at=253402300800\nused_hint=1x\n", f);
    fprintf(f, "mistake=1%cx\n%0127dused_hint=1\nreminder_due=1", 0, 1);
    fclose(f);
    reminders_load(&r, now);
    CHECK(r.last_lock_ok == now - 1 && r.last_unlock_ok == now && r.due_at == 1800086400);
    CHECK(r.interval_days == 30 && r.retry_count == 3 && r.reminder_due);
    CHECK(!r.used_hint && !r.mistake);
    remove(REMINDERS_FILE);
    f = fopen(REMINDERS_FILE, "w");
    if (!f) abort();
    fputs("last_lock_ok=1799999999\nlast_unlock_ok=1800000000\nreminder_due=1\ninterval_days=", f);
    fclose(f);
    reminders_load(&r, now);
    CHECK(!r.reminder_due && r.interval_days >= 7 && r.interval_days <= 10);
    CHECK(r.last_lock_ok == now && r.last_unlock_ok == now);
    remove(REMINDERS_FILE);
    /* Missing only `disabled` still forces a clean reinitialization. */
    f = fopen(REMINDERS_FILE, "w");
    if (!f) abort();
    fputs("last_lock_ok=1799999999\nlast_unlock_ok=1800000000\ndue_at=1800086400\n"
          "interval_days=30\nreminder_due=1\nretry_count=1\nused_hint=0\nmistake=0\n",
          f);
    fclose(f);
    reminders_load(&r, now);
    CHECK(r.last_lock_ok == now && r.last_unlock_ok == now);
    CHECK(!r.reminder_due && !r.retry_count && r.interval_days >= 7 && r.interval_days <= 10);
    remove(REMINDERS_FILE);
}

int main(void) {
    RUN(test_state_corpus);
    RUN(test_baseline_and_cadence);
    RUN(test_live_refresh);
    RUN(test_disabled_and_stale_baseline);
    RUN(test_delivery_and_gates);
    RUN(test_persistence);
    RUN(test_clock_and_boot);
    TEST_SUMMARY();
    return TEST_EXIT();
}
