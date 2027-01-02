#include "job.h"
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/wait.h>
#include <unistd.h>

bool job_start(job_t *job, job_work_t work, const void *input, int keep_fd, int64_t ends_at) {
    int fd[2];
    *job = (job_t){0};
    if (pipe2(fd, O_CLOEXEC)) return false;
    pid_t parent = getpid();
    pid_t pid = fork();
    if (pid == 0) {
        sigset_t none;
        sigemptyset(&none);
        sigprocmask(SIG_SETMASK, &none, NULL);
        signal(SIGPIPE, SIG_DFL);
        if (prctl(PR_SET_PDEATHSIG, SIGKILL) || getppid() != parent) _exit(1);
        if (keep_fd >= 0 && fcntl(keep_fd, F_SETFD, 0)) _exit(1);
        job_answer_t answer = {0};
        work(input, &answer);
        ssize_t written = write(fd[1], &answer, sizeof answer);
        _exit(written == (ssize_t)sizeof answer ? 0 : 1);
    }
    close(fd[1]);
    if (pid < 0) {
        close(fd[0]);
        return false;
    }
    *job = (job_t){.pid = pid, .fd = fd[0], .ends_at = ends_at};
    return true;
}

static void collect(job_t *job) {
    close(job->fd);
    while (waitpid(job->pid, NULL, 0) < 0 && errno == EINTR) {
    }
    *job = (job_t){0};
}

bool job_end(job_t *job, job_answer_t *answer) {
    /* Smaller than PIPE_BUF, so it comes whole or not at all. */
    ssize_t got;
    do got = read(job->fd, answer, sizeof *answer);
    while (got < 0 && errno == EINTR);
    collect(job);
    return got == (ssize_t)sizeof *answer;
}

void job_kill(job_t *job) {
    if (!job->pid) return;
    kill(job->pid, SIGKILL);
    collect(job);
}
