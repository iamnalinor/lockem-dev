/* A virtual volume and power keyboard for the end-to-end tests. Runs as the adb shell user.
 *
 * Every line on stdin is one gesture: "MARKER AT:CODE:VALUE AT:CODE:VALUE ...", AT in microseconds
 * from the first event. The whole gesture is timed here, so delays of adb do not stretch it.
 * After the gesture comes an EV_MSC event with MARKER: Android and the daemon ignore it, and
 * whoever reads the device knows that everything before it has arrived.
 * The answer is "done MARKER TIME TIME ...": when each event was written, in microseconds of
 * CLOCK_MONOTONIC. The device lives until stdin closes. */
#include <errno.h>
#include <fcntl.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/prctl.h>
#include <time.h>
#include <unistd.h>

#define MAX_EVENTS 256
#define START_DELAY_US 20000

typedef struct {
    long long at;
    int code;
    int value;
} step_t;

static void die(const char *what) {
    fprintf(stderr, "%s: %s\n", what, strerror(errno));
    exit(1);
}

static long long now_us(void) {
    struct timespec t;
    if (clock_gettime(CLOCK_MONOTONIC, &t)) die("clock_gettime");
    return t.tv_sec * 1000000LL + t.tv_nsec / 1000;
}

static void sleep_until(long long us) {
    struct timespec t = {.tv_sec = (time_t)(us / 1000000), .tv_nsec = (long)(us % 1000000) * 1000};
    int error;
    while ((error = clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &t, NULL)) != 0) {
        if (error == EINTR) continue;
        errno = error;
        die("clock_nanosleep");
    }
}

static void emit(int fd, int type, int code, int value) {
    struct input_event events[2];
    memset(events, 0, sizeof(events));
    events[0].type = (unsigned short)type;
    events[0].code = (unsigned short)code;
    events[0].value = value;
    events[1].type = EV_SYN;
    events[1].code = SYN_REPORT;
    if (write(fd, events, sizeof(events)) != (ssize_t)sizeof(events)) die("write");
}

static int create_device(void) {
    static const int codes[] = {KEY_VOLUMEDOWN, KEY_VOLUMEUP, KEY_POWER};
    int fd = open("/dev/uinput", O_WRONLY | O_CLOEXEC);
    if (fd < 0) die("open /dev/uinput");
    if (ioctl(fd, UI_SET_EVBIT, EV_KEY) || ioctl(fd, UI_SET_EVBIT, EV_MSC) ||
        ioctl(fd, UI_SET_MSCBIT, MSC_SERIAL))
        die("set event bits");
    for (size_t i = 0; i < sizeof(codes) / sizeof(codes[0]); i++)
        if (ioctl(fd, UI_SET_KEYBIT, codes[i])) die("set key bits");
    struct uinput_setup setup;
    memset(&setup, 0, sizeof(setup));
    setup.id.bustype = BUS_VIRTUAL;
    snprintf(setup.name, sizeof(setup.name), "lockem-e2e-keys");
    if (ioctl(fd, UI_DEV_SETUP, &setup) || ioctl(fd, UI_DEV_CREATE)) die("create the device");
    return fd;
}

/* Returns the number of steps, or -1 for a line that is not a gesture. */
static int parse(char *line, int *marker, step_t *steps) {
    char *rest = NULL;
    char *word = strtok_r(line, " \n", &rest);
    if (!word || sscanf(word, "%d", marker) != 1) return -1;
    int count = 0;
    while ((word = strtok_r(NULL, " \n", &rest)) != NULL) {
        if (count == MAX_EVENTS) return -1;
        step_t *step = &steps[count++];
        if (sscanf(word, "%lld:%d:%d", &step->at, &step->code, &step->value) != 3) return -1;
    }
    return count;
}

int main(void) {
    static step_t steps[MAX_EVENTS];
    static long long written[MAX_EVENTS];
    /* By default the kernel may wake us 50 microseconds late to save power. */
    if (prctl(PR_SET_TIMERSLACK, 1UL, 0UL, 0UL, 0UL)) die("prctl");
    int fd = create_device();
    printf("ready\n");
    fflush(stdout);

    char *line = NULL;
    size_t size = 0;
    while (getline(&line, &size, stdin) > 0) {
        int marker;
        int count = parse(line, &marker, steps);
        if (count < 0) {
            fprintf(stderr, "bad gesture\n");
            return 2;
        }
        long long start = now_us() + START_DELAY_US;
        for (int i = 0; i < count; i++) {
            sleep_until(start + steps[i].at);
            /* Not after the write: it wakes Android, which may take this processor for a while. */
            written[i] = now_us();
            emit(fd, EV_KEY, steps[i].code, steps[i].value);
        }
        emit(fd, EV_MSC, MSC_SERIAL, marker);
        printf("done %d", marker);
        for (int i = 0; i < count; i++) printf(" %lld", written[i]);
        printf("\n");
        fflush(stdout);
    }
    free(line);
    if (ioctl(fd, UI_DEV_DESTROY)) die("destroy the device");
    return 0;
}
