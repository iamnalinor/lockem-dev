/* Exercise the real poll, inotify and recording loops with pipe-backed evdev
   devices. Only device discovery, ioctls and the injected rename failure are fake. */
#include "test.h"
#include "input.h"
#include <linux/input.h>
#include <stdarg.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <time.h>

static int device;
static int fake_open(input_t *in) {
    *in = (input_t){.nfds = 1, .fds = {device}};
    return 1;
}

#define input_open fake_open
#define main daemon_main
#include "../src/lockemd.c"
#undef main
#undef input_open

static int grabs, releases, fail_rename, fail_grab;
int __wrap_ioctl(int fd, unsigned long op, ...) {
    (void)fd;
    if (op != EVIOCGRAB) return -1;
    va_list ap;
    va_start(ap, op);
    if (va_arg(ap, int)) {
        if (fail_grab) {
            va_end(ap);
            return -1;
        }
        grabs++;
    } else
        releases++;
    va_end(ap);
    return 0;
}

int __real_rename(const char *, const char *);
int __wrap_rename(const char *from, const char *to) {
    if (fail_rename && !strcmp(to, CFG_FILE)) return -1;
    return __real_rename(from, to);
}

static void put(const char *path, const char *data) {
    FILE *f = fopen(path, "w");
    if (!f) abort();
    fputs(data, f);
    fclose(f);
}

static int contains(const char *path, const char *needle) {
    char buf[8192] = {0};
    FILE *f = fopen(path, "r");
    if (!f) return 0;
    size_t n = fread(buf, 1, sizeof(buf) - 1, f);
    fclose(f);
    return n && strstr(buf, needle);
}

static int wait_for_line(const char *file, const char *line) {
    for (int i = 0; i < 300; i++) {
        if (contains(file, line)) return 1;
        usleep(10000);
    }
    return 0;
}

static int make_input(input_t *in) {
    int fd[2];
    if (pipe(fd)) abort();
    device = fd[0];
    fake_open(in);
    return fd[1];
}

static void send_event(int fd, int type, int code, int val, long ms) {
    struct input_event ev = {.type = type, .code = code, .value = val};
    ev.time.tv_sec = ms / 1000;
    ev.time.tv_usec = (ms % 1000) * 1000;
    if (write(fd, &ev, sizeof(ev)) != sizeof(ev)) abort();
}

static void test_lost_device(void) {
    input_t in;
    int w = make_input(&in);
    close(w);
    long start = now_ms();
    clock_t cpu = clock();
    do_record(&in, "record_lock", "hup");
    CHECK(now_ms() - start < 500);
    CHECK(clock() - cpu < CLOCKS_PER_SEC / 10);
    CHECK(grabs == 1 && releases == 1);
    CHECK(!in.nfds && fcntl(device, F_GETFD) < 0 && errno == EBADF);
    CHECK(in.retry_at > now_ms());
    CHECK(contains(REC_RESULT, "status=cancelled"));
    rawev_t ev;
    short flags[] = {POLLERR, POLLNVAL, POLLIN};
    for (size_t i = 0; i < sizeof(flags) / sizeof(flags[0]); i++) {
        close(make_input(&in));
        CHECK(input_read_event(&in, 0, flags[i], &ev) == INPUT_LOST);
        CHECK(!in.nfds);
    }
}

static void test_event_time_and_drop(void) {
    input_t in;
    int w = make_input(&in);
    rawev_t ev;
    in.monotonic[0] = 1;
    send_event(w, EV_KEY, KEY_POWER, 1, 12345);
    CHECK(input_read_event(&in, 0, POLLIN, &ev) == INPUT_KEY && ev.t == 12345);
    send_event(w, EV_SYN, SYN_DROPPED, 0, 0);
    send_event(w, EV_KEY, KEY_POWER, 0, 0);
    send_event(w, EV_SYN, SYN_REPORT, 0, 0);
    CHECK(input_read_event(&in, 0, POLLIN, &ev) == INPUT_LOST);
    CHECK(input_read_event(&in, 0, POLLIN, &ev) == INPUT_IGNORE);
    CHECK(input_read_event(&in, 0, POLLIN, &ev) == INPUT_IGNORE);
    in.monotonic[0] = 0;
    long start = now_ms();
    send_event(w, EV_KEY, KEY_VOLUMEUP, 1, 0);
    CHECK(input_read_event(&in, 0, POLLIN, &ev) == INPUT_KEY && ev.t >= start);
    struct timespec ts;
    clock_gettime(CLOCK_BOOTTIME, &ts);
    CHECK(labs(boottime_ms() - ts.tv_sec * 1000 - ts.tv_nsec / 1000000) < 50);
    input_close(&in);
    close(w);
}

static void test_draft_and_cli(void) {
    input_t in;
    int w = make_input(&in);
    put(CFG_FILE, "hold_ms=2000\nlock_pattern=click:KEY_POWER\n");
    in.monotonic[0] = 1;
    put(LIVE_EVENTS_FILE, "stale");
    pid_t pid = fork();
    if (pid < 0) abort();
    if (pid == 0) {
        struct stat st;
        if (!wait_for_line(REC_RESULT, "id=web\nstatus=listening") ||
            !access(LIVE_EVENTS_FILE, F_OK))
            _exit(1);
        send_event(w, EV_KEY, KEY_VOLUMEDOWN, 1, 1000);
        if (!wait_for_line(LIVE_EVENTS_FILE, "id=web\n0:KEY_VOLUMEDOWN:1\n") ||
            stat(LIVE_EVENTS_FILE, &st) || (st.st_mode & 0777) != 0600)
            _exit(2);
        usleep(2200000);
        send_event(w, EV_KEY, KEY_VOLUMEDOWN, 0, 3222);
        if (!wait_for_line(LIVE_EVENTS_FILE, "0:KEY_VOLUMEDOWN:1\n2222:KEY_VOLUMEDOWN:0\n"))
            _exit(3);
        put(CTL_DIR "/request", "id=web\naction=finish\n");
        _exit(0);
    }
    long rec_start = now_ms();
    put(CTL_DIR "/request", "id=web\naction=record_lock\n");
    int dirty = 0;
    handle_request(&in, &dirty);
    /* Release happens at ~2.2s and finish immediately terminates before the 2.5s idle timeout. */
    CHECK(now_ms() - rec_start < 3200);
    int status;
    waitpid(pid, &status, 0);
    CHECK(WIFEXITED(status) && WEXITSTATUS(status) == 0);
    CHECK(access(LIVE_EVENTS_FILE, F_OK) && access(LIVE_EVENTS_FILE ".tmp", F_OK));
    CHECK(contains(REC_RESULT, "events=0:KEY_VOLUMEDOWN:1,2222:KEY_VOLUMEDOWN:0\n"));
    CHECK(!contains(LOG_FILE, "KEY_VOLUMEDOWN") && !contains(LOG_FILE, "events="));
    CHECK(!dirty && contains(REC_RESULT, "id=web\nstatus=ok\nlock_pattern=hold:KEY_VOLUMEDOWN"));
    CHECK(contains(CFG_FILE, "lock_pattern=click:KEY_POWER"));
    CHECK(grabs == releases);
    put(CFG_FILE, "hold_ms=500\nlock_pattern=click:KEY_POWER");
    for (int fail = 1; fail >= 0; fail--) {
        fail_rename = fail;
        send_event(w, EV_KEY, KEY_VOLUMEUP, 1, 0);
        send_event(w, EV_KEY, KEY_VOLUMEUP, 0, 0);
        do_record(&in, "record_lock", NULL);
        CHECK(contains(REC_RESULT, fail ? "status=error" : "status=ok"));
        CHECK(contains(CFG_FILE, fail ? "click:KEY_POWER" : "click:KEY_VOLUMEUP"));
        CHECK(access(CFG_FILE ".daemon.tmp", F_OK) != 0);
    }
    send_event(w, EV_KEY, KEY_VOLUMEUP, 1, 0);
    send_event(w, EV_KEY, KEY_VOLUMEUP, 0, 0);
    do_record(&in, "record_unlock", NULL);
    CHECK(contains(REC_RESULT, "status=error"));
    CHECK(!contains(CFG_FILE, "unlock_pattern="));
    input_close(&in);
    close(w);
}

static void test_cancel_handshake(void) {
    input_t in;
    int w = make_input(&in);
    pid_t pid = fork();
    if (pid < 0) abort();
    if (pid == 0) {
        if (!wait_for_line(REC_RESULT, "id=cancel_me\nstatus=listening")) _exit(1);
        put(CTL_DIR "/request.ui.tmp", "id=cancel_me\naction=cancel\n");
        if (rename(CTL_DIR "/request.ui.tmp", CTL_DIR "/request")) _exit(1);
        _exit(0);
    }
    long start = now_ms();
    send_event(w, EV_KEY, KEY_POWER, 1, 0);
    do_record(&in, "record_lock", "cancel_me");
    CHECK(access(LIVE_EVENTS_FILE, F_OK) && !contains(REC_RESULT, "events="));
    CHECK(now_ms() - start < 2000);
    CHECK(contains(REC_RESULT, "id=cancel_me\nstatus=cancelled"));
    CHECK(grabs == releases);
    waitpid(pid, NULL, 0);
    input_close(&in);
    close(w);
}

static void test_reload_before_lock(void) {
    config_t cfg = {.lock_cmd = "touch " LOCKEM_DIR "/stale", .lock_cmd_as_root = 1};
    matcher_t ml, mu;
    input_t in = {0};
    autolock_t al;
    autolock_init(&al);
    autolock_step(&al, &cfg, 1, 1000, 1000);
    put(CFG_FILE,
        "lock_cmd=touch " LOCKEM_DIR "/fresh\nlock_cmd_user=root\nopt_autolock_screenoff=1\n");
    int fd = inotify_init1(IN_NONBLOCK | IN_CLOEXEC);
    CHECK(fd >= 0 && inotify_add_watch(fd, CTL_DIR, IN_CLOSE_WRITE) >= 0);
    put(CTL_DIR "/reload", "");
    put(CTL_DIR "/lock_now", "");
    drain_ctl_and_handle(fd, &in, &cfg, &ml, &mu, &al);
    CHECK(access(LOCKEM_DIR "/stale", F_OK) != 0);
    CHECK(access(LOCKEM_DIR "/fresh", F_OK) == 0);
    CHECK(!al.initialized && al.last_probe == -1);
    CHECK(autolock_step(&al, &cfg, 0, 5000, 5000) == AUTOLOCK_NONE);
    close(fd);
}

static void test_noisy_timeout(void) {
    input_t in;
    int w = make_input(&in);
    int other[2];
    if (pipe(other)) abort();
    in.fds[in.nfds++] = other[0];
    close(other[1]); /* secondary HUP before the first press must not extend 15s */
    pid_t pid = fork();
    if (pid < 0) abort();
    if (pid == 0) {
        for (int i = 0; i < 1700; i++) {
            send_event(w, EV_SYN, SYN_REPORT, 0, 0);
            usleep(10000);
        }
        _exit(0);
    }
    long start = now_ms();
    put(LIVE_EVENTS_FILE, "stale");
    do_record(&in, "record_lock", "noise");
    CHECK(access(LIVE_EVENTS_FILE, F_OK));
    CHECK(now_ms() - start >= 14900 && now_ms() - start <= 15500);
    CHECK(contains(REC_RESULT, "status=empty") && grabs == releases);
    kill(pid, SIGKILL);
    waitpid(pid, NULL, 0);
    input_close(&in);
    close(w);
}

static void test_stop(void) {
    signal(SIGTERM, on_sig);
    for (int i = 0; i < 3; i++) {
        input_t in;
        int w = make_input(&in);
        pid_t pid = fork();
        if (pid < 0) abort();
        if (pid == 0) {
            usleep(100000);
            if (!i)
                kill(getppid(), SIGTERM);
            else
                put(DISABLE_FILE, "");
            _exit(0);
        }
        long start = now_ms();
        if (i == 2) {
            config_t c = {.lock_cmd = "sleep 30", .lock_cmd_as_root = 1};
            act_lock(&c);
        } else {
            send_event(w, EV_KEY, KEY_POWER, 1, 0);
            do_record(&in, "record_lock", "stop");
            CHECK(access(LIVE_EVENTS_FILE, F_OK) && access(LIVE_EVENTS_FILE ".tmp", F_OK));
        }
        CHECK(g_stop && now_ms() - start < 5000);
        CHECK(grabs == releases);
        waitpid(pid, NULL, 0);
        input_close(&in);
        close(w);
        g_stop = 0;
        remove(DISABLE_FILE);
    }
}

#define EVENTS LOCKEM_DIR "/notifications.calls"
#define LOCK_ACTION LOCKEM_DIR "/lock_action"
#define UNLOCK_ACTION LOCKEM_DIR "/unlock_action"

static void fake_android(void) {
    const char *names[] = {"cmd", "pm", "lockemd", "dumpsys", "am", "settings", "telecom"};
    for (size_t i = 0; i < sizeof(names) / sizeof(names[0]); i++) {
        char path[512];
        snprintf(path, sizeof(path), LOCKEM_DIR "/%s", names[i]);
        put(path, "#!/bin/sh\n"
                  "line=\"${0##*/} $*\"\n"
                  "echo \"$line\" >> " EVENTS "\n"
                  "case \"$line\" in\n"
                  "  'pm path io.github.'*) test -z \"$NO_KSU\" ;;\n"
                  "  'dumpsys power')\n"
                  "     if [ -e " LOCKED_FILE " ]; then AWAKE=Asleep; echo dark >> " EVENTS "; fi\n"
                  "     echo mWakefulness=${AWAKE:-Awake} ;;\n"
                  "  'lockemd --notifications '*)\n"
                  "     if [ -n \"$CANCEL_DELAY\" ]; then sleep \"$CANCEL_DELAY\"; fi\n"
                  "     test -z \"$NO_CANCEL\" || exit 1; echo cancelled >> " EVENTS " ;;\n"
                  "  'pm disable '*) if [ -n \"$STALL_PM\" ]; then sleep 10; fi; echo disabled ;;\n"
                  "  'pm hide '*) test -z \"$FAIL_HIDE\" ;;\n"
                  "  'pm unhide '*) test -z \"$FAIL_UNHIDE\" ;;\n"
                  "  'cmd notification post '*)\n"
                  "     case \"$line\" in *'-c activity '*) if [ -n \"$NO_INTENT\" ]; then echo "
                  "'usage: cmd notification post'; exit 0; fi;; esac\n"
                  "     if [ -n \"$STALL\" ]; then sleep 10; fi\n"
                  "     while [ -e " LOCKEM_DIR "/hold_post ]; do sleep .02; done\n"
                  "     echo 'posting:'; echo delivered >> " EVENTS " ;;\n"
                  "  'cmd notification list') if [ -n \"$STALL_LIST\" ]; then sleep 10; fi ;;\n"
                  "esac\n");
        chmod(path, 0755);
    }
    char path[4096];
    snprintf(path, sizeof(path), LOCKEM_DIR ":%s", getenv("PATH"));
    setenv("PATH", path, 1);
    time_t now = time(NULL);
    struct tm tm;
    gmtime_r(&now, &tm);
    char zone[24];
    snprintf(zone, sizeof(zone), "TST%d", tm.tm_hour - 12);
    setenv("TZ", zone, 1);
    tzset();
}

static int event_count(const char *needle) {
    FILE *f = fopen(EVENTS, "r");
    if (!f) return 0;
    char line[1024];
    int n = 0;
    while (fgets(line, sizeof(line), f))
        if (strstr(line, needle)) n++;
    fclose(f);
    return n;
}

static void test_pause_and_notifications(void) {
    fake_android();
    remove(EVENTS);
    config_t cfg = {.lock_cmd = "touch " LOCK_ACTION,
                    .lock_cmd_as_root = 1,
                    .unlock_cmd = "touch " UNLOCK_ACTION,
                    .unlock_cmd_as_root = 1};
    pattern_parse("click:KEY_POWER", &cfg.lock_pat);
    pattern_parse("click:KEY_VOLUMEUP", &cfg.unlock_pat);
    reminders_changed(&history, 1, 1, MIN_VALID_EPOCH);
    put(LOCKED_FILE, "");
    history.reminder_due = 1;
    history.retry_count = 2;
    int64_t due = history.due_at;
    emergency_recovery(&cfg);
    CHECK(!history.reminder_due && history.retry_count == 2 && history.due_at == due);
    CHECK(contains(PAUSED_FILE, "reason=boot_escape"));
    CHECK(!is_locked() && access(UNLOCK_ACTION, F_OK) != 0);
    CHECK(wait_for_line(EVENTS, "delivered"));
    CHECK(contains(EVENTS, "Lockem paused"));
    CHECK(contains(EVENTS, "-c activity "
                           "intent:#Intent;component=io.github.a13e300.ksuwebui/"
                           ".WebUIActivity;S.id=lockem;end lockem.boot_escape"));
    request_lock(&cfg);
    CHECK(!is_locked() && access(LOCK_ACTION, F_OK) != 0);
    remove(PAUSED_FILE);
    notifications_cancel(NOTIFY_BOOT);
    CHECK(contains(EVENTS, "lockemd --notifications boot"));
    put(PAUSED_FILE, "reason=manual\n");
    CHECK(!boot_paused());
    matcher_t ml, mu;
    matcher_init(&ml, &cfg.lock_pat, 500);
    matcher_init(&mu, &cfg.unlock_pat, 500);
    live_key(&cfg, &ml, &mu, &(rawev_t){.key = KEY_POWER, .dir = 1, .t = 1});
    live_key(&cfg, &ml, &mu, &(rawev_t){.key = KEY_POWER, .dir = 0, .t = 200});
    CHECK(!is_locked() && access(LOCK_ACTION, F_OK) != 0 && history.last_lock_ok > MIN_VALID_EPOCH);
    put(LOCKED_FILE, "");
    live_key(&cfg, &ml, &mu, &(rawev_t){.key = KEY_VOLUMEUP, .dir = 1, .t = 201});
    live_key(&cfg, &ml, &mu, &(rawev_t){.key = KEY_VOLUMEUP, .dir = 0, .t = 300});
    CHECK(!is_locked() && !access(UNLOCK_ACTION, F_OK) && history.last_unlock_ok > MIN_VALID_EPOCH);
    remove(UNLOCK_ACTION);
    autolock_t al;
    autolock_init(&al);
    input_t in = {0};
    int ifd = inotify_init1(IN_NONBLOCK | IN_CLOEXEC);
    CHECK(ifd >= 0 && inotify_add_watch(ifd, CTL_DIR, IN_CLOSE_WRITE) >= 0);
    put(CTL_DIR "/lock_now", "");
    drain_ctl_and_handle(ifd, &in, &cfg, &ml, &mu, &al);
    close(ifd);
    CHECK(!is_locked() && access(LOCK_ACTION, F_OK) != 0);
    remove(PAUSED_FILE);
    remove(EVENTS);
    put(LOCKEM_DIR "/combo_notice", "");
    history.reminder_due = 1;
    live_key(&cfg, &ml, &mu, &(rawev_t){.key = KEY_POWER, .dir = 1, .t = 400});
    live_key(&cfg, &ml, &mu, &(rawev_t){.key = KEY_POWER, .dir = 0, .t = 450});
    CHECK(is_locked() && !access(LOCK_ACTION, F_OK));
    CHECK(!history.reminder_due);
    CHECK(event_count("lockemd --notifications all") == 1);
    CHECK(!contains(EVENTS, "lockemd --notifications combo"));
    remove(EVENTS);
    CHECK(!notification_start(NOTIFY_BOOT) && !notification_start(NOTIFY_COMBO));
    CHECK(access(EVENTS, F_OK) != 0);
    remove(LOCK_ACTION);
    act_unlock_emergency(&cfg);
    CHECK(!is_locked());
}

static void test_daemon_clock(void) {
    config_t cfg;
    put(CFG_FILE, "lock_pattern=click:KEY_POWER\nunlock_pattern=hold:KEY_VOLUMEUP\n");
    config_load(&cfg);
    remove(REMINDERS_FILE);
    remove(EVENTS);
    time_t now = time(NULL);
    startup_reminders(&cfg, 0, 0);
    tick_reminders(&cfg, 3600, 1000);
    CHECK(access(REMINDERS_FILE, F_OK) != 0);
    tick_reminders(&cfg, now, 2000);
    CHECK(history.last_lock_ok == now && history.last_unlock_ok == now);
    CHECK(reminders_due_at(&history) > now && !history.reminder_due);
    /* A plausible but stale RTC can also be above the floor. A wall clock jump
       without matching CLOCK_BOOTTIME progress must not trigger delivery. */
    tick_reminders(&cfg, now + 90 * DAY_SECONDS, 65000);
    CHECK(reminders_due_at(&history) > now + 90 * DAY_SECONDS && !history.reminder_due);
    tick_reminders(&cfg, now + 126, 128000);
    CHECK(history.last_lock_ok == now + 126 && history.last_unlock_ok == now + 126);
    /* A real day of sleep advances both clocks and keeps the existing baseline. */
    tick_reminders(&cfg, now + 126 + DAY_SECONDS, 128000 + DAY_SECONDS * 1000L);
    CHECK(history.last_lock_ok == now + 126 && history.last_unlock_ok == now + 126);
    CHECK(!contains(EVENTS, "notification post") && !contains(EVENTS, "dumpsys power"));
    remove(EVENTS);
}

static void test_delivery_and_defer(void) {
    config_t cfg;
    put(CFG_FILE, "lock_pattern=click:KEY_POWER\nunlock_pattern=hold:KEY_VOLUMEUP\n");
    config_load(&cfg);
    CHECK(cfg.opt_combo_reminders == 1);
    time_t now = time(NULL);
    reminders_changed(&history, 1, 1, now - 31 * DAY_SECONDS);
    reminders_save(&history);
    next_probe = 0;
    setenv("NO_KSU", "1", 1);
    setenv("NO_INTENT", "1", 1);
    /* Daytime delivery does not require an awake screen or invoke dumpsys power. */
    setenv("AWAKE", "Asleep", 1);
    tick_reminders(&cfg, now, 100);
    CHECK(wait_for_line(EVENTS, "delivered"));
    for (int i = 0; i < 100 && !history.reminder_due; i++) {
        tick_reminders(&cfg, now, 200);
        usleep(10000);
    }
    CHECK(history.reminder_due && history.retry_count == 1 && history.due_at > now);
    CHECK(event_count("dumpsys power") == 0);
    CHECK(contains(REMINDERS_FILE, "reminder_due=1\nretry_count=1"));
    CHECK(contains(EVENTS,
                   ".ui.activity.webui.WebUIActivity;S.MOD_ID=lockem;end lockem.combo_reminder"));
    CHECK(contains(EVENTS, "-t Combo check-in lockem.combo_reminder "));
    unsetenv("AWAKE");
    unsetenv("NO_INTENT");
    unsetenv("NO_KSU");
    remove(EVENTS);
    int64_t due = history.due_at;
    tick_reminders(&cfg, now + 900, 900000);
    CHECK(access(EVENTS, F_OK) != 0 && history.reminder_due);
    int dirty = 0;
    put(CTL_DIR "/request", "id=delivered\naction=defer\n");
    handle_request(NULL, &dirty);
    CHECK(!history.reminder_due && history.retry_count == 1 && history.due_at == due);
    CHECK(contains(EVENTS, "lockemd --notifications combo"));
    remove(EVENTS);
    put(PAUSED_FILE, "reason=boot_escape\n");
    long retry = 906000 + (long)(history.due_at - now) * 1000L;
    tick_reminders(&cfg, history.due_at, retry);
    CHECK(access(EVENTS, F_OK) != 0);
    remove(PAUSED_FILE);
    setenv("NO_CANCEL", "1", 1);
    tick_reminders(&cfg, history.due_at, retry + 70000);
    CHECK(wait_for_line(EVENTS, "lockemd --notifications all"));
    usleep(30000);
    tick_reminders(&cfg, history.due_at, retry + 71000);
    CHECK(!contains(EVENTS, "cmd notification post"));
    unsetenv("NO_CANCEL");

    /* A slow in-flight post cannot finish after lock begins. */
    setenv("STALL", "1", 1);
    CHECK(notification_start(NOTIFY_COMBO));
    CHECK(wait_for_line(EVENTS, "cmd notification post"));
    long start = now_ms();
    request_lock(&cfg);
    CHECK(now_ms() - start < 1500);
    CHECK(is_locked() && contains(EVENTS, "lockemd --notifications all") &&
          !contains(EVENTS, "delivered"));
    unsetenv("STALL");
    act_unlock_emergency(&cfg);
    remove(EVENTS);
    put(CFG_FILE, "lock_pattern=hold:KEY_POWER\nunlock_pattern=hold:KEY_VOLUMEUP\n");
    int64_t u = history.last_unlock_ok;
    reload_config(&cfg);
    CHECK(history.last_lock_ok >= now && history.last_unlock_ok == u);
    CHECK(history.interval_days >= 7 && history.interval_days <= 10);
    put(CFG_FILE,
        "lock_pattern=hold:KEY_POWER\nunlock_pattern=hold:KEY_VOLUMEUP\nopt_combo_reminders=0\n");
    history.reminder_due = 1;
    reload_config(&cfg);
    CHECK(!cfg.opt_combo_reminders && !history.reminder_due && history.disabled);
    CHECK(contains(EVENTS, "lockemd --notifications combo"));

    put(CFG_FILE, "lock_saved_at=1750000500\nunlock_saved_at=1750000800\n");
    config_load(&cfg);
    history = (reminders_t){0};
    reminders_changed(&history, 1, 1, 1750000200);
    history.last_unlock_ok = 1750000850;
    reminders_complete(&history);
    reminders_save(&history);
    startup_reminders(&cfg, 1750000900, 0);
    CHECK(history.last_lock_ok == 1750000500 && history.last_unlock_ok == 1750000850);
    CHECK(history.interval_days >= 7 && history.interval_days <= 10);
}

static void verify_request(input_t *in, const char *request) {
    int dirty = 0;
    put(CTL_DIR "/request", request);
    handle_request(in, &dirty);
    CHECK(!dirty && grabs == releases);
    CHECK(!contains(REC_RESULT, "_pattern="));
    CHECK(access(LIVE_EVENTS_FILE, F_OK) && access(LIVE_EVENTS_FILE ".tmp", F_OK));
}

#define COMBOS "lock_pattern=click:KEY_POWER\nunlock_pattern=click:KEY_VOLUMEUP\n"

static void check_new_cycle(time_t now) {
    CHECK(!history.disabled && !pending_enable && !history.reminder_due && !history.retry_count);
    CHECK(history.interval_days >= 7 && history.interval_days <= 10);
    CHECK(history.due_at > now + 6 * DAY_SECONDS && history.due_at < now + 11 * DAY_SECONDS);
    CHECK(contains(REMINDERS_FILE, "disabled=0"));
}

static void test_startup_prompt(void) {
    config_t cfg;
    put(CFG_FILE, COMBOS);
    config_load(&cfg);
    time_t now = time(NULL);
    reminders_changed(&history, 1, 1, now);
    reminders_delivered(&history, now);
    int64_t due = history.due_at;
    CHECK(!reminders_save(&history));
    startup_reminders(&cfg, now, 0);
    CHECK(history.reminder_due && history.retry_count == 1 && history.due_at == due);
    const char *markers[] = {LOCKED_FILE, PAUSED_FILE};
    for (int i = 0; i < 2; i++) {
        history.reminder_due = 1;
        CHECK(!reminders_save(&history));
        put(markers[i], "");
        startup_reminders(&cfg, now, 0);
        CHECK(!history.reminder_due && history.retry_count == 1 && history.due_at == due);
        CHECK(contains(REMINDERS_FILE, "reminder_due=0\nretry_count=1"));
        remove(markers[i]);
    }
    boot_notice = 0;
}

static void test_enable_reminders(void) {
    config_t cfg;
    time_t now = time(NULL), old = now - 60 * DAY_SECONDS;
    put(CFG_FILE, COMBOS);
    config_load(&cfg);
    reminders_changed(&history, 1, 1, old);
    history.retry_count = history.reminder_due = 1;
    reminders_save(&history);
    startup_reminders(&cfg, now, 0);
    put(CFG_FILE, COMBOS "opt_combo_reminders=0\n");
    reload_config(&cfg);
    CHECK(history.disabled && !history.reminder_due && !history.retry_count);
    CHECK(contains(REMINDERS_FILE, "disabled=1"));
    put(CFG_FILE, COMBOS);
    reload_config(&cfg);
    check_new_cycle(now);
    CHECK(history.last_lock_ok == old && history.last_unlock_ok == old);

    put(CFG_FILE, COMBOS "opt_combo_reminders=0\n");
    reload_config(&cfg);
    put(CFG_FILE, "lock_pattern=hold:KEY_POWER\nunlock_pattern=click:KEY_VOLUMEUP\n");
    reload_config(&cfg);
    check_new_cycle(now);
    CHECK(history.last_lock_ok >= now && history.last_unlock_ok == old);

    /* A save before the clock became usable cannot replace on-disk history,
       even if time has synchronized by reload_config(). */
    reminders_changed(&history, 1, 1, old);
    reminders_save(&history);
    cfg.opt_combo_reminders = 0;
    startup_reminders(&cfg, 0, 0);
    tick_reminders(&cfg, 10, 0);
    reload_config(&cfg);
    CHECK(pending_enable && !boot_epoch && !history.last_lock_ok);
    tick_reminders(&cfg, now, 0);
    check_new_cycle(now);
    CHECK(history.last_lock_ok == old && history.last_unlock_ok == old);

    put(CFG_FILE, COMBOS "opt_combo_reminders=0\n");
    reload_config(&cfg);
    CHECK(history.disabled);
    tick_reminders(&cfg, now + 3 * DAY_SECONDS, 0);
    CHECK(history.disabled && contains(REMINDERS_FILE, "disabled=1"));
    reminders_changed(&history, 1, 1, old);
    CHECK(reminders_live(&history, 1, 1, old + 15 * DAY_SECONDS));
    reminders_save(&history);
    cfg.opt_combo_reminders = 1;
    cfg.lock_saved_at = old + 20 * DAY_SECONDS;
    startup_reminders(&cfg, 0, 0);
    tick_reminders(&cfg, now, 0);
    check_new_cycle(now);
    CHECK(history.last_lock_ok == cfg.lock_saved_at &&
          history.last_unlock_ok == old + 15 * DAY_SECONDS);
}

static void click_key(const config_t *c, int key) {
    matcher_t ml, mu;
    matcher_init(&ml, &c->lock_pat, 500);
    matcher_init(&mu, &c->unlock_pat, 500);
    live_key(c, &ml, &mu, &(rawev_t){.key = key, .dir = 1, .t = 1});
    live_key(c, &ml, &mu, &(rawev_t){.key = key, .dir = 0, .t = 100});
}

/* Wait for a real worker exit without consuming the daemon's wait status. */
static void finished_post(int retries) {
    history.retry_count = retries;
    history.reminder_due = 0;
    if (!notification_start(NOTIFY_COMBO)) abort();
    siginfo_t info;
    CHECK(!waitid(P_ALL, 0, &info, WEXITED | WNOWAIT) && info.si_status == NOTIFY_POSTED);
}

static void test_reap_before_actions(void) {
    config_t cfg;
    put(CFG_FILE, COMBOS);
    config_load(&cfg);
    time_t now = time(NULL);
    reminders_changed(&history, 1, 1, now - 40 * DAY_SECONDS);
    finished_post(0);
    request_lock(&cfg);
    CHECK(!history.reminder_due && history.retry_count == 1 && history.due_at > now);
    CHECK(contains(REMINDERS_FILE, "reminder_due=0\nretry_count=1"));
    act_unlock_emergency(&cfg);

    finished_post(1);
    verify_request(NULL, "id=just-posted\naction=defer\n");
    CHECK(!history.reminder_due && history.retry_count == 2 &&
          history.due_at > now + 2 * DAY_SECONDS);
    history.last_unlock_ok = now;
    finished_post(0);
    click_key(&cfg, KEY_POWER);
    CHECK(!history.reminder_due && !history.retry_count && history.interval_days >= 21);
    CHECK(history.due_at > now + 20 * DAY_SECONDS);
    act_unlock_emergency(&cfg);
    /* Live refresh via unlock combo also cancels any combo notification. */
    reminders_changed(&history, 1, 1, now - 40 * DAY_SECONDS);
    history.reminder_due = 1;
    click_key(&cfg, KEY_POWER);
    remove(EVENTS);
    click_key(&cfg, KEY_VOLUMEUP);
    CHECK(!history.reminder_due && contains(EVENTS, "lockemd --notifications combo"));
    finished_post(3);
    verify_request(NULL, "id=fourth-hint\naction=hint\n");
    CHECK(history.reminder_due && !history.retry_count && history.used_hint);
    CHECK(history.due_at > now + 20 * DAY_SECONDS);
    int64_t due = history.due_at;
    verify_request(NULL, "id=fourth-defer\naction=defer\n");
    CHECK(!history.reminder_due && !history.retry_count && history.due_at == due);

    input_t in;
    int w = make_input(&in);
    finished_post(3);
    send_event(w, EV_KEY, KEY_VOLUMEDOWN, 1, 0);
    send_event(w, EV_KEY, KEY_VOLUMEDOWN, 0, 0);
    verify_request(&in, "id=fourth-error\naction=verify_lock\n");
    CHECK(history.reminder_due && !history.used_hint && history.mistake && !history.retry_count);
    CHECK(contains(REMINDERS_FILE, "mistake=1"));
    finished_post(0);
    send_event(w, EV_KEY, KEY_POWER, 1, 0);
    send_event(w, EV_KEY, KEY_POWER, 0, 0);
    verify_request(&in, "id=reap-lock\nsession=reap\naction=verify_lock\n");
    CHECK(history.reminder_due && history.retry_count == 1);
    finished_post(1);
    send_event(w, EV_KEY, KEY_VOLUMEUP, 1, 0);
    send_event(w, EV_KEY, KEY_VOLUMEUP, 0, 0);
    verify_request(&in, "id=reap-unlock\nsession=reap\naction=verify_unlock\n");
    CHECK(contains(REC_RESULT, "complete=1"));
    CHECK(!history.reminder_due && !history.retry_count && history.interval_days <= 10);
    input_close(&in);
    close(w);

    finished_post(0);
    tick_reminders(&cfg, now + 3 * DAY_SECONDS, 0);
    CHECK(!history.reminder_due && !history.retry_count);
    CHECK(history.last_lock_ok == now + 3 * DAY_SECONDS);
    notifications_cancel(NOTIFY_ALL);
}

static void test_boot_post_survives_practice(void) {
    config_t cfg;
    put(CFG_FILE, COMBOS);
    config_load(&cfg);
    remove(EVENTS);
    put(LOCKEM_DIR "/hold_post", "");
    emergency_recovery(&cfg);
    CHECK(wait_for_line(EVENTS, "cmd notification post"));
    put(CFG_FILE, COMBOS "opt_combo_reminders=0\n");
    reload_config(&cfg);
    click_key(&cfg, KEY_VOLUMEUP);
    click_key(&cfg, KEY_POWER);
    verify_request(NULL, "id=boot-defer\naction=defer\n");
    verify_request(NULL, "id=boot-hint\naction=hint\n");
    remove(LOCKEM_DIR "/hold_post");
    CHECK(wait_for_line(EVENTS, "delivered"));
    CHECK(!is_locked() && event_count("Lockem paused") == 1);
    remove(PAUSED_FILE);
    notifications_cancel(NOTIFY_BOOT);
    boot_notice = 0;
    put(CFG_FILE, COMBOS);
    reload_config(&cfg);
}

static void test_lock_shutdown(void) {
    for (int i = 0; i < 4; i++) {
        remove(EVENTS);
        remove(LOCKED_FILE);
        remove(LOCKEM_DIR "/combo_notice");
        remove(LOCKEM_DIR "/boot_notice");
        config_t cfg = {.lock_cmd = "touch " LOCK_ACTION};
        const char *trigger = "pm disable com.example";
        if (i < 3) put(LOCKEM_DIR "/combo_notice", "");
        if (i < 2) {
            cfg.npkgs = 1;
            strcpy(cfg.pkgs[0], "com.example");
            setenv("STALL_PM", "1", 1);
        } else if (i == 2) {
            trigger = "lockemd --notifications all";
            setenv("CANCEL_DELAY", "0.5", 1);
        } else {
            trigger = "cmd notification list";
            setenv("STALL_LIST", "1", 1);
            setenv("CANCEL_DELAY", "10", 1);
        }
        pid_t pid = fork();
        if (pid < 0) abort();
        if (!pid) {
            int ok = wait_for_line(EVENTS, trigger);
            if (i == 1)
                put(DISABLE_FILE, "");
            else
                kill(getppid(), SIGTERM);
            _exit(!ok);
        }
        long start = now_ms();
        request_lock(&cfg);
        long took = now_ms() - start;
        int status;
        CHECK(waitpid(pid, &status, 0) == pid && WIFEXITED(status) && !WEXITSTATUS(status));
        CHECK(g_stop && !still_locked_clean() && is_locked() && access(LOCK_ACTION, F_OK));
        CHECK(contains(EVENTS, "lockemd --notifications all"));
        if (i == 3) {
            CHECK(took >= 2900 && took <= 3500 && !contains(EVENTS, "cancelled"));
        } else {
            CHECK(took < 4000 && contains(EVENTS, "cancelled"));
            CHECK(access(LOCKEM_DIR "/combo_notice", F_OK) != 0);
        }
        unsetenv("CANCEL_DELAY");
        unsetenv("STALL_PM");
        unsetenv("STALL_LIST");
        remove(DISABLE_FILE);
        g_stop = 0;
    }
    remove(LOCKED_FILE);
}

static void test_clean_lock(void) {
    config_t cfg;
    put(CFG_FILE, COMBOS "lock_cmd=echo custom >> " EVENTS "\n");
    config_load(&cfg);
    remove(EVENTS);
    put(LOCKED_FILE, ""); /* Installer suppression marker, no completed lock. */
    locked_clean = 0;
    auto_lock(&cfg, AUTOLOCK_SCREENOFF);
    CHECK(event_count("custom") == 1 && still_locked_clean());
    click_key(&cfg, KEY_VOLUMEUP);
    CHECK(!still_locked_clean() && !is_locked());
    click_key(&cfg, KEY_POWER);
    CHECK(still_locked_clean());
    auto_lock(&cfg, AUTOLOCK_SCREENOFF);
    CHECK(event_count("custom") == 2);

    CHECK(!rename(LOCKED_FILE, UNLOCKING_FILE));
    CHECK(!remove(UNLOCKING_FILE));
    auto_lock(&cfg, AUTOLOCK_TIMEOUT);
    CHECK(event_count("custom") == 3 && still_locked_clean());

    put(UNLOCKING_FILE, "");
    CHECK(!still_locked_clean());
    remove(UNLOCKING_FILE);
    CHECK(!rename(LOCKED_FILE, UNLOCKING_FILE));
    put(LOCKED_FILE, "");
    CHECK(!still_locked_clean());
    remove(UNLOCKING_FILE); /* Replacement inode alone invalidates the old success. */
    CHECK(!still_locked_clean());
    auto_lock(&cfg, AUTOLOCK_SCREENOFF);
    CHECK(event_count("custom") == 4 && still_locked_clean());
    reload_config(&cfg);
    CHECK(!still_locked_clean());
    auto_lock(&cfg, AUTOLOCK_SCREENOFF);
    CHECK(event_count("custom") == 5 && still_locked_clean());

    cfg.npkgs = 1;
    strcpy(cfg.pkgs[0], "com.example");
    setenv("FAIL_HIDE", "1", 1);
    request_lock(&cfg);
    CHECK(!still_locked_clean());
    unsetenv("FAIL_HIDE");
    auto_lock(&cfg, AUTOLOCK_SCREENOFF);
    CHECK(event_count("custom") == 7 && still_locked_clean());
    setenv("FAIL_UNHIDE", "1", 1);
    click_key(&cfg, KEY_VOLUMEUP);
    CHECK(is_locked() && !still_locked_clean());
    unsetenv("FAIL_UNHIDE");
    click_key(&cfg, KEY_VOLUMEUP);
    CHECK(!still_locked_clean() && !is_locked());
}

static void test_power_in_main_loop(void) {
    input_t in;
    int w = make_input(&in);
    remove(EVENTS);
    remove(REMINDERS_FILE);
    put(CFG_FILE, COMBOS "escape_window_sec=2\nopt_autolock_screenoff=1\n"
                         "lock_cmd=echo custom >> " EVENTS "\n");
    pid_t pid = fork();
    if (pid < 0) abort();
    if (!pid) _exit(daemon_main(1, NULL));
    CHECK(wait_for_line(EVENTS, "dumpsys power"));
    send_event(w, EV_KEY, KEY_POWER, 1, 0);
    send_event(w, EV_KEY, KEY_POWER, 0, 0);
    CHECK(wait_for_line(EVENTS, "custom"));
    CHECK(wait_for_line(EVENTS, "dark"));
    /* Fence the probe and its resulting action before counting calls. */
    put(CTL_DIR "/request", "id=power-fence\naction=cancel\n");
    CHECK(wait_for_line(REC_RESULT, "id=power-fence\nstatus=cancelled"));
    CHECK(event_count("dumpsys power") == 2 && event_count("custom") == 1);
    kill(pid, SIGTERM);
    int status;
    CHECK(waitpid(pid, &status, 0) == pid && WIFEXITED(status) && !WEXITSTATUS(status));
    remove(LOCKED_FILE);
    input_close(&in);
    close(w);
}

static void test_exit_reaps_delivery(void) {
    input_t in;
    int w = make_input(&in);
    remove(EVENTS);
    put(CFG_FILE, COMBOS "escape_window_sec=2\n");
    time_t now = time(NULL);
    reminders_changed(&history, 1, 1, now - 40 * DAY_SECONDS);
    CHECK(!reminders_save(&history));
    pid_t pid = fork();
    if (pid < 0) abort();
    if (!pid) _exit(daemon_main(1, NULL));
    CHECK(wait_for_line(EVENTS, "delivered"));
    /* The worker exits while the parent is still inside its one-second poll. */
    usleep(100000);
    CHECK(contains(REMINDERS_FILE, "reminder_due=0"));
    kill(pid, SIGTERM);
    int status;
    CHECK(waitpid(pid, &status, 0) == pid && WIFEXITED(status) && !WEXITSTATUS(status));
    reminders_load(&history, time(NULL));
    CHECK(history.reminder_due && history.retry_count == 1 && history.due_at > now);
    CHECK(!contains(EVENTS, "dumpsys power"));
    notifications_cancel(NOTIFY_ALL);
    input_close(&in);
    close(w);
}

static void test_verify(void) {
    input_t in;
    int w = make_input(&in);
    in.monotonic[0] = 1;
    put(CFG_FILE,
        "hold_ms=800\nlock_pattern=hold:KEY_VOLUMEUP\nunlock_pattern=click:KEY_POWER\n"
        "lock_cmd=touch " LOCK_ACTION "\nlock_cmd_user=root\nunlock_cmd=touch " UNLOCK_ACTION
        "\nunlock_cmd_user=root\n");
    remove(LOG_FILE ".1");
    remove(EVENTS);
    reminders_changed(&history, 1, 1, MIN_VALID_EPOCH);
    history.reminder_due = 1;
    fail_grab = 1;
    verify_request(&in, "id=nograb\nsession=clean\naction=verify_lock\n");
    CHECK(contains(REC_RESULT, "status=cancelled"));
    fail_grab = 0;
    send_event(w, EV_KEY, KEY_VOLUMEUP, 1, 1000);
    send_event(w, EV_KEY, KEY_VOLUMEUP, 0, 1800);
    verify_request(&in, "id=first\nsession=clean\naction=verify_lock\n");
    CHECK(contains(REC_RESULT, "id=first\nstatus=matched\ncomplete=0"));
    CHECK(contains(REC_RESULT, "events=0:KEY_VOLUMEUP:1,800:KEY_VOLUMEUP:0\n"));
    CHECK(history.last_lock_ok > MIN_VALID_EPOCH && history.last_unlock_ok == MIN_VALID_EPOCH);
    send_event(w, EV_KEY, KEY_POWER, 1, 2000);
    send_event(w, EV_KEY, KEY_POWER, 0, 2050);
    verify_request(&in, "id=second\nsession=clean\naction=verify_unlock\n");
    CHECK(contains(REC_RESULT, "status=matched\ncomplete=1"));
    CHECK(contains(REC_RESULT, "events=0:KEY_POWER:1,50:KEY_POWER:0\n"));
    CHECK(history.interval_days >= 21 && history.interval_days <= 30 && !history.reminder_due);
    CHECK(history.last_unlock_ok > 1 && contains(EVENTS, "lockemd --notifications combo"));
    CHECK(!contains(EVENTS, "vibrator"));
    FILE *f = fopen(CFG_FILE, "a");
    if (!f) abort();
    fputs("opt_vibrate=1\n", f);
    fclose(f);

    send_event(w, EV_KEY, KEY_VOLUMEUP, 1, 3000);
    send_event(w, EV_KEY, KEY_VOLUMEUP, 0, 3799);
    verify_request(&in, "id=short\nsession=retry\naction=verify_lock\n");
    CHECK(contains(REC_RESULT, "status=mismatch") && history.mistake);
    CHECK(contains(REC_RESULT, "events=0:KEY_VOLUMEUP:1,799:KEY_VOLUMEUP:0\n"));
    CHECK(history.interval_days >= 7 && history.interval_days <= 10);
    verify_request(&in, "id=show\nsession=retry\naction=hint\n");
    CHECK(contains(REMINDERS_FILE, "used_hint=1"));
    send_event(w, EV_KEY, KEY_VOLUMEUP, 1, 4000);
    send_event(w, EV_KEY, KEY_VOLUMEUP, 0, 4900);
    verify_request(&in, "id=again\nsession=retry\naction=verify_lock\n");
    send_event(w, EV_KEY, KEY_POWER, 1, 5000);
    send_event(w, EV_KEY, KEY_POWER, 0, 5050);
    verify_request(&in, "id=other-session\nsession=else\naction=verify_unlock\n");
    CHECK(contains(REC_RESULT, "complete=0"));
    send_event(w, EV_KEY, KEY_POWER, 1, 6000);
    send_event(w, EV_KEY, KEY_POWER, 0, 6050);
    verify_request(&in, "id=retry-end\nsession=retry\naction=verify_unlock\n");
    CHECK(contains(REC_RESULT, "complete=1") && history.interval_days >= 7 &&
          history.interval_days <= 10);
    CHECK(!history.used_hint && !history.mistake);
    CHECK(wait_for_line(EVENTS, "cmd vibrator_manager synced -f oneshot 55"));
    pid_t pid = fork();
    if (pid < 0) abort();
    if (!pid) {
        if (!wait_for_line(REC_RESULT, "id=stop-verify\nstatus=listening")) _exit(1);
        put(CTL_DIR "/request", "id=stop-verify\naction=cancel\n");
        _exit(0);
    }
    verify_request(&in, "id=stop-verify\nsession=s\naction=verify_unlock\n");
    int status;
    waitpid(pid, &status, 0);
    CHECK(WIFEXITED(status) && WEXITSTATUS(status) == 0);
    CHECK(contains(REC_RESULT, "id=stop-verify\nstatus=cancelled"));
    verify_request(&in, "id=noevents\nsession=s\naction=verify_lock\n");
    CHECK(contains(REC_RESULT, "id=noevents\nstatus=empty"));
    /* WebUI can catch a due retry just before the worker reposts it. */
    history.reminder_due = history.retry_count = 1;
    time_t now = time(NULL);
    history.due_at = now - 1;
    verify_request(&in, "id=later\naction=defer\n");
    CHECK(!history.reminder_due && history.retry_count == 2 &&
          history.due_at > now + 2 * DAY_SECONDS);
    verify_request(&in, "id=still-later\naction=defer\n");
    CHECK(history.retry_count == 2);
    CHECK(!is_locked() && access(LOCK_ACTION, F_OK) && access(UNLOCK_ACTION, F_OK));
    CHECK(!contains(LOG_FILE, "KEY_") && !contains(LOG_FILE, "events="));
    CHECK(contains(CFG_FILE, "lock_pattern=hold:KEY_VOLUMEUP"));
    input_close(&in);
    close(w);
}

static void test_main_hup(void) {
    put(CFG_FILE, "escape_window_sec=2\n");
    input_t in;
    close(make_input(&in));
    pid_t pid = fork();
    if (pid < 0) abort();
    if (pid == 0) {
        usleep(2500000);
        put(DISABLE_FILE, "");
        _exit(0);
    }
    long start = now_ms();
    clock_t cpu = clock();
    CHECK(daemon_main(1, NULL) == 0);
    CHECK(now_ms() - start >= 2400 && now_ms() - start < 5000);
    CHECK(clock() - cpu < CLOCKS_PER_SEC / 10);
    CHECK(fcntl(device, F_GETFD) < 0 && errno == EBADF);
    waitpid(pid, NULL, 0);
}

static void test_request_corpus(void) {
    input_t in = {0};
    int dirty = 0;
    const char *bad[] = {
        "",
        "id=only\n",
        "id=short\naction=can",
        "id=space\naction= cancel",
        "id=bad\001id\naction=cancel",
        "id=overlong\naction=cancelled",
        ("id=session\nsession=0123456789012345678901234567890123456789012345678901234567890123"
         "\naction=cancel"),
        "id=control\ta\naction=cancel",
        "id=0123456789012345678901234567890123456789012345678901234567890123\naction=cancel"};
    put(REC_RESULT, "unchanged");
    for (size_t i = 0; i < sizeof(bad) / sizeof(*bad); i++) {
        put(CTL_DIR "/request", bad[i]);
        handle_request(&in, &dirty);
        CHECK(contains(REC_RESULT, "unchanged"));
        CHECK(access(CTL_DIR "/request", F_OK) && access(LOCKEM_DIR "/request.active", F_OK));
    }
    FILE *f = fopen(CTL_DIR "/request", "w");
    if (!f) abort();
    fprintf(f, "id=binary\naction=cancel%cx\n", 0);
    fclose(f);
    handle_request(&in, &dirty);
    CHECK(contains(REC_RESULT, "unchanged"));
    f = fopen(CTL_DIR "/request", "w");
    if (!f) abort();
    fprintf(f, "id=long\n%0255daction=cancel\n", 1);
    fclose(f);
    handle_request(&in, &dirty);
    CHECK(contains(REC_RESULT, "unchanged"));
    put(CTL_DIR "/request", "id=ok\r\naction=cancel\r\n");
    handle_request(&in, &dirty);
    CHECK(contains(REC_RESULT, "id=ok\nstatus=cancelled\n"));
    put(REC_RESULT, "unchanged");
    put(CTL_DIR "/request", "id=ok\naction=cancel");
    handle_request(&in, &dirty);
    CHECK(contains(REC_RESULT, "unchanged") && !dirty);
    remove(REC_RESULT);
}

int main(void) {
    mkdir(CTL_DIR, 0700);
    RUN(test_request_corpus);
    RUN(test_lost_device);
    RUN(test_event_time_and_drop);
    RUN(test_draft_and_cli);
    RUN(test_stop);
    RUN(test_pause_and_notifications);
    RUN(test_daemon_clock);
    RUN(test_delivery_and_defer);
    RUN(test_startup_prompt);
    RUN(test_enable_reminders);
    RUN(test_reap_before_actions);
    RUN(test_boot_post_survives_practice);
    RUN(test_lock_shutdown);
    RUN(test_clean_lock);
    RUN(test_power_in_main_loop);
    RUN(test_exit_reaps_delivery);
    RUN(test_verify);
    RUN(test_cancel_handshake);
    RUN(test_reload_before_lock);
    RUN(test_noisy_timeout);
    RUN(test_main_hup);
    TEST_SUMMARY();
    return TEST_EXIT();
}
