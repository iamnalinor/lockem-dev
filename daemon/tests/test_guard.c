/* A process that hangs with the keys in its hands is killed, even when it is stopped. */
#include "guard.h"
#include "test.h"
#include <signal.h>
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

int main(void) {
    RUN(test_stopped_process_is_killed);
    RUN(test_living_process_is_left_alone);
    RUN(test_guard_does_not_keep_open_files);
    TEST_SUMMARY();
    return TEST_EXIT();
}
