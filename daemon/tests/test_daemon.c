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

static int is_locked(void) {
    return !access(LOCKED_FILE, F_OK) || errno != ENOENT || !access(UNLOCKING_FILE, F_OK) ||
           errno != ENOENT;
}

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

#define EVENTS LOCKEM_DIR "/daemon.calls"
#define LOCK_ACTION LOCKEM_DIR "/lock_action"
#define UNLOCK_ACTION LOCKEM_DIR "/unlock_action"

static void fake_android(void) {
    const char *names[] = {"cmd", "pm", "dumpsys", "am", "settings", "telecom"};
    for (size_t i = 0; i < sizeof(names) / sizeof(names[0]); i++) {
        char path[512];
        snprintf(path, sizeof(path), LOCKEM_DIR "/%s", names[i]);
        put(path, "#!/bin/sh\n"
                  "line=\"${0##*/} $*\"\n"
                  "echo \"$line\" >> " EVENTS "\n"
                  "case \"$line\" in\n"
                  "  'dumpsys power')\n"
                  "     if [ -e " LOCKED_FILE " ]; then AWAKE=Asleep; echo dark >> " EVENTS "; fi\n"
                  "     echo mWakefulness=${AWAKE:-Awake} ;;\n"
                  "  'pm disable '*) if [ -n \"$STALL_PM\" ]; then sleep 10; fi; echo disabled ;;\n"
                  "  'pm hide '*) test -z \"$FAIL_HIDE\" ;;\n"
                  "  'pm unhide '*) test -z \"$FAIL_UNHIDE\" ;;\n"
                  "esac\n");
        chmod(path, 0755);
    }
    char path[4096];
    snprintf(path, sizeof(path), LOCKEM_DIR ":%s", getenv("PATH"));
    setenv("PATH", path, 1);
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

static void test_pause(void) {
    fake_android();
    remove(EVENTS);
    config_t cfg = {.lock_cmd = "touch " LOCK_ACTION,
                    .lock_cmd_as_root = 1,
                    .unlock_cmd = "touch " UNLOCK_ACTION,
                    .unlock_cmd_as_root = 1};
    pattern_parse("click:KEY_POWER", &cfg.lock_pat);
    pattern_parse("click:KEY_VOLUMEUP", &cfg.unlock_pat);
    put(LOCKED_FILE, "");
    emergency_recovery(&cfg);
    CHECK(contains(PAUSED_FILE, "reason=boot_escape"));
    CHECK(!is_locked() && access(UNLOCK_ACTION, F_OK) != 0);
    request_lock(&cfg);
    CHECK(!is_locked() && access(LOCK_ACTION, F_OK) != 0);
    remove(PAUSED_FILE);
    put(PAUSED_FILE, "reason=manual\n");
    matcher_t ml, mu;
    matcher_init(&ml, &cfg.lock_pat, 500);
    matcher_init(&mu, &cfg.unlock_pat, 500);
    live_key(&cfg, &ml, &mu, &(rawev_t){.key = KEY_POWER, .dir = 1, .t = 1});
    live_key(&cfg, &ml, &mu, &(rawev_t){.key = KEY_POWER, .dir = 0, .t = 200});
    CHECK(!is_locked() && access(LOCK_ACTION, F_OK) != 0);
    put(LOCKED_FILE, "");
    live_key(&cfg, &ml, &mu, &(rawev_t){.key = KEY_VOLUMEUP, .dir = 1, .t = 201});
    live_key(&cfg, &ml, &mu, &(rawev_t){.key = KEY_VOLUMEUP, .dir = 0, .t = 300});
    CHECK(!is_locked() && !access(UNLOCK_ACTION, F_OK));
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
    live_key(&cfg, &ml, &mu, &(rawev_t){.key = KEY_POWER, .dir = 1, .t = 400});
    live_key(&cfg, &ml, &mu, &(rawev_t){.key = KEY_POWER, .dir = 0, .t = 450});
    CHECK(is_locked() && !access(LOCK_ACTION, F_OK));
    remove(LOCK_ACTION);
    act_unlock_emergency(&cfg);
    CHECK(!is_locked());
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

static void click_key(const config_t *c, int key) {
    matcher_t ml, mu;
    matcher_init(&ml, &c->lock_pat, 500);
    matcher_init(&mu, &c->unlock_pat, 500);
    live_key(c, &ml, &mu, &(rawev_t){.key = key, .dir = 1, .t = 1});
    live_key(c, &ml, &mu, &(rawev_t){.key = key, .dir = 0, .t = 100});
}

static void test_lock_shutdown(void) {
    for (int i = 0; i < 2; i++) {
        remove(EVENTS);
        remove(LOCKED_FILE);
        config_t cfg = {.lock_cmd = "touch " LOCK_ACTION};
        cfg.npkgs = 1;
        strcpy(cfg.pkgs[0], "com.example");
        setenv("STALL_PM", "1", 1);
        pid_t pid = fork();
        if (pid < 0) abort();
        if (!pid) {
            int ok = wait_for_line(EVENTS, "pm disable com.example");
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
        CHECK(took < 4000);
        unsetenv("STALL_PM");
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
    fail_grab = 1;
    verify_request(&in, "id=nograb\naction=verify_lock\n");
    CHECK(contains(REC_RESULT, "status=cancelled"));
    fail_grab = 0;
    send_event(w, EV_KEY, KEY_VOLUMEUP, 1, 1000);
    send_event(w, EV_KEY, KEY_VOLUMEUP, 0, 1800);
    verify_request(&in, "id=first\naction=verify_lock\n");
    CHECK(contains(REC_RESULT, "id=first\nstatus=matched\n"));
    CHECK(contains(REC_RESULT, "events=0:KEY_VOLUMEUP:1,800:KEY_VOLUMEUP:0\n"));
    send_event(w, EV_KEY, KEY_POWER, 1, 2000);
    send_event(w, EV_KEY, KEY_POWER, 0, 2050);
    verify_request(&in, "id=second\naction=verify_unlock\n");
    CHECK(contains(REC_RESULT, "id=second\nstatus=matched\n"));
    CHECK(contains(REC_RESULT, "events=0:KEY_POWER:1,50:KEY_POWER:0\n"));
    CHECK(!contains(EVENTS, "vibrator"));
    FILE *f = fopen(CFG_FILE, "a");
    if (!f) abort();
    fputs("opt_vibrate=1\n", f);
    fclose(f);

    send_event(w, EV_KEY, KEY_VOLUMEUP, 1, 3000);
    send_event(w, EV_KEY, KEY_VOLUMEUP, 0, 3799);
    verify_request(&in, "id=short\naction=verify_lock\n");
    CHECK(contains(REC_RESULT, "status=mismatch"));
    CHECK(contains(REC_RESULT, "events=0:KEY_VOLUMEUP:1,799:KEY_VOLUMEUP:0\n"));
    send_event(w, EV_KEY, KEY_POWER, 1, 6000);
    send_event(w, EV_KEY, KEY_POWER, 0, 6050);
    verify_request(&in, "id=retry-end\naction=verify_unlock\n");
    CHECK(contains(REC_RESULT, "id=retry-end\nstatus=matched\n"));
    CHECK(wait_for_line(EVENTS, "cmd vibrator_manager synced -f oneshot 55"));
    pid_t pid = fork();
    if (pid < 0) abort();
    if (!pid) {
        if (!wait_for_line(REC_RESULT, "id=stop-verify\nstatus=listening")) _exit(1);
        put(CTL_DIR "/request", "id=stop-verify\naction=cancel\n");
        _exit(0);
    }
    verify_request(&in, "id=stop-verify\naction=verify_unlock\n");
    int status;
    waitpid(pid, &status, 0);
    CHECK(WIFEXITED(status) && WEXITSTATUS(status) == 0);
    CHECK(contains(REC_RESULT, "id=stop-verify\nstatus=cancelled"));
    verify_request(&in, "id=noevents\naction=verify_lock\n");
    CHECK(contains(REC_RESULT, "id=noevents\nstatus=empty"));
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
    RUN(test_pause);
    RUN(test_lock_shutdown);
    RUN(test_clean_lock);
    RUN(test_power_in_main_loop);
    RUN(test_verify);
    RUN(test_cancel_handshake);
    RUN(test_reload_before_lock);
    RUN(test_noisy_timeout);
    RUN(test_main_hup);
    TEST_SUMMARY();
    return TEST_EXIT();
}
