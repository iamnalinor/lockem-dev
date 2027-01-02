#ifndef LOCKEM_COMBO_H
#define LOCKEM_COMBO_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Well-known Linux evdev key codes (from linux/input-event-codes.h). */
enum {
    COMBO_KEY_VOLUMEDOWN = 114,
    COMBO_KEY_VOLUMEUP = 115,
    COMBO_KEY_POWER = 116,
};

enum {
    COMBO_KEY_MIN = 1,
    COMBO_KEY_MAX = 65535,
    COMBO_MIN_PRESSES = 3,
    COMBO_MAX_PRESSES = 12,
    COMBO_MAX_ACTIVE_KEYS = 16,
    COMBO_TEXT_MAX = 128,

    COMBO_TOGETHER_DOWN_MS = 80,
    COMBO_TOGETHER_UP_MS = 300,
    COMBO_HOLD_MS = 500,
    COMBO_RESET_GAP_MS = 4000,
};

typedef enum {
    COMBO_CLICK = 0,
    COMBO_HOLD = 1,
} combo_kind_t;

typedef struct {
    int32_t key;
    combo_kind_t kind;
    uint8_t depth;
    bool with_previous;
} combo_press_t;

typedef struct {
    combo_press_t presses[COMBO_MAX_PRESSES];
    uint8_t len;
} combo_t;

typedef enum {
    COMBO_EVENT_NONE = 0,
    COMBO_EVENT_MATCH = 1,
    COMBO_EVENT_RECORDED = 2,
    COMBO_EVENT_TOO_LONG = 3,
} combo_event_t;

/* Validation bitflags returned by combo_validate and combo_validate_presses. */
enum {
    COMBO_VALID_OK = 0u,
    COMBO_ERR_TOO_SHORT = 1u << 0,
    COMBO_ERR_TOO_LONG = 1u << 1,
    COMBO_WARN_SAME_KEY_CLICKS = 1u << 2,
    COMBO_WARN_SCREENSHOT = 1u << 3,
    COMBO_ERR_INVALID = 1u << 4,
};

typedef enum {
    COMBO_MODE_MATCH = 0,
    COMBO_MODE_RECORD = 1,
} combo_mode_t;

typedef struct {
    int32_t key;
    int8_t raw_idx;
} combo_active_key_t;

typedef struct {
    int32_t key;
    int64_t down_ms;
    int64_t up_ms;
    uint32_t down_seq;
    uint32_t up_seq;
} combo_raw_press_t;

typedef struct {
    combo_mode_t mode;
    bool has_target;
    combo_t target;

    combo_press_t buf[COMBO_MAX_PRESSES];
    bool buf_cluster_start[COMBO_MAX_PRESSES];
    uint8_t buf_len;

    bool has_last_time;
    int64_t last_time_ms;
    bool has_last_release;
    int64_t last_release_ms;
    bool draining_keys;

    combo_active_key_t active[COMBO_MAX_ACTIVE_KEYS];
    uint8_t active_len;

    combo_raw_press_t raw[COMBO_MAX_PRESSES];
    uint8_t raw_len;
    uint32_t cluster_seq;
    bool cluster_overflow;
} combo_recognizer_t;

bool combo_equal(const combo_t *a, const combo_t *b);

/* Formats a combo (0..COMBO_MAX_PRESSES presses) into canonical text.
 * Writes a NUL-terminated string to buf (capacity cap).
 * Returns the byte length (excluding NUL), or -1 on invalid combo or small buffer.
 * On error, writes buf[0] = '\0' whenever buf != NULL and cap > 0. */
int combo_format(const combo_t *combo, char *buf, size_t cap);

/* Strictly parses canonical text form (3..12 presses, bounded length).
 * Rejects any non-canonical spelling, invalid key/kind, self-nesting, or extra chars. */
bool combo_parse(const char *text, size_t text_len, combo_t *out);

/* Validates an arbitrary-length press array; returns COMBO_ERR_* | COMBO_WARN_* bitmask. */
uint32_t combo_validate_presses(const combo_press_t *presses, size_t len);
uint32_t combo_validate(const combo_t *combo);

void combo_recognizer_init(combo_recognizer_t *r);

/* Full reset for lost input: clears held keys, draining state, cluster, buffer, and timestamps.
 * Preserves the configured mode and target combo. */
void combo_recognizer_reset(combo_recognizer_t *r);

/* Switches to matching mode with target (NULL or invalid length clears target to none).
 * Clears typed buffer and in-progress cluster; if keys are currently down, ignores input
 * until all held keys are released. */
void combo_recognizer_set_target(combo_recognizer_t *r, const combo_t *target);

/* Switches to recording mode, clearing typed buffer and in-progress cluster.
 * If keys are currently down, ignores input until all held keys are released. */
void combo_recognizer_start_recording(combo_recognizer_t *r);

/* Feeds a single raw key transition (monotonic ms, evdev key code, down/up).
 * At most COMBO_MAX_ACTIVE_KEYS (16) distinct keys are tracked simultaneously; any
 * additional down while 16 keys are held is ignored (and its up is ignored as stray).
 * Call combo_recognizer_reset() if input events are lost or exceed this limit. */
combo_event_t combo_recognizer_feed(combo_recognizer_t *r, int64_t time_ms, int32_t key,
                                    bool is_down);

/* Copies the currently recorded combo (0..COMBO_MAX_PRESSES presses) into *out. */
void combo_recognizer_recorded(const combo_recognizer_t *r, combo_t *out);

#ifdef __cplusplus
}
#endif

#endif /* LOCKEM_COMBO_H */
