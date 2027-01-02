/* The grammar of protocol.h. */
#include "message.h"
#include "protocol.h"
#include "test.h"
#include <string.h>

static message_t message;

static bool reads(const char *line) {
    static char copy[2 * PROTO_LINE_MAX];
    snprintf(copy, sizeof copy, "%s", line);
    return message_read(copy, &message);
}

static void test_splits_a_line(void) {
    CHECK(reads("ready"));
    CHECK_STREQ(message.word, "ready");
    CHECK(message.count == 0);
    CHECK(reads("show 4 com.example"));
    CHECK_STREQ(message.word, "show");
    CHECK(message.count == 2);
    CHECK_STREQ(message.fields[0], "4");
    CHECK_STREQ(message.fields[1], "com.example");
    CHECK(reads("later 1 2 3 4 5 6 7 8 9"));
    CHECK(message.count == 9);
}

static void test_refuses_what_breaks_the_grammar(void) {
    static const char *const bad[] = {
        "",         " ready",    "ready ",        "show  4", "Ready", "ready\r",          "show\t4",
        "show 4\t", "show \x7f", "show \xc3\xa9", "r3ady",   "_",     "abcdefghijklmnopq"};
    for (size_t i = 0; i < sizeof bad / sizeof bad[0]; i++) CHECK(!reads(bad[i]));
    char field[262] = "show ";
    memset(field + 5, 'a', 255);
    CHECK(reads(field));
    field[260] = 'a';
    CHECK(!reads(field));
}

static void test_numbers_have_one_form(void) {
    int64_t n = -1;
    CHECK(number_read("0", 0, 5, &n) && n == 0);
    CHECK(number_read("9223372036854775807", 0, INT64_MAX, &n) && n == INT64_MAX);
    static const char *const bad[] = {
        "", "00", "01", "+1", "-1", "1a", " 1", "6", "9223372036854775808", "99999999999999999999"};
    for (size_t i = 0; i < sizeof bad / sizeof bad[0]; i++) CHECK(!number_read(bad[i], 0, 5, &n));
    CHECK(!number_read("0", 1, 5, &n));
}

static void test_daemon_names(void) {
    CHECK(daemon_valid("0123456789abcdef"));
    CHECK(!daemon_valid("0123456789abcde"));
    CHECK(!daemon_valid("0123456789abcdeF"));
    CHECK(!daemon_valid("0123456789abcdef0"));
}

static void test_text_of_android_is_cleaned(void) {
    char out[PROTO_TEXT_MAX];
    text_clean("  Error:\n\tno\x01way \xd0\xb9 \xff\xc3 \r\n", out);
    CHECK_STREQ(out, "Error:  no way \xd0\xb9");
    text_clean("a\xc2\x85z\xed\xa0\x80.", out); /* a control character and a surrogate */
    CHECK_STREQ(out, "a z   .");
    text_clean("\n \t", out);
    CHECK_STREQ(out, "");
    /* Cut at the edge of a character. */
    char long_text[2 * PROTO_TEXT_MAX];
    for (size_t i = 0; i < sizeof long_text - 2; i += 2) memcpy(long_text + i, "\xd0\xb9", 2);
    long_text[sizeof long_text - 2] = '\0';
    text_clean(long_text, out);
    CHECK(strlen(out) == PROTO_TEXT_MAX - 2);
    CHECK((unsigned char)out[strlen(out) - 1] == 0xb9);
}

int main(void) {
    RUN(test_splits_a_line);
    RUN(test_refuses_what_breaks_the_grammar);
    RUN(test_numbers_have_one_form);
    RUN(test_daemon_names);
    RUN(test_text_of_android_is_cleaned);
    TEST_SUMMARY();
    return TEST_EXIT();
}
