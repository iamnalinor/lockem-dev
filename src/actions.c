#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include "defs.h"
#include "pkgname.h"
#include "notifications.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <stdarg.h>
#include <unistd.h>
#include <sys/wait.h>
#include <sys/stat.h>
#include <time.h>
#include <errno.h>
#include <fcntl.h>
#include <grp.h>
#include <poll.h>

/* Haptic feedback for lock/unlock: a double buzz (two pulses) fired at the start
   of the action so it acknowledges the combo immediately, not after the work.
   80 ms pulses were imperceptible on Pixel-class LRA actuators. */
#define VIBRATE_MS 100    /* length of one pulse */
#define VIBRATE_GAP_MS 60 /* gap between pulses: short, so they read as one double buzz */

int drop_to_shell(void) {
    return setgroups(0, NULL) || setgid(2000) || setuid(2000);
}

static long mono_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec * 1000L + ts.tv_nsec / 1000000L;
}

/* Only notification cleanup may continue after stop. The caller shares its
   absolute deadline across commands, even when the first one times out. */
static int poll_budget(long *deadline, int grace_ms) {
    if (!stop_requested()) return 250;
    if (!deadline) return 0;
    long now = mono_ms();
    if (!*deadline) *deadline = now + grace_ms;
    long left = *deadline - now;
    return left <= 0 ? 0 : left < 250 ? (int)left : 250;
}

/* Keep the event loop interruptible even during a hung binder call or custom command.
   Each child execs timeout as its process group leader. Drain the pipe even when the
   caller only needs a prefix, and only accept output from successful commands. */
static int run_child(const char *cmd, const char *label, char *out, size_t size, int shell_uid,
                     long *stop_deadline_ms, int grace_ms) {
    if (out) out[0] = 0;
    int fd[2];
    if (!poll_budget(stop_deadline_ms, grace_ms) || pipe2(fd, O_CLOEXEC)) return -1;
    pid_t pid = fork();
    if (pid == 0) {
        int nullfd = open("/dev/null", O_RDONLY);
        if (nullfd < 0 || setpgid(0, 0) || dup2(nullfd, STDIN_FILENO) < 0 ||
            dup2(fd[1], STDOUT_FILENO) < 0)
            _exit(127);
        if (nullfd > STDERR_FILENO) close(nullfd);
        if (label) dup2(fd[1], STDERR_FILENO);
#ifdef __ANDROID__
        /* Keep shell commands in our own killable process group (no su relay). */
        if (shell_uid && drop_to_shell()) _exit(127);
#else
        (void)shell_uid;
#endif
        execlp("sh", "sh", "-c", cmd, (char *)NULL);
        _exit(127);
    }
    close(fd[1]);
    if (pid < 0) {
        close(fd[0]);
        return -1;
    }
    setpgid(pid, pid);
    struct pollfd p = {fd[0], POLLIN, 0};
    int status = -1;
    size_t used = 0, pending = 0;
    char line[896]; /* leave room for the label in log_msg */
    int eof = 0;
    for (;;) {
        int budget = poll_budget(stop_deadline_ms, grace_ms);
        if (!budget) break;
        if (eof) {
            pid_t done = waitpid(pid, &status, WNOHANG);
            if (done == pid || (done < 0 && errno != EINTR)) break;
            usleep(1000);
            continue;
        }
        int r = poll(&p, 1, budget);
        if (r == 0 || (r < 0 && errno == EINTR)) continue;
        if (r < 0) break;
        char buf[4096];
        ssize_t n = read(fd[0], buf, sizeof(buf) - 1);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) {
            eof = 1;
            continue;
        }
        buf[n] = 0;
        if (out) {
            size_t take = (size_t)n < size - 1 - used ? (size_t)n : size - 1 - used;
            memcpy(out + used, buf, take);
            used += take;
            out[used] = 0;
        }
        if (label) {
            for (ssize_t i = 0; i < n; i++) {
                if (buf[i] != '\r' && buf[i] != '\n')
                    line[pending++] = buf[i];
                else if (!pending)
                    continue;
                if (pending == sizeof(line) || buf[i] == '\r' || buf[i] == '\n') {
                    log_msg("  %s | %.*s", label, (int)pending, line);
                    pending = 0;
                }
            }
        }
    }
    if (pending) log_msg("  %s | %.*s", label, (int)pending, line);
    close(fd[0]);
    if (!eof || status == -1) {
        kill(-pid, SIGKILL);
        while (waitpid(pid, NULL, 0) < 0 && errno == EINTR) {
        }
        return -1;
    }
    int rc = WIFEXITED(status) ? WEXITSTATUS(status) : -1;
    if (label) log_msg("%s: rc=%d", label, rc);
    return rc;
}

int run_command(const char *cmd, const char *label, char *out, size_t size) {
    return run_child(cmd, label, out, size, 0, NULL, 0);
}

int run_command_cleanup(const char *cmd, char *out, size_t size, long *stop_deadline_ms,
                        int grace_ms) {
    return run_child(cmd, NULL, out, size, 0, stop_deadline_ms, grace_ms);
}

int run_as_shell(const char *cmd, char *out, size_t size) {
    return run_child(cmd, NULL, out, size, 1, NULL, 0);
}

static int run_logged(const char *label, const char *fmt, ...) {
    char cmd[4096] = "exec ";
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(cmd + 5, sizeof(cmd) - 5, fmt, ap);
    va_end(ap);
    return run_command(cmd, label, NULL, 0);
}

static int run_capture(const char *cmd, char *out, size_t size) {
    int rc = run_command(cmd, NULL, out, size);
    size_t n = strlen(out);
    if (rc || !n || n == size - 1) return -1;
    while (n && strchr(" \r\n\t", out[n - 1])) out[--n] = 0;
    return n ? 0 : -1;
}

/* single-quote a string for safe use in `sh -c '<...>'` (' -> '\'') */
static void sh_squote(const char *in, char *out, size_t outsz) {
    size_t o = 0;
    if (o + 1 < outsz) out[o++] = '\'';
    for (const char *p = in; *p; p++) {
        if (*p == '\'') {
            if (o + 4 >= outsz) break;
            out[o++] = '\'';
            out[o++] = '\\';
            out[o++] = '\'';
            out[o++] = '\'';
        } else {
            if (o + 1 >= outsz) break;
            out[o++] = *p;
        }
    }
    if (o + 1 < outsz) out[o++] = '\'';
    out[o < outsz ? o : outsz - 1] = 0;
}

/* Max wall-clock for a user custom command. It runs synchronously on the daemon's
   single-threaded event loop, so a hung command would stall combo detection — `timeout`
   caps that (a timed-out command logs rc=124). Keep custom commands quick. */
#define CUSTOM_CMD_TIMEOUT_SEC 60

/* Run a user-configured custom command as root or dropped to the shell user
   (uid 2000), under a timeout, logging its output. No-op when empty. */
static void run_custom(const char *label, const char *cmd, int as_root) {
    if (!cmd || !cmd[0]) return;
    char q[2100];
    sh_squote(cmd, q, sizeof(q));
    char command[sizeof(q) + 64];
    snprintf(command, sizeof(command), "exec timeout %d sh -c %s", CUSTOM_CMD_TIMEOUT_SEC, q);
    run_child(command, label, NULL, 0, !as_root, NULL, 0);
}

static int valid_devopts(const char *s) {
    return !strcmp(s, "1") || !strcmp(s, "0") || !strcmp(s, "null");
}

static int read_devopts(char prev[32]) {
    FILE *f = fopen(STATE_FILE, "r");
    if (!f) return 0;
    int ok = fscanf(f, "devopts_prev=%31s", prev) == 1 && valid_devopts(prev);
    fclose(f);
    return ok;
}

static int save_devopts_prev(void) {
    char cur[32];
    if (access(STATE_FILE, F_OK) == 0) return read_devopts(cur);
    if (run_capture("exec timeout 15 settings get global development_settings_enabled 2>/dev/null",
                    cur, sizeof(cur)) ||
        !valid_devopts(cur))
        return 0;
    FILE *f = fopen(STATE_FILE ".tmp", "w");
    if (!f) return 0;
    int ok = fprintf(f, "devopts_prev=%s\n", cur) > 0;
    if (fclose(f) || !ok || rename(STATE_FILE ".tmp", STATE_FILE)) {
        remove(STATE_FILE ".tmp");
        return 0;
    }
    return 1;
}

static void restore_devopts(void) {
    if (access(STATE_FILE, F_OK)) return;
    char prev[32];
    if (!read_devopts(prev)) {
        log_msg("FAILED restore devopts: invalid state");
        return;
    }
    int rc =
        !strcmp(prev, "null")
            ? run_logged("restore devopts",
                         "timeout 15 settings delete global development_settings_enabled")
            : run_logged("restore devopts",
                         "timeout 15 settings put global development_settings_enabled %s", prev);
    if (rc || remove(STATE_FILE)) log_msg("FAILED restore devopts: retaining state");
}

static void vibrate_now(void) {
    /* Android's vibrator CLI changed across versions and the right syntax varies by
       device, so try candidates in order and stop at the first that exits 0. `-f`
       forces the pulse past haptic-intensity settings. Each attempt's output + rc is
       logged (via run_logged), and we log which path worked (or that all failed).
       Each call is wrapped in `timeout` so a hung vibrator binary can't hang us.

       Preferred: one waveform (on/off/on as duration-amplitude pairs), so the gap is
       timed by the vibrator itself and the two pulses read as one double buzz. */
    static const char *waveforms[] = {
        "timeout 3 cmd vibrator_manager synced -f waveform -a %d 255 %d 0 %d 255", /* A12+ */
        "timeout 3 cmd vibrator_manager synced waveform -a %d 255 %d 0 %d 255",
        "timeout 3 cmd vibrator waveform -a %d 255 %d 0 %d 255", /* legacy, <=A11 */
        NULL,
    };
    for (int i = 0; waveforms[i]; i++) {
        if (!run_logged("vibrate", waveforms[i], VIBRATE_MS, VIBRATE_GAP_MS, VIBRATE_MS)) {
            log_msg("vibrate: ok via '%s'", waveforms[i]);
            return;
        }
    }

    /* Fallback: two oneshots. `cmd vibrator_manager` blocks until the pulse ends on
       most builds, so time the first call and only sleep what's left of pulse + gap —
       otherwise the gap doubles and the buzzes feel like two separate events. */
    static const char *oneshots[] = {
        "timeout 3 cmd vibrator_manager synced -f oneshot %d", /* A12+, forced */
        "timeout 3 cmd vibrator_manager synced oneshot %d",    /* A12+, if -f rejected */
        "timeout 3 cmd vibrator vibrate %d",                   /* legacy service, <=A11 */
        "timeout 3 cmd vibrator_manager vibrate %d",           /* old form, likely dead */
        NULL,
    };
    for (int i = 0; oneshots[i]; i++) {
        long t0 = mono_ms();
        if (!run_logged("vibrate", oneshots[i], VIBRATE_MS)) {
            long spent = mono_ms() - t0;
            long wait = spent >= VIBRATE_MS ? VIBRATE_GAP_MS : VIBRATE_MS + VIBRATE_GAP_MS - spent;
            usleep(wait * 1000);
            run_logged("vibrate", oneshots[i], VIBRATE_MS);
            log_msg("vibrate: ok via '%s'", oneshots[i]);
            return;
        }
    }
    log_msg("vibrate: all methods failed");
}

/* Fire the buzz in a detached grandchild so it starts the instant the combo matches
   and the lock/unlock work runs in parallel instead of waiting ~0.5 s for it. Double
   fork so init reaps it: the daemon must not ignore SIGCHLD (commands need waitpid).
   Falls back to vibrating inline if fork fails. Two quick combos may overlap two
   buzz children; the vibrator service cancels the older vibration, so that's fine. */
static void buzz(void (*play)(void)) {
    pid_t pid = fork();
    if (pid < 0) {
        play();
        return;
    }
    if (pid == 0) {
        log_no_rotate();
        /* grandchild buzzes; if that fork fails, buzz here (the parent waits) */
        if (fork() <= 0) play();
        _exit(0);
    }
    waitpid(pid, NULL, 0);
}

static void verify_pulse(void) {
    if (run_command("exec timeout 2 cmd vibrator_manager synced -f oneshot 55 2>/dev/null", NULL,
                    NULL, 0) &&
        run_command("exec timeout 2 cmd vibrator_manager synced oneshot 55 2>/dev/null", NULL, NULL,
                    0))
        run_command("exec timeout 2 cmd vibrator vibrate 55 2>/dev/null", NULL, NULL, 0);
}

void verify_buzz(void) {
    buzz(verify_pulse);
}

int screen_awake(void) {
    char power[32768];
    if (run_command("exec timeout 15 dumpsys power 2>/dev/null", NULL, power, sizeof(power)))
        return -1;
    char *p = strstr(power, "mWakefulness=");
    if (!p) return -1;
    p += strlen("mWakefulness=");
    p[strcspn(p, " \r\n\t")] = 0;
    if (!strcmp(p, "Awake")) return 1;
    if (!strcmp(p, "Asleep") || !strcmp(p, "Dozing")) return 0;
    return -1;
}

/* Accept fields in the UserInfo suffix or on separate indented lines. */
static int field_is(const char *line, const char *name, const char *value) {
    size_t n = strlen(name), v = strlen(value);
    for (const char *p = line; *p; p += strcspn(p, " \t")) {
        p += strspn(p, " \t");
        if (strncasecmp(p, name, n)) continue;
        const char *q = p + n;
        q += strspn(q, " \t");
        if (*q != '=' && *q != ':') continue;
        q++;
        q += strspn(q, " \t");
        if (!strncmp(q, value, v) && (!q[v] || q[v] == ' ' || q[v] == '\t')) return 1;
    }
    return 0;
}

/* Only installed Users count. The later user-type catalog also lists PRIVATE. */
static int private_profile(char *dump) {
    int users = 0, id = -1, owner = 0, private_type = 0;
    char *save = NULL;
    for (char *raw = strtok_r(dump, "\r\n", &save); raw; raw = strtok_r(NULL, "\r\n", &save)) {
        char *line = raw + strspn(raw, " \t");
        size_t len = strlen(line);
        while (len && (line[len - 1] == ' ' || line[len - 1] == '\t')) line[--len] = 0;
        if (!len) continue;
        if (!users) {
            users = !strcmp(line, "Users:");
            continue;
        }
        if (line == raw) break;
        if (!strncmp(line, "UserInfo{", 9)) {
            id = -1;
            owner = private_type = 0;
            char *end = strrchr(line, '}');
            size_t digits = strspn(line + 9, "0123456789");
            if (!end || !digits || digits > 9 || line[9] == '0' || line[9 + digits] != ':')
                continue;
            id = atoi(line + 9);
            line = end + 1;
        }
        if (id <= 0) continue;
        owner |= field_is(line, "parentId", "0") || field_is(line, "parent", "0") ||
                 field_is(line, "profileGroupId", "0") || field_is(line, "Profile group", "0");
        private_type |= field_is(line, "type", "android.os.usertype.profile.PRIVATE");
        if (owner && private_type) return id;
    }
    return -1;
}

static void stop_private_space(void) {
    char *dump = malloc(256 * 1024);
    if (!dump) return;
    if (!run_capture("exec timeout 15 dumpsys user 2>/dev/null", dump, 256 * 1024)) {
        int id = private_profile(dump);
        if (id > 0) run_logged("stop private space", "timeout 15 am stop-user -f %d", id);
    } else
        log_msg("WARNING: dumpsys user failed, empty or truncated; skipping Private Space");
    free(dump);
}

static void do_lockdown(void) {
    /* Real user-lockdown: set the strong-auth flag so the next unlock requires
       PIN/pattern and biometrics are blocked (the point of lockdown). This does NOT
       touch the display — the device locks on its own and an already-off screen is
       never woken. The flag clears on the next successful PIN/pattern auth. (No
       `--user 0`: the subcommand ignores it and applies to the lockdown context
       regardless — verified on-device it logged USER_ID -1 with the arg present.) */
    run_logged("lockdown", "timeout 15 cmd lock_settings require-strong-auth "
                           "STRONG_AUTH_REQUIRED_AFTER_USER_LOCKDOWN");
}

static int role_packages(const char *cmd, char *holders) {
    char out[ROLE_LIST_SIZE];
    if (run_capture(cmd, out, sizeof(out))) return 0;
    /* Ignore resolve-activity metadata. Some ROMs separate holders with commas,
       others with newlines. Normalization can only shorten the captured string. */
    char *save = NULL;
    size_t used = 0;
    for (char *name = strtok_r(out, ",\r\n", &save); name; name = strtok_r(NULL, ",\r\n", &save)) {
        name += strspn(name, " \t");
        name[strcspn(name, "/")] = 0;
        size_t n = strlen(name);
        while (n && (name[n - 1] == ' ' || name[n - 1] == '\t')) name[--n] = 0;
        if (!pkg_valid(name) || !strcmp(name, "null") || n >= 160) continue;
        if (used) holders[used++] = ',';
        memcpy(holders + used, name, n);
        used += n;
    }
    holders[used] = 0;
    return used > 0;
}

static void load_roles(roles_t *r) {
    if (!role_packages(
            "exec timeout 15 cmd role get-role-holders --user 0 android.app.role.HOME 2>/dev/null",
            r->home) &&
        !role_packages(
            "exec timeout 15 pm resolve-activity --brief --user 0 -a android.intent.action.MAIN "
            "-c android.intent.category.HOME 2>/dev/null",
            r->home))
        log_msg("WARNING: cannot determine active launcher");
    if (!role_packages(
            "exec timeout 15 settings --user 0 get secure default_input_method 2>/dev/null",
            r->ime))
        log_msg("WARNING: cannot determine active keyboard");
    if (!role_packages("exec timeout 15 cmd role get-role-holders --user 0 android.app.role.DIALER "
                       "2>/dev/null",
                       r->dialer) &&
        !role_packages("exec timeout 15 cmd telecom get-default-dialer 2>/dev/null", r->dialer) &&
        !role_packages("exec timeout 15 telecom get-default-dialer 2>/dev/null", r->dialer))
        log_msg("WARNING: cannot determine default dialer");
}

static int lock_one(const roles_t *roles, const char *pkg) {
    if (!pkg_valid(pkg) || pkg_blocked(pkg) || pkg_critical(pkg, roles)) {
        log_msg("skip invalid or protected pkg: %s", pkg);
        return 0;
    }
    /* DISABLED vs DISABLED_USER for user 0. Some ROMs reject the former. */
    char out[512], cmd[320];
    snprintf(cmd, sizeof(cmd), "exec timeout 15 pm disable %s 2>&1", pkg);
    int rc = run_capture(cmd, out, sizeof(out));
    log_msg("  pm disable %s | %s", pkg, out[0] ? out : "(no output)");
    if (rc || strstr(out, "Shell cannot") || strstr(out, "Exception") || strstr(out, "Error") ||
        strstr(out, "cannot be"))
        rc = run_logged("pm disable-user", "timeout 15 pm disable-user --user 0 %s", pkg);
    int hide = run_logged("pm hide", "timeout 15 pm hide %s", pkg);
    int stop = run_logged("am force-stop", "timeout 15 am force-stop --user 0 %s", pkg);
    log_msg(rc || hide || stop ? "FAILED lock: %s" : "locked: %s", pkg);
    return rc || hide || stop;
}

static int unlock_one(const char *pkg) {
    if (!pkg_valid(pkg)) {
        log_msg("skip invalid pkg name");
        return -1;
    }
    int failed = run_logged("pm unhide", "timeout 15 pm unhide %s", pkg);
    if (run_logged("pm enable --user 0", "timeout 15 pm enable --user 0 %s", pkg))
        failed |= run_logged("pm enable", "timeout 15 pm enable %s", pkg);
    log_msg(failed ? "FAILED unlock: %s" : "unlocked: %s", pkg);
    return failed;
}

int act_lock(const config_t *c) {
    if (c->opt_vibrate) buzz(vibrate_now);
    /* Daemon callers reap any finished delivery first; keep the marker fd open
       through the final stat() so a concurrent unlock cannot recycle its inode. */
    notification_stop(NOTIFY_ALL);
    int fd = open(LOCKED_FILE, O_CREAT | O_WRONLY | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (fd < 0) {
        log_msg("ERROR: cannot persist locked state, skipping lock");
        notifications_cancel(NOTIFY_ALL);
        return -1;
    }
    struct stat created, current;
    int failed = fstat(fd, &created) != 0;
    log_msg("LOCK (%d pkgs)", c->npkgs);
    roles_t roles = {0};
    if (c->npkgs) load_roles(&roles);
    for (int i = 0; i < c->npkgs && !stop_requested(); i++)
        if (lock_one(&roles, c->pkgs[i])) failed = 1;
    if (!stop_requested() && c->opt_disable_devopts) {
        if (save_devopts_prev())
            run_logged("disable devopts",
                       "timeout 15 settings put global development_settings_enabled 0");
        else
            log_msg("FAILED to save devopts: leaving unchanged");
    }
    if (!stop_requested() && c->opt_private_space) stop_private_space();
    if (!stop_requested() && c->opt_lockdown) do_lockdown();
    notifications_cancel(NOTIFY_ALL);
    if (!stop_requested()) run_custom("custom lock cmd", c->lock_cmd, c->lock_cmd_as_root);
    /* A concurrent CLI unlock may have replaced our marker during the lock. */
    if (!failed && (stat(LOCKED_FILE, &current) || current.st_dev != created.st_dev ||
                    current.st_ino != created.st_ino))
        failed = 1;
    close(fd);
    return failed || stop_requested() ? -1 : 0;
}

void act_unlock_emergency(const config_t *c) {
    int failed = 0;
    for (int i = 0; i < c->npkgs && !stop_requested(); i++)
        if (unlock_one(c->pkgs[i])) failed = 1;
    restore_devopts();
    if (!failed && !stop_requested()) {
        remove(LOCKED_FILE);
        remove(UNLOCKING_FILE);
    }
}

void act_unlock(const config_t *c) {
    log_msg("UNLOCK (%d pkgs)", c->npkgs);
    if (c->opt_vibrate) buzz(vibrate_now);
    run_custom("custom unlock cmd", c->unlock_cmd, c->unlock_cmd_as_root);
    act_unlock_emergency(c);
}
