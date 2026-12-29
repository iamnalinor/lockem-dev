#include "test.h"
#include "defs.h"
#include "reminders.h"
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
}

static void test_persistence(void) {
    reminders_t r, copy;
    reminders_load(&r, 100);
    CHECK(r.last_lock_ok == 100 && r.last_unlock_ok == 100);
    struct stat st;
    CHECK(!stat(REMINDERS_FILE, &st) && (st.st_mode & 0777) == 0600);
    CHECK(!stat(LOCKEM_DIR, &st) && (st.st_mode & 0777) == 0700);
    r.last_lock_ok = 4200000000LL;
    r.reminder_due = r.mistake = r.used_hint = 1;
    reminders_swiped(&r, 4200000000LL);
    CHECK(!reminders_save(&r));
    CHECK(access(REMINDERS_FILE ".tmp", F_OK) != 0);
    reminders_load(&copy, 200);
    CHECK(copy.last_lock_ok == r.last_lock_ok && copy.last_unlock_ok == 100);
    CHECK(copy.interval_days == r.interval_days && copy.retry_at == r.retry_at);
    CHECK(copy.retry_count == 1 && copy.mistake && copy.used_hint && copy.reminder_due);
    remove(REMINDERS_FILE);
}

int main(void) {
    RUN(test_baseline_and_cadence);
    RUN(test_swipes_and_gates);
    RUN(test_persistence);
    TEST_SUMMARY();
    return TEST_EXIT();
}
