#ifndef LOCKEM_KEYS_H
#define LOCKEM_KEYS_H

/* Volume and power keys from /dev/input, from every device that has them. */
#include <poll.h>
#include <stdbool.h>
#include <stdint.h>
#include <sys/types.h>

#define KEYS_DEVICES 16

typedef struct {
    int watch; /* inotify: devices come and go */
    int count;
    struct {
        int fd;
        char name[32];
        dev_t device; /* and the number of its node, because names are used again */
        ino_t node;
        bool monotonic;
        bool dropped;
        bool grabbed;
    } devices[KEYS_DEVICES];
    bool grab_wanted;
    bool grab_failed; /* since it was wanted last time */
} keys_t;

typedef struct {
    int64_t ms;
    int key;
    bool down;
} key_event_t;

typedef enum { KEYS_NOTHING, KEYS_EVENT, KEYS_LOST } keys_read_t;

void keys_open(keys_t *keys);
/* Fills in KEYS_DEVICES + 1 entries at most and returns how many. */
int keys_poll(const keys_t *keys, struct pollfd *out);
/* True when a device came, went or was replaced by another one of the same name. */
bool keys_rescan(keys_t *keys);
/* One event of a device. KEYS_LOST: some events are missing, so a half-typed combo is void. */
keys_read_t keys_read(keys_t *keys, int fd, key_event_t *out);
bool keys_down(const keys_t *keys, int key);

/* Takes the keys away from Android, or gives them back. Taking waits until they are all released:
   otherwise Android never sees the release and turns the volume up to the end. Call keys_settle
   often until it returns true. */
void keys_grab(keys_t *keys, bool on);
bool keys_settle(keys_t *keys);

#endif
