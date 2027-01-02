/* The daemon and the other commands of this program. What they do is in context/decisions.md,
   step 4. What the daemon decides is in core.c, here are its eyes and hands. */
#include "android.h"
#include "guard.h"
#include "home.h"
#include "job.h"
#include "keys.h"
#include "pkgname.h"
#include "state.h"
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/signalfd.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#ifndef LOCKEM_VERSION_CODE
#error "LOCKEM_VERSION_CODE comes from the build"
#endif
/* The tests run as anybody and do not wait that long. */
#ifndef SHELL_UID
#define SHELL_UID 2000
#endif
#ifndef RECOVER_WAIT_MS
#define RECOVER_WAIT_MS 90000
#endif
#ifndef RECOVER_CHECK_MS
#define RECOVER_CHECK_MS 20000
#endif

enum {
    SCREEN_CHECK_MS = 1000, /* reading a property */
    SCREEN_DUMP_MS = 5000,  /* starting a command */
    USER_CHECK_MS = 500,
    GRAB_CHECK_MS = 50,
    WAKE_TO_RECOVER = 1,
};

/* The commands that the loop waits for. */
enum { JOB_COMMAND, JOB_CALL, JOB_HOLD, JOB_BUZZ, JOB_SCREEN, JOBS };

typedef struct {
    bool hide;
    run_mode_t mode;
    char package[PROTO_PACKAGE_MAX];
} command_input_t;

typedef struct {
    const home_t *home;
    int socket;
} call_input_t;

static core_t core;
static home_t home;
static keys_t keys;
static job_t jobs[JOBS];
static int session = -1;
static int offered = -1; /* our end, while the courier carries the other one */
static char received[PROTO_LINE_MAX];
static size_t received_size;
static bool leaving;
static int exit_code = EXIT_STARTED;
static bool terminated;

static int64_t clock_ms(clockid_t clock) {
    struct timespec time;
    clock_gettime(clock, &time);
    return (int64_t)time.tv_sec * 1000 + time.tv_nsec / 1000000;
}

static int64_t now_ms(void) {
    return clock_ms(CLOCK_MONOTONIC);
}

/* ---- jobs ---- */

static void do_command(const void *input, job_answer_t *answer) {
    const command_input_t *command = input;
    answer->code = (int)app_set(command->mode, command->hide, command->package, answer->text);
}

static void do_call(const void *input, job_answer_t *answer) {
    const call_input_t *call = input;
    char socket[12], out[HOME_PATH_MAX];
    snprintf(socket, sizeof socket, "%d", call->socket);
    const char *const arguments[] = {COURIER_ATTACH, call->home->package, call->home->certificate,
                                     socket, NULL};
    int code = courier_run(call->home->courier, arguments, out, sizeof out);
    answer->code = (int)(code == 0                        ? CALL_OK
                         : code == COURIER_EXIT_UNTRUSTED ? CALL_UNTRUSTED
                         : code == COURIER_EXIT_GONE      ? CALL_GONE
                                                          : CALL_FAILED);
}

static void do_hold(const void *input, job_answer_t *answer) {
    const home_t *of = input;
    char out[16];
    const char *const arguments[] = {COURIER_HOLD, of->package, of->certificate, NULL};
    answer->code = courier_run(of->courier, arguments, out, sizeof out);
}

static void do_buzz(const void *input, job_answer_t *answer) {
    (void)input;
    (void)answer;
    vibrate();
}

static void do_screen(const void *input, job_answer_t *answer) {
    (void)input;
    answer->code = screen_from_dump();
}

/* ---- returning without a daemon ---- */

/* What a return without a daemon works with. */
typedef struct {
    FILE *more;           /* names of other apps to return, one in a line, or NULL */
    bool forget_unknown;  /* a person has agreed to lose what the damaged file does not say */
    app_list_t *not_back; /* gets what did not come back as far as it fits, or NULL */
} return_t;

/* Returns the apps in the list and writes down and prints those that did not come back. */
static bool return_list(run_mode_t mode, app_list_t *apps, app_list_t *not_back) {
    bool fits = true;
    apps_return(mode, home.package, apps);
    for (int i = 0; i < apps->count; i++) {
        printf("%s\n", apps->names[i]);
        fits = apps_add(not_back, apps->names[i]) && fits;
    }
    if (!fits) fprintf(stderr, "there are too many of them to remember\n");
    return !apps->count;
}

/* The next names from the file. False at its end. */
static bool read_names(FILE *in, app_list_t *out) {
    char line[PROTO_PACKAGE_MAX + 2];
    out->count = 0;
    while (out->count < PROTO_HELD_LIMIT && fgets(line, sizeof line, in)) {
        line[strcspn(line, "\r\n")] = '\0';
        if (pkg_valid(line)) apps_add(out, line);
    }
    return out->count > 0;
}

/* Returns what the last daemon left and `more`. True when everything is back and that is on the
   disk. Needs the lock. Without a folder there is no list, and nowhere to write one. */
static bool return_left(run_mode_t mode, return_t with) {
    static core_t left;
    static app_list_t names;
    bool saved = home.folder >= 0;
    left.mode = mode;
    state_result_t result = saved ? state_load(&left, home.folder) : STATE_MISSING;
    bool known = result != STATE_DAMAGED && result != STATE_REFUSED;
    names = left.held;
    left.held.count = 0;
    bool owed = names.count > 0;
    bool all = return_list(mode, &names, &left.held);
    while (with.more && read_names(with.more, &names))
        all = return_list(mode, &names, &left.held) && all;
    /* A damaged file stays as it is: it may have names that we have not read. */
    if (known && saved && (owed || left.held.count)) all = state_save(&left, home.folder) && all;
    if (!known) fprintf(stderr, "the list of hidden apps is damaged\n");
    if (with.not_back) *with.not_back = left.held;
    return all && (known || (with.forget_unknown && result == STATE_DAMAGED));
}

/* ---- what the core asks for ---- */

static void close_session(void) {
    if (session < 0) return;
    /* A job may still have a copy of the descriptor. The app sees the end at once all the same. */
    shutdown(session, SHUT_RDWR);
    close(session);
    session = -1;
    received_size = 0;
}

static void op_send(void *context, const char *line) {
    (void)context;
    if (session < 0) return;
    char out[PROTO_LINE_MAX + 1];
    int size = snprintf(out, sizeof out, "%s\n", line);
    /* The socket has SO_SNDTIMEO, so a frozen app cannot stop the keys for long. */
    for (int sent = 0; sent < size;) {
        ssize_t written = send(session, out + sent, (size_t)(size - sent), MSG_NOSIGNAL);
        if (written < 0 && errno == EINTR) continue;
        if (written <= 0) {
            /* The loop reads the end of the session and tells the core. */
            shutdown(session, SHUT_RDWR);
            return;
        }
        sent += (int)written;
    }
}

static void op_hang_up(void *context) {
    (void)context;
    close_session();
}

static void op_call(void *context) {
    (void)context;
    int pair[2];
    bool started = socketpair(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0, pair) == 0;
    if (started) {
        /* A frozen app must not stop the daemon, nor the other way round. Both ends are set here,
           because Android does not let the app do it. */
        struct timeval limit = {.tv_sec = WRITE_TIMEOUT_MS / 1000};
        for (int i = 0; i < 2; i++)
            setsockopt(pair[i], SOL_SOCKET, SO_SNDTIMEO, &limit, sizeof limit);
        call_input_t input = {&home, pair[1]};
        started =
            job_start(&jobs[JOB_CALL], do_call, &input, pair[1], now_ms() + COURIER_TIMEOUT_MS);
        close(pair[1]);
        offered = pair[0];
        if (!started) close(pair[0]);
    }
    if (!started) offered = -1; /* the loop sees that no call is going on */
}

static void op_hold(void *context, bool on) {
    (void)context;
    if (!on)
        job_kill(&jobs[JOB_HOLD]);
    else if (jobs[JOB_HOLD].pid)
        jobs[JOB_HOLD].ends_at = now_ms() + COURIER_HOLD_MS;
    else
        job_start(&jobs[JOB_HOLD], do_hold, &home, -1, now_ms() + COURIER_HOLD_MS);
}

static void op_buzz(void *context) {
    (void)context;
    job_kill(&jobs[JOB_BUZZ]);
    job_start(&jobs[JOB_BUZZ], do_buzz, NULL, -1, now_ms() + 5000);
}

static void op_run(void *context, bool hide, const char *package) {
    (void)context;
    if (terminated) return; /* nobody would wait for it */
    command_input_t input = {.hide = hide, .mode = core.mode};
    strcpy(input.package, package);
    /* When it cannot start, the loop sees a command that runs without a job. */
    job_start(&jobs[JOB_COMMAND], do_command, &input, -1, now_ms() + PM_TIMEOUT_MS);
}

static void op_grab(void *context, bool on) {
    (void)context;
    keys_grab(&keys, on);
    if (!on) guard_stop();
}

static bool op_save(void *context) {
    (void)context;
    return state_save(&core, home.folder);
}

static bool op_forget(void *context, app_list_t *left) {
    (void)context;
    /* Light keeps its list in the same folder, and it is not ours to forget. */
    bool forced = !strcmp(core.bye, BYE_RESET_FORCE);
    return_t with = {.not_back = left};
    if (core.mode == MODE_IS_FULL && !forced && !return_left(MODE_IS_LIGHT, with)) return false;
    home_delete(&home);
    return true;
}

static void op_recovered(void *context) {
    (void)context;
    /* Without the answer the command from a computer must not think that it has one. */
    if (targets_save(&core, home.folder))
        home_recover_done(&home);
    else
        core_log(&core, 'e', LOG_STATE_NOT_SAVED, 0);
}

static void op_leave(void *context, int code) {
    (void)context;
    leaving = true;
    exit_code = code;
}

static const core_ops_t OPS = {
    .send = op_send,
    .hang_up = op_hang_up,
    .call = op_call,
    .hold = op_hold,
    .buzz = op_buzz,
    .run = op_run,
    .grab = op_grab,
    .save = op_save,
    .forget = op_forget,
    .recovered = op_recovered,
    .leave = op_leave,
};

/* ---- the loop ---- */

static void call_ended(call_result_t result) {
    if (result == CALL_OK) {
        session = offered;
        received_size = 0;
    } else if (offered >= 0) {
        close(offered);
    }
    offered = -1;
    core_called(&core, now_ms(), result);
}

/* Without an answer the job was killed, or died, or never started. */
static void job_ended(int which, const job_answer_t *answer) {
    static const job_answer_t none;
    bool answered = answer != NULL;
    if (!answered) answer = &none;
    int64_t now = now_ms();
    if (which == JOB_COMMAND) {
        core_ran(&core, now, answered ? (run_result_t)answer->code : RAN_UNKNOWN, answer->text);
    } else if (which == JOB_CALL) {
        call_ended(answered ? (call_result_t)answer->code : CALL_FAILED);
    } else if (which == JOB_SCREEN && answered && answer->code >= 0) {
        core_screen(&core, now, clock_ms(CLOCK_BOOTTIME), answer->code == 1);
    }
}

static void check_jobs(const struct pollfd *polled, int count) {
    for (int i = 0; i < count; i++) {
        if (!polled[i].revents) continue;
        for (int which = 0; which < JOBS; which++) {
            if (!jobs[which].pid || jobs[which].fd != polled[i].fd) continue;
            job_answer_t answer;
            bool answered = job_end(&jobs[which], &answer);
            job_ended(which, answered ? &answer : NULL);
            break;
        }
    }
    for (int which = 0; which < JOBS; which++) {
        if (!jobs[which].pid || now_ms() < jobs[which].ends_at) continue;
        job_kill(&jobs[which]);
        if (which == JOB_COMMAND) core_log(&core, 'e', LOG_PM_TIMEOUT, 0);
        job_ended(which, NULL);
    }
    /* Jobs that could not even start: the phone is out of processes. */
    if (core.running && !jobs[JOB_COMMAND].pid && !leaving) {
        usleep(100000);
        job_ended(JOB_COMMAND, NULL);
    }
    if (core.session == SESSION_CALLING && !jobs[JOB_CALL].pid) job_ended(JOB_CALL, NULL);
}

static void read_session(void) {
    ssize_t got =
        recv(session, received + received_size, sizeof received - received_size, MSG_DONTWAIT);
    if (got < 0 && (errno == EAGAIN || errno == EINTR)) return;
    if (got <= 0) {
        close_session();
        core_session_lost(&core, now_ms());
        return;
    }
    if (memchr(received + received_size, '\0', (size_t)got)) {
        core_line_broken(&core, now_ms());
        return;
    }
    received_size += (size_t)got;
    size_t start = 0;
    while (session >= 0 && !leaving) {
        char *end = memchr(received + start, '\n', received_size - start);
        if (!end) break;
        *end = '\0';
        char *line = received + start;
        start = (size_t)(end - received) + 1;
        core_line(&core, now_ms(), line);
    }
    if (session < 0) return;
    received_size -= start;
    memmove(received, received + start, received_size);
    if (received_size == sizeof received) core_line_broken(&core, now_ms());
}

static void read_keys(int fd) {
    key_event_t event;
    for (;;) {
        keys_read_t result = keys_read(&keys, fd, &event);
        if (result == KEYS_EVENT) {
            core_key(&core, event.ms, event.key, event.down);
            continue;
        }
        if (result == KEYS_LOST) {
            core_keys_lost(&core);
            core_keys_present(&core, keys.count > 0);
            return;
        }
        /* Nothing of interest, or nothing more. */
        struct pollfd more = {.fd = fd, .events = POLLIN};
        if (poll(&more, 1, 0) != 1 || !(more.revents & POLLIN)) return;
    }
}

/* The time of the next look also counts while the phone sleeps: after that the screen is probably
   on, and the sooner we look, the less anybody sees. */
static void check_screen(int64_t now, int64_t boottime, int64_t *next_look) {
    if (!core_wants_screen(&core)) {
        *next_look = 0;
        return;
    }
    if (boottime < *next_look) return;
    int screen = screen_from_property();
    if (screen >= 0)
        core_screen(&core, now, boottime, screen == 1);
    else if (!jobs[JOB_SCREEN].pid)
        job_start(&jobs[JOB_SCREEN], do_screen, NULL, -1, now + PM_TIMEOUT_MS);
    *next_look = boottime + (screen >= 0 ? SCREEN_CHECK_MS : SCREEN_DUMP_MS);
}

/* No keys in our hands without somebody who would take them away from a daemon that hangs. */
static void check_grab(void) {
    if (!keys.grab_wanted) return;
    bool failed_before = keys.grab_failed;
    if (guard_feed(GRAB_WATCHDOG_S)) {
        keys_settle(&keys);
    } else {
        keys_grab(&keys, false);
        keys.grab_wanted = keys.grab_failed = true;
    }
    if (keys.grab_failed && !failed_before) core_log(&core, 'e', LOG_GRAB_FAILED, errno);
}

static bool grab_pending(void) {
    for (int i = 0; i < keys.count; i++)
        if (keys.grab_wanted && !keys.devices[i].grabbed) return true;
    return false;
}

static void read_signals(int signals) {
    struct signalfd_siginfo info;
    while (read(signals, &info, sizeof info) == (ssize_t)sizeof info) {
        if (info.ssi_signo == SIGTERM) terminated = true;
        /* On a full disk there is no file, so the signal itself says it. */
        bool recover = info.ssi_code == SI_QUEUE && info.ssi_int == WAKE_TO_RECOVER;
        if (info.ssi_signo == SIGNAL_WAKE)
            core_wake(&core, now_ms(), recover || home_recover_wanted(&home));
    }
}

static int until(int64_t at, int64_t now, int wait) {
    if (at < 0) return wait;
    int64_t left = at > now ? at - now : 0;
    return wait < 0 || left < wait ? (int)(left < 1000000 ? left : 1000000) : wait;
}

static void loop(int signals) {
    int64_t next_look = 0;
    while (!leaving && !terminated) {
        int64_t next = core_tick(&core, now_ms());
        /* A tick may start a job or end the work. */
        if (leaving) break;
        check_grab();
        int64_t now = now_ms();
        int64_t boottime = clock_ms(CLOCK_BOOTTIME);
        check_screen(now, boottime, &next_look);

        struct pollfd polled[KEYS_DEVICES + JOBS + 4];
        int count = 0;
        polled[count++] = (struct pollfd){.fd = signals, .events = POLLIN};
        polled[count++] = (struct pollfd){.fd = session, .events = POLLIN}; /* -1 is skipped */
        polled[count++] = (struct pollfd){.fd = guard_fd()}; /* its end wakes us for check_grab */
        int keys_from = count;
        count += keys_poll(&keys, polled + count);
        int jobs_from = count;
        int wait = until(next, now, -1);
        for (int i = 0; i < JOBS; i++) {
            if (!jobs[i].pid) continue;
            polled[count++] = (struct pollfd){.fd = jobs[i].fd, .events = POLLIN};
            wait = until(jobs[i].ends_at, now, wait);
        }
        bool unstarted = (core.running && !jobs[JOB_COMMAND].pid) ||
                         (core.session == SESSION_CALLING && !jobs[JOB_CALL].pid);
        if (unstarted) wait = 0;
        if (core_wants_screen(&core)) wait = until(next_look, boottime, wait);
        if (grab_pending()) wait = until(now + GRAB_CHECK_MS, now, wait);

        if (poll(polled, (nfds_t)count, wait) < 0) {
            if (errno != EINTR) break;
            continue;
        }
        if (polled[0].revents) read_signals(signals);
        /* Keys first: everything else can wait. */
        for (int i = keys_from; i < jobs_from; i++) {
            if (!polled[i].revents) continue;
            if (polled[i].fd == keys.watch) {
                if (keys_rescan(&keys)) core_keys_lost(&core);
                core_keys_present(&core, keys.count > 0);
            } else {
                read_keys(polled[i].fd);
            }
        }
        if (polled[1].revents && polled[1].fd == session && session >= 0) read_session();
        check_jobs(polled + jobs_from, count - jobs_from);
    }
}

/* Android encrypts the apps' data until the first unlock, so Lockem cannot answer before it. */
static void wait_for_user(int signals) {
    while (!user_unlocked() && !terminated) {
        struct pollfd polled = {.fd = signals, .events = POLLIN};
        struct signalfd_siginfo info;
        if (poll(&polled, 1, USER_CHECK_MS) == 1 &&
            read(signals, &info, sizeof info) == (ssize_t)sizeof info && info.ssi_signo == SIGTERM)
            terminated = true;
    }
}

static void random_name(char out[PROTO_DAEMON_MAX]) {
    unsigned char bytes[(PROTO_DAEMON_MAX - 1) / 2];
    arc4random_buf(bytes, sizeof bytes);
    for (size_t i = 0; i < sizeof bytes; i++) sprintf(out + 2 * i, "%02x", bytes[i]);
}

static void read_boot_id(char *out, size_t size) {
    int fd = open("/proc/sys/kernel/random/boot_id", O_RDONLY | O_CLOEXEC);
    ssize_t got = fd < 0 ? 0 : read(fd, out, size - 1);
    if (fd >= 0) close(fd);
    out[got > 0 ? got : 0] = '\0';
    out[strcspn(out, "\n")] = '\0';
}

static bool load_state(void) {
    if (core.mode == MODE_IS_FULL) return true;
    state_result_t result = state_load(&core, home.folder);
    if (result == STATE_OLD || result == STATE_DAMAGED)
        core_log(&core, 'e', LOG_STATE_DAMAGED, (int)result);
    /* Lockem itself may be hidden too. Once in view, it sends its own list. */
    core.damaged = result == STATE_DAMAGED;
    if (core.damaged) apps_add(&core.held, home.package);
    /* Another installation of the same Lockem starts with its own settings. What the previous one
       has hidden still has to come back. */
    if (core.mode == MODE_IS_ROOT && home.installed && core.installed != home.installed) {
        if (core.installed) {
            core.config = (config_t){.lock_text = "-", .unlock_text = "-"};
            core.target = core.held.count ? LISTEN_UNLOCK : LISTEN_NONE;
        }
        core.installed = home.installed;
    }
    return result != STATE_REFUSED;
}

/* Runs as the daemon until it has to end. */
static int serve(run_mode_t mode, const char *start, int signals) {
    char name[PROTO_DAEMON_MAX];
    random_name(name);
    core_init(&core, &OPS, NULL, mode, start, home.package, LOCKEM_VERSION_CODE, name);
    if (!load_state()) return EXIT_FAILED;
    if (mode == MODE_IS_ROOT) wait_for_user(signals);
    if (!terminated) {
        keys_open(&keys);
        core_start(&core, now_ms(), keys.count > 0);
        if (mode == MODE_IS_ROOT) {
            char boot_id[40];
            read_boot_id(boot_id, sizeof boot_id);
            core_boot_window(&core, now_ms(), boot_id, keys_down(&keys, COMBO_KEY_VOLUMEDOWN));
        }
        if (!strcmp(start, START_COMPUTER) || home_recover_wanted(&home))
            core_wake(&core, now_ms(), true);
        loop(signals);
    }
    /* Keys first. Then the command that runs: if it is cut off, nobody knows what it has done. */
    keys_grab(&keys, false);
    guard_stop();
    if (jobs[JOB_COMMAND].pid) {
        int64_t left = jobs[JOB_COMMAND].ends_at - now_ms();
        struct pollfd polled = {.fd = jobs[JOB_COMMAND].fd, .events = POLLIN};
        if (left > 0 && poll(&polled, 1, (int)left) == 1) {
            job_answer_t answer;
            bool answered = job_end(&jobs[JOB_COMMAND], &answer);
            leaving = true;
            job_ended(JOB_COMMAND, answered ? &answer : NULL);
        }
    }
    for (int i = 0; i < JOBS; i++) job_kill(&jobs[i]);
    close_session();
    return exit_code;
}

/* ---- starting ---- */

static int say_untrusted(void) {
    fprintf(stderr, "this Lockem is not trusted: set up the access again\n");
    return EXIT_UNTRUSTED;
}

/* Waits for the lock while the daemon that has it ends. */
static int lock_within(int64_t ms) {
    owner_t owner;
    for (int64_t end = now_ms() + ms;;) {
        int lock = home_lock(&home, &owner);
        if (lock >= 0 || now_ms() >= end) return lock;
        usleep(20000);
    }
}

/* The lock, or -1 and the daemon that has it, or -1 and no daemon: then something is wrong. The
   file may still name a dead one: then a command of it still runs, or the next one has not signed
   yet. One of a later version, whose mode we do not know, is waited for and never ended. */
static int lock_or_owner(owner_t *owner) {
    for (int64_t end = now_ms() + PM_TIMEOUT_MS;;) {
        int lock = home_lock(&home, owner);
        if (lock >= 0 || (owner->known && home_is_daemon(&home, owner->pid))) return lock;
        owner->pid = 0;
        if (now_ms() >= end || home_is_deleted(&home)) return -1;
        usleep(20000);
    }
}

/* Ends that daemon and takes its place, or returns -1. */
static int replace_owner(const owner_t *owner) {
    kill(owner->pid, SIGTERM);
    int lock = lock_within(TERM_TIMEOUT_MS);
    if (lock >= 0) return lock;
    /* The whole group: its commands are in it, and they would finish behind our back. */
    if (home_is_daemon(&home, owner->pid)) kill(-owner->pid, SIGKILL);
    return lock_within(5000);
}

/* True when the daemon of another mode still has something to return or to tell. */
static bool has_work(run_mode_t mode) {
    static core_t other;
    if (mode == MODE_IS_FULL) return false;
    other.mode = mode;
    state_result_t result = state_load(&other, home.folder);
    return result == STATE_DAMAGED || result == STATE_REFUSED || other.held.count ||
           other.alone.active;
}

/* The lock after the daemon that has it, or -1. */
static int take_lock(void) {
    owner_t owner;
    int lock = lock_or_owner(&owner);
    return lock < 0 && owner.pid ? replace_owner(&owner) : lock;
}

/* Returns the lock, or -1 when another daemon goes on and was told to connect. -2: failed. */
static int become_the_only_one(run_mode_t mode, const char *start, bool replace) {
    owner_t owner;
    int lock = lock_or_owner(&owner);
    if (lock >= 0) return lock;
    if (!owner.pid) return -2;
    bool stays = owner.mode == mode ? !replace && owner.version == LOCKEM_VERSION_CODE &&
                                          !home_is_outdated(owner.pid)
                                    : has_work(owner.mode);
    if (!stays) return (lock = replace_owner(&owner)) >= 0 ? lock : -2;
    union sigval why = {.sival_int = strcmp(start, START_COMPUTER) ? 0 : WAKE_TO_RECOVER};
    return sigqueue(owner.pid, SIGNAL_WAKE, why) ? -2 : -1;
}

/* Returns what is left without a daemon. Nobody else may do it at the same time, so any other one
   ends first, also the one of full: it shares the folder of light. */
static int return_saved(run_mode_t mode, FILE *more, bool forget) {
    bool no_files = home.folder < 0;
    if (no_files && !more) return EXIT_STARTED;
    int lock = no_files ? -1 : take_lock();
    if (!no_files && lock < 0) {
        fprintf(stderr, "another daemon does not end\n");
        return EXIT_FAILED;
    }
    bool all = return_left(mode == MODE_IS_FULL ? MODE_IS_LIGHT : mode, (return_t){.more = more});
    if (all && forget) home_delete(&home);
    if (lock >= 0) close(lock);
    return all ? EXIT_STARTED : EXIT_NOT_ALL;
}

static void close_everything(int keep) {
    int null = open("/dev/null", O_RDWR);
    for (int fd = 0; fd < 3 && null >= 0; fd++) dup2(null, fd);
    for (int fd = 3; fd < 1024; fd++)
        if (fd != keep && fd != home.folder && fd != home.parent) close(fd);
}

static _Noreturn void run_detached(run_mode_t mode, const char *start, bool replace, int ready,
                                   const home_t *found) {
    setsid();
    signal(SIGHUP, SIG_IGN);
    signal(SIGPIPE, SIG_IGN);
    close_everything(ready);
    sigset_t set;
    sigemptyset(&set);
    sigaddset(&set, SIGTERM);
    sigaddset(&set, SIGNAL_WAKE);
    sigprocmask(SIG_BLOCK, &set, NULL);
    int signals = signalfd(-1, &set, SFD_NONBLOCK | SFD_CLOEXEC);

    int lock = signals < 0 ? -2 : become_the_only_one(mode, start, replace);
    if (lock >= 0) home_lock_sign(lock, LOCKEM_VERSION_CODE, mode);
    if (lock >= 0 && !home_renew(&home, found)) lock = -2;
    unsigned char code = lock == -2 ? EXIT_FAILED : EXIT_STARTED;
    /* The starter waits for this byte, so the daemon is already on its own when the shell ends. */
    ssize_t told = write(ready, &code, 1);
    (void)told;
    close(ready);
    _exit(lock >= 0 ? serve(mode, start, signals) : code);
}

static int detach(run_mode_t mode, const char *start, bool replace, const home_t *found) {
    int ready[2];
    unsigned char code = EXIT_FAILED;
    if (pipe2(ready, O_CLOEXEC)) return EXIT_FAILED;
    pid_t pid = fork();
    if (pid < 0) return EXIT_FAILED;
    if (pid == 0) run_detached(mode, start, replace, ready[1], found);
    close(ready[1]);
    ssize_t got;
    do got = read(ready[0], &code, 1);
    while (got < 0 && errno == EINTR);
    if (got != 1) return EXIT_FAILED;
    return code;
}

/* *runs: false when no daemon was needed or possible. */
static int start_daemon(run_mode_t mode, const char *start, bool replace, bool *runs) {
    home_t found;
    call_result_t result = home_verify(&home, &found);
    *runs = result != CALL_UNTRUSTED && result != CALL_GONE;
    /* No answer is not a wrong answer: the daemon asks again before every call. */
    if (*runs) return detach(mode, start, replace, &found);
    int code = return_saved(mode, NULL, result == CALL_GONE);
    return result == CALL_UNTRUSTED ? say_untrusted() : code;
}

/* ---- trust ---- */

static int trust(bool forget_unknown) {
    home_t found;
    if (!home_identify(&home, &found)) {
        fprintf(stderr, "cannot confirm this Lockem\n");
        return EXIT_FAILED;
    }
    int lock = home_make(&home) ? take_lock() : -1;
    if (lock < 0) {
        fprintf(stderr, "cannot write to %s\n", home.path);
        return EXIT_FAILED;
    }
    /* What the one we trusted before has hidden. Only then the next one. */
    run_mode_t mode = home.root ? MODE_IS_ROOT : MODE_IS_LIGHT;
    int code = EXIT_STARTED;
    if (!return_left(mode, (return_t){.forget_unknown = forget_unknown})) {
        fprintf(stderr, "not every app came back, so nothing has changed\n");
        code = EXIT_NOT_ALL;
    } else if (!home_trust(&home, &found)) {
        fprintf(stderr, "cannot copy this Lockem\n");
        code = EXIT_FAILED;
    }
    close(lock);
    return code;
}

/* ---- the command from a computer ---- */

static void add_list(app_list_t *to, const app_list_t *from) {
    for (int i = 0; i < from->count; i++) apps_add(to, from->names[i]);
}

/* True when Android shows every app. */
static bool all_in_view(app_list_t *apps) {
    int left = 0;
    for (int i = 0; i < apps->count; i++) {
        app_state_t state = app_state(apps->names[i]);
        if (state == APP_VISIBLE || state == APP_GONE) continue;
        if (left != i) strcpy(apps->names[left], apps->names[i]);
        left++;
    }
    apps->count = left;
    return left == 0;
}

/* The last list that the daemon got. */
static void read_copy(run_mode_t mode, app_list_t *wanted, list_source_t *from) {
    static core_t copy;
    copy.mode = mode;
    state_load(&copy, home.folder);
    *wanted = copy.held;
    add_list(wanted, &copy.chosen);
    *from = copy.chosen_known ? LIST_COPY : LIST_NONE;
}

static int recover(run_mode_t mode) {
    static app_list_t wanted;
    list_source_t from = LIST_NONE;
    if (home.folder < 0) return say_untrusted();
    bool asked = home_recover_ask(&home);
    bool known = false;
    bool runs;
    int started = start_daemon(mode, START_COMPUTER, false, &runs);
    if (started != EXIT_STARTED || !runs) return started;
    int64_t end = now_ms() + RECOVER_WAIT_MS;
    while (asked && !known && now_ms() < end) {
        known = home_recover_read(&home, &wanted, &from);
        if (!known) usleep(300000);
    }
    if (!known) {
        /* The old list is no proof: Lockem may have a newer one. */
        read_copy(mode, &wanted, &from);
        end = now_ms() + RECOVER_CHECK_MS;
        fprintf(stderr, "Lockem has not said which apps it returns. Maybe the disk is full.\n");
    } else if (from == LIST_COPY)
        fprintf(stderr, "Lockem did not answer. This is its last list, and it may be old.\n");
    if (from == LIST_NONE) {
        if (!wanted.count) {
            fprintf(stderr,
                    "There is no list of hidden apps. Return them in Android settings: Apps, "
                    "then the app, then Enable.\n");
            return EXIT_NO_LIST;
        }
        fprintf(stderr,
                "There is no list of apps. Only those that Lockem has hidden are checked.\n");
    }
    for (;;) {
        if (all_in_view(&wanted)) return known ? EXIT_STARTED : EXIT_NOT_ALL;
        if (now_ms() >= end) break;
        usleep(300000);
    }
    for (int i = 0; i < wanted.count; i++) printf("%s\n", wanted.names[i]);
    return EXIT_NOT_ALL;
}

static int restore(run_mode_t mode) {
    return return_saved(mode, isatty(STDIN_FILENO) ? NULL : stdin, false);
}

static int kick(void) {
    owner_t owner;
    int lock = home.folder < 0 ? -1 : home_lock(&home, &owner);
    if (lock >= 0) close(lock);
    bool runs = home.folder >= 0 && lock < 0 && home_is_daemon(&home, owner.pid);
    return runs && !kill(owner.pid, SIGNAL_WAKE) ? EXIT_STARTED : EXIT_FAILED;
}

/* ---- arguments ---- */

static int usage(void) {
    fprintf(stderr, "usage: trust <package> [forget]\n"
                    "       daemon full|light|root <package> app|boot|computer [replace]\n"
                    "       kick <package>\n"
                    "       recover light|root <package>\n"
                    "       restore light|root <package>\n");
    return EXIT_USAGE;
}

/* Each mode has its own rights, and the files of one are out of reach for the other. */
static bool mode_read(const char *word, run_mode_t *mode) {
    if (!strcmp(word, MODE_FULL))
        *mode = MODE_IS_FULL;
    else if (!strcmp(word, MODE_LIGHT))
        *mode = MODE_IS_LIGHT;
    else if (!strcmp(word, MODE_ROOT))
        *mode = MODE_IS_ROOT;
    else
        return false;
    return getuid() == (*mode == MODE_IS_ROOT ? 0 : SHELL_UID);
}

static const char *start_read(const char *word) {
    static const char *const words[] = {START_APP, START_BOOT, START_COMPUTER};
    for (size_t i = 0; i < sizeof words / sizeof words[0]; i++)
        if (!strcmp(word, words[i])) return words[i];
    return NULL;
}

int main(int argc, char **argv) {
    /* A shell may start us with these closed, and then a file of ours would take their place. */
    while (true) {
        int fd = open("/dev/null", O_RDWR);
        if (fd < 0 || fd > STDERR_FILENO) {
            if (fd >= 0) close(fd);
            break;
        }
    }
    umask(077);
    if (argc < 3) return usage();
    const char *command = argv[1];
    bool has_mode = strcmp(command, "trust") != 0 && strcmp(command, "kick") != 0;
    run_mode_t mode = MODE_IS_LIGHT;
    if (has_mode && (argc < 4 || !mode_read(argv[2], &mode))) return usage();
    const char *package = argv[has_mode ? 3 : 2];
    if (!pkg_valid(package) || (getuid() != 0 && getuid() != SHELL_UID)) return usage();
    home_open(&home, package);
    if (home.refused) {
        fprintf(stderr, "%s has files that are not ours\n", home.path);
        return EXIT_FAILED;
    }

    if (!strcmp(command, "trust") && argc == 3) return trust(false);
    if (!strcmp(command, "trust") && argc == 4 && !strcmp(argv[3], "forget")) return trust(true);
    if (!strcmp(command, "kick") && argc == 3) return kick();
    if (!strcmp(command, "daemon") && (argc == 5 || argc == 6)) {
        const char *start = start_read(argv[4]);
        bool replace = argc == 6 && !strcmp(argv[5], "replace");
        if (!start || (argc == 6 && !replace)) return usage();
        bool runs;
        return start_daemon(mode, start, replace, &runs);
    }
    if (mode == MODE_IS_FULL || argc != 4) return usage();
    if (!strcmp(command, "recover")) return recover(mode);
    if (!strcmp(command, "restore")) return restore(mode);
    return usage();
}
