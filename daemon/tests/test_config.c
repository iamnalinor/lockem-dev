/* Unit tests for config key=value parsing (config_apply_kv). */
#include "defs.h"
#include "test.h"

#include <string.h>
#include <stdlib.h>

static void test_bools_and_ints(void) {
    config_t c;
    memset(&c, 0, sizeof(c));
    config_apply_kv(&c, "opt_vibrate", "1");
    config_apply_kv(&c, "opt_lockdown", "0");
    config_apply_kv(&c, "hold_ms", "750");
    config_apply_kv(&c, "autolock_timeout_min", "9");
    CHECK(c.opt_vibrate == 1);
    CHECK(c.opt_lockdown == 0);
    CHECK(c.hold_ms == 750);
    CHECK(c.autolock_timeout_min == 9);
}

static void test_escape_key(void) {
    config_t c;
    memset(&c, 0, sizeof(c));
    c.escape_key = key_from_name("KEY_VOLUMEUP");
    config_apply_kv(&c, "escape_key", "KEY_VOLUMEDOWN");
    CHECK(c.escape_key == key_from_name("KEY_VOLUMEDOWN"));
    /* bad key name leaves the previous value untouched */
    config_apply_kv(&c, "escape_key", "KEY_NONSENSE");
    CHECK(c.escape_key == key_from_name("KEY_VOLUMEDOWN"));
}

static void test_custom_command(void) {
    config_t c;
    memset(&c, 0, sizeof(c));
    config_apply_kv(&c, "lock_cmd", "input keyevent 26");
    config_apply_kv(&c, "unlock_cmd", "echo hi");
    /* run-as is now per command */
    config_apply_kv(&c, "lock_cmd_user", "root");
    config_apply_kv(&c, "unlock_cmd_user", "shell");
    CHECK_STREQ(c.lock_cmd, "input keyevent 26");
    CHECK_STREQ(c.unlock_cmd, "echo hi");
    CHECK(c.lock_cmd_as_root == 1);
    CHECK(c.unlock_cmd_as_root == 0);

    /* the flags default to shell for anything that is not "root" */
    config_t d;
    memset(&d, 0, sizeof(d));
    config_apply_kv(&d, "lock_cmd_user", "shell");
    config_apply_kv(&d, "unlock_cmd_user", "root");
    CHECK(d.lock_cmd_as_root == 0);
    CHECK(d.unlock_cmd_as_root == 1);
}

static void test_legacy_cmd_user(void) {
    /* the old single key (<= v0.2.0) applies to both commands */
    config_t c;
    memset(&c, 0, sizeof(c));
    config_apply_kv(&c, "cmd_user", "root");
    CHECK(c.lock_cmd_as_root == 1);
    CHECK(c.unlock_cmd_as_root == 1);

    config_t d;
    memset(&d, 0, sizeof(d));
    config_apply_kv(&d, "cmd_user", "shell");
    CHECK(d.lock_cmd_as_root == 0);
    CHECK(d.unlock_cmd_as_root == 0);
}

static void test_cmd_bounded(void) {
    config_t c;
    memset(&c, 0, sizeof(c));
    char big[700];
    memset(big, 'x', sizeof(big));
    big[sizeof(big) - 1] = 0;
    config_apply_kv(&c, "lock_cmd", big);
    CHECK(strlen(c.lock_cmd) == sizeof(c.lock_cmd) - 1); /* truncated, not overflowed */
    CHECK(c.lock_cmd[sizeof(c.lock_cmd) - 1] == 0);      /* still NUL-terminated */
}

static void test_unknown_key_ignored(void) {
    config_t c;
    memset(&c, 0, sizeof(c));
    config_apply_kv(&c, "bogus_key", "whatever");
    CHECK(c.hold_ms == 0);
    CHECK(c.lock_cmd[0] == 0);
}

static void test_load_limits(void) {
    int minutes[][2] = {{0, 1}, {-5, 1}, {77, 77}, {3000, 1440}};
    int windows[][2] = {{0, 2}, {-5, 2}, {6, 6}, {31, 30}};
    FILE *f = fopen(PKG_FILE, "w");
    if (!f) abort();
    for (int i = 0; i < 257; i++) fprintf(f, "app.%d\n", i);
    fclose(f);
    for (size_t i = 0; i < sizeof(windows) / sizeof(windows[0]); i++) {
        f = fopen(CFG_FILE, "w");
        if (!f) abort();
        fprintf(f, "escape_window_sec=%d\nlock_cmd=%0512d\nunlock_cmd=%0511d\n", windows[i][0], 1,
                2);
        fprintf(f, "autolock_timeout_min=%d\n", minutes[i][0]);
        fprintf(f, "lock_pattern=");
        for (int k = 0; k < 32; k++) fprintf(f, "unpress:KEY_VOLUMEDOWN,");
        fclose(f);
        config_t c;
        config_load(&c);
        CHECK(c.escape_window_sec == windows[i][1]);
        CHECK(c.autolock_timeout_min == minutes[i][1]);
        CHECK(!c.lock_cmd[0] && strlen(c.unlock_cmd) == 511);
        CHECK(c.npkgs == 256 && c.lock_pat.n == 32);
    }
    remove(CFG_FILE);
    remove(PKG_FILE);
}

static void test_malformed_lines(void) {
    config_t c = {.hold_ms = 750};
    const char *invalid[] = {"",           "  ",          "17ms",
                             "2147483648", "-2147483649", "999999999999999999999"};
    for (size_t i = 0; i < sizeof(invalid) / sizeof(*invalid); i++) {
        config_apply_kv(&c, "hold_ms", invalid[i]);
        CHECK(c.hold_ms == 750);
    }
    FILE *f = fopen(CFG_FILE, "w");
    if (!f) abort();
    fprintf(f, "lock_cmd=bad%cvalue\n\t hold_ms \t= 640\r\n", 0);
    fprintf(f, "lock_cmd=%0*dopt_lockdown=1\n", CONFIG_LINE_SIZE - 10, 1);
    fputs("opt_private_space=1\r\nescape_window_sec=4294967300\nunlock_pattern=click:KEY_POW", f);
    fclose(f);
    f = fopen(PKG_FILE, "w");
    if (!f) abort();
    fprintf(f, "com.bad%csuffix\n\t app.kept \r\n%0159d\n%0160d\n%0*d\napp.last", 0, 1, 1,
            CONFIG_LINE_SIZE + 1, 1);
    fclose(f);
    CHECK(!config_load(&c));
    CHECK(!c.lock_cmd[0] && c.hold_ms == 640 && !c.opt_lockdown && c.opt_private_space);
    CHECK(c.escape_window_sec == 6 && !c.unlock_pat.n);
    CHECK(c.npkgs == 3);
    CHECK_STREQ(c.pkgs[0], "app.kept");
    CHECK(strlen(c.pkgs[1]) == 159);
    CHECK_STREQ(c.pkgs[2], "app.last");
    remove(CFG_FILE);
    remove(PKG_FILE);
}

int main(void) {
    RUN(test_malformed_lines);
    RUN(test_load_limits);
    RUN(test_bools_and_ints);
    RUN(test_escape_key);
    RUN(test_custom_command);
    RUN(test_legacy_cmd_user);
    RUN(test_cmd_bounded);
    RUN(test_unknown_key_ignored);
    TEST_SUMMARY();
    return TEST_EXIT();
}
