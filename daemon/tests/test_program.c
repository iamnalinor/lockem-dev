/* The whole program on a computer. Android's commands are this file too, started under their names:
   `world` has a file for every app with what Android knows about it. Every test has a folder and a
   process of its own, and all of them run at once. */
#include "state.h"
#include "test.h"
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdarg.h>
#include <stdlib.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>

#define LOCKEM "app.lockem"
#define HOME ".lockem-" LOCKEM
#define PROGRAM "app/lib/x86_64/liblockemd.so"
#define CERTIFICATE "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
#define DISABLED "3"
#define ENABLED "1"

int lockem_main(int argc, char **argv);

/* ---- files ---- */

static bool exists(const char *path) {
    struct stat info;
    return lstat(path, &info) == 0;
}

static void write_text(const char *path, const char *text) {
    int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0600);
    bool good = fd >= 0 && write(fd, text, strlen(text)) == (ssize_t)strlen(text);
    if (fd >= 0) close(fd);
    if (!good) perror(path);
}

static const char *read_text(const char *path) {
    static char text[1 << 16];
    int fd = open(path, O_RDONLY);
    ssize_t got = fd < 0 ? 0 : read(fd, text, sizeof text - 1);
    if (fd >= 0) close(fd);
    text[got > 0 ? got : 0] = '\0';
    return text;
}

static const char *in_world(const char *name, const char *suffix) {
    static char path[2][512];
    static int next;
    next = !next;
    snprintf(path[next], sizeof path[next], "world/%s%s", name, suffix);
    return path[next];
}

/* ---- Android ---- */

/* cmd package <verb> --user 0 <package> */
static int fake_cmd(int argc, char **argv) {
    if (argc != 6 || strcmp(argv[1], "package") != 0) return 1;
    const char *app = in_world(argv[5], "");
    if (!exists(app)) return 1;
    bool on = !strcmp(argv[2], "enable");
    if (on && exists(in_world(argv[5], ".stuck"))) {
        puts("Shell cannot change component state");
        return 1;
    }
    write_text(app, on ? ENABLED : DISABLED);
    return 0;
}

/* dumpsys package <package> */
static int fake_dumpsys(int argc, char **argv) {
    if (argc != 3) return 1;
    const char *app = in_world(argv[2], "");
    if (!exists(app)) {
        printf("Unable to find package: %s\n", argv[2]);
        return 0;
    }
    printf("Packages:\n  Package [%s] (1):\n    User 0: installed=true hidden=false enabled=%s\n",
           argv[2], read_text(app));
    return 0;
}

static void say(FILE *to, const char *format, ...) __attribute__((format(printf, 2, 3)));
static void say(FILE *to, const char *format, ...) {
    va_list arguments;
    va_start(arguments, format);
    vfprintf(to, format, arguments);
    va_end(arguments);
    fflush(to);
}

/* Lockem itself: says what is in world/says after the greeting and writes down what it hears. To a
   command from a computer it answers with the apps in world/list, if there is one. */
static void fake_lockem(int socket) {
    FILE *in = fdopen(socket, "r"), *out = fdopen(dup(socket), "w");
    FILE *heard = fopen("world/heard", "a");
    if (!in || !out || !heard) return;
    char line[PROTO_LINE_MAX];
    while (fgets(line, sizeof line, in)) {
        char daemon[PROTO_DAEMON_MAX], sequence[16];
        say(heard, "%s", line);
        if (!strncmp(line, "ready ", 6)) say(out, "%s", read_text("world/says"));
        if (!strstr(line, " " CAUSE_COMPUTER) || !exists("world/list")) continue;
        if (sscanf(line, "trigger %16s %15s", daemon, sequence) != 2) continue;
        if (exists("world/no-answer-file")) mkdir(HOME "/targets.new", 0700);
        char list[512];
        snprintf(list, sizeof list, "%s", read_text("world/list"));
        for (char *name = strtok(list, "\n"); name; name = strtok(NULL, "\n"))
            say(out, "held %s\n", name);
        say(out, "ack %s %s\n", daemon, sequence);
        snprintf(list, sizeof list, "%s", read_text("world/list"));
        int id = 0;
        for (char *name = strtok(list, "\n"); name; name = strtok(NULL, "\n"))
            say(out, "show %d %s\n", ++id, name);
        say(out, "arm 1 none\n");
    }
}

/* app_process <folder> <class> <command> <package> ... */
static int fake_courier(int argc, char **argv) {
    if (argc < 5) return 1;
    if (!exists(in_world(LOCKEM, ""))) return 4;
    if (!strcmp(argv[3], "identity"))
        printf(CERTIFICATE " %s\n", read_text("world/installation"));
    else if (exists("world/untrusted"))
        return 3;
    else if (!strcmp(argv[3], "verify"))
        printf("%s\n", read_text("world/installation"));
    else if (!strcmp(argv[3], "attach")) {
        if (!exists("world/says")) return 1;
        if (fork() == 0) {
            setsid();
            int socket = atoi(argv[6]);
            for (int fd = 0; fd < 64; fd++)
                if (fd != socket && fd != STDERR_FILENO) close(fd);
            fake_lockem(socket);
            _exit(0);
        }
    }
    return 0;
}

/* ---- the program ---- */

static pid_t start(const char *input, const char *const *arguments) {
    pid_t pid = fork();
    if (pid) return pid;
    int in = open(input ? input : "/dev/null", O_RDONLY);
    dup2(in, STDIN_FILENO);
    dup2(open("world/printed", O_WRONLY | O_CREAT | O_TRUNC, 0600), STDOUT_FILENO);
    dup2(STDOUT_FILENO, STDERR_FILENO);
    const char *argv[8] = {PROGRAM};
    int count = 1;
    for (; arguments[count - 1]; count++) argv[count] = arguments[count - 1];
    execv(argv[0], (char *const *)(uintptr_t)argv);
    _exit(99);
}

static int end_of(pid_t pid) {
    int status = 0;
    while (waitpid(pid, &status, 0) < 0 && errno == EINTR) {
    }
    return WIFEXITED(status) ? WEXITSTATUS(status) : -1;
}

#define START(input, ...) start(input, (const char *const[]){__VA_ARGS__, NULL})
#define RUN_PROGRAM(...) end_of(START(NULL, __VA_ARGS__))
#define TRUST() RUN_PROGRAM("trust", LOCKEM)
#define STATE HOME "/state"

/* ---- the beginning of every test ---- */

static void install(const char *package, const char *state) {
    write_text(in_world(package, ""), state);
}

static bool visible(const char *package) {
    return !strcmp(read_text(in_world(package, "")), ENABLED);
}

/* A whole file with its last line. */
static void write_state(const char *name, const char *lines) {
    char text[1024];
    int count = 0;
    for (const char *p = lines; *p; p++) count += *p == '\n';
    snprintf(text, sizeof text, "%send %d %08x\n", lines, count,
             (unsigned)crc32_of(lines, strlen(lines)));
    write_text(name, text);
}

/* Lockem is trusted, and two apps are hidden. */
static void prepare(void) {
    CHECK(TRUST() == EXIT_STARTED);
    install("app.a", DISABLED);
    install("app.b", DISABLED);
}

static bool wait_for(const char *path, const char *text) {
    for (int i = 0; i < 1500; i++) {
        if (text ? strstr(read_text(path), text) != NULL : !exists(path)) return true;
        usleep(10000);
    }
    fprintf(stderr, "  %s has no \"%s\": %s\n", path, text ? text : "end", read_text(path));
    return false;
}

/* ---- tests ---- */

static void copy_without_the_last_app_is_completed_by_the_chosen_ones(void) {
    prepare();
    write_state(HOME "/state.old", "held app.a\nlist 2\nchosen app.a\nchosen app.b\n");
    write_text(STATE, "held app.a\nhel");
    CHECK(TRUST() == EXIT_STARTED);
    CHECK(visible("app.a") && visible("app.b"));
    CHECK(!exists(STATE) && !exists(HOME "/state.old"));
}

static void unknown_debt_is_never_forgotten_silently(void) {
    prepare();
    write_state(HOME "/state.old", "held app.a\n");
    write_text(STATE, "held app.a\nhel");
    CHECK(TRUST() == EXIT_NOT_ALL);
    CHECK(visible("app.a") && !visible("app.b"));
    CHECK_STREQ(read_text(STATE), "held app.a\nhel");
    CHECK(exists(HOME "/signer"));
    /* The person has read about it and agrees. */
    CHECK(RUN_PROGRAM("trust", LOCKEM, "forget") == EXIT_STARTED);
    CHECK(!exists(STATE) && exists(HOME "/signer"));
}

static void trust_keeps_what_did_not_come_back(void) {
    prepare();
    write_state(STATE, "held app.a\nheld app.b\nlist 0\n");
    write_text("world/app.a.stuck", "");
    CHECK(TRUST() == EXIT_NOT_ALL);
    CHECK(RUN_PROGRAM("trust", LOCKEM, "forget") == EXIT_NOT_ALL);
    CHECK(!visible("app.a") && visible("app.b"));
    CHECK(strstr(read_text(STATE), "held app.a\n") && !strstr(read_text(STATE), "app.b"));
    unlink("world/app.a.stuck");
    CHECK(TRUST() == EXIT_STARTED);
    CHECK(visible("app.a") && !exists(STATE));
}

static void removed_lockem_leaves_a_record_of_the_rest(void) {
    prepare();
    write_state(STATE, "held app.a\nheld app.b\nlist 0\n");
    write_text("world/app.a.stuck", "");
    unlink(in_world(LOCKEM, ""));
    CHECK(RUN_PROGRAM("daemon", "light", LOCKEM, "app") == EXIT_NOT_ALL);
    CHECK(!visible("app.a") && visible("app.b"));
    CHECK(strstr(read_text(STATE), "held app.a\n") && exists(HOME "/signer"));
    unlink("world/app.a.stuck");
    CHECK(RUN_PROGRAM("daemon", "light", LOCKEM, "app") == EXIT_STARTED);
    CHECK(visible("app.a") && !exists(HOME));
}

static void lockem_of_somebody_else_leaves_a_record_of_the_rest(void) {
    prepare();
    write_state(STATE, "held app.a\nheld app.b\nlist 0\n");
    write_text("world/app.a.stuck", "");
    write_text("world/untrusted", "");
    CHECK(RUN_PROGRAM("daemon", "light", LOCKEM, "app") == EXIT_UNTRUSTED);
    CHECK(!visible("app.a") && visible("app.b"));
    CHECK(strstr(read_text(STATE), "held app.a\n") && exists(HOME "/signer"));
}

static void full_does_not_say_goodbye_while_light_still_owes(void) {
    prepare();
    write_state(STATE, "held app.a\nheld app.b\nlist 0\n");
    write_text("world/app.a.stuck", "");
    write_text("world/says", "hello 1 1\nbye reset\n");
    CHECK(RUN_PROGRAM("daemon", "full", LOCKEM, "app") == EXIT_STARTED);
    CHECK(wait_for("world/heard", "held app.a\nstay 1\n"));
    CHECK(!strstr(read_text("world/heard"), "bye reset"));
    CHECK(visible("app.b") && strstr(read_text(STATE), "held app.a\n"));
    unlink("world/app.a.stuck");
    unlink("world/heard");
    CHECK(RUN_PROGRAM("daemon", "full", LOCKEM, "app", "replace") == EXIT_STARTED);
    CHECK(wait_for("world/heard", "bye reset\n"));
    CHECK(wait_for(HOME, NULL) && visible("app.a"));
}

/* We hold the lock and look like a daemon of a later version, whose mode nobody here knows. */
static void nothing_changes_while_another_one_has_the_lock(void) {
    prepare();
    write_state(STATE, "held app.a\nlist 0\n");
    char before[256], owner[64];
    snprintf(before, sizeof before, "%s", read_text(STATE));
    snprintf(owner, sizeof owner, "%d 1 future\n", (int)getpid());
    write_text(HOME "/lock", owner);
    write_text("world/input", "app.b\n");
    int lock = open(HOME "/lock", O_RDWR | O_CLOEXEC);
    CHECK(flock(lock, LOCK_EX | LOCK_NB) == 0);
    signal(SIGTERM, SIG_IGN);
    pid_t programs[] = {START(NULL, "trust", LOCKEM),
                        START("world/input", "restore", "light", LOCKEM),
                        START(NULL, "daemon", "light", LOCKEM, "app", "replace")};
    for (int i = 0; i < 3; i++) CHECK(end_of(programs[i]) == EXIT_FAILED);
    CHECK_STREQ(read_text(STATE), before);
    CHECK(!visible("app.a") && !visible("app.b") && exists(HOME "/signer"));
    close(lock);
    CHECK(end_of(START("world/input", "restore", "light", LOCKEM)) == EXIT_STARTED);
    CHECK(visible("app.a") && visible("app.b"));
}

static void two_trusts_at_once_leave_whole_files(void) {
    pid_t programs[6];
    for (int i = 0; i < 6; i++) programs[i] = START(NULL, "trust", LOCKEM);
    for (int i = 0; i < 6; i++) CHECK(end_of(programs[i]) == EXIT_STARTED);
    CHECK(!strncmp(read_text(HOME "/signer"), CERTIFICATE "\n/", sizeof CERTIFICATE + 1));
    CHECK_STREQ(read_text(HOME "/courier.apk"), "the courier");
}

static void restore_takes_any_number_of_apps(void) {
    prepare();
    write_state(STATE, "held app.b\nlist 0\n");
    enum { MANY = 3 * PROTO_HELD_LIMIT + 1 };
    char input[2048] = "";
    for (int i = 0; i < MANY; i++) {
        char name[32];
        snprintf(name, sizeof name, "many.app%d", i);
        install(name, DISABLED);
        snprintf(input + strlen(input), sizeof input - strlen(input), "%s\n", name);
    }
    write_text("world/many.app0.stuck", "");
    write_text("world/input", input);
    CHECK(end_of(START("world/input", "restore", "light", LOCKEM)) == EXIT_NOT_ALL);
    CHECK_STREQ(read_text("world/printed"), "many.app0\n");
    CHECK(strstr(read_text(STATE), "held many.app0\n"));
    CHECK(visible("app.b") && !visible("many.app0"));
    for (int i = 1; i < MANY; i++) {
        char name[32];
        snprintf(name, sizeof name, "many.app%d", i);
        CHECK(visible(name));
    }
}

static void recover_believes_only_the_present_list(void) {
    prepare();
    write_state(STATE, "list 1\nchosen app.a\n");
    write_text("world/says", "hello 1 1\narm 1 none\n");
    write_text("world/list", "app.b\n");
    CHECK(RUN_PROGRAM("recover", "light", LOCKEM) == EXIT_STARTED);
    CHECK(visible("app.b") && !visible("app.a"));
    CHECK(!exists(HOME "/targets") && !exists(HOME "/recover"));
}

/* Otherwise the previous list would be checked, where everything is in view. */
static void recover_does_not_succeed_without_the_answer(void) {
    prepare();
    install("app.a", ENABLED);
    write_state(STATE, "list 1\nchosen app.a\n");
    write_text("world/says", "hello 1 1\narm 1 none\n");
    write_text("world/list", "app.b\n");
    write_text("world/app.b.stuck", "");
    write_text("world/no-answer-file", "");
    CHECK(RUN_PROGRAM("recover", "light", LOCKEM) == EXIT_NOT_ALL);
    CHECK(exists(HOME "/recover"));
}

static void recover_works_after_lockem_lost_its_data(void) {
    prepare();
    write_state(STATE, "list 1\nchosen app.a\n");
    write_text("world/says", "bye mode\n");
    CHECK(RUN_PROGRAM("recover", "light", LOCKEM) == EXIT_STARTED);
    CHECK(visible("app.a") && !visible("app.b"));
}

static void recover_without_any_list_says_what_to_do(void) {
    prepare();
    write_text("world/says", "bye mode\n");
    CHECK(RUN_PROGRAM("recover", "light", LOCKEM) == EXIT_NO_LIST);
    CHECK(strstr(read_text("world/printed"), "Android settings"));
}

/* ---- all at once ---- */

#define TEST(name)                                                                                 \
    { #name, name }
static const struct {
    const char *name;
    void (*run)(void);
} TESTS[] = {
    TEST(copy_without_the_last_app_is_completed_by_the_chosen_ones),
    TEST(unknown_debt_is_never_forgotten_silently),
    TEST(trust_keeps_what_did_not_come_back),
    TEST(removed_lockem_leaves_a_record_of_the_rest),
    TEST(lockem_of_somebody_else_leaves_a_record_of_the_rest),
    TEST(full_does_not_say_goodbye_while_light_still_owes),
    TEST(nothing_changes_while_another_one_has_the_lock),
    TEST(two_trusts_at_once_leave_whole_files),
    TEST(restore_takes_any_number_of_apps),
    TEST(recover_believes_only_the_present_list),
    TEST(recover_does_not_succeed_without_the_answer),
    TEST(recover_works_after_lockem_lost_its_data),
    TEST(recover_without_any_list_says_what_to_do),
};
enum { TEST_COUNT = sizeof TESTS / sizeof TESTS[0] };

/* Daemons are in sessions of their own, so they are found by the lock that they signed. */
static void stop_daemon(void) {
    int pid = atoi(read_text(HOME "/lock"));
    if (pid > 1 && pid != getpid()) kill(pid, SIGKILL);
}

static int run_one(const char *root, int i, const char *self) {
    char folder[256];
    snprintf(folder, sizeof folder, "%s/%d", root, i);
    if (mkdir(folder, 0700) || chdir(folder)) return 1;
    for (const char *const *name =
             (const char *const[]){"app", "app/lib", "app/lib/x86_64", "world", "bin", NULL};
         *name; name++)
        mkdir(*name, 0700);
    const char *const links[] = {PROGRAM, "bin/cmd", "bin/dumpsys", "bin/app_process"};
    for (int at = 0; at < 4; at++) CHECK(link(self, links[at]) == 0);
    write_text("app/base.apk", "the courier");
    char installation[512];
    snprintf(installation, sizeof installation, "1 %s/app/base.apk", folder);
    write_text("world/installation", installation);
    install(LOCKEM, ENABLED);
    TESTS[i].run();
    stop_daemon();
    return TEST_EXIT();
}

int main(int argc, char **argv) {
    const char *name = strrchr(argv[0], '/');
    name = name ? name + 1 : argv[0];
    if (!strcmp(name, "cmd")) return fake_cmd(argc, argv);
    if (!strcmp(name, "dumpsys")) return fake_dumpsys(argc, argv);
    if (!strcmp(name, "app_process")) return fake_courier(argc, argv);
    if (argc > 1) return lockem_main(argc, argv);

    char root[] = "/tmp/lockem-program-XXXXXX", self[64];
    /* Root has files of its own and may do more than shell. */
    char command[1024];
    CHECK(mkdtemp(root) != NULL);
    snprintf(self, sizeof self, "%s/self", root);
    snprintf(command, sizeof command, "cp /proc/%d/exe %s && chmod 755 %s", (int)getpid(), self,
             self);
    CHECK(system(command) == 0);
    if (!getuid()) {
        CHECK(chown(root, 2000, 2000) == 0 && chown(self, 2000, 2000) == 0);
        CHECK(setgid(2000) == 0 && setuid(2000) == 0);
    }
    pid_t pids[TEST_COUNT];
    for (int i = 0; i < TEST_COUNT; i++) {
        pids[i] = fork();
        if (pids[i] == 0) _exit(run_one(root, i, self));
    }
    for (int i = 0; i < TEST_COUNT; i++) {
        int code = end_of(pids[i]);
        fprintf(stderr, "- %s: %s\n", TESTS[i].name, code ? "FAILED" : "ok");
        CHECK(code == 0);
    }
    snprintf(command, sizeof command, "rm -rf %s", root);
    CHECK(system(command) == 0);
    TEST_SUMMARY();
    return TEST_EXIT();
}
