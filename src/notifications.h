#ifndef LOCKEM_NOTIFICATIONS_H
#define LOCKEM_NOTIFICATIONS_H

typedef enum { NOTIFY_BOOT, NOTIFY_COMBO, NOTIFY_ALL } notify_task;
typedef enum { NOTIFY_IDLE, NOTIFY_POSTED, NOTIFY_FAILED } notify_result;

int is_locked(void);
int boot_paused(void);
int exec_notification_helper(const char *action);
int notifications_cancel(notify_task which);
int notification_start(notify_task task);
notify_result notification_poll(void);
notify_result notification_stop(notify_task which);

#endif
