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

static int grabs, releases, fail_rename;
int __wrap_ioctl(int fd, unsigned long op, ...) {
    (void)fd;
    if (op != EVIOCGRAB) return -1;
    va_list ap;
    va_start(ap, op);
    if (va_arg(ap, int))
        grabs++;
    else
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
    pid_t pid = fork();
    if (pid < 0) abort();
    if (pid == 0) {
        send_event(w, EV_KEY, KEY_VOLUMEDOWN, 1, 0);
        usleep(2200000);
        send_event(w, EV_KEY, KEY_VOLUMEDOWN, 0, 0);
        _exit(0);
    }
    put(CTL_DIR "/request", "id=web\naction=record_lock\n");
    int dirty = 0;
    handle_request(&in, &dirty);
    waitpid(pid, NULL, 0);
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
        usleep(100000);
        put(CTL_DIR "/request.ui.tmp", "id=cancel_me\naction=cancel\n");
        if (rename(CTL_DIR "/request.ui.tmp", CTL_DIR "/request")) _exit(1);
        _exit(0);
    }
    long start = now_ms();
    do_record(&in, "record_lock", "cancel_me");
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
    autolock_step(&al, &cfg, 1, 1000);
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
    CHECK(autolock_step(&al, &cfg, 0, 5000) == AUTOLOCK_NONE);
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
    do_record(&in, "record_lock", "noise");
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
        } else
            do_record(&in, "record_lock", "stop");
        CHECK(g_stop && now_ms() - start < 5000);
        CHECK(grabs == releases);
        waitpid(pid, NULL, 0);
        input_close(&in);
        close(w);
        g_stop = 0;
        remove(DISABLE_FILE);
    }
}

static void test_pause(void) {
    config_t cfg = {.lock_cmd = "touch " LOCKEM_DIR "/locked",
                    .lock_cmd_as_root = 1,
                    .unlock_cmd = "touch " LOCKEM_DIR "/custom",
                    .unlock_cmd_as_root = 1};
    emergency_recovery(&cfg);
    CHECK(access(PAUSED_FILE, F_OK) == 0 && access(LOCKEM_DIR "/custom", F_OK) != 0);
    request_lock(&cfg);
    CHECK(access(LOCKEM_DIR "/locked", F_OK) != 0);
    remove(PAUSED_FILE);
    request_lock(&cfg);
    CHECK(access(LOCKEM_DIR "/locked", F_OK) == 0);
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
    CHECK(daemon_main() == 0);
    CHECK(now_ms() - start >= 2400 && now_ms() - start < 5000);
    CHECK(clock() - cpu < CLOCKS_PER_SEC / 10);
    CHECK(fcntl(device, F_GETFD) < 0 && errno == EBADF);
    waitpid(pid, NULL, 0);
}

int main(void) {
    mkdir(CTL_DIR, 0700);
    RUN(test_lost_device);
    RUN(test_event_time_and_drop);
    RUN(test_draft_and_cli);
    RUN(test_stop);
    RUN(test_pause);
    RUN(test_cancel_handshake);
    RUN(test_reload_before_lock);
    RUN(test_noisy_timeout);
    RUN(test_main_hup);
    TEST_SUMMARY();
    return TEST_EXIT();
}
