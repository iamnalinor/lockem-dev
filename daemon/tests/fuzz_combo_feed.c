#include "combo.h"

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

static int64_t next_time(int64_t cur, uint8_t op, uint8_t dt_byte) {
    uint8_t mode = (op >> 5) & 0x07u;
    if (mode == 6u) {
        return INT64_MIN + (int64_t)dt_byte * 50;
    }
    if (mode == 7u) {
        return INT64_MAX - (int64_t)dt_byte * 50;
    }
    int64_t scale = (mode == 4u) ? 500 : ((mode == 5u) ? 1000000 : 20);
    int64_t delta = (int64_t)dt_byte * scale;
    if ((op & 0x10u) != 0u) {
        delta = -delta;
    }
    if ((delta > 0 && cur > INT64_MAX - delta) || (delta < 0 && cur < INT64_MIN - delta)) {
        return (delta > 0) ? INT64_MAX : INT64_MIN;
    }
    return cur + delta;
}

static int32_t decode_key(uint8_t key_byte) {
    if (key_byte == 255u) {
        return 0;
    }
    if (key_byte == 254u) {
        return -1;
    }
    if (key_byte == 253u) {
        return 70000;
    }
    /* 24 distinct keys (100..123) exercise the 16-active-key capacity and evdev codes 114..116. */
    return 100 + (int32_t)(key_byte % 24u);
}

int LLVMFuzzerTestOneInput(const uint8_t *data, size_t size) {
    combo_recognizer_t rec;
    combo_recognizer_init(&rec);

    combo_t target;
    const char *default_target = "115h(114c),114c+115c";
    if (combo_parse(default_target, strlen(default_target), &target)) {
        combo_recognizer_set_target(&rec, &target);
    }

    int64_t t = 0;
    size_t i = 0;
    while (i + 3 <= size) {
        uint8_t op = data[i];
        uint8_t key_byte = data[i + 1];
        uint8_t dt_byte = data[i + 2];
        i += 3;

        t = next_time(t, op, dt_byte);

        uint8_t cmd = op & 0x07u;
        if (cmd <= 3u) {
            int32_t key = decode_key(key_byte);
            bool is_down = (cmd & 1u) != 0u;
            combo_event_t ev = combo_recognizer_feed(&rec, t, key, is_down);
            if (ev == COMBO_EVENT_RECORDED) {
                combo_t recorded;
                combo_recognizer_recorded(&rec, &recorded);
                if (recorded.len > COMBO_MAX_PRESSES) {
                    abort();
                }
                char buf[COMBO_TEXT_MAX];
                int written = combo_format(&recorded, buf, sizeof(buf));
                if (written < 0) {
                    abort();
                }
                uint32_t v = combo_validate(&recorded);
                if ((v & (COMBO_ERR_INVALID | COMBO_ERR_TOO_LONG)) != 0u) {
                    abort();
                }
                if (recorded.len >= COMBO_MIN_PRESSES) {
                    combo_t reparsed;
                    if (!combo_parse(buf, (size_t)written, &reparsed) ||
                        !combo_equal(&recorded, &reparsed)) {
                        abort();
                    }
                }
            }
        } else if (cmd == 4u) {
            combo_recognizer_start_recording(&rec);
        } else if (cmd == 5u) {
            combo_t recorded;
            combo_recognizer_recorded(&rec, &recorded);
            if (recorded.len >= COMBO_MIN_PRESSES && recorded.len <= COMBO_MAX_PRESSES) {
                combo_recognizer_set_target(&rec, &recorded);
            } else {
                combo_recognizer_set_target(&rec, NULL);
            }
        } else if (cmd == 6u) {
            combo_recognizer_reset(&rec);
        } else {
            combo_recognizer_set_target(&rec, &target);
        }
    }

    return 0;
}
