#include "input.h"
#include <string.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>
#include <fcntl.h>
#include <dirent.h>
#include <poll.h>
#include <errno.h>
#include <time.h>
#include <sys/ioctl.h>
#include <linux/input.h>

#define BITS_PER_LONG (sizeof(long) * 8)
#define NBITS(x) ((((x) - 1) / BITS_PER_LONG) + 1)

static int test_bit(int bit, const unsigned long *arr) {
    return (arr[bit / BITS_PER_LONG] >> (bit % BITS_PER_LONG)) & 1UL;
}

long now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (long)ts.tv_sec * 1000L + ts.tv_nsec / 1000000L;
}

long boottime_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_BOOTTIME, &ts);
    return (long)ts.tv_sec * 1000L + ts.tv_nsec / 1000000L;
}

static int dev_has_our_keys(int fd) {
    unsigned long evbit[NBITS(EV_MAX)];
    memset(evbit, 0, sizeof(evbit));
    if (ioctl(fd, EVIOCGBIT(0, sizeof(evbit)), evbit) < 0) return 0;
    if (!test_bit(EV_KEY, evbit)) return 0;

    unsigned long keybit[NBITS(KEY_MAX)];
    memset(keybit, 0, sizeof(keybit));
    if (ioctl(fd, EVIOCGBIT(EV_KEY, sizeof(keybit)), keybit) < 0) return 0;

    return test_bit(KEY_POWER, keybit) || test_bit(KEY_VOLUMEUP, keybit) ||
           test_bit(KEY_VOLUMEDOWN, keybit);
}

int input_open(input_t *in) {
    memset(in, 0, sizeof(*in));
    DIR *d = opendir("/dev/input");
    if (!d) return -1;
    struct dirent *de;
    while ((de = readdir(d)) && in->nfds < MAX_INPUT_FDS) {
        if (strncmp(de->d_name, "event", 5) != 0) continue;
        char path[300];
        snprintf(path, sizeof(path), "/dev/input/%s", de->d_name);
        int fd = open(path, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
        if (fd < 0) continue;
        if (dev_has_our_keys(fd)) {
            int clock_id = CLOCK_MONOTONIC;
            int i = in->nfds++;
            in->fds[i] = fd;
            in->monotonic[i] = ioctl(fd, EVIOCSCLOCKID, &clock_id) == 0;
        } else {
            close(fd);
        }
    }
    closedir(d);
    return in->nfds;
}

static void remove_device(input_t *in, int i) {
    if (in->grabbed[i]) ioctl(in->fds[i], EVIOCGRAB, 0);
    close(in->fds[i]);
    int last = --in->nfds;
    if (last != i) {
        in->fds[i] = in->fds[last];
        in->monotonic[i] = in->monotonic[last];
        in->dropped[i] = in->dropped[last];
        in->grabbed[i] = in->grabbed[last];
    }
    if (!last) in->retry_at = now_ms() + 1000;
}

void input_close(input_t *in) {
    while (in->nfds) remove_device(in, in->nfds - 1);
}

void input_retry(input_t *in, int grab) {
    if (in->nfds || now_ms() < in->retry_at) return;
    if (input_open(in) <= 0)
        in->retry_at = now_ms() + 1000;
    else if (grab)
        input_grab(in, 1);
}

int input_grab(input_t *in, int grab) {
    int ok = 0;
    for (int i = in->nfds - 1; i >= 0; i--) {
        if (in->grabbed[i] == grab) continue;
        if (ioctl(in->fds[i], EVIOCGRAB, grab) == 0) {
            in->grabbed[i] = grab;
            ok++;
        } else if (!grab) {
            /* Closing is the last resort for a failed release. */
            remove_device(in, i);
        }
    }
    return ok;
}

int input_key_down(input_t *in, int key) {
    unsigned long keys[NBITS(KEY_MAX)];
    for (int i = 0; i < in->nfds; i++) {
        memset(keys, 0, sizeof(keys));
        if (ioctl(in->fds[i], EVIOCGKEY(sizeof(keys)), keys) < 0) continue;
        if (test_bit(key, keys)) return 1;
    }
    return 0;
}

static int is_our_key(int code) {
    return code == KEY_POWER || code == KEY_VOLUMEUP || code == KEY_VOLUMEDOWN;
}

int input_read_event(input_t *in, int i, short revents, rawev_t *out) {
    if (revents & (POLLERR | POLLHUP | POLLNVAL)) {
        remove_device(in, i);
        return INPUT_LOST;
    }
    if (!(revents & POLLIN)) return INPUT_IGNORE;
    struct input_event ev;
    ssize_t n = read(in->fds[i], &ev, sizeof(ev));
    if (n < 0 && (errno == EAGAIN || errno == EINTR)) return INPUT_IGNORE;
    if (n != (ssize_t)sizeof(ev)) {
        remove_device(in, i);
        return INPUT_LOST;
    }
    if (ev.type == EV_SYN && ev.code == SYN_DROPPED) {
        in->dropped[i] = 1;
        return INPUT_LOST;
    }
    if (in->dropped[i]) {
        if (ev.type == EV_SYN && ev.code == SYN_REPORT) in->dropped[i] = 0;
        return INPUT_IGNORE;
    }
    if (ev.type != EV_KEY || !is_our_key(ev.code) || (ev.value != 0 && ev.value != 1))
        return INPUT_IGNORE;
    out->key = ev.code;
    out->dir = ev.value;
    out->t = in->monotonic[i] ? ev.time.tv_sec * 1000L + ev.time.tv_usec / 1000L : now_ms();
    return INPUT_KEY;
}
