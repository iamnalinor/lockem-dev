#ifndef LOCKEM_INPUT_H
#define LOCKEM_INPUT_H
#include "pattern.h"

typedef struct {
    int fds[MAX_INPUT_FDS];
    int monotonic[MAX_INPUT_FDS];
    int dropped[MAX_INPUT_FDS];
    int grabbed[MAX_INPUT_FDS];
    int nfds;
    long retry_at;
} input_t;

int input_open(input_t *in); /* open all key devices; returns nfds (<0 err) */
void input_close(input_t *in);
int input_grab(input_t *in, int grab);    /* EVIOCGRAB all; 1=grab 0=release */
int input_key_down(input_t *in, int key); /* EVIOCGKEY: 1 if currently pressed */

/* Call in descending slot order. Lost input invalidates partial combos. */
enum { INPUT_LOST = -1, INPUT_IGNORE, INPUT_KEY };
int input_read_event(input_t *in, int i, short revents, rawev_t *ev);
void input_retry(input_t *in, int grab);
long now_ms(void);
long boottime_ms(void);
#endif
