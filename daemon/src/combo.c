#include "combo.h"

#include <string.h>

/* Stub implementation for the initial red test run. */

bool combo_equal(const combo_t *a, const combo_t *b) {
    (void)a;
    (void)b;
    return false;
}

int combo_format(const combo_t *combo, char *buf, size_t cap) {
    (void)combo;
    if (buf != NULL && cap > 0) {
        buf[0] = '\0';
    }
    return -1;
}

bool combo_parse(const char *text, size_t text_len, combo_t *out) {
    (void)text;
    (void)text_len;
    if (out != NULL) {
        memset(out, 0, sizeof(*out));
    }
    return false;
}

uint32_t combo_validate_presses(const combo_press_t *presses, size_t len) {
    (void)presses;
    (void)len;
    return COMBO_VALID_OK;
}

uint32_t combo_validate(const combo_t *combo) {
    (void)combo;
    return COMBO_VALID_OK;
}

void combo_recognizer_init(combo_recognizer_t *r) {
    if (r != NULL) {
        memset(r, 0, sizeof(*r));
    }
}

void combo_recognizer_reset(combo_recognizer_t *r) {
    (void)r;
}

void combo_recognizer_set_target(combo_recognizer_t *r, const combo_t *target) {
    (void)r;
    (void)target;
}

void combo_recognizer_start_recording(combo_recognizer_t *r) {
    (void)r;
}

combo_event_t combo_recognizer_feed(combo_recognizer_t *r, int64_t time_ms, int32_t key,
                                    bool is_down) {
    (void)r;
    (void)time_ms;
    (void)key;
    (void)is_down;
    return COMBO_EVENT_NONE;
}

void combo_recognizer_recorded(const combo_recognizer_t *r, combo_t *out) {
    (void)r;
    if (out != NULL) {
        memset(out, 0, sizeof(*out));
    }
}
