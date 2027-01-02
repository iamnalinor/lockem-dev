/* Checks that protocol.h is consistent: limits fit together, timeouts nest, frozen words stay. */
#include "protocol.h"
#include "combo.h"
#include "pkgname.h"
#include "test.h"
#include <signal.h>
#include <string.h>

_Static_assert(PROTO_COMBO_MAX == COMBO_TEXT_MAX, "a stored combo fits a message");
_Static_assert(PROTO_HELD_LIMIT >= 2 * PROTO_HELD_MAX, "both lists fit together");

/* A killed `pm` may still change the app, so nobody is killed before the command can end. */
_Static_assert(TERM_TIMEOUT_MS > PM_TIMEOUT_MS, "a replaced daemon finishes its command");
_Static_assert(RESULT_TIMEOUT_MS > PM_TIMEOUT_MS, "the app waits longer than the command");

_Static_assert(ALONE_AFTER_MS > ACK_TIMEOUT_MS + COURIER_TIMEOUT_MS,
               "the app is called a second time before the daemon acts alone");
_Static_assert(COURIER_HOLD_MS > ALONE_AFTER_MS, "the app stays awake while it is waited for");
_Static_assert(GRAB_LEASE_MS >= 2 * GRAB_RENEW_MS, "one late repeat does not free the keys");
_Static_assert(GRAB_WATCHDOG_S * 1000 > GRAB_LEASE_MS, "the lease ends before the watchdog");
_Static_assert(BOOT_KEY_WINDOW_MS > BOOT_KEY_HOLD_MS, "the hold fits the window");

#define ID_MAX "4294967295"
#define INT_MAX_TEXT "2147483647"
#define LONG_MAX_TEXT "9223372036854775807"
#define DAEMON "0123456789abcdef"

static char package_max[PROTO_PACKAGE_MAX];
static char combo_max[PROTO_COMBO_MAX];
static char text_max[PROTO_TEXT_MAX];

static void fill(char *out, size_t size, char c) {
    memset(out, c, size - 1);
    out[size - 1] = '\0';
}

static void check_fits(const char *const *parts) {
    size_t length = 0;
    for (int i = 0; parts[i]; i++) length += strlen(parts[i]) + 1; /* a space or the '\n' */
    CHECK(length + 1 <= PROTO_LINE_MAX);                           /* and '\0' in a C buffer */
}

static void test_longest_lines_fit(void) {
    fill(package_max, sizeof package_max, 'a');
    fill(combo_max, sizeof combo_max, 'c');
    fill(text_max, sizeof text_max, 't');
    CHECK(pkg_valid(package_max));
    check_fits((const char *const[]){MSG_RESULT, ID_MAX, RESULT_UNKNOWN, text_max, NULL});
    check_fits((const char *const[]){MSG_CONFIG, LONG_MAX_TEXT, combo_max, combo_max, "1",
                                     AUTO_FIVE_MINUTES_OFF, "1000", NULL});
    check_fits((const char *const[]){MSG_TRIGGER, DAEMON, ID_MAX, LONG_MAX_TEXT, LONG_MAX_TEXT,
                                     TARGET_UNLOCK, CAUSE_COMPUTER, NULL});
    check_fits((const char *const[]){MSG_HELLO, INT_MAX_TEXT, INT_MAX_TEXT, MODE_LIGHT,
                                     START_COMPUTER, DAEMON, NULL});
    check_fits((const char *const[]){MSG_HIDE, ID_MAX, package_max, NULL});
    CHECK(sizeof DAEMON == PROTO_DAEMON_MAX);
}

static void test_package_grammar(void) {
    static const char *const good[] = {"a", "android", "com.example", "com.a_b.C9", "A.1"};
    static const char *const bad[] = {"",      "9a",    ".a",        "_a",  "-a",
                                      "com-a", "com a", "a\n",       "a\r", "a\t",
                                      "com/a", "a\x7f", "a\xc3\xa9", " a",  "a "};
    static char too_long[PROTO_PACKAGE_MAX + 1];
    fill(too_long, sizeof too_long, 'a');
    for (size_t i = 0; i < sizeof good / sizeof good[0]; i++) CHECK(pkg_valid(good[i]));
    for (size_t i = 0; i < sizeof bad / sizeof bad[0]; i++) CHECK(!pkg_valid(bad[i]));
    CHECK(!pkg_valid(too_long));
}

static void test_words_follow_the_grammar(void) {
    static const char *const words[] = {
        MSG_HELD,          MSG_HELLO,       MSG_ALONE,          MSG_READY,
        MSG_TRIGGER,       MSG_RESULT,      MSG_STAY,           MSG_KEY,
        MSG_KEYS,          MSG_LOG,         MSG_CONFIG,         MSG_ARM,
        MSG_ACK,           MSG_HIDE,        MSG_SHOW,           MSG_DO,
        MSG_FEED,          MSG_BYE,         MSG_CHOSEN,         STATE_END,
        LOG_STARTED,       LOG_ACTED_ALONE, LOG_COURIER_FAILED, LOG_GRAB_FAILED,
        LOG_HELD_OVERFLOW, LOG_PM_TIMEOUT,  LOG_STATE_DAMAGED,  LOG_STATE_NOT_SAVED,
        LOG_UNTRUSTED};
    enum { COUNT = sizeof words / sizeof words[0] };
    for (int i = 0; i < COUNT; i++) {
        size_t length = strlen(words[i]);
        CHECK(length >= 1 && length <= 16);
        CHECK(strspn(words[i], "abcdefghijklmnopqrstuvwxyz-") == length);
        for (int j = 0; j < i; j++) CHECK(strcmp(words[i], words[j]) != 0);
    }
}

/* Written out by hand. If this fails, an installed daemon no longer understands the new app and
   cannot return the apps after an update. Do not adjust the expected text. */
static void test_frozen_lines(void) {
    static const struct {
        const char *expected;
        const char *actual;
    } lines[] = {
        {"held com.example", MSG_HELD " com.example"},
        {"hello 1 7 root boot " DAEMON, MSG_HELLO " 1 7 " MODE_ROOT " " START_BOOT " " DAEMON},
        {"hello 1 7 light app " DAEMON, MSG_HELLO " 1 7 " MODE_LIGHT " " START_APP " " DAEMON},
        {"hello 1 7 full computer " DAEMON,
         MSG_HELLO " 1 7 " MODE_FULL " " START_COMPUTER " " DAEMON},
        {"alone " DAEMON " 3 computer", MSG_ALONE " " DAEMON " 3 " CAUSE_COMPUTER},
        {"ready 12 1", MSG_READY " 12 1"},
        {"trigger " DAEMON " 3 9 5000 unlock combo",
         MSG_TRIGGER " " DAEMON " 3 9 5000 " TARGET_UNLOCK " " CAUSE_COMBO},
        {"trigger " DAEMON " 3 9 5000 lock auto",
         MSG_TRIGGER " " DAEMON " 3 9 5000 " TARGET_LOCK " " CAUSE_AUTO},
        {"trigger " DAEMON " 3 9 5000 unlock boot-key",
         MSG_TRIGGER " " DAEMON " 3 9 5000 " TARGET_UNLOCK " " CAUSE_BOOT_KEY},
        {"result 4 ok", MSG_RESULT " 4 " RESULT_OK},
        {"result 4 gone", MSG_RESULT " 4 " RESULT_GONE},
        {"result 4 failed why", MSG_RESULT " 4 " RESULT_FAILED " why"},
        {"result 4 unknown", MSG_RESULT " 4 " RESULT_UNKNOWN},
        {"stay 2", MSG_STAY " 2"},
        {"arm 9 none", MSG_ARM " 9 " TARGET_NONE},
        {"arm 9 both", MSG_ARM " 9 " TARGET_BOTH},
        {"ack " DAEMON " 3", MSG_ACK " " DAEMON " 3"},
        {"show 4 com.example", MSG_SHOW " 4 com.example"},
        {"bye replaced", MSG_BYE " " BYE_REPLACED},
        {"bye busy", MSG_BYE " " BYE_BUSY},
        {"bye upgrade", MSG_BYE " " BYE_UPGRADE},
        {"bye mode", MSG_BYE " " BYE_MODE},
        {"bye reset", MSG_BYE " " BYE_RESET},
        {"bye reset-force", MSG_BYE " " BYE_RESET_FORCE},
        {"bye protocol", MSG_BYE " " BYE_PROTOCOL},
    };
    for (size_t i = 0; i < sizeof lines / sizeof lines[0]; i++)
        CHECK_STREQ(lines[i].actual, lines[i].expected);
}

/* Installed daemons and the command from a computer may have different versions. */
static void test_frozen_recovery(void) {
    CHECK(SIGNAL_WAKE == SIGUSR1);
    CHECK_STREQ(FILE_RECOVER, "recover");
    CHECK_STREQ(FILE_STATE, "state");
}

int main(void) {
    RUN(test_longest_lines_fit);
    RUN(test_words_follow_the_grammar);
    RUN(test_package_grammar);
    RUN(test_frozen_lines);
    RUN(test_frozen_recovery);
    TEST_SUMMARY();
    return TEST_EXIT();
}
