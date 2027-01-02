#include "android.h"
#include "message.h"
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/wait.h>
#include <unistd.h>
#ifdef __ANDROID__
#include <sys/system_properties.h>
#endif

#ifndef SYSTEM_BIN /* the tests have a folder of their own */
#define SYSTEM_BIN "/system/bin"
#endif
static const char CMD[] = SYSTEM_BIN "/cmd";
static const char DUMPSYS[] = SYSTEM_BIN "/dumpsys";
static const char APP_PROCESS[] = SYSTEM_BIN "/app_process";

/* ---- programs ---- */

/* Dies together with the process that waits for it: a killed job leaves no command behind. */
static pid_t start(const char *const *argv, const char *classpath, int *output) {
    int fd[2];
    if (pipe2(fd, O_CLOEXEC)) return -1;
    pid_t parent = getpid();
    pid_t pid = fork();
    if (pid == 0) {
        int null = open("/dev/null", O_RDWR | O_CLOEXEC);
        if (prctl(PR_SET_PDEATHSIG, SIGKILL) || getppid() != parent || null < 0 ||
            dup2(null, STDIN_FILENO) < 0 || dup2(fd[1], STDOUT_FILENO) < 0 ||
            /* The courier's answer is one line, and the runtime writes warnings of its own. */
            dup2(classpath ? null : fd[1], STDERR_FILENO) < 0)
            _exit(127);
        if (classpath && setenv("CLASSPATH", classpath, 1)) _exit(127);
        execv(argv[0], (char *const *)(uintptr_t)argv);
        _exit(127);
    }
    close(fd[1]);
    if (pid < 0) {
        close(fd[0]);
        return -1;
    }
    *output = fd[0];
    return pid;
}

static int finish(pid_t pid) {
    int status;
    while (waitpid(pid, &status, 0) < 0)
        if (errno != EINTR) return -1;
    return WIFEXITED(status) ? WEXITSTATUS(status) : -1;
}

/* Keeps the beginning of the output and reads the rest, so the program never waits for us. */
static int run(const char *const *argv, const char *classpath, char *out, size_t size) {
    int fd;
    size_t used = 0;
    out[0] = '\0';
    pid_t pid = start(argv, classpath, &fd);
    if (pid < 0) return -1;
    for (;;) {
        char buffer[1024];
        ssize_t got = read(fd, buffer, sizeof buffer);
        if (got < 0 && errno == EINTR) continue;
        if (got <= 0) break;
        size_t take = (size_t)got < size - 1 - used ? (size_t)got : size - 1 - used;
        memcpy(out + used, buffer, take);
        used += take;
    }
    out[used] = '\0';
    close(fd);
    return finish(pid);
}

/* ---- apps ---- */

static bool flag_read(const char *line, const char *name, char *value, size_t size) {
    for (const char *at = line; (at = strstr(at, name)); at++) {
        size_t length = strlen(name);
        if ((at != line && at[-1] != ' ') || at[length] != '=') continue;
        size_t count = strcspn(at + length + 1, " \n");
        if (count >= size) return false;
        memcpy(value, at + length + 1, count);
        value[count] = '\0';
        return true;
    }
    return false;
}

app_state_t app_state_read(FILE *in, const char *package) {
    char title[PROTO_PACKAGE_MAX + 32];
    char missing[PROTO_PACKAGE_MAX + 32];
    snprintf(title, sizeof title, "  Package [%s] ", package);
    snprintf(missing, sizeof missing, "Unable to find package: %s\n", package);
    app_state_t state = APP_UNKNOWN;
    bool ours = false;
    bool factory = false; /* an updated system app is listed once more, as it was made */
    char *line = NULL;
    size_t size = 0;
    while (getline(&line, &size, in) > 0) {
        if (state != APP_UNKNOWN) continue; /* the rest, so that dumpsys can end */
        if (strstr(line, missing)) state = APP_GONE;
        if (!strncmp(line, "  Package [", 11)) ours = !strncmp(line, title, strlen(title));
        if (!strncmp(line, "Hidden system packages:", 23)) factory = true;
        if (!ours || factory || strncmp(line, "    User 0: ", 12) != 0) continue;
        char installed[8], hidden[8], enabled[8];
        if (!flag_read(line, "installed", installed, sizeof installed) ||
            !flag_read(line, "hidden", hidden, sizeof hidden) ||
            !flag_read(line, "enabled", enabled, sizeof enabled))
            break;
        /* 0 is the default and 1 is enabled, the rest are kinds of disabled. */
        bool is_enabled = !strcmp(enabled, "0") || !strcmp(enabled, "1");
        bool is_hidden = strcmp(hidden, "false") != 0;
        if (strcmp(installed, "true") != 0)
            state = APP_GONE;
        else if (is_hidden)
            state = is_enabled ? APP_HIDDEN : APP_DISABLED_AND_HIDDEN;
        else
            state = is_enabled ? APP_VISIBLE : APP_DISABLED;
    }
    free(line);
    return state;
}

app_state_t app_state(const char *package) {
    const char *const argv[] = {DUMPSYS, "package", package, NULL};
    int fd;
    pid_t pid = start(argv, NULL, &fd);
    if (pid < 0) return APP_UNKNOWN;
    FILE *in = fdopen(fd, "r");
    app_state_t state = in ? app_state_read(in, package) : APP_UNKNOWN;
    if (in)
        fclose(in);
    else
        close(fd);
    return finish(pid) == 0 ? state : APP_UNKNOWN;
}

/* One command of Android's package manager for the main user. */
static bool package_command(const char *verb, const char *package, char text[PROTO_TEXT_MAX]) {
    const char *const argv[] = {CMD, "package", verb, "--user", "0", package, NULL};
    char out[PROTO_TEXT_MAX];
    bool worked = run(argv, NULL, out, sizeof out) == 0;
    /* The first refusal says the most. */
    if (!worked && !text[0]) text_clean(out, text);
    return worked;
}

run_result_t app_set(run_mode_t mode, bool hide, const char *package, char text[PROTO_TEXT_MAX]) {
    text[0] = '\0';
    bool worked;
    if (mode == MODE_IS_ROOT && hide) {
        /* Some ROMs refuse the first one. Disabled and hidden, the app is not in the settings. */
        worked = package_command("disable", package, text) ||
                 package_command("disable-user", package, text);
        worked = package_command("hide", package, text) && worked;
    } else if (mode == MODE_IS_ROOT) {
        worked = package_command("unhide", package, text);
        worked = package_command("enable", package, text) && worked;
    } else {
        worked = package_command(hide ? "disable-user" : "enable", package, text);
    }
    /* The exit code is not enough: what counts is the state that Android reports. */
    app_state_t state = app_state(package);
    if (state == APP_UNKNOWN) return RAN_UNKNOWN;
    if (state == APP_GONE) return RAN_GONE;
    bool enough = mode == MODE_IS_ROOT ? state == APP_DISABLED_AND_HIDDEN : app_out_of_view(state);
    if (hide ? enough : state == APP_VISIBLE) return RAN_OK;
    /* Android said yes, and yet nothing changed: somebody else may be at work. */
    return worked ? RAN_UNKNOWN : RAN_FAILED;
}

void apps_return(run_mode_t mode, const char *lockem, app_list_t *apps) {
    char text[PROTO_TEXT_MAX];
    int left = 0;
    bool first = apps_have(apps, lockem);
    run_result_t lockem_back = first ? app_set(mode, false, lockem, text) : RAN_OK;
    for (int i = 0; i < apps->count; i++) {
        bool done = first && !strcmp(apps->names[i], lockem);
        run_result_t result = done ? lockem_back : app_set(mode, false, apps->names[i], text);
        if (result == RAN_OK || result == RAN_GONE) continue;
        if (left != i) strcpy(apps->names[left], apps->names[i]);
        left++;
    }
    apps->count = left;
}

/* ---- the phone ---- */

/* Two short pulses, which read as one double buzz. The command differs between versions and
   phones, so the first one that works is used. -f: also in the silent mode. */
void vibrate(void) {
    static const char *const commands[][16] = {
        {CMD, "vibrator_manager", "synced", "-f", "waveform", "-a", "100", "255", "60", "0", "100",
         "255", NULL},
        {CMD, "vibrator_manager", "synced", "waveform", "-a", "100", "255", "60", "0", "100", "255",
         NULL},
        {CMD, "vibrator", "waveform", "-f", "-a", "100", "255", "60", "0", "100", "255", NULL},
        {CMD, "vibrator", "waveform", "-a", "100", "255", "60", "0", "100", "255", NULL},
        {CMD, "vibrator_manager", "synced", "-f", "oneshot", "200", NULL},
        {CMD, "vibrator_manager", "synced", "oneshot", "200", NULL},
        {CMD, "vibrator", "vibrate", "-f", "200", NULL},
        {CMD, "vibrator", "vibrate", "200", NULL},
    };
    char out[256];
    for (size_t i = 0; i < sizeof commands / sizeof commands[0]; i++)
        if (run(commands[i], NULL, out, sizeof out) == 0) return;
}

static bool property(const char *name, char *value) {
#ifdef __ANDROID__
    return __system_property_get(name, value) > 0;
#else
    (void)name;
    (void)value;
    return false;
#endif
}

enum { PROPERTY_SIZE = 92 };

/* Android writes Display.STATE_* there for its own tracing: 1 off, 2 on, 3 and 4 always-on
   display, which is off for a person. */
int screen_from_property(void) {
    char value[PROPERTY_SIZE];
    if (!property("debug.tracing.screen_state", value) || value[1]) return -1;
    return value[0] == '2' ? 1 : value[0] == '1' || value[0] == '3' || value[0] == '4' ? 0 : -1;
}

int screen_from_dump(void) {
    const char *const argv[] = {DUMPSYS, "power", NULL};
    static char out[65536];
    if (run(argv, NULL, out, sizeof out) != 0) return -1;
    const char *found = strstr(out, "mWakefulness=");
    if (!found) return -1;
    found += strlen("mWakefulness=");
    if (!strncmp(found, "Awake", 5)) return 1;
    return !strncmp(found, "Asleep", 6) || !strncmp(found, "Dozing", 6) ? 0 : -1;
}

bool user_unlocked(void) {
    char value[PROPERTY_SIZE];
    return property("sys.user.0.ce_available", value) && !strcmp(value, "true");
}

/* ---- the courier ---- */

enum { COURIER_ARGUMENTS = 4 };

static void courier_argv(const char *const *arguments, const char **argv) {
    *argv++ = APP_PROCESS;
    *argv++ = "/system/bin";
    *argv++ = COURIER_CLASS;
    for (int i = 0; i < COURIER_ARGUMENTS && arguments[i]; i++) *argv++ = arguments[i];
    *argv = NULL;
}

int courier_run(const char *apk, const char *const *arguments, char *out, size_t size) {
    const char *argv[COURIER_ARGUMENTS + 4];
    courier_argv(arguments, argv);
    int code = run(argv, apk, out, size);
    out[strcspn(out, "\n")] = '\0';
    return code;
}
