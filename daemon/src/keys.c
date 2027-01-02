#include "keys.h"
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/input.h>
#include <stdio.h>
#include <string.h>
#include <sys/inotify.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#ifndef INPUT_FOLDER /* the tests have a folder of their own */
#define INPUT_FOLDER "/dev/input"
#endif

static const int OUR_KEYS[] = {KEY_VOLUMEDOWN, KEY_VOLUMEUP, KEY_POWER};
enum { OUR_KEYS_COUNT = sizeof OUR_KEYS / sizeof OUR_KEYS[0] };
typedef unsigned char key_bits_t[KEY_MAX / 8 + 1];

static bool has(const key_bits_t bits, int key) {
    return bits[key / 8] >> (key % 8) & 1;
}

static bool is_ours(int key) {
    for (int i = 0; i < OUR_KEYS_COUNT; i++)
        if (OUR_KEYS[i] == key) return true;
    return false;
}

static int known(const keys_t *keys, const char *name) {
    for (int i = 0; i < keys->count; i++)
        if (!strcmp(keys->devices[i].name, name)) return i;
    return -1;
}

static void drop(keys_t *keys, int i) {
    if (i < 0 || i >= keys->count) return;
    close(keys->devices[i].fd); /* gives the device back too */
    keys->devices[i] = keys->devices[--keys->count];
}

static void path_of(const char *name, char path[64]) {
    strcpy(path, INPUT_FOLDER "/");
    strcat(path, name);
}

static bool add(keys_t *keys, const char *name) {
    key_bits_t bits = {0};
    char path[64];
    if (keys->count == KEYS_DEVICES || strlen(name) >= sizeof keys->devices[0].name) return false;
    path_of(name, path);
    int fd = open(path, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) return false; /* no rights yet: an IN_ATTRIB follows */
    bool ours = false;
    struct stat info = {0};
    fstat(fd, &info);
    if (ioctl(fd, EVIOCGBIT(EV_KEY, sizeof bits), bits) >= 0)
        for (int i = 0; i < OUR_KEYS_COUNT; i++) ours |= has(bits, OUR_KEYS[i]);
    if (!ours) {
        close(fd);
        return false;
    }
    int clock = CLOCK_MONOTONIC;
    int i = keys->count++;
    memset(&keys->devices[i], 0, sizeof keys->devices[i]);
    keys->devices[i].fd = fd;
    keys->devices[i].monotonic = ioctl(fd, EVIOCSCLOCKID, &clock) == 0;
    keys->devices[i].device = info.st_dev;
    keys->devices[i].node = info.st_ino;
    strcpy(keys->devices[i].name, name);
    return true;
}

static bool is_same(const keys_t *keys, int i) {
    struct stat info;
    char path[64];
    path_of(keys->devices[i].name, path);
    return stat(path, &info) == 0 && info.st_dev == keys->devices[i].device &&
           info.st_ino == keys->devices[i].node;
}

static bool scan(keys_t *keys) {
    bool changed = false;
    DIR *folder = opendir(INPUT_FOLDER);
    if (!folder) return false;
    for (int i = keys->count - 1; i >= 0; i--) {
        if (is_same(keys, i)) continue;
        drop(keys, i);
        changed = true;
    }
    for (struct dirent *entry; (entry = readdir(folder));)
        if (!strncmp(entry->d_name, "event", 5) && known(keys, entry->d_name) < 0)
            changed |= add(keys, entry->d_name);
    closedir(folder);
    return changed;
}

void keys_open(keys_t *keys) {
    memset(keys, 0, sizeof *keys);
    keys->watch = inotify_init1(IN_NONBLOCK | IN_CLOEXEC);
    /* Before the first look, so nothing is missed in between. */
    if (keys->watch >= 0)
        inotify_add_watch(keys->watch, INPUT_FOLDER, IN_CREATE | IN_ATTRIB | IN_DELETE);
    scan(keys);
}

int keys_poll(const keys_t *keys, struct pollfd *out) {
    int count = 0;
    if (keys->watch >= 0) out[count++] = (struct pollfd){.fd = keys->watch, .events = POLLIN};
    for (int i = 0; i < keys->count; i++)
        out[count++] = (struct pollfd){.fd = keys->devices[i].fd, .events = POLLIN};
    return count;
}

bool keys_rescan(keys_t *keys) {
    char events[4096];
    while (read(keys->watch, events, sizeof events) > 0) {
    }
    return scan(keys);
}

static int64_t clock_ms(void) {
    struct timespec time;
    clock_gettime(CLOCK_MONOTONIC, &time);
    return (int64_t)time.tv_sec * 1000 + time.tv_nsec / 1000000;
}

keys_read_t keys_read(keys_t *keys, int fd, key_event_t *out) {
    int i = 0;
    while (i < keys->count && keys->devices[i].fd != fd) i++;
    if (i == keys->count) return KEYS_NOTHING;
    struct input_event event;
    ssize_t got = read(fd, &event, sizeof event);
    if (got < 0 && (errno == EAGAIN || errno == EINTR)) return KEYS_NOTHING;
    if (got != (ssize_t)sizeof event) { /* unplugged */
        drop(keys, i);
        scan(keys); /* the next one may be there already */
        return KEYS_LOST;
    }
    /* The kernel's buffer was full. Everything up to the next report is a fragment. */
    if (event.type == EV_SYN && event.code == SYN_DROPPED) {
        keys->devices[i].dropped = true;
        return KEYS_LOST;
    }
    if (keys->devices[i].dropped) {
        keys->devices[i].dropped = !(event.type == EV_SYN && event.code == SYN_REPORT);
        return KEYS_NOTHING;
    }
    /* 2 is a repeat of a key that is held. */
    if (event.type != EV_KEY || !is_ours(event.code) || event.value < 0 || event.value > 1)
        return KEYS_NOTHING;
    out->key = event.code;
    out->down = event.value == 1;
    out->ms = keys->devices[i].monotonic
                  ? (int64_t)event.input_event_sec * 1000 + event.input_event_usec / 1000
                  : clock_ms();
    return KEYS_EVENT;
}

bool keys_down(const keys_t *keys, int key) {
    for (int i = 0; i < keys->count; i++) {
        key_bits_t down = {0};
        if (ioctl(keys->devices[i].fd, EVIOCGKEY(sizeof down), down) >= 0 && has(down, key))
            return true;
    }
    return false;
}

/* Any key of the device, also one we do not read: Android would miss its release too. */
static bool released(int fd) {
    static const key_bits_t none;
    key_bits_t down = {0};
    return ioctl(fd, EVIOCGKEY(sizeof down), down) >= 0 && !memcmp(down, none, sizeof down);
}

void keys_grab(keys_t *keys, bool on) {
    keys->grab_wanted = on;
    keys->grab_failed = false;
    if (on) return;
    for (int i = keys->count - 1; i >= 0; i--) {
        if (!keys->devices[i].grabbed) continue;
        keys->devices[i].grabbed = false;
        /* Closing always works. The scan opens the device again. */
        if (ioctl(keys->devices[i].fd, EVIOCGRAB, 0)) drop(keys, i);
    }
    scan(keys);
}

bool keys_settle(keys_t *keys) {
    bool settled = true;
    if (!keys->grab_wanted) return true;
    for (int i = 0; i < keys->count; i++) {
        int fd = keys->devices[i].fd;
        if (keys->devices[i].grabbed) continue;
        if (!released(fd)) {
            settled = false;
            continue;
        }
        if (ioctl(fd, EVIOCGRAB, 1)) {
            keys->grab_failed = true; /* somebody else has it */
            settled = false;
            continue;
        }
        if (released(fd)) {
            keys->devices[i].grabbed = true;
        } else { /* pressed in between */
            ioctl(fd, EVIOCGRAB, 0);
            settled = false;
        }
    }
    return settled;
}
