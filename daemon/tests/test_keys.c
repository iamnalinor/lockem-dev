/* Keys with pipes instead of devices and a pretend ioctl. Real devices are tested on an emulator.
 */
#include "keys.h"
#include "test.h"
#include <errno.h>
#include <fcntl.h>
#include <linux/input.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <unistd.h>

enum { DEVICES = 2, MOST_FDS = 64 };

static struct {
    int held;       /* the key that is down, 0 when none */
    int held_later; /* goes down at the moment of the grab */
    bool taken;     /* by another program */
    bool grabbed;
    int grabs;
} devices[MOST_FDS];

int __real_ioctl(int fd, unsigned long request, ...);
int __wrap_ioctl(int fd, unsigned long request, ...);

int __wrap_ioctl(int fd, unsigned long request, ...) {
    va_list arguments;
    va_start(arguments, request);
    void *argument = va_arg(arguments, void *);
    va_end(arguments);
    if (request == EVIOCGRAB) {
        if (!argument) {
            devices[fd].grabbed = false;
            return 0;
        }
        if (devices[fd].taken) {
            errno = EBUSY;
            return -1;
        }
        devices[fd].grabbed = true;
        devices[fd].grabs++;
        if (devices[fd].held_later) devices[fd].held = devices[fd].held_later;
        return 0;
    }
    if (_IOC_NR(request) == _IOC_NR(EVIOCGKEY(0))) {
        unsigned char *bits = argument;
        memset(bits, 0, _IOC_SIZE(request));
        int key = devices[fd].held;
        if (key) bits[key / 8] = (unsigned char)(1 << (key % 8));
        return 0;
    }
    if (_IOC_NR(request) == _IOC_NR(EVIOCGBIT(EV_KEY, 0))) {
        unsigned char *bits = argument;
        memset(bits, 0, _IOC_SIZE(request));
        bits[KEY_POWER / 8] = (unsigned char)(1 << (KEY_POWER % 8));
        return 0;
    }
    return __real_ioctl(fd, request, argument);
}

static keys_t keys;
static int ends[DEVICES];

static void make_node(const char *name) {
    int fd = open(name, O_CREAT | O_EXCL | O_WRONLY, 0600);
    CHECK(fd >= 0 && close(fd) == 0);
}

/* A device that left and came back between two looks has the same name, and is not the same. */
static void test_replaced_device_is_opened_again(void) {
    char folder[] = "/tmp/lockem-keys-XXXXXX", before[128], after[128];
    CHECK(mkdtemp(folder) && chdir(folder) == 0 && mkdir("input", 0700) == 0);
    make_node("input/event3");
    keys_open(&keys);
    CHECK(keys.count == 1 && !keys_rescan(&keys));
    make_node("next"); /* first, so that it gets another number */
    CHECK(rename("next", "input/event3") == 0);
    CHECK(keys_rescan(&keys) && keys.count == 1);
    snprintf(before, sizeof before, "/proc/self/fd/%d", keys.devices[0].fd);
    ssize_t size = readlink(before, after, sizeof after - 1);
    after[size > 0 ? size : 0] = '\0';
    CHECK(strstr(after, "/input/event3") && !strstr(after, "deleted"));
    CHECK(unlink("input/event3") == 0);
    CHECK(keys_rescan(&keys) && !keys.count);
    close(keys.watch);
    CHECK(rmdir("input") == 0 && chdir("/") == 0 && rmdir(folder) == 0);
}

static void plug(void) {
    memset(&keys, 0, sizeof keys);
    memset(devices, 0, sizeof devices);
    keys.watch = -1;
    for (int i = 0; i < DEVICES; i++) {
        int fd[2];
        if (pipe2(fd, O_NONBLOCK)) return;
        keys.devices[i].fd = fd[0];
        keys.devices[i].monotonic = true;
        ends[i] = fd[1];
        keys.count++;
    }
}

static void unplug(void) {
    for (int i = 0; i < DEVICES; i++) close(ends[i]);
    while (keys.count) close(keys.devices[--keys.count].fd);
}

static void emit(int type, int code, int value) {
    struct input_event event = {.type = (unsigned short)type, .code = (unsigned short)code};
    event.value = value;
    event.input_event_sec = 5;
    event.input_event_usec = 123999;
    CHECK(write(ends[0], &event, sizeof event) == (ssize_t)sizeof event);
}

static void test_our_keys_are_read(void) {
    plug();
    key_event_t event = {0};
    int fd = keys.devices[0].fd;
    emit(EV_KEY, KEY_VOLUMEUP, 1);
    CHECK(keys_read(&keys, fd, &event) == KEYS_EVENT);
    CHECK(event.key == KEY_VOLUMEUP && event.down && event.ms == 5123);
    emit(EV_KEY, KEY_VOLUMEUP, 2);
    CHECK(keys_read(&keys, fd, &event) == KEYS_NOTHING);
    emit(EV_KEY, KEY_HOMEPAGE, 1);
    CHECK(keys_read(&keys, fd, &event) == KEYS_NOTHING);
    emit(EV_SYN, SYN_REPORT, 0);
    CHECK(keys_read(&keys, fd, &event) == KEYS_NOTHING);
    emit(EV_KEY, KEY_VOLUMEUP, 0);
    CHECK(keys_read(&keys, fd, &event) == KEYS_EVENT && !event.down);
    CHECK(keys_read(&keys, fd, &event) == KEYS_NOTHING);
    unplug();
}

static void test_dropped_events_end_the_combo(void) {
    plug();
    key_event_t event;
    int fd = keys.devices[0].fd;
    emit(EV_SYN, SYN_DROPPED, 0);
    emit(EV_KEY, KEY_POWER, 0);
    emit(EV_SYN, SYN_REPORT, 0);
    emit(EV_KEY, KEY_POWER, 1);
    CHECK(keys_read(&keys, fd, &event) == KEYS_LOST);
    CHECK(keys_read(&keys, fd, &event) == KEYS_NOTHING);
    CHECK(keys_read(&keys, fd, &event) == KEYS_NOTHING);
    CHECK(keys_read(&keys, fd, &event) == KEYS_EVENT && event.down);
    unplug();
}

static void test_unplugged_device_is_forgotten(void) {
    plug();
    key_event_t event;
    int fd = keys.devices[0].fd;
    close(ends[0]);
    CHECK(keys_read(&keys, fd, &event) == KEYS_LOST);
    CHECK(keys.count == 1);
    CHECK(keys_read(&keys, fd, &event) == KEYS_NOTHING);
    ends[0] = open("/dev/null", O_WRONLY);
    unplug();
}

static void test_held_key_delays_the_grab(void) {
    plug();
    int first = keys.devices[0].fd, second = keys.devices[1].fd;
    devices[first].held = KEY_VOLUMEUP;
    keys_grab(&keys, true);
    CHECK(!keys_settle(&keys));
    CHECK(!devices[first].grabs && devices[second].grabbed);
    CHECK(keys_down(&keys, KEY_VOLUMEUP) && !keys_down(&keys, KEY_VOLUMEDOWN));
    devices[first].held = 0;
    CHECK(keys_settle(&keys) && devices[first].grabbed);
    CHECK(keys_settle(&keys) && devices[first].grabs == 1);
    unplug();
}

static void test_key_pressed_during_the_grab_goes_back(void) {
    plug();
    int fd = keys.devices[0].fd;
    devices[fd].held_later = KEY_POWER;
    keys_grab(&keys, true);
    CHECK(!keys_settle(&keys) && devices[fd].grabs == 1);
    CHECK(!devices[fd].grabbed);
    devices[fd].held = devices[fd].held_later = 0;
    CHECK(keys_settle(&keys) && devices[fd].grabbed);
    unplug();
}

static void test_device_of_another_program(void) {
    plug();
    int fd = keys.devices[0].fd;
    devices[fd].taken = true;
    keys_grab(&keys, true);
    CHECK(!keys_settle(&keys) && keys.grab_failed);
    devices[fd].taken = false;
    CHECK(keys_settle(&keys));
    unplug();
}

static void test_nothing_is_taken_unasked(void) {
    plug();
    CHECK(keys_settle(&keys));
    CHECK(!devices[keys.devices[0].fd].grabs);
    unplug();
}

int main(void) {
    RUN(test_our_keys_are_read);
    RUN(test_dropped_events_end_the_combo);
    RUN(test_unplugged_device_is_forgotten);
    RUN(test_held_key_delays_the_grab);
    RUN(test_key_pressed_during_the_grab_goes_back);
    RUN(test_device_of_another_program);
    RUN(test_nothing_is_taken_unasked);
    RUN(test_replaced_device_is_opened_again);
    TEST_SUMMARY();
    return TEST_EXIT();
}
