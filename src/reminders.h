#ifndef LOCKEM_REMINDERS_H
#define LOCKEM_REMINDERS_H

#include <stdint.h>

#define DAY_SECONDS 86400
#define MIN_VALID_EPOCH 1735689600LL /* 2025-01-01 UTC */

typedef struct {
    int64_t last_lock_ok, last_unlock_ok, due_at;
    int interval_days, reminder_due, retry_count, disabled;
    int used_hint, mistake;
} reminders_t;

void reminders_load(reminders_t *r, int64_t now);
int reminders_save(const reminders_t *r);
int64_t reminders_due_at(const reminders_t *r);
int reminders_eligible(int enabled, int boot_paused, int hour);
void reminders_reschedule(reminders_t *r, int steady, int64_t base);
void reminders_set_disabled(reminders_t *r, int disabled, int64_t now);
void reminders_changed(reminders_t *r, int lock, int unlock, int64_t now);
int reminders_live(reminders_t *r, int lock, int unlock, int64_t now);
void reminders_delivered(reminders_t *r, int64_t now);
void reminders_assisted(reminders_t *r, int hint, int64_t now);
void reminders_complete(reminders_t *r);

#endif
