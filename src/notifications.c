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
    int rc = run_command(cmd, NULL, NULL, 0);
    if (!rc) {
        if (which != NOTIFY_BOOT) remove(COMBO_PENDING);
        if (which != NOTIFY_COMBO) remove(BOOT_PENDING);
    }
    return rc;
}

/* Parse the user, package, numeric ID and exact tag of each notification key.
   Never assume OEMs use the AOSP ID. Unknown output requires the Binder probe. */
static int listed(notify_task which) {
    char out[65536];
    if (run_command("exec timeout 2 cmd notification list 2>/dev/null", NULL, out, sizeof(out)) ||
        strlen(out) == sizeof(out) - 1)
        return -1;
    char *save = NULL;
    for (char *p = strtok_r(out, "\r\n", &save); p; p = strtok_r(NULL, "\r\n", &save)) {
        char *user = strsep(&p, "|"), *pkg = strsep(&p, "|"), *id = strsep(&p, "|");
        char *tag = strsep(&p, "|");
        if (!p || !*p || !*user || !*pkg || !*id) return -1;
        if (strcmp(user, "0") || strcmp(pkg, "com.android.shell")) continue;
        if (id[strspn(id, "0123456789")]) return -1;
        if (!strcmp(tag, COMBO_TAG) || (which == NOTIFY_ALL && !strcmp(tag, BOOT_TAG))) return 1;
    }
    return 0;
}

int notifications_cancel(notify_task which) {
    if (which == NOTIFY_ALL || (which == NOTIFY_BOOT) == (work == NOTIFY_BOOT)) notification_stop();
    /* A list can miss a just-enqueued or snoozed notification. Bypass ART only
       if no post is outstanding AND the framework confirms a clean shade. */
    if (which == NOTIFY_ALL && !marked(BOOT_PENDING) && !marked(COMBO_PENDING) &&
        listed(NOTIFY_ALL) == 0)
        return 0;
    int rc = cancel_tag(which);
    if (rc) log_msg("notifications: cancellation unavailable or failed");
    return rc;
}

/* cmd notification list returns one StatusBarNotification key per line.
   Ignore other apps, tags and users. Failed/truncated reads are not swipes. */
static int combo_visible(void) {
    int result = listed(NOTIFY_COMBO);
    if (result >= 0) return result;
    char out[16];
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

static int can_deliver(notify_task task, int awake) {
    if (is_locked() || stop_requested()) return 0;
    if (task == NOTIFY_BOOT) return boot_paused();
    time_t now = time(NULL);
    struct tm tm;
    if (now < MIN_VALID_EPOCH || !localtime_r(&now, &tm)) return 0;
    config_t cfg;
    config_load(&cfg);
    return reminders_eligible(cfg.opt_combo_reminders, is_locked(), boot_paused(), awake,
                              tm.tm_hour);
}

static notify_result post_notification(notify_task task) {
    if (is_locked()) return NOTIFY_IDLE;
    int boot = task == NOTIFY_BOOT;
    int awake = boot ? 0 : screen_awake();
    if (!boot && awake != 1) return NOTIFY_ASLEEP;
    time_t sampled = time(NULL);
    /* Don't post on a build that cannot remove our notifications. */
    if (cancel_tag(NOTIFY_ALL)) return NOTIFY_FAILED;
    const char *intent = renderer();
    for (;;) {
        /* Reuse a fresh power probe across a fast preflight or intent fallback.
           A slow Binder call can outlive the awake state. */
        if (!boot && llabs(time(NULL) - sampled) > 1) {
            awake = screen_awake();
            if (awake != 1) return NOTIFY_ASLEEP;
            sampled = time(NULL);
        }
        if (!can_deliver(task, awake)) return NOTIFY_IDLE;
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
