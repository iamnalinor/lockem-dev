#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include "defs.h"
#include "notifications.h"
#include "reminders.h"
#include <errno.h>
#include <fcntl.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#ifndef LOCKEM_BIN
#define LOCKEM_BIN "/data/adb/modules/lockem/bin/lockemd"
#endif
#define HELPER "exec timeout 10 " LOCKEM_BIN " --notifications "
#define BOOT_PENDING LOCKEM_DIR "/boot_notice"
#define COMBO_PENDING LOCKEM_DIR "/combo_notice"
#define BOOT_TAG "lockem.boot_escape"
#define COMBO_TAG "lockem.combo_reminder"
#define KSU "io.github.a13e300.ksuwebui"
#define WX "com.dergoogler.mmrl.wx"

static pid_t worker;
static notify_task work;

/* app_process starts its Binder pool before Java main. Start it as the Shell
   uid that posted the notifications. Only this read-only descriptor crosses
   the uid change, so /data/adb and the module stay private. */
int exec_notification_helper(const char *action) {
    int fd = open("/data/adb/modules/lockem/bin/labeldump.dex", O_RDONLY | O_NOFOLLOW);
    if (fd < 0) return 1;
    char path[64];
    snprintf(path, sizeof(path), "/proc/self/fd/%d", fd);
    if (setenv("CLASSPATH", path, 1) || drop_to_shell()) return 1;
    execl("/system/bin/app_process", "app_process", "/system/bin", "com.lockem.ShellNotifications",
          action, (char *)NULL);
    return 1;
}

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

/* Stop posts before hiding anything. A boot notice is independent of practice. */
notify_result notification_stop(notify_task which) {
    if (!worker || (which != NOTIFY_ALL && (which == NOTIFY_BOOT) != (work == NOTIFY_BOOT)))
        return NOTIFY_IDLE;
    notify_result result = notification_poll();
    if (!worker) return result;
    kill(worker, SIGTERM);
    int status;
    pid_t pid;
    do {
        pid = waitpid(worker, &status, 0);
    } while (pid < 0 && errno == EINTR);
    worker = 0;
    return pid > 0 && WIFEXITED(status) && WEXITSTATUS(status) == NOTIFY_POSTED ? NOTIFY_POSTED
                                                                                : NOTIFY_IDLE;
}

#define STOP_GRACE_MS 3000

static int cancel_tag(notify_task which, long *stop_deadline) {
    const char *cmd = which == NOTIFY_ALL    ? HELPER "all 2>/dev/null"
                      : which == NOTIFY_BOOT ? HELPER "boot 2>/dev/null"
                                             : HELPER "combo 2>/dev/null";
    int rc = run_command_cleanup(cmd, NULL, 0, stop_deadline, STOP_GRACE_MS);
    if (!rc) {
        if (which != NOTIFY_BOOT) remove(COMBO_PENDING);
        if (which != NOTIFY_COMBO) remove(BOOT_PENDING);
    }
    return rc;
}

/* Parse the user, package, numeric ID and exact tag of each notification key.
   Never assume OEMs use the AOSP ID. Unknown output requires the Binder probe. */
static int listed(long *stop_deadline) {
    char out[65536];
    if (run_command_cleanup("exec timeout 2 cmd notification list 2>/dev/null", out, sizeof(out),
                            stop_deadline, STOP_GRACE_MS) ||
        strlen(out) == sizeof(out) - 1)
        return -1;
    char *save = NULL;
    for (char *p = strtok_r(out, "\r\n", &save); p; p = strtok_r(NULL, "\r\n", &save)) {
        char *user = strsep(&p, "|"), *pkg = strsep(&p, "|"), *id = strsep(&p, "|");
        char *tag = strsep(&p, "|");
        if (!p || !*p || !*user || !*pkg || !*id) return -1;
        if (strcmp(user, "0") || strcmp(pkg, "com.android.shell")) continue;
        if (id[strspn(id, "0123456789")]) return -1;
        if (!strcmp(tag, COMBO_TAG) || !strcmp(tag, BOOT_TAG)) return 1;
    }
    return 0;
}

int notifications_cancel(notify_task which) {
    notification_stop(which);
    /* Both commands share one shutdown budget. Worker preflight stays interruptible. */
    long stop_deadline = 0;
    /* A list can miss a just-enqueued or snoozed notification. Bypass ART only
       if no post is outstanding AND the framework confirms a clean shade. */
    if (which == NOTIFY_ALL && !marked(BOOT_PENDING) && !marked(COMBO_PENDING) &&
        listed(&stop_deadline) == 0)
        return 0;
    int rc = cancel_tag(which, which == NOTIFY_ALL ? &stop_deadline : NULL);
    if (rc) log_msg("notifications: cancellation unavailable or failed");
    return rc;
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
    if (stop_requested()) return 0;
    if (task == NOTIFY_BOOT) return !is_locked() && boot_paused();
    time_t now = time(NULL);
    struct tm tm;
    if (now < MIN_VALID_EPOCH || !localtime_r(&now, &tm)) return 0;
    config_t cfg;
    config_load(&cfg);
    return !is_locked() && reminders_eligible(cfg.opt_combo_reminders, boot_paused(), tm.tm_hour);
}

static notify_result post_notification(notify_task task) {
    int boot = task == NOTIFY_BOOT;
    if (!can_deliver(task)) return NOTIFY_IDLE;
    /* Don't post on a build that cannot remove our notifications. */
    if (cancel_tag(NOTIFY_ALL, NULL)) return NOTIFY_FAILED;
    const char *intent = renderer();
    for (;;) {
        if (!can_deliver(task)) return NOTIFY_IDLE;
        /* Record the attempt before sending, even if killed before the post
           returns. Only a verified cancellation removes the marker. */
        int fd = open(boot ? BOOT_PENDING : COMBO_PENDING,
                      O_CREAT | O_WRONLY | O_CLOEXEC | O_NOFOLLOW, 0600);
        if (fd < 0 || close(fd)) return NOTIFY_FAILED;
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

/* Only the parent writes the schedule. Keep framework calls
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
