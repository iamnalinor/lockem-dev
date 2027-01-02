/* The real core of the daemon on a computer, for the tests of the app's side: daemon/RigTest.kt.
   A session is a TCP connection instead of a socket pair. Everything that Android would do is asked
   and answered over stdin and stdout, one line at a time. */
#include "core.h"
#include <arpa/inet.h>
#include <errno.h>
#include <poll.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <time.h>
#include <unistd.h>

static core_t core;
static int session = -1;
static int offered = -1;
static bool leaving;
static char received[PROTO_LINE_MAX];
static size_t received_size;

static int64_t now_ms(void) {
    struct timespec time;
    clock_gettime(CLOCK_MONOTONIC, &time);
    return (int64_t)time.tv_sec * 1000 + time.tv_nsec / 1000000;
}

static void close_session(void) {
    if (session >= 0) close(session);
    session = -1;
    received_size = 0;
}

static void op_send(void *context, const char *line) {
    (void)context;
    char out[PROTO_LINE_MAX + 1];
    int size = snprintf(out, sizeof out, "%s\n", line);
    if (session >= 0 && send(session, out, (size_t)size, MSG_NOSIGNAL) != size)
        shutdown(session, SHUT_RDWR);
}

static void op_hang_up(void *context) {
    (void)context;
    close_session();
}

static bool op_forget(void *context, app_list_t *left) {
    (void)context;
    (void)left;
    return true;
}

static void op_nothing(void *context) {
    (void)context;
}

static void op_switch(void *context, bool on) {
    (void)context;
    (void)on;
}

static void op_run(void *context, bool hide, const char *package) {
    (void)context;
    printf("run %s %s\n", hide ? "hide" : "show", package);
}

static bool op_save(void *context) {
    (void)context;
    return true;
}

static void op_leave(void *context, int code) {
    (void)context;
    (void)code;
    leaving = true;
}

static const core_ops_t OPS = {
    .send = op_send,
    .hang_up = op_hang_up,
    .call = op_nothing,
    .hold = op_switch,
    .buzz = op_nothing,
    .run = op_run,
    .grab = op_switch,
    .save = op_save,
    .forget = op_forget,
    .recovered = op_nothing,
    .leave = op_leave,
};

static void read_session(void) {
    while (session >= 0 && !leaving) {
        ssize_t got =
            recv(session, received + received_size, sizeof received - received_size, MSG_DONTWAIT);
        if (got < 0 && errno == EAGAIN) return;
        if (got <= 0) {
            close_session();
            core_session_lost(&core, now_ms());
            return;
        }
        received_size += (size_t)got;
        char *end;
        while (session >= 0 && (end = memchr(received, '\n', received_size))) {
            char line[PROTO_LINE_MAX];
            size_t size = (size_t)(end - received);
            memcpy(line, received, size);
            line[size] = '\0';
            received_size -= size + 1;
            memmove(received, end + 1, received_size);
            core_line(&core, now_ms(), line);
        }
        if (received_size == sizeof received) core_line_broken(&core, now_ms());
    }
}

static void print_apps(const app_list_t *apps) {
    for (int i = 0; i < apps->count; i++) printf(" %s", apps->names[i]);
    printf("\n");
}

static void control(char *line) {
    const char *word = strsep(&line, " ");
    if (!strcmp(word, "call")) {
        if (core.session == SESSION_NONE) core_wake(&core, now_ms(), false);
    } else if (!strcmp(word, "drop")) {
        close_session();
        core_session_lost(&core, now_ms());
    } else if (!strcmp(word, "hold") && line) {
        apps_add(&core.held, line);
    } else if (!strcmp(word, "held")) {
        printf("held");
        print_apps(&core.held);
    } else if (!strcmp(word, "config")) {
        const config_t *config = &core.config;
        if (!config->known) {
            printf("config\n");
            return;
        }
        printf("config %lld %s %s %d %d", (long long)config->revision, config->lock_text,
               config->unlock_text, config->vibrate, (int)config->auto_lock);
        print_apps(&core.chosen);
    } else if (!strcmp(word, "request") && line) {
        bool lock = !strcmp(strsep(&line, " "), "lock");
        printf("request %d\n", core_request(&core, now_ms(), lock, line ? line : ""));
    } else if (!strcmp(word, "ran") && line) {
        const char *result = strsep(&line, " ");
        core_ran(&core, now_ms(),
                 !strcmp(result, RESULT_OK)       ? RAN_OK
                 : !strcmp(result, RESULT_GONE)   ? RAN_GONE
                 : !strcmp(result, RESULT_FAILED) ? RAN_FAILED
                                                  : RAN_UNKNOWN,
                 line ? line : "");
    }
}

static int listen_here(void) {
    struct sockaddr_in address = {.sin_family = AF_INET, .sin_addr.s_addr = htonl(INADDR_LOOPBACK)};
    socklen_t size = sizeof address;
    int fd = socket(AF_INET, SOCK_STREAM, 0);
    if (fd < 0 || bind(fd, (struct sockaddr *)&address, size) || listen(fd, 1) ||
        getsockname(fd, (struct sockaddr *)&address, &size)) {
        perror("listen");
        exit(1);
    }
    printf("port %d\n", ntohs(address.sin_port));
    return fd;
}

int main(void) {
    setvbuf(stdout, NULL, _IOLBF, 0);
    setvbuf(stdin, NULL, _IONBF, 0);
    int server = listen_here();
    core_init(&core, &OPS, NULL, MODE_IS_LIGHT, START_APP, "app.lockem", 7, "00000000000000d1");
    core_start(&core, now_ms(), true);
    while (!leaving) {
        int64_t next = core_tick(&core, now_ms());
        if (offered >= 0 && core.session == SESSION_CALLING) {
            session = offered;
            offered = -1;
            core_called(&core, now_ms(), CALL_OK);
            continue;
        }
        if (leaving) break;
        int64_t left = next < 0 ? -1 : next > now_ms() ? next - now_ms() : 0;
        struct pollfd polled[] = {{.fd = STDIN_FILENO, .events = POLLIN},
                                  {.fd = server, .events = POLLIN},
                                  {.fd = session, .events = POLLIN}};
        if (poll(polled, 3, left < 1000 ? (int)left : 1000) < 0) break;
        if (polled[2].revents) read_session();
        if (polled[1].revents) {
            if (offered >= 0) close(offered);
            offered = accept(server, NULL, NULL);
        }
        if (polled[0].revents) {
            char line[PROTO_LINE_MAX];
            if (!fgets(line, sizeof line, stdin)) break;
            line[strcspn(line, "\n")] = '\0';
            /* What the app sent before this command counts before it. */
            read_session();
            control(line);
        }
    }
    close_session();
    return 0;
}
