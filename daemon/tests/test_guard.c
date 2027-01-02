/* A process that hangs with the keys in its hands is killed, even when it is stopped. */
#include "guard.h"
#include "test.h"
#include <poll.h>
#include <signal.h>
#include <sys/resource.h>
#include <sys/wait.h>
#include <unistd.h>

static int end_of(pid_t pid) {
    int status = 0;
    CHECK(waitpid(pid, &status, 0) == pid);
    return status;
}

static void test_stopped_process_is_killed(void) {
    pid_t pid = fork();
    if (pid == 0) {
        guard_feed(1);
        raise(SIGSTOP);
        _exit(0);
    }
    int status = end_of(pid);
    CHECK(WIFSIGNALED(status) && WTERMSIG(status) == SIGKILL);
}

static void test_living_process_is_left_alone(void) {
    pid_t pid = fork();
    if (pid == 0) {
        for (int i = 0; i < 8; i++) {
            guard_feed(1);
            usleep(200000);
        }
        guard_stop();
        usleep(1200000); /* nobody watches any more */
        _exit(7);
    }
    int status = end_of(pid);
    CHECK(WIFEXITED(status) && WEXITSTATUS(status) == 7);
}

static void test_guard_does_not_keep_open_files(void) {
    int ends[2];
    CHECK(pipe(ends) == 0);
    pid_t pid = fork();
    if (pid == 0) {
        close(ends[0]);
        guard_feed(10);
        kill(getpid(), SIGKILL);
    }
    close(ends[1]);
    char byte;
    CHECK(read(ends[0], &byte, 1) == 0);
    close(ends[0]);
    end_of(pid);
}

/* The caller gives the keys back, so it has to know. */
static void test_loss_of_the_guard_is_seen(void) {
    CHECK(guard_fd() < 0);
    CHECK(guard_feed(10) && guard_feed(10));
    struct pollfd polled = {.fd = guard_fd()};
    CHECK(poll(&polled, 1, 0) == 0);
    FILE *children = fopen("/proc/thread-self/children", "r");
    int guard = 0;
    CHECK(children && fscanf(children, "%d", &guard) == 1);
    if (children) fclose(children);
    CHECK(guard > 1 && kill(guard, SIGKILL) == 0);
    CHECK(poll(&polled, 1, 5000) == 1 && (polled.revents & POLLERR));
    CHECK(!guard_feed(10));
    CHECK(guard_feed(10)); /* another one */
    guard_stop();
}

static void test_no_guard_without_a_pipe(void) {
    struct rlimit before, none;
    CHECK(getrlimit(RLIMIT_NOFILE, &before) == 0);
    none = before;
    none.rlim_cur = 3;
    CHECK(setrlimit(RLIMIT_NOFILE, &none) == 0);
    bool watched = guard_feed(10);
    CHECK(setrlimit(RLIMIT_NOFILE, &before) == 0);
    CHECK(!watched && guard_fd() < 0);
}

int main(void) {
    signal(SIGPIPE, SIG_IGN); /* as the daemon does */
    RUN(test_stopped_process_is_killed);
    RUN(test_living_process_is_left_alone);
    RUN(test_guard_does_not_keep_open_files);
    RUN(test_loss_of_the_guard_is_seen);
    RUN(test_no_guard_without_a_pipe);
    TEST_SUMMARY();
    return TEST_EXIT();
}
