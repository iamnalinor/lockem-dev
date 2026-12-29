#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include "defs.h"
#include "notifications.h"
#include "reminders.h"
#include <errno.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#define HELPER                                                                                     \
    "CLASSPATH=/data/adb/modules/lockem/bin/labeldump.dex exec timeout 3 "                         \
    "app_process /system/bin com.lockem.ShellNotifications "
#define BOOT_TAG "lockem.boot_escape"
#define COMBO_TAG "lockem.combo_reminder"
#define KSU "io.github.a13e300.ksuwebui"
#define WX "com.dergoogler.mmrl.wx"

static pid_t worker;
static notify_task work;

static int marked(const char *file) {
    return !access(file, F_OK) || errno != ENOENT;
}

int is_locked(void) {
    return marked(LOCKED_FILE) || marked(UNLOCKING_FILE);
}

int boot_paused(void) {
    FILE *f = fopen(PAUSED_FILE, "r");
    if (!f) return errno != ENOENT;
    char line[64] = "";
    /* The original marker was empty and always meant boot escape. */
    if (fgets(line, sizeof(line), f)) line[strcspn(line, "\r\n")] = 0;
    int manual = !strcmp(line, "reason=manual");
    fclose(f);
    return !manual;
}

/* Cancel before hiding anything. A background post must not outlive this barrier. */
void notification_stop(void) {
    if (!worker) return;
    kill(worker, SIGTERM);
    while (waitpid(worker, NULL, 0) < 0 && errno == EINTR) {
    }
    worker = 0;
}

static int cancel_tag(notify_task which) {
    const char *cmd = which == NOTIFY_ALL    ? HELPER "all 2>/dev/null"
                      : which == NOTIFY_BOOT ? HELPER "boot 2>/dev/null"
                                             : HELPER "combo 2>/dev/null";
    return run_command(cmd, NULL, NULL, 0);
}

int notifications_cancel(notify_task which) {
    if (which == NOTIFY_ALL || (which == NOTIFY_BOOT) == (work == NOTIFY_BOOT)) notification_stop();
    int rc = cancel_tag(which);
    if (rc) log_msg("notifications: cancellation unavailable or failed");
    return rc;
}

/* cmd notification list returns one StatusBarNotification key per line.
   Ignore other apps, tags and users. Failed/truncated reads are not swipes. */
static int combo_visible(void) {
    char out[65536];
    if (!run_command("exec timeout 3 cmd notification list 2>/dev/null", NULL, out, sizeof(out)) &&
        strlen(out) < sizeof(out) - 1) {
        char *save = NULL;
        int valid = 1;
        for (char *p = strtok_r(out, "\r\n", &save); p; p = strtok_r(NULL, "\r\n", &save)) {
            if (!strncmp(p, "0|com.android.shell|2020|" COMBO_TAG "|",
                         sizeof("0|com.android.shell|2020|" COMBO_TAG "|") - 1))
                return 1;
            if (!strchr(p, '|')) valid = 0;
        }
        if (valid) return 0;
    }
    if (run_command(HELPER "visible 2>/dev/null", NULL, out, sizeof(out))) return -1;
    return !strcmp(out, "yes\n") ? 1 : !strcmp(out, "no\n") ? 0 : -1;
}

static const char *renderer(void) {
    /* Intent.parseCommandArgs consumes a positional URI. Supplying only -n/-e
       would consume the following notification tag as part of the intent. */
    if (!run_command("exec timeout 2 pm path " KSU " >/dev/null 2>&1", NULL, NULL, 0))
        return "-c activity 'intent:#Intent;component=" KSU "/.WebUIActivity;S.id=lockem;end' ";
    if (!run_command("exec timeout 2 pm path " WX " >/dev/null 2>&1", NULL, NULL, 0))
        return "-c activity 'intent:#Intent;component=" WX
               "/.ui.activity.webui.WebUIActivity;S.MOD_ID=lockem;end' ";
    return "";
}

static int can_deliver(notify_task task) {
    if (is_locked() || stop_requested()) return 0;
    if (task == NOTIFY_BOOT) return boot_paused();
    int awake = screen_awake();
    time_t now = time(NULL);
    struct tm tm;
    if (!localtime_r(&now, &tm)) return 0;
    config_t cfg;
    config_load(&cfg);
    return reminders_eligible(cfg.opt_combo_reminders, is_locked(), boot_paused(), awake,
                              tm.tm_hour);
}

static notify_result post_notification(notify_task task) {
    if (is_locked() || (task == NOTIFY_COMBO && screen_awake() != 1)) return NOTIFY_IDLE;
    /* Don't post on a build that cannot remove our notifications. */
    if (cancel_tag(NOTIFY_ALL)) return NOTIFY_FAILED;
    const char *intent = renderer();
    int boot = task == NOTIFY_BOOT;
    for (;;) {
        if (!can_deliver(task)) return NOTIFY_IDLE;
        char cmd[1024], out[2048];
        /* All arguments are constants. Post as Shell even on builds that now
           attribute root's cmd notification to a distinct package. */
        snprintf(cmd, sizeof(cmd),
                 "exec timeout 3 cmd notification post -S bigtext "
                 "-t '%s' %s%s '%s' 2>&1",
                 boot ? "Lockem paused" : "Combo check-in", intent, boot ? BOOT_TAG : COMBO_TAG,
                 boot ? "Boot escape unlocked your apps and paused locking. Open Lockem to resume."
                      : "Practice both button combos in Lockem without changing your apps.");
        if (!run_as_shell(cmd, out, sizeof(out)) && strstr(out, "posting:") &&
            !strstr(out, "Exception") && !strstr(out, "error:") && !strstr(out, "Error occurred"))
            return boot ? NOTIFY_IDLE : NOTIFY_POSTED;
        if (!*intent) return NOTIFY_FAILED;
        intent = "";
    }
}

/* Only the parent writes the schedule. Keep framework calls and swipe probes
   off the input loop, with at most one cancellable worker in flight. */
static void stop_worker(int sig) {
    (void)sig;
    g_stop = 1;
}

int notification_start(notify_task task) {
    if (worker || is_locked() || stop_requested()) return 0;
    pid_t parent = getpid();
    pid_t pid = fork();
    if (pid < 0) return 0;
    if (!pid) {
        signal(SIGTERM, stop_worker);
        if (prctl(PR_SET_PDEATHSIG, SIGTERM) || getppid() != parent) _exit(NOTIFY_IDLE);
        log_no_rotate();
        if (task == NOTIFY_CHECK) {
            if (screen_awake() != 1) _exit(NOTIFY_IDLE);
            _exit(combo_visible() == 0 ? NOTIFY_GONE : NOTIFY_IDLE);
        }
        _exit(post_notification(task));
    }
    work = task;
    worker = pid;
    return 1;
}

notify_result notification_poll(void) {
    if (!worker) return NOTIFY_IDLE;
    int status;
    pid_t pid = waitpid(worker, &status, WNOHANG);
    if (!pid || (pid < 0 && errno == EINTR)) return NOTIFY_IDLE;
    worker = 0;
    if (pid > 0 && WIFEXITED(status) && WEXITSTATUS(status) < NOTIFY_FAILED)
        return (notify_result)WEXITSTATUS(status);
    log_msg("notifications: delivery unavailable (needs Android 10+, Shell and module helper)");
    return NOTIFY_FAILED;
}
