#include "combo.h"

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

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

        /* Allow both small monotonic deltas, large gaps, and occasional backward jumps. */
        int64_t delta = (int64_t)dt_byte * 20;
        if ((op & 0x80u) != 0u) {
            delta = -delta;
        }
        if ((delta > 0 && t > INT64_MAX - delta) || (delta < 0 && t < INT64_MIN - delta)) {
            t = 0;
        } else {
            t += delta;
        }

        uint8_t cmd = op & 0x07u;
        if (cmd <= 3u) {
            int32_t key = 113 + (int32_t)(key_byte % 8u);
            if (key_byte == 255u) {
                key = 0;
            } else if (key_byte == 254u) {
                key = 70000;
            }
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
                if (recorded.len >= COMBO_MIN_PRESSES) {
                    combo_t reparsed;
                    if (!combo_parse(buf, (size_t)written, &reparsed) ||
                        !combo_equal(&recorded, &reparsed)) {
                        abort();
                    }
                }
                (void)combo_validate(&recorded);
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
