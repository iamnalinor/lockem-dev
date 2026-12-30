#include "test.h"
#include "defs.h"
#include "reminders.h"
#include <stdlib.h>
#include <sys/stat.h>
#include <unistd.h>

static void test_baseline_and_cadence(void) {
    reminders_t r = {0};
    reminders_changed(&r, 1, 1, 1700000000);
    CHECK(r.last_lock_ok == 1700000000 && r.last_unlock_ok == r.last_lock_ok);
    CHECK(r.interval_days >= 7 && r.interval_days <= 10);
    reminders_changed(&r, 0, 1, 1700001234);
    CHECK(reminders_due_at(&r) == 1700000000 + r.interval_days * DAY_SECONDS);
    reminders_changed(&r, 1, 0, 1700002345);
    CHECK(reminders_due_at(&r) == 1700001234 + r.interval_days * DAY_SECONDS);
    unsigned short_intervals = 0, long_intervals = 0;
    for (int i = 0; i < 128; i++) {
        r.reminder_due = r.notif_active = r.retry_count = 1;
        r.retry_at = 100;
        reminders_complete(&r);
        CHECK(r.interval_days >= 21 && r.interval_days <= 30);
        long_intervals |= 1U << r.interval_days;
        CHECK(!r.notif_active && !r.reminder_due && !r.retry_at && !r.retry_count);
        r.mistake = i % 2;
        r.used_hint = !r.mistake;
        reminders_complete(&r);
        CHECK(r.interval_days >= 7 && r.interval_days <= 10 && !r.mistake && !r.used_hint);
        short_intervals |= 1U << r.interval_days;
    }
    CHECK(short_intervals & (short_intervals - 1));
    CHECK(long_intervals & (long_intervals - 1));
}

static void test_swipes_and_gates(void) {
    reminders_t r = {0};
    reminders_changed(&r, 1, 1, 1000);
    int64_t now = reminders_due_at(&r);
    const int days[] = {1, 3, 7};
    for (int i = 0; i < 4; i++) {
        CHECK(!reminders_eligible(0, 0, 0, 1, 12));
        CHECK(!reminders_eligible(1, 1, 0, 1, 12));
        CHECK(!reminders_eligible(1, 0, 1, 1, 12));
        CHECK(!reminders_eligible(1, 0, 0, -1, 12));
        CHECK(!reminders_eligible(1, 0, 0, 0, 12));
        CHECK(!reminders_eligible(1, 0, 0, 1, 9));
        CHECK(!reminders_eligible(1, 0, 0, 1, 21));
        CHECK(reminders_eligible(1, 0, 0, 1, 10));
        CHECK(reminders_eligible(1, 0, 0, 1, 20));
        if (i == 3) {
            reminders_assisted(&r, 1);
            reminders_assisted(&r, 0);
        }
        r.reminder_due = r.notif_active = 1;
        reminders_swiped(&r, now);
        CHECK(!r.notif_active);
        if (i < 3) {
            now += days[i] * DAY_SECONDS;
            CHECK(r.reminder_due && r.retry_count == i + 1 && reminders_due_at(&r) == now);
        }
    }
    CHECK(!r.reminder_due && !r.retry_count && !r.retry_at);
    CHECK(reminders_due_at(&r) == now + r.interval_days * DAY_SECONDS);
    CHECK(r.last_lock_ok == 1000 && r.last_unlock_ok == 1000);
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
    CHECK(copy.interval_days == r.interval_days && copy.retry_at == r.retry_at);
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
    CHECK(reminders_due_at(&r) >= now + 7 * DAY_SECONDS);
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
    CHECK(!r.notif_active && r.reminder_due && r.retry_count == 2 && !r.retry_at);
    reminders_load(&r, 123); /* an unsynced restart must not overwrite the old history */
    reminders_load(&r, now + 102);
    CHECK(r.last_lock_ok == now && r.retry_count == 2 && !r.notif_active);

    /* Corrupt/unsynced old values and future jumps cannot make an immediate
       reminder or permanently freeze the schedule. */
    const char *invalid[] = {"last_lock_ok=1", "last_unlock_ok=4200000000", "retry_at=4200000000",
                             "next_cycle=4200000000"};
    for (size_t i = 0; i < sizeof(invalid) / sizeof(invalid[0]); i++) {
        f = fopen(REMINDERS_FILE, "a");
        if (!f) abort();
        fprintf(f, "%s\n", invalid[i]);
        fclose(f);
        reminders_load(&r, now);
        CHECK(r.last_lock_ok == now && r.last_unlock_ok == now);
        CHECK(reminders_due_at(&r) >= now + 7 * DAY_SECONDS &&
              reminders_due_at(&r) <= now + 10 * DAY_SECONDS);
        CHECK(!r.reminder_due && !r.retry_at && !r.next_cycle);
    }
    remove(REMINDERS_FILE);
}

static void test_state_corpus(void) {
    reminders_t r;
    const int64_t now = 1800000000;
    FILE *f = fopen(REMINDERS_FILE, "w");
    if (!f) abort();
    fputs("last_lock_ok=1799999999\r\nlast_unlock_ok=1800000000\r\ninterval_days=30\r\n", f);
    fputs("interval_days=11\ninterval_days=31\nretry_count=3\nretry_count=4\nretry_count=-1\n", f);
    fputs("retry_at=9999999999999999999999\nnext_cycle=253402300800\nused_hint=1x\n", f);
    fprintf(f, "mistake=1%cx\n%0127dused_hint=1\nreminder_due=1", 0, 1);
    fclose(f);
    reminders_load(&r, now);
    CHECK(r.last_lock_ok == now - 1 && r.last_unlock_ok == now);
    CHECK(r.interval_days == 30 && r.retry_count == 3 && r.reminder_due);
    CHECK(!r.retry_at && !r.next_cycle && !r.used_hint && !r.mistake);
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
    RUN(test_swipes_and_gates);
    RUN(test_persistence);
    RUN(test_clock_and_boot);
    TEST_SUMMARY();
    return TEST_EXIT();
}
