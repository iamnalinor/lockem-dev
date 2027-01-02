#include "message.h"
#include "protocol.h"
#include <string.h>

enum { WORD_MAX = 16, FIELD_MAX = 255 };

static bool word_valid(const char *text) {
    size_t length = strlen(text);
    return length >= 1 && length <= WORD_MAX &&
           strspn(text, "abcdefghijklmnopqrstuvwxyz-") == length;
}

static bool field_valid(const char *text) {
    size_t length = 0;
    for (; text[length]; length++)
        if (text[length] < 0x21 || text[length] > 0x7e) return false;
    return length >= 1 && length <= FIELD_MAX;
}

bool message_read(char *line, message_t *out) {
    *out = (message_t){.word = line};
    char *space = strchr(line, ' ');
    if (space) *space = '\0';
    if (!word_valid(line)) return false;
    while (space) {
        char *field = space + 1;
        space = strchr(field, ' ');
        if (space) *space = '\0';
        if (!field_valid(field)) return false;
        if (out->count < MESSAGE_FIELDS) out->fields[out->count] = field;
        out->count++;
    }
    return true;
}

bool number_read(const char *text, int64_t min, int64_t max, int64_t *out) {
    if (!text[0] || (text[0] == '0' && text[1])) return false;
    int64_t value = 0;
    for (const char *p = text; *p; p++) {
        if (*p < '0' || *p > '9') return false;
        int digit = *p - '0';
        if (value > (INT64_MAX - digit) / 10) return false;
        value = value * 10 + digit;
    }
    if (value < min || value > max) return false;
    *out = value;
    return true;
}

bool daemon_valid(const char *text) {
    size_t length = strlen(text);
    return length == PROTO_DAEMON_MAX - 1 && strspn(text, "0123456789abcdef") == length;
}

/* The length of the UTF-8 character at `text`, 0 when it is broken. */
static size_t character_length(const unsigned char *text) {
    unsigned char first = text[0];
    if (first < 0x80) return 1;
    size_t length = first >= 0xf0 ? 4 : first >= 0xe0 ? 3 : 2;
    if (first < 0xc2 || first > 0xf4) return 0;
    for (size_t i = 1; i < length; i++)
        if ((text[i] & 0xc0) != 0x80) return 0;
    /* Overlong forms, surrogates, and what is above U+10FFFF. */
    if ((first == 0xe0 && text[1] < 0xa0) || (first == 0xed && text[1] > 0x9f) ||
        (first == 0xf0 && text[1] < 0x90) || (first == 0xf4 && text[1] > 0x8f))
        return 0;
    return length;
}

void text_clean(const char *text, char *out) {
    size_t used = 0;
    while (*text) {
        size_t length = character_length((const unsigned char *)text);
        bool blank =
            length == 0 || (length == 1 && (*text <= ' ' || *text == 0x7f)) ||
            /* U+0080..U+009F are control characters too */
            (length == 2 && (unsigned char)text[0] == 0xc2 && (unsigned char)text[1] < 0xa0);
        if (length == 0) length = 1;
        if (used + (blank ? 1 : length) >= PROTO_TEXT_MAX) break;
        if (!blank) {
            memcpy(out + used, text, length);
            used += length;
        } else if (used) {
            out[used++] = ' ';
        }
        text += length;
    }
    while (used && out[used - 1] == ' ') used--;
    out[used] = '\0';
}
