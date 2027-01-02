#include "guard.h"
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <sys/wait.h>
#include <unistd.h>

static int alive = -1; /* our end of the pipe */
static pid_t guard;

static _Noreturn void watch(int from, pid_t whom, int seconds) {
    /* A copy of a key device here would keep the keys after its owner is dead. */
    for (int fd = 0; fd < 1024; fd++)
        if (fd != from) close(fd);
    for (;;) {
        struct pollfd polled = {.fd = from, .events = POLLIN};
        int got = poll(&polled, 1, seconds * 1000);
        if (got < 0 && errno == EINTR) continue;
        if (got == 0 && getppid() == whom) kill(whom, SIGKILL);
        char byte[64];
        if (got <= 0 || read(from, byte, sizeof byte) <= 0) _exit(0);
    }
}

bool guard_feed(int seconds) {
    if (alive < 0) {
        int fd[2];
        pid_t whom = getpid();
        if (pipe2(fd, O_CLOEXEC | O_NONBLOCK)) return false;
        guard = fork();
        if (guard == 0) watch(fd[0], whom, seconds);
        close(fd[0]);
        if (guard < 0) {
            close(fd[1]);
            return false;
        }
        alive = fd[1];
    }
    if (write(alive, "", 1) == 1) return true;
    /* It is dead, or it does not read: somebody has stopped it. The next call starts another. */
    guard_stop();
    return false;
}

int guard_fd(void) {
    return alive;
}

void guard_stop(void) {
    if (alive < 0) return;
    close(alive);
    alive = -1;
    kill(guard, SIGKILL);
    while (waitpid(guard, NULL, 0) < 0 && errno == EINTR) {
    }
}
