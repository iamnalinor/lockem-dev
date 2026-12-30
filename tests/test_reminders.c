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
        r.reminder_due = r.notif_active = r.retry_count = 1;
        reminders_complete(&r);
        CHECK(r.interval_days >= 21 && r.interval_days <= 30);
        check_daytime_window(base + 1234, r.due_at, 21, 30);
        long_intervals |= 1U << r.interval_days;
        hours_seen |= 1U << local_hour(r.due_at);
        CHECK(!r.notif_active && !r.reminder_due && !r.retry_count);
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
    reminders_assisted(&r, 1);
    CHECK(r.interval_days >= 7 && r.interval_days <= 10);
    CHECK(r.due_at < long_due);
    check_daytime_window(t0 + 5 * DAY_SECONDS, r.due_at, 7, 10);
}

static int file_contains(const char *path, const char *needle) {
    char buf[1024];
    FILE *f = fopen(path, "r");
    if (!f) return 0;
    size_t n = fread(buf, 1, sizeof(buf) - 1, f);
    buf[n] = 0;
    fclose(f);
    return strstr(buf, needle) != NULL;
}

static void test_legacy_migration(void) {
    reminders_t r, again;
    const int64_t now = 1800000000LL;
    const int64_t base = now - 2 * DAY_SECONDS;

    /* 1) next_cycle sooner than baseline + interval_days must keep max(). */
    FILE *f = fopen(REMINDERS_FILE, "w");
    if (!f) abort();
    fprintf(f, "last_lock_ok=%lld\nlast_unlock_ok=%lld\ninterval_days=28\nnext_cycle=%lld\n",
            (long long)base, (long long)base, (long long)(now + 3 * DAY_SECONDS));
    fclose(f);
    reminders_load(&r, now);
    check_daytime_window(base, r.due_at, 28, 28);
    CHECK(r.due_at > now + 20 * DAY_SECONDS);
    CHECK(file_contains(REMINDERS_FILE, "due_at=") &&
          !file_contains(REMINDERS_FILE, "next_cycle="));
    reminders_load(&again, now);
    CHECK(again.due_at == r.due_at);

    /* 2) next_cycle later than baseline + interval_days wins. */
    const int64_t far_next = now + 29 * DAY_SECONDS;
    f = fopen(REMINDERS_FILE, "w");
    if (!f) abort();
    fprintf(f, "last_lock_ok=%lld\nlast_unlock_ok=%lld\ninterval_days=21\nnext_cycle=%lld\n",
            (long long)(now - 10 * DAY_SECONDS), (long long)(now - 10 * DAY_SECONDS),
            (long long)far_next);
    fclose(f);
    reminders_load(&r, now);
    CHECK(r.due_at == far_next);

    /* 3) retry_at takes precedence over both baseline + interval and next_cycle. */
    const int64_t retry = now + 2 * DAY_SECONDS;
    f = fopen(REMINDERS_FILE, "w");
    if (!f) abort();
    fprintf(f,
            "last_lock_ok=%lld\nlast_unlock_ok=%lld\ninterval_days=28\nretry_at=%lld\n"
            "next_cycle=%lld\nreminder_due=1\nretry_count=1\n",
            (long long)base, (long long)base, (long long)retry, (long long)far_next);
    fclose(f);
    reminders_load(&r, now);
    CHECK(r.due_at == retry && r.reminder_due && r.retry_count == 1);
    CHECK(file_contains(REMINDERS_FILE, "due_at=") && !file_contains(REMINDERS_FILE, "retry_at="));

    /* 4) Neither retry_at nor next_cycle: pick once and persist across restarts. */
    f = fopen(REMINDERS_FILE, "w");
    if (!f) abort();
    fprintf(f, "last_lock_ok=%lld\nlast_unlock_ok=%lld\ninterval_days=25\n", (long long)base,
            (long long)base);
    fclose(f);
    reminders_load(&r, now);
    check_daytime_window(base, r.due_at, 25, 25);
    CHECK(file_contains(REMINDERS_FILE, "due_at="));
    reminders_load(&again, now);
    CHECK(again.due_at == r.due_at);
    remove(REMINDERS_FILE);
}

static void test_swipes_and_gates(void) {
    reminders_t r = {0};
    const int64_t t0 = 1798761600LL;
    reminders_changed(&r, 1, 1, t0);
    int64_t now = reminders_due_at(&r);
    const int days[] = {1, 3, 7};
    for (int i = 0; i < 4; i++) {
        CHECK(!reminders_eligible(0, 0, 12));
        CHECK(!reminders_eligible(1, 1, 12));
        CHECK(!reminders_eligible(1, 0, 9));
        CHECK(!reminders_eligible(1, 0, 21));
        CHECK(reminders_eligible(1, 0, 10));
        CHECK(reminders_eligible(1, 0, 20));
        if (i == 3) {
            reminders_assisted(&r, 1);
            reminders_assisted(&r, 0);
        }
        r.reminder_due = r.notif_active = 1;
        reminders_swiped(&r, now);
        CHECK(!r.notif_active);
        if (i < 3) {
            CHECK(r.reminder_due && r.retry_count == i + 1);
            check_daytime_window(now, r.due_at, days[i], days[i]);
            now = r.due_at;
        }
    }
    CHECK(!r.reminder_due && !r.retry_count);
    check_daytime_window(now, r.due_at, 7, 10);
    CHECK(r.last_lock_ok == t0 && r.last_unlock_ok == t0);
    CHECK(!r.used_hint && !r.mistake && r.interval_days >= 7 && r.interval_days <= 10);
    reminders_complete(&r);
    CHECK(r.interval_days >= 21 && r.interval_days <= 30);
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
    reminders_swiped(&r, now + 60);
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
    r.reminder_due = r.notif_active = 1;
    r.retry_count = 2;
    CHECK(!reminders_save(&r));
    reminders_load(&r, now + 100);
    CHECK(r.notif_active && r.reminder_due && r.retry_count == 2);
    /* A new boot clears Android's notifications. Re-deliver without charging a retry. */
    FILE *f = fopen(REMINDERS_FILE, "a");
    if (!f) abort();
    fputs("boot_id=00000000-0000-0000-0000-000000000000\n", f);
    fclose(f);
    reminders_load(&r, now + 101);
    CHECK(!r.notif_active && r.reminder_due && r.retry_count == 2);
    reminders_load(&r, 123); /* an unsynced restart must not overwrite the old history */
    reminders_load(&r, now + 102);
    CHECK(r.last_lock_ok == now && r.retry_count == 2 && !r.notif_active);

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
          "interval_days=30\r\n",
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
}

int main(void) {
    RUN(test_state_corpus);
    RUN(test_baseline_and_cadence);
    RUN(test_live_refresh);
    RUN(test_legacy_migration);
    RUN(test_swipes_and_gates);
    RUN(test_persistence);
    RUN(test_clock_and_boot);
    TEST_SUMMARY();
    return TEST_EXIT();
}
