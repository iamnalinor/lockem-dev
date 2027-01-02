#ifndef LOCKEM_MESSAGE_H
#define LOCKEM_MESSAGE_H

/* Reads and checks single lines of protocol.h. */
#include <stdbool.h>
#include <stdint.h>

/* No known message has more fields. Longer unknown ones are counted but not kept. */
#define MESSAGE_FIELDS 7

typedef struct {
    const char *word;
    const char *fields[MESSAGE_FIELDS];
    int count; /* of all fields, also those that are not kept */
} message_t;

/* Splits a line without its LF in place. False when it breaks the grammar. */
bool message_read(char *line, message_t *out);

/* Only the canonical form: no sign, no leading zeros. */
bool number_read(const char *text, int64_t min, int64_t max, int64_t *out);

bool daemon_valid(const char *text);

/* Writes at most PROTO_TEXT_MAX - 1 bytes of `text` without control bytes, broken UTF-8 and spaces
   at the ends. */
void text_clean(const char *text, char *out);

#endif
