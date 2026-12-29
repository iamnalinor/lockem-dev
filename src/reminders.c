#include "defs.h"
#include "reminders.h"
#include <fcntl.h>
#include <inttypes.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

/* Pick once per cycle, never on a poll or daemon restart. */
static int interval(int steady) {
    return steady ? 21 + rand() % 10 : 7 + rand() % 4;
}

void reminders_reset(reminders_t *r, int steady) {
    *r = (reminders_t){.last_lock_ok = r->last_lock_ok,
                       .last_unlock_ok = r->last_unlock_ok,
                       .interval_days = interval(steady)};
}

void reminders_changed(reminders_t *r, int lock, int unlock, int64_t now) {
    if (lock) r->last_lock_ok = now;
    if (unlock) r->last_unlock_ok = now;
    reminders_reset(r, 0);
}

void reminders_assisted(reminders_t *r, int hint) {
    if (hint)
        r->used_hint = 1;
    else
        r->mistake = 1;
    if (r->interval_days < 7 || r->interval_days > 10) r->interval_days = interval(0);
}

void reminders_complete(reminders_t *r) {
    reminders_reset(r, !r->used_hint && !r->mistake);
}

int64_t reminders_due_at(const reminders_t *r) {
    if (r->retry_at) return r->retry_at;
    int64_t base = r->last_lock_ok < r->last_unlock_ok ? r->last_lock_ok : r->last_unlock_ok;
    int64_t due = base + r->interval_days * DAY_SECONDS;
    return due > r->next_cycle ? due : r->next_cycle;
}

int reminders_eligible(int enabled, int locked, int boot_paused, int awake, int hour) {
    return enabled && !locked && !boot_paused && awake == 1 && hour >= 10 && hour < 21;
}

void reminders_swiped(reminders_t *r, int64_t now) {
    static const int days[] = {1, 3, 7};
    r->notif_active = 0;
    if (r->retry_count < 3) {
        r->retry_at = now + days[r->retry_count++] * DAY_SECONDS;
    } else {
        /* Do not manufacture a successful verification on dismissal. */
        r->reminder_due = r->retry_count = 0;
        r->retry_at = 0;
        r->interval_days = interval(r->interval_days >= 21 && !r->used_hint && !r->mistake);
        r->next_cycle = now + r->interval_days * DAY_SECONDS;
    }
}

int reminders_save(const reminders_t *r) {
    const char *tmp = REMINDERS_FILE ".tmp";
    int fd = open(tmp, O_CREAT | O_TRUNC | O_WRONLY | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (fd < 0) goto fail;
    int ok = !fchmod(fd, 0600) &&
             dprintf(fd,
                     "last_lock_ok=%" PRId64 "\nlast_unlock_ok=%" PRId64
                     "\ninterval_days=%d\nreminder_due=%d\nnotif_active=%d\nretry_count=%d"
                     "\nretry_at=%" PRId64 "\nnext_cycle=%" PRId64 "\nused_hint=%d\nmistake=%d\n",
                     r->last_lock_ok, r->last_unlock_ok, r->interval_days, r->reminder_due,
                     r->notif_active, r->retry_count, r->retry_at, r->next_cycle, r->used_hint,
                     r->mistake) > 0;
    if (!close(fd) && ok && !rename(tmp, REMINDERS_FILE)) return 0;
    remove(tmp);
fail:
    log_msg("reminders: could not persist schedule");
    return -1;
}

void reminders_load(reminders_t *r, int64_t now) {
    *r = (reminders_t){0};
    FILE *f = fopen(REMINDERS_FILE, "r");
    if (f) {
        char line[128];
        while (fgets(line, sizeof(line), f)) {
            char *eq = strchr(line, '=');
            if (!eq) continue;
            *eq++ = 0;
            char *end;
            int64_t v = strtoll(eq, &end, 10);
            if (eq == end || (*end && *end != '\n') || v < 0 || v > 253402300799LL) continue;
            if (!strcmp(line, "last_lock_ok"))
                r->last_lock_ok = v;
            else if (!strcmp(line, "last_unlock_ok"))
                r->last_unlock_ok = v;
            else if (!strcmp(line, "retry_at"))
                r->retry_at = v;
            else if (!strcmp(line, "next_cycle"))
                r->next_cycle = v;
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
    if (!r->interval_days || !r->last_lock_ok || !r->last_unlock_ok) {
        reminders_changed(r, 1, 1, now);
        reminders_save(r);
    }
}
