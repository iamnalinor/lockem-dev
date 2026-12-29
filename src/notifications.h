#ifndef LOCKEM_NOTIFICATIONS_H
#define LOCKEM_NOTIFICATIONS_H

typedef enum { NOTIFY_BOOT, NOTIFY_COMBO, NOTIFY_CHECK, NOTIFY_ALL } notify_task;
typedef enum {
    NOTIFY_IDLE,
    NOTIFY_POSTED,
    NOTIFY_GONE,
    NOTIFY_ASLEEP,
    NOTIFY_FAILED
} notify_result;

int is_locked(void);
int boot_paused(void);
int exec_notification_helper(const char *action);
int notifications_cancel(notify_task which);
int notification_start(notify_task task);
notify_result notification_poll(void);
void notification_stop(void);

#endif
