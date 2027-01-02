/* Reading Android's answers. The commands themselves are tested on an emulator. */
#include "android.h"
#include "test.h"
#include <string.h>

/* The beginning is what Android 11 to 17 print before the part we need. */
#define BEFORE                                                                                     \
    "Activity Resolver Table:\n"                                                                   \
    "  Non-Data Actions:\n"                                                                        \
    "      android.intent.action.MAIN:\n"                                                          \
    "        1234567 com.chat/.Main filter 89abcde\n"                                              \
    "\n"                                                                                           \
    "Packages:\n"
#define PACKAGE(name) "  Package [" name "] (1a2b3c4):\n    appId=10100\n    versionCode=1\n"
#define USER(id, installed, hidden, enabled)                                                       \
    "    User " id ": ceDataInode=8234 installed=" installed " hidden=" hidden                     \
    " suspended=false distractionFlags=0 stopped=true notLaunched=true enabled=" enabled           \
    " instant=false virtual=false\n"                                                               \
    "      gids=[3003]\n"

static app_state_t read_text(const char *text, const char *package) {
    FILE *in = fmemopen((void *)(uintptr_t)text, strlen(text), "r");
    app_state_t state = app_state_read(in, package);
    /* Everything is read, or the program that prints it would wait for us. */
    CHECK(fgetc(in) == EOF);
    fclose(in);
    return state;
}

#define CHECK_STATE(expected, text) CHECK(read_text(text, "com.chat") == (expected))

static void test_states(void) {
    CHECK_STATE(APP_VISIBLE, BEFORE PACKAGE("com.chat") USER("0", "true", "false", "0"));
    CHECK_STATE(APP_VISIBLE, BEFORE PACKAGE("com.chat") USER("0", "true", "false", "1"));
    CHECK_STATE(APP_DISABLED, BEFORE PACKAGE("com.chat") USER("0", "true", "false", "2"));
    CHECK_STATE(APP_DISABLED, BEFORE PACKAGE("com.chat") USER("0", "true", "false", "3"));
    CHECK_STATE(APP_DISABLED, BEFORE PACKAGE("com.chat") USER("0", "true", "false", "4"));
    CHECK_STATE(APP_HIDDEN, BEFORE PACKAGE("com.chat") USER("0", "true", "true", "1"));
    CHECK_STATE(APP_DISABLED_AND_HIDDEN, BEFORE PACKAGE("com.chat") USER("0", "true", "true", "3"));
    CHECK_STATE(APP_GONE, BEFORE PACKAGE("com.chat") USER("0", "false", "false", "0"));
}

static void test_only_the_main_user_counts(void) {
    CHECK_STATE(APP_VISIBLE, BEFORE PACKAGE("com.chat") USER("0", "true", "false", "0")
                                 USER("10", "true", "true", "3"));
    CHECK_STATE(APP_DISABLED, BEFORE PACKAGE("com.chat") USER("10", "true", "false", "0")
                                  USER("0", "true", "false", "3"));
}

static void test_other_apps_do_not_count(void) {
    CHECK_STATE(APP_VISIBLE, BEFORE PACKAGE("com.chat.two") USER("0", "true", "false", "3")
                                 PACKAGE("com.chat") USER("0", "true", "false", "0"));
    CHECK_STATE(APP_UNKNOWN, BEFORE PACKAGE("com.chat.two") USER("0", "true", "false", "3"));
    /* The factory version of an updated system app. */
    CHECK_STATE(APP_DISABLED, BEFORE PACKAGE("com.chat")
                                  USER("0", "true", "false",
                                       "3") "\nHidden system packages:\n" PACKAGE("com.chat")
                                      USER("0", "true", "false", "0"));
    CHECK_STATE(APP_UNKNOWN, BEFORE "\nHidden system packages:\n" PACKAGE("com.chat")
                                 USER("0", "true", "false", "0"));
}

static void test_missing(void) {
    CHECK_STATE(APP_GONE, BEFORE "\nUnable to find package: com.chat\n");
    CHECK_STATE(APP_GONE, "Dexopt state:\n  Unable to find package: com.chat\n");
    CHECK_STATE(APP_UNKNOWN, "Unable to find package: com.chat.two\n");
}

/* No answer must never look like an app in view or an app that is gone. */
static void test_strange_answers(void) {
    CHECK_STATE(APP_UNKNOWN, "\n");
    CHECK_STATE(APP_UNKNOWN, "Can't find service: package\n");
    CHECK_STATE(APP_UNKNOWN, BEFORE PACKAGE("com.chat"));
    CHECK_STATE(APP_UNKNOWN, BEFORE PACKAGE("com.chat") "    User 0: installed=true\n");
    CHECK_STATE(
        APP_UNKNOWN,
        BEFORE PACKAGE("com.chat") "    User 0: installed=true nothidden=false enabled=0\n");
    CHECK_STATE(APP_DISABLED, BEFORE PACKAGE("com.chat") USER("0", "true", "false", "9"));
}

int main(void) {
    RUN(test_states);
    RUN(test_only_the_main_user_counts);
    RUN(test_other_apps_do_not_count);
    RUN(test_missing);
    RUN(test_strange_answers);
    TEST_SUMMARY();
    return TEST_EXIT();
}
