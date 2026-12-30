#include "defs.h"
#include "reminders.h"
#include <fcntl.h>
#include <inttypes.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

/* Android clears active notifications on reboot. An unknown boot id is not
   proof of a swipe either. Only persist this id while a reminder is active. */
static void read_boot_id(char id[37]) {
    FILE *f = fopen("/proc/sys/kernel/random/boot_id", "r");
    if (!f || !fgets(id, 37, f) || strlen(id) != 36) id[0] = 0;
    if (f) fclose(f);
}

/* Pick once per cycle, never on a poll or daemon restart. */
static int interval(int steady) {
    return steady ? 21 + rand() % 10 : 7 + rand() % 4;
}

static int64_t baseline(const reminders_t *r) {
    return r->last_lock_ok < r->last_unlock_ok ? r->last_lock_ok : r->last_unlock_ok;
}

/* Pick a random local daytime moment (10:00:00..20:59:59) `days` calendar days
   after `base`, so reminders arrive at natural varied daytime hours instead of
   always snapping to 10:00:00 or repeating the exact hour of last use. */
static int64_t pick_daytime(int64_t base, int days) {
    int64_t fallback = base + (int64_t)days * DAY_SECONDS;
    time_t target = (time_t)fallback;
    struct tm tm;
    if (!localtime_r(&target, &tm)) return fallback;
    tm.tm_hour = 10 + rand() % 11; /* 10..20 */
    tm.tm_min = rand() % 60;
    tm.tm_sec = rand() % 60;
    tm.tm_isdst = -1;
    time_t picked = mktime(&tm);
    if (picked == (time_t)-1 || (int64_t)picked <= base) return fallback;
    return (int64_t)picked;
}

static void reset_from(reminders_t *r, int steady, int64_t base) {
    int days = interval(steady);
    int64_t lock = r->last_lock_ok, unlock = r->last_unlock_ok;
    *r = (reminders_t){.last_lock_ok = lock,
                       .last_unlock_ok = unlock,
                       .interval_days = days,
                       .due_at = pick_daytime(base, days)};
}

void reminders_reset(reminders_t *r, int steady) {
    reset_from(r, steady, baseline(r));
}

void reminders_changed(reminders_t *r, int lock, int unlock, int64_t now) {
    if (lock) r->last_lock_ok = now;
    if (unlock) r->last_unlock_ok = now;
    reminders_reset(r, 0);
}

int reminders_live(reminders_t *r, int lock, int unlock, int64_t now) {
    int64_t prev = baseline(r);
    if (lock) r->last_lock_ok = now;
    if (unlock) r->last_unlock_ok = now;
    int64_t cur = baseline(r);
    if (cur >= MIN_VALID_EPOCH &&
        (cur > prev || (r->reminder_due && cur + (int64_t)r->interval_days * DAY_SECONDS > now))) {
        reminders_reset(r, !r->used_hint && !r->mistake);
        return 1;
    }
    return 0;
}

void reminders_assisted(reminders_t *r, int hint) {
    if (hint)
        r->used_hint = 1;
    else
        r->mistake = 1;
    if (r->interval_days < 7 || r->interval_days > 10) {
        r->interval_days = interval(0);
        int64_t base = baseline(r);
        if (base >= MIN_VALID_EPOCH) {
            int64_t sooner = pick_daytime(base, r->interval_days);
            if (!r->due_at || sooner < r->due_at) r->due_at = sooner;
        }
    }
}

void reminders_complete(reminders_t *r) {
    reminders_reset(r, !r->used_hint && !r->mistake);
}

int64_t reminders_due_at(const reminders_t *r) {
    return r->due_at;
}

int reminders_eligible(int enabled, int boot_paused, int hour) {
    return enabled && !boot_paused && hour >= 10 && hour < 21;
}

void reminders_swiped(reminders_t *r, int64_t now) {
    static const int days[] = {1, 3, 7};
    r->notif_active = 0;
    if (r->retry_count < 3) {
        r->due_at = pick_daytime(now, days[r->retry_count++]);
    } else {
        /* Do not manufacture a successful verification on dismissal. */
        reset_from(r, r->interval_days >= 21 && !r->used_hint && !r->mistake, now);
    }
}

int reminders_save(const reminders_t *r) {
    /* A live match or reload can also happen before network time is available. */
    if (time(NULL) < MIN_VALID_EPOCH || r->last_lock_ok < MIN_VALID_EPOCH ||
        r->last_unlock_ok < MIN_VALID_EPOCH || r->due_at < MIN_VALID_EPOCH)
        return 0;
    char boot[37] = "";
    if (r->notif_active) read_boot_id(boot);
    const char *tmp = REMINDERS_FILE ".tmp";
    int fd = open(tmp, O_CREAT | O_TRUNC | O_WRONLY | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (fd < 0) goto fail;
    int ok =
        !fchmod(fd, 0600) &&
        dprintf(fd,
                "last_lock_ok=%" PRId64 "\nlast_unlock_ok=%" PRId64 "\ndue_at=%" PRId64
                "\ninterval_days=%d\nreminder_due=%d\nnotif_active=%d\nretry_count=%d"
                "\nused_hint=%d\nmistake=%d\nboot_id=%s\n",
                r->last_lock_ok, r->last_unlock_ok, r->due_at, r->interval_days, r->reminder_due,
                r->notif_active, r->retry_count, r->used_hint, r->mistake, boot) > 0;
    if (!close(fd) && ok && !rename(tmp, REMINDERS_FILE)) return 0;
    remove(tmp);
fail:
    log_msg("reminders: could not persist schedule");
    return -1;
}

void reminders_load(reminders_t *r, int64_t now) {
    *r = (reminders_t){0};
    if (now < MIN_VALID_EPOCH) return;
    char previous_boot[37] = "";
    int64_t legacy_retry = 0, legacy_next = 0;
    FILE *f = fopen(REMINDERS_FILE, "r");
    if (f) {
        char line[128];
        int rc;
        while ((rc = read_text_line(f, line, sizeof(line)))) {
            if (rc < 0) continue;
            char *eq = strchr(line, '=');
            if (!eq) continue;
            *eq++ = 0;
            if (!strcmp(line, "boot_id")) {
                if (strlen(eq) == 36) memcpy(previous_boot, eq, sizeof(previous_boot));
                continue;
            }
            char *end;
            int64_t v = strtoll(eq, &end, 10);
            if (eq == end || *end || v < 0 || v > 253402300799LL) continue;
            if (!strcmp(line, "last_lock_ok"))
                r->last_lock_ok = v;
            else if (!strcmp(line, "last_unlock_ok"))
                r->last_unlock_ok = v;
            else if (!strcmp(line, "due_at"))
                r->due_at = v;
            else if (!strcmp(line, "retry_at"))
                legacy_retry = v;
            else if (!strcmp(line, "next_cycle"))
                legacy_next = v;
            else if (!strcmp(line, "interval_days") &&
                     ((v >= 7 && v <= 10) || (v >= 21 && v <= 30)))
                r->interval_days = (int)v;
            else if (!strcmp(line, "retry_count") && v <= 3)
                r->retry_count = (int)v;
            else if (!strcmp(line, "reminder_due"))
                r->reminder_due = v == 1;
            else if (!strcmp(line, "notif_active"))
                r->notif_active = v == 1;
            else if (!strcmp(line, "used_hint"))
                r->used_hint = v == 1;
            else if (!strcmp(line, "mistake"))
                r->mistake = v == 1;
        }
        fclose(f);
    }
    int migrated = 0;
    if (!r->due_at && r->interval_days && r->last_lock_ok >= MIN_VALID_EPOCH &&
        r->last_unlock_ok >= MIN_VALID_EPOCH) {
        int64_t due = pick_daytime(baseline(r), r->interval_days);
        if (legacy_retry)
            due = legacy_retry;
        else if (legacy_next > due)
            due = legacy_next;
        r->due_at = due;
        migrated = 1;
    }
    /* Allow small time corrections and daytime jitter, but reject deadlines beyond a real cycle. */
    if (!r->interval_days || r->last_lock_ok < MIN_VALID_EPOCH ||
        r->last_unlock_ok < MIN_VALID_EPOCH || r->due_at < MIN_VALID_EPOCH ||
        r->last_lock_ok > now + DAY_SECONDS || r->last_unlock_ok > now + DAY_SECONDS ||
        r->due_at > now + 32 * DAY_SECONDS) {
        reminders_changed(r, 1, 1, now);
        reminders_save(r);
    } else {
        int dirty = migrated;
        if (r->notif_active) {
            char boot[37];
            read_boot_id(boot);
            if (!boot[0] || strcmp(boot, previous_boot)) {
                r->notif_active = 0;
                dirty = 1;
            }
        }
        if (dirty) reminders_save(r);
    }
}
