#ifndef LOCKEM_JOB_H
#define LOCKEM_JOB_H

/* Work that has to wait for Android, in a child process, so that the keys never wait for it. */
#include "core.h"
#include <sys/types.h>

typedef struct {
    int code;
    char text[PROTO_TEXT_MAX];
} job_answer_t;

typedef struct {
    pid_t pid;       /* 0 when there is no job */
    int fd;          /* readable when the job has ended */
    int64_t ends_at; /* then it is killed */
} job_t;

typedef void (*job_work_t)(const void *input, job_answer_t *answer);

/* The child has a copy of `input`. keep_fd: the only descriptor it passes on to programs, or -1. */
bool job_start(job_t *job, job_work_t work, const void *input, int keep_fd, int64_t ends_at);
/* After fd became readable. False when the job died without an answer. */
bool job_end(job_t *job, job_answer_t *answer);
void job_kill(job_t *job);

#endif
