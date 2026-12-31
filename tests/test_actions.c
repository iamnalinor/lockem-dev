/* Host integration tests for the lock/unlock actions (actions.c) and log rotation.
   The Android CLIs the actions shell out to (pm, am, settings, cmd, su) are replaced
   by fake scripts on PATH that append each call to LOCKEM_DIR/calls as
   `name|arg|arg|...`, so the tests assert on the real command lines that would run.
   LOCKEM_DIR is a temp dir passed in at build time by run_tests.sh. */
#include "defs.h"
#include "test.h"

#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#define CALLS LOCKEM_DIR "/calls"
#define FAKEBIN LOCKEM_DIR "/fakebin"

/* One script serves every fake tool; behaviour knobs come from FAKE_* env vars. */
static const char *FAKE_SH =
    "#!/bin/sh\n"
    "n=$(basename \"$0\")\n"
    "if [ \"$n $1\" = 'pm disable' ] && [ -f " LOCKED_FILE " ]; then echo marker-present >> " CALLS
    "; fi\n"
    /* The detached buzz and foreground commands can log concurrently. */
    "line=$n; for a in \"$@\"; do line=\"$line|$a\"; done; printf '%s\\n' \"$line\" >> " CALLS "\n"
    "if [ -n \"$FAKE_FAIL\" ]; then case \"$n $*\" in \"$FAKE_FAIL\"*) exit 7;; esac; fi\n"
    "case \"$n $*\" in\n"
    "  'cmd notification list') echo \"$FAKE_LIST\";;\n"
    "  'lockemd --notifications all')\n"
    "    [ -n \"$FAKE_CANCEL_SLEEP\" ] && sleep \"$FAKE_CANCEL_SLEEP\"\n"
    "    echo cancel-verified >> " CALLS ";;\n"
    "  'cmd role get-role-holders --user 0 android.app.role.HOME') echo \"$FAKE_HOME\";;\n"
    "  'cmd role get-role-holders --user 0 android.app.role.DIALER') echo \"$FAKE_DIALER\";;\n"
    "  'cmd telecom get-default-dialer') echo \"$FAKE_TELECOM\";;\n"
    "  'pm resolve-activity --brief --user 0 '*) echo \"$FAKE_RESOLVE\";;\n"
    "  'settings --user 0 get secure default_input_method') echo \"$FAKE_IME\";;\n"
    "  'dumpsys power') echo \"$FAKE_POWER\";;\n"
    "  'cmd vibrator'*)\n"
    "    case \" $* \" in *\" $FAKE_CMD_REJECT \"*) [ -n \"$FAKE_CMD_REJECT\" ] && exit 1;; esac\n"
    "    [ -n \"$FAKE_CMD_SLEEP\" ] && sleep \"$FAKE_CMD_SLEEP\"\n"
    "    echo 'cmd-done' >> " CALLS ";;\n"
    "  'settings get'*) echo \"${FAKE_DEVOPTS:-null}\";;\n"
    "  'pm disable '*) echo \"Package $2 new state: disabled\";;\n"
    "  'dumpsys user'*) echo \"$FAKE_USERS\";;\n"
    "  'telecom get-default-dialer') echo \"$FAKE_LEGACY_DIALER\";;\n"
    "esac\n"
    "exit 0\n";

static long ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec * 1000L + ts.tv_nsec / 1000000L;
}

static void setup_fakes(void) {
    mkdir(LOCKEM_DIR, 0755);
    mkdir(FAKEBIN, 0755);
    const char *tools[] = {"pm",      "am",      "settings", "cmd", "su",
                           "telecom", "dumpsys", "lockemd",  NULL};
    for (int i = 0; tools[i]; i++) {
        char path[512];
        snprintf(path, sizeof(path), "%s/%s", FAKEBIN, tools[i]);
        FILE *f = fopen(path, "w");
        if (!f) abort();
        fputs(FAKE_SH, f);
        fclose(f);
        chmod(path, 0755);
    }
    char newpath[4096];
    snprintf(newpath, sizeof(newpath), "%s:%s", FAKEBIN, getenv("PATH"));
    setenv("PATH", newpath, 1);
}

static void clear_calls(void) {
    remove(CALLS);
}

static void reset(void) {
    clear_calls();
    remove(LOCKED_FILE);
    remove(STATE_FILE);
    unsetenv("FAKE_CMD_REJECT");
    unsetenv("FAKE_CMD_SLEEP");
    unsetenv("FAKE_CANCEL_SLEEP");
    unsetenv("FAKE_LIST");
    unsetenv("FAKE_DEVOPTS");
    unsetenv("FAKE_USERS");
    unsetenv("FAKE_FAIL");
    unsetenv("FAKE_HOME");
    unsetenv("FAKE_RESOLVE");
    unsetenv("FAKE_IME");
    unsetenv("FAKE_DIALER");
    unsetenv("FAKE_TELECOM");
    unsetenv("FAKE_LEGACY_DIALER");
    unsetenv("FAKE_POWER");
}

static char g_calls[65536];

static const char *calls(void) {
    g_calls[0] = 0;
    FILE *f = fopen(CALLS, "r");
    if (!f) return g_calls;
    size_t n = fread(g_calls, 1, sizeof(g_calls) - 1, f);
    g_calls[n] = 0;
    fclose(f);
    return g_calls;
}

/* position of a whole call line in the log, or -1 */
static long pos(const char *line) {
    const char *all = calls();
    char needle[600];
    snprintf(needle, sizeof(needle), "%s\n", line);
    for (const char *p = all; (p = strstr(p, needle)); p++)
        if (p == all || p[-1] == '\n') return p - all;
    return -1;
}

static int count(const char *line) {
    const char *all = calls();
    char needle[600];
    snprintf(needle, sizeof(needle), "%s\n", line);
    int n = 0;
    for (const char *p = all; (p = strstr(p, needle)); p++)
        if (p == all || p[-1] == '\n') n++;
    return n;
}

/* the buzz runs in a detached process: wait (bounded) for n lines to show up */
static int wait_count(const char *line, int n, int timeout_ms) {
    long end = ms() + timeout_ms;
    while (ms() < end) {
        if (count(line) >= n) return 1;
        usleep(20 * 1000);
    }
    return 0;
}

static config_t base_cfg(void) {
    config_t c;
    memset(&c, 0, sizeof(c));
    return c;
}

static void add_pkg(config_t *c, const char *pkg) {
    strcpy(c->pkgs[c->npkgs++], pkg);
}

/* ---- lock / unlock ---- */
static void test_lock_hides_and_stops_each_pkg(void) {
    reset();
    config_t c = base_cfg();
    add_pkg(&c, "com.a");
    add_pkg(&c, "com.b");
    CHECK(act_lock(&c) == 0);
    CHECK(count("marker-present") == 2 && pos("marker-present") < pos("pm|disable|com.a"));
    CHECK(pos("cmd|notification|list") > pos("am|force-stop|--user|0|com.b"));
    CHECK(pos("lockemd|--notifications|all") < 0);
    CHECK(access(LOCKED_FILE, F_OK) == 0);
    CHECK(pos("pm|disable|com.a") >= 0);
    CHECK(pos("pm|hide|com.a") >= 0);
    CHECK(pos("am|force-stop|--user|0|com.a") >= 0);
    CHECK(pos("pm|disable|com.b") >= 0);
    CHECK(pos("pm|hide|com.b") >= 0);
    CHECK(pos("am|force-stop|--user|0|com.b") >= 0);
    CHECK(pos("pm|disable-user|--user|0|com.a") < 0); /* DISABLED accepted */
}

static void test_notification_barrier(void) {
    config_t c = base_cfg();
    add_pkg(&c, "com.a");
    /* A different user, package or tag must not force a cold runtime start. */
    reset();
    setenv("FAKE_LIST",
           "10|com.android.shell|1138|lockem.boot_escape|2000\n"
           "0|other.app|2020|lockem.combo_reminder|2000\n"
           "0|com.android.shell|1|lockem.combo_reminder.extra|2000",
           1);
    act_lock(&c);
    CHECK(pos("cmd|notification|list") > pos("pm|hide|com.a") &&
          pos("lockemd|--notifications|all") < 0);
    const char *cases[] = {"0|com.android.shell|19|lockem.combo_reminder|2000",
                           "0|com.android.shell|87654|lockem.boot_escape|2000",
                           "unrecognized output", "0|com.android.shell|bad|other|2000", NULL};
    for (int i = 0; i < 5; i++) {
        reset();
        if (cases[i])
            setenv("FAKE_LIST", cases[i], 1);
        else
            setenv("FAKE_FAIL", "cmd notification list", 1);
        act_lock(&c);
        CHECK(pos("lockemd|--notifications|all") > 0);
        CHECK(pos("cancel-verified") > 0 &&
              pos("cancel-verified") > pos("am|force-stop|--user|0|com.a"));
    }

    /* Even an empty list is inconclusive after a post whose cancellation failed. */
    reset();
    FILE *marker = fopen(LOCKEM_DIR "/combo_notice", "w");
    if (!marker) abort();
    fclose(marker);
    setenv("FAKE_FAIL", "lockemd", 1);
    act_lock(&c);
    CHECK(pos("lockemd|--notifications|all") > pos("pm|hide|com.a") &&
          !access(LOCKEM_DIR "/combo_notice", F_OK));
    reset();
    setenv("FAKE_CANCEL_SLEEP", "0.5", 1);
    c.opt_vibrate = 1;
    act_lock(&c);
    CHECK(pos("cmd-done") >= 0 && pos("cmd-done") < pos("cancel-verified"));
    CHECK(pos("cancel-verified") > pos("am|force-stop|--user|0|com.a"));
    CHECK(access(LOCKEM_DIR "/combo_notice", F_OK));
}

static void test_marker_failure(void) {
    reset();
    config_t c = base_cfg();
    add_pkg(&c, "com.a");
    strcpy(c.lock_cmd, "settings put custom lock");
    CHECK(!symlink(STATE_FILE, LOCKED_FILE));
    setenv("FAKE_LIST", "unknown", 1);
    CHECK(act_lock(&c) == -1);
    CHECK(pos("cancel-verified") > pos("cmd|notification|list"));
    CHECK(!strstr(calls(), "com.a") && !strstr(calls(), "custom"));
    CHECK(access(STATE_FILE, F_OK) != 0);
    remove(LOCKED_FILE);
}

static void test_lock_skips_invalid_and_blocked_pkgs(void) {
    reset();
    config_t c = base_cfg();
    add_pkg(&c, "com.x;reboot");
    add_pkg(&c, "com.android.systemui");
    act_lock(&c);
    CHECK(strstr(calls(), "com.x") == NULL);
    CHECK(strstr(calls(), "systemui") == NULL);
}

static void test_unlock_restores_each_pkg(void) {
    reset();
    config_t c = base_cfg();
    add_pkg(&c, "com.a");
    act_unlock(&c);
    CHECK(access(LOCKED_FILE, F_OK) != 0);
    CHECK(pos("pm|unhide|com.a") >= 0);
    CHECK(pos("pm|enable|com.a") < 0);
    CHECK(pos("pm|enable|--user|0|com.a") >= 0);
}

static void test_lockdown_and_private_space(void) {
    reset();
    setenv("FAKE_USERS",
           "Users:\n\tUserInfo{0:Owner:c13} running\n\tUserInfo{11:Личное пространство:1410} "
           "parentId=0\n    Type: android.os.usertype.profile.PRIVATE",
           1);
    config_t c = base_cfg();
    c.opt_lockdown = 1;
    c.opt_private_space = 1;
    act_lock(&c);
    CHECK(pos("am|stop-user|-f|11") >= 0);
    CHECK(pos("am|stop-user|-f|0") < 0);
    CHECK(pos("cmd|lock_settings|require-strong-auth|STRONG_AUTH_REQUIRED_AFTER_USER_LOCKDOWN") >=
          0);
}

/* ---- developer options ---- */
static void test_devopts_disabled_then_restored(void) {
    reset();
    setenv("FAKE_DEVOPTS", "1", 1);
    config_t c = base_cfg();
    c.opt_disable_devopts = 1;
    act_lock(&c);
    CHECK(pos("settings|put|global|development_settings_enabled|0") >= 0);
    clear_calls();
    act_unlock(&c);
    CHECK(pos("settings|put|global|development_settings_enabled|1") >= 0);
    CHECK(access(STATE_FILE, F_OK) != 0); /* state consumed */
}

static void test_devopts_second_lock_keeps_original_value(void) {
    reset();
    setenv("FAKE_DEVOPTS", "1", 1);
    config_t c = base_cfg();
    c.opt_disable_devopts = 1;
    act_lock(&c);
    setenv("FAKE_DEVOPTS", "0", 1); /* now off because we turned it off */
    act_lock(&c);
    clear_calls();
    act_unlock(&c);
    CHECK(pos("settings|put|global|development_settings_enabled|1") >= 0);
}

static void test_devopts_unset_is_deleted_on_restore(void) {
    reset();
    config_t c = base_cfg();
    c.opt_disable_devopts = 1;
    act_lock(&c); /* settings get -> "null" */
    clear_calls();
    act_unlock(&c);
    CHECK(pos("settings|delete|global|development_settings_enabled") >= 0);
}

/* ---- custom commands ---- */
static void test_custom_lock_cmd_runs_after_builtins(void) {
    reset();
    config_t c = base_cfg();
    add_pkg(&c, "com.a");
    strcpy(c.lock_cmd, "settings put custom lock");
    c.lock_cmd_as_root = 1;
    c.opt_disable_devopts = c.opt_private_space = c.opt_lockdown = 1;
    setenv("FAKE_USERS",
           "Users:\n  UserInfo{11:X:1} parent=0 type=android.os.usertype.profile.PRIVATE", 1);
    setenv("FAKE_LIST", "0|com.android.shell|19|lockem.combo_reminder|2000", 1);
    CHECK(act_lock(&c) == 0);
    const char *order[] = {
        "marker-present",
        "pm|disable|com.a",
        "pm|hide|com.a",
        "am|force-stop|--user|0|com.a",
        "settings|put|global|development_settings_enabled|0",
        "am|stop-user|-f|11",
        "cmd|lock_settings|require-strong-auth|STRONG_AUTH_REQUIRED_AFTER_USER_LOCKDOWN",
        "cmd|notification|list",
        "lockemd|--notifications|all",
        "cancel-verified",
        "settings|put|custom|lock"};
    long previous = -1;
    for (size_t i = 0; i < sizeof(order) / sizeof(*order); i++) {
        long current = pos(order[i]);
        CHECK(current > previous);
        previous = current;
    }
}

static void test_custom_unlock_cmd_runs_before_builtins(void) {
    reset();
    config_t c = base_cfg();
    add_pkg(&c, "com.a");
    strcpy(c.unlock_cmd, "settings put custom unlock");
    c.unlock_cmd_as_root = 1;
    act_unlock(&c);
    long custom = pos("settings|put|custom|unlock");
    CHECK(custom >= 0);
    CHECK(custom < pos("pm|unhide|com.a"));
}

static int file_has(const char *path, const char *needle);

static void test_custom_cmd_as_shell(void) {
    reset();
    config_t c = base_cfg();
    FILE *f = fopen(FAKEBIN "/timeout", "w");
    if (!f) abort();
    fputs("#!/bin/sh\nif [ \"$1\" = 60 ]; then echo custom-timeout >> " CALLS
          "; fi\nshift; exec \"$@\"\n",
          f);
    fclose(f);
    chmod(FAKEBIN "/timeout", 0755);
    strcpy(c.lock_cmd, "settings put custom 'a $b' \"it's\"; echo shell-marker");
    c.lock_cmd_as_root = 0;
    act_lock(&c);
    remove(FAKEBIN "/timeout");
    CHECK(pos("custom-timeout") >= 0);
    CHECK(!strstr(calls(), "su|"));
    CHECK(pos("settings|put|custom|a $b|it's") >= 0);
    CHECK(file_has(LOG_FILE, "custom lock cmd | shell-marker"));
}

static void test_custom_cmd_quotes_survive(void) {
    reset();
    config_t c = base_cfg();
    strcpy(c.lock_cmd, "settings put q 'a b' \"it's\"");
    c.lock_cmd_as_root = 1;
    act_lock(&c);
    CHECK(pos("settings|put|q|a b|it's") >= 0);
}

/* ---- vibration ---- */
static void test_no_buzz_when_disabled(void) {
    reset();
    config_t c = base_cfg();
    act_lock(&c);
    usleep(200 * 1000);
    CHECK(strstr(calls(), "vibrator") == NULL);
}

static void test_buzz_is_one_waveform(void) {
    reset();
    config_t c = base_cfg();
    c.opt_vibrate = 1;
    act_unlock(&c);
    CHECK(wait_count("cmd-done", 1, 3000));
    CHECK(pos("cmd|vibrator_manager|synced|-f|waveform|-a|100|255|60|0|100|255") >= 0);
    CHECK(strstr(calls(), "oneshot") == NULL);
}

static void test_buzz_falls_back_to_two_oneshots(void) {
    reset();
    setenv("FAKE_CMD_REJECT", "waveform", 1);
    config_t c = base_cfg();
    c.opt_vibrate = 1;
    act_lock(&c);
    CHECK(wait_count("cmd-done", 2, 3000));
    CHECK(count("cmd|vibrator_manager|synced|-f|oneshot|100") == 2);
}

static void test_practice_pulse_fallback(void) {
    reset();
    setenv("FAKE_CMD_REJECT", "-f", 1);
    verify_buzz();
    CHECK(wait_count("cmd-done", 1, 2000));
    CHECK(pos("cmd|vibrator_manager|synced|-f|oneshot|55") == 0);
    CHECK(pos("cmd|vibrator_manager|synced|oneshot|55") > 0);
    CHECK(pos("cmd|vibrator|vibrate|55") < 0);
}

static void test_buzz_does_not_delay_the_action(void) {
    reset();
    setenv("FAKE_CMD_SLEEP", "1", 1); /* a vibrator call that blocks for 1 s */
    config_t c = base_cfg();
    c.opt_vibrate = 1;
    add_pkg(&c, "com.a");
    long t0 = ms();
    act_lock(&c);
    long took = ms() - t0;
    CHECK(took < 800);
    CHECK(pos("pm|hide|com.a") >= 0);
    CHECK(pos("cmd-done") < 0); /* buzz still in progress in the background */
    CHECK(wait_count("cmd-done", 1, 3000));
}

/* ---- log rotation ---- */
static void make_big_log(void) {
    FILE *f = fopen(LOG_FILE, "w");
    if (!f) abort();
    for (int i = 0; i < 300 * 1024 / 64; i++) fprintf(f, "%063d\n", i);
    fclose(f);
}

static void log_lines(int n) {
    for (int i = 0; i < n; i++) log_msg("line %d", i);
}

static int file_has(const char *path, const char *needle) {
    static char buf[512 * 1024];
    FILE *f = fopen(path, "r");
    if (!f) return 0;
    size_t n = fread(buf, 1, sizeof(buf) - 1, f);
    buf[n] = 0;
    fclose(f);
    return strstr(buf, needle) != NULL;
}

/* The buzz runs in a forked copy of the daemon that shares its log. If that copy
   rotated the log, the daemon would keep writing into lockem.log.1 forever. Walk the
   daemon's 50-line rotation counter through every value with a buzz at each step,
   then check the daemon's own lines still land in lockem.log. */
static void test_buzz_child_never_rotates_daemon_log(void) {
    reset();
    make_big_log();
    for (int i = 0; i < 200 && access(LOG_FILE ".1", F_OK) != 0; i++) log_msg("sync %d", i);
    CHECK(access(LOG_FILE ".1", F_OK) == 0); /* counter now at 0 */
    remove(LOG_FILE ".1");
    make_big_log();

    config_t c = base_cfg();
    c.opt_vibrate = 1;
    for (int i = 1; i <= 60; i++) {
        act_lock(&c);
        CHECK(wait_count("cmd-done", i, 3000));
    }
    log_msg("daemon-marker");
    CHECK(file_has(LOG_FILE, "daemon-marker"));
}

static void test_daemon_rotates_big_log(void) {
    remove(LOG_FILE ".1");
    make_big_log();
    log_lines(120);
    CHECK(access(LOG_FILE ".1", F_OK) == 0);
}

static void test_profile_isolation(void) {
    config_t c = base_cfg();
    c.opt_private_space = 1;
    const char *invalid[] = {
        "",
        "garbage",
        "Users:\n  UserInfo{0:X:1} parentId=0 type=android.os.usertype.profile.PRIVATE",
        "Users:\n  UserInfo{10:X:1} parentId=1 type=android.os.usertype.profile.PRIVATE",
        "Users:\n  UserInfo{99999999999999999999:X:1} parent=0 "
        "type=android.os.usertype.profile.PRIVATE",
        "Users:\n  UserInfo{12:X:1 parent=0 type=android.os.usertype.profile.PRIVATE",
        "Users:\n  UserInfo{12:X:1} parent=0 type=android.os.usertype.profile.PRIVA",
        "Users:\n  UserInfo{12:X:1} parent=0\001 type=android.os.usertype.profile.PRIVATE",
        "Users:\n  UserInfo{012:X:1} parent=0 type=android.os.usertype.profile.PRIVATE",
        "  UserInfo{10:X:1} parentId=0\n Type: android.os.usertype.profile.PRIVATE",
        "Users:\n  UserInfo{10:Private Work:1} parentId=0\n    Type: "
        "android.os.usertype.profile.MANAGED\n"
        "\nDevice properties:\n  Max users: 5\nUser types:\n    Type: "
        "android.os.usertype.profile.PRIVATE",
        "Users:\n  UserInfo{10:X:1} parentId=01\n Type: android.os.usertype.profile.PRIVATE",
        "Users:\n  UserInfo{10:X:1} parentId=0\n  UserInfo{11:Other:1}\n Type: "
        "android.os.usertype.profile.PRIVATE",
        "Users:\n  UserInfo{12:Profile:1} parentId=0\nUser types:\n  Type: "
        "android.os.usertype.profile.PRIVATE",
        "Users:\n  UserInfo{12:Profile:1} parentId=0\n  Type: android.os.usertype.profile.PRIVATE2",
        "Users:\n  UserInfo{12:type=android.os.usertype.profile.PRIVATE :1} parentId=0",
        NULL};
    for (int i = 0; invalid[i]; i++) {
        reset();
        setenv("FAKE_USERS", invalid[i], 1);
        act_lock(&c);
        CHECK(!strstr(calls(), "stop-user"));
    }
    const char *valid[] = {"Users:\r\n\tUserInfo{12:X:1}\r\n\tParent\t=\t0\tType : "
                           "android.os.usertype.profile.PRIVATE",
                           "Users:\n  UserInfo{12:Profile:1}\n    Type: "
                           "android.os.usertype.profile.PRIVATE  \n    profileGroupId=0",
                           "Users:\n  UserInfo{12:X:1} serialNo=12 parentId=0 "
                           "type=android.os.usertype.profile.PRIVATE running",
                           "Users:\r\n  UserInfo{12:X:1}\r\n    Parent: 0\r\n    Type: "
                           "android.os.usertype.profile.PRIVATE  \r\n",
                           "Users:\n  UserInfo{12:X:1}\n    Profile group: 0\n    "
                           "type=android.os.usertype.profile.PRIVATE\nDevice properties:",
                           "Users:\n  UserInfo{12:X:1}\n    profileGroupId: 0\n    Type: "
                           "android.os.usertype.profile.PRIVATE",
                           NULL};
    for (int i = 0; valid[i]; i++) {
        reset();
        setenv("FAKE_USERS", valid[i], 1);
        act_lock(&c);
        CHECK(pos("am|stop-user|-f|12") >= 0);
    }
    reset();
    setenv("FAKE_FAIL", "dumpsys user", 1);
    act_lock(&c);
    CHECK(file_has(LOG_FILE, "WARNING: dumpsys user"));
    CHECK(!strstr(calls(), "stop-user"));
}

static void test_roles_and_fallback(void) {
    reset();
    config_t c = base_cfg();
    add_pkg(&c, "com.home");
    add_pkg(&c, "com.ime");
    add_pkg(&c, "com.dialer");
    add_pkg(&c, "com.vpn");
    add_pkg(&c, "com.second");
    add_pkg(&c, "com.calls");
    setenv("FAKE_HOME", "com.home, com.second", 1);
    setenv("FAKE_IME", "com.ime/.Service", 1);
    setenv("FAKE_DIALER", "com.dialer\ncom.calls", 1);
    act_lock(&c);
    CHECK(!strstr(calls(), "com.home") && !strstr(calls(), "com.ime") &&
          !strstr(calls(), "com.dialer"));
    CHECK(!strstr(calls(), "com.second") && !strstr(calls(), "com.calls"));
    CHECK(pos("pm|hide|com.vpn") >= 0);
    reset();
    setenv("FAKE_FAIL", "cmd role", 1);
    setenv("FAKE_RESOLVE", "priority=0\ncom.home/.Launch", 1);
    act_lock(&c);
    CHECK(!strstr(calls(), "com.home"));
    CHECK(pos("pm|hide|com.vpn") >= 0);
    CHECK(file_has(LOG_FILE, "WARNING: cannot determine default dialer"));
    clear_calls();
    setenv("FAKE_TELECOM", "com.calls", 1);
    act_lock(&c);
    CHECK(pos("cmd|telecom|get-default-dialer") >= 0);
    CHECK(pos("telecom|get-default-dialer") < 0);
    CHECK(!strstr(calls(), "com.calls"));
    clear_calls();
    setenv("FAKE_TELECOM", "Unknown command: get-default-dialer", 1);
    setenv("FAKE_LEGACY_DIALER", "diagnostic: com.vpn\ncom.calls", 1);
    act_lock(&c);
    CHECK(pos("telecom|get-default-dialer") > pos("cmd|telecom|get-default-dialer"));
    CHECK(!strstr(calls(), "com.calls"));
    CHECK(pos("pm|hide|com.vpn") >= 0);
}

static void test_devopts_errors_and_emergency(void) {
    reset();
    config_t c = base_cfg();
    c.opt_disable_devopts = 1;
    setenv("FAKE_FAIL", "settings get", 1);
    act_lock(&c);
    CHECK(access(STATE_FILE, F_OK) != 0);
    CHECK(!strstr(calls(), "settings|put"));
    unsetenv("FAKE_FAIL");
    setenv("FAKE_DEVOPTS", "1", 1);
    act_lock(&c);
    c.opt_disable_devopts = 0;
    setenv("FAKE_FAIL", "settings put", 1);
    act_unlock(&c);
    CHECK(file_has(STATE_FILE, "devopts_prev=1"));
    unsetenv("FAKE_FAIL");
    clear_calls();
    add_pkg(&c, "com.rescue");
    strcpy(c.unlock_cmd, "settings put danger 1");
    c.unlock_cmd_as_root = 1;
    act_unlock_emergency(&c);
    CHECK(!strstr(calls(), "danger"));
    CHECK(pos("pm|unhide|com.rescue") >= 0);
    CHECK(pos("settings|put|global|development_settings_enabled|1") >= 0);
    CHECK(access(STATE_FILE, F_OK) != 0);
    reset();
    c.opt_disable_devopts = 1;
    act_lock(&c);
    setenv("FAKE_FAIL", "settings delete", 1);
    act_unlock(&c);
    CHECK(file_has(STATE_FILE, "devopts_prev=null"));
}

static void test_failed_pm(void) {
    reset();
    config_t c = base_cfg();
    add_pkg(&c, "com.broken");
    setenv("FAKE_FAIL", "pm", 1);
    CHECK(act_lock(&c) == -1);
    act_unlock(&c);
    CHECK(file_has(LOG_FILE, "FAILED lock: com.broken"));
    CHECK(file_has(LOG_FILE, "FAILED unlock: com.broken"));
    CHECK(!file_has(LOG_FILE, "locked: com.broken"));
    reset();
    c = base_cfg();
    add_pkg(&c, "com.fallback");
    setenv("FAKE_FAIL", "pm enable --user", 1);
    act_unlock(&c);
    CHECK(pos("pm|enable|com.fallback") >= 0);
    CHECK(file_has(LOG_FILE, "unlocked: com.fallback"));
    setenv("FAKE_FAIL", "pm enable", 1);
    act_unlock(&c);
    CHECK(file_has(LOG_FILE, "FAILED unlock: com.fallback"));
}

static void test_command_io(void) {
    reset();
    config_t c = base_cfg();
    c.lock_cmd_as_root = 1;
    strcpy(c.lock_cmd,
           "read line || printf input-closed; sleep .1; printf -- '-joined\\ntail-marker'");
    int fds[2], saved = dup(STDIN_FILENO);
    if (saved < 0 || pipe(fds)) abort();
    CHECK(write(fds[1], "secret\n", 7) == 7);
    close(fds[1]);
    CHECK(dup2(fds[0], STDIN_FILENO) >= 0);
    act_lock(&c);
    CHECK(dup2(saved, STDIN_FILENO) >= 0);
    close(fds[0]);
    close(saved);
    CHECK(file_has(LOG_FILE, "input-closed-joined"));
    CHECK(file_has(LOG_FILE, "tail-marker"));
}

static void test_screen_probe(void) {
    reset();
    CHECK(screen_awake() == -1);
    setenv("FAKE_POWER", "mWakefulness=Awake", 1);
    CHECK(screen_awake() == 1);
    setenv("FAKE_POWER", "mWakefulness=Asleep", 1);
    CHECK(screen_awake() == 0);
    setenv("FAKE_POWER", "mWakefulness=Dozing", 1);
    CHECK(screen_awake() == 0);
    setenv("FAKE_FAIL", "dumpsys", 1);
    CHECK(screen_awake() == -1);
}

int main(void) {
    setup_fakes();
    RUN(test_command_io);
    RUN(test_screen_probe);
    RUN(test_failed_pm);
    RUN(test_devopts_errors_and_emergency);
    RUN(test_roles_and_fallback);
    RUN(test_profile_isolation);
    RUN(test_lock_hides_and_stops_each_pkg);
    RUN(test_notification_barrier);
    RUN(test_marker_failure);
    RUN(test_lock_skips_invalid_and_blocked_pkgs);
    RUN(test_unlock_restores_each_pkg);
    RUN(test_lockdown_and_private_space);
    RUN(test_devopts_disabled_then_restored);
    RUN(test_devopts_second_lock_keeps_original_value);
    RUN(test_devopts_unset_is_deleted_on_restore);
    RUN(test_custom_lock_cmd_runs_after_builtins);
    RUN(test_custom_unlock_cmd_runs_before_builtins);
    RUN(test_custom_cmd_as_shell);
    RUN(test_custom_cmd_quotes_survive);
    RUN(test_no_buzz_when_disabled);
    RUN(test_buzz_is_one_waveform);
    RUN(test_buzz_falls_back_to_two_oneshots);
    RUN(test_practice_pulse_fallback);
    RUN(test_buzz_does_not_delay_the_action);
    RUN(test_buzz_child_never_rotates_daemon_log);
    RUN(test_daemon_rotates_big_log);
    TEST_SUMMARY();
    return TEST_EXIT();
}
