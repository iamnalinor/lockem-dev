#include "combo.h"

#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

int LLVMFuzzerTestOneInput(const uint8_t *data, size_t size) {
    combo_t parsed;
    if (!combo_parse((const char *)data, size, &parsed)) {
        return 0;
    }

    /* Every accepted input must be within valid length bounds. */
    if (parsed.len < COMBO_MIN_PRESSES || parsed.len > COMBO_MAX_PRESSES) {
        abort();
    }

    /* Strict parser invariant: accepted text must be the unique canonical spelling. */
    char formatted[COMBO_TEXT_MAX];
    int formatted_len = combo_format(&parsed, formatted, sizeof(formatted));
    if (formatted_len < 0 || (size_t)formatted_len != size ||
        memcmp(formatted, data, size) != 0) {
        abort();
    }

    /* Re-parsing the formatted output must yield an identical combo. */
    combo_t reparsed;
    if (!combo_parse(formatted, (size_t)formatted_len, &reparsed) ||
        !combo_equal(&parsed, &reparsed)) {
        abort();
    }

    /* Parsed combos must have no length validation errors. */
    uint32_t v = combo_validate(&parsed);
    if ((v & (COMBO_ERR_TOO_SHORT | COMBO_ERR_TOO_LONG)) != 0u) {
        abort();
    }

    return 0;
}
