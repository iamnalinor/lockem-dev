/* What the daemon decides. Every test plays the app, Android and the clock, and compares everything
   the daemon did with the expected steps, so an extra step fails too. */
#include "core.h"
#include "test.h"
#include <stdlib.h>
#include <string.h>

#define ME "0123456789abcdef"
#define LOCKEM "app.lockem"
#define VOLUME_UP COMBO_KEY_VOLUMEUP
#define VOLUME_DOWN COMBO_KEY_VOLUMEDOWN
#define LOCK_COMBO "115c,115c,115c"
#define UNLOCK_COMBO "114c,114c,114c"

static core_t core;
static int64_t now;
static char did[1 << 16]; /* every step, separated with "; " */
static bool save_works;
static char broken[256]; /* this app answers every command with a failure */

static const char *light_owes; /* in the files of light, to a daemon of full */

static void note(const char *step, const char *detail) {
    size_t used = strlen(did);
    snprintf(did + used, sizeof did - used, "%s%s%s", used ? "; " : "", step, detail);
}

static void op_send(void *context, const char *line) {
    (void)context;
    if (strncmp(line, MSG_LOG " ", 4) != 0) note("> ", line);
}
static void op_hang_up(void *context) {
    (void)context;
    note("hang up", "");
}
static void op_call(void *context) {
    (void)context;
    note("call", "");
}
static void op_hold(void *context, bool on) {
    (void)context;
    if (on) note("hold", "");
}
static void op_buzz(void *context) {
    (void)context;
    note("buzz", "");
}
static void op_run(void *context, bool hide, const char *package) {
    (void)context;
    note(hide ? "hide " : "show ", package);
}
static void op_grab(void *context, bool on) {
    (void)context;
    note(on ? "grab" : "release", "");
}
static bool op_save(void *context) {
    (void)context;
    note(save_works ? "save" : "save fails", "");
    return save_works;
}
static bool op_forget(void *context, app_list_t *left) {
    (void)context;
    if (light_owes[0]) {
        note("forget fails", "");
        return !apps_add(left, light_owes);
    }
    note("forget", "");
    return true;
}
static void op_recovered(void *context) {
    (void)context;
    note("recovered", "");
}
static void op_leave(void *context, int code) {
    (void)context;
    char text[12];
    snprintf(text, sizeof text, "%d", code);
    note("leave ", text);
}

static const core_ops_t OPS = {op_send, op_hang_up, op_call,   op_hold,      op_buzz, op_run,
                               op_grab, op_save,    op_forget, op_recovered, op_leave};

/* Compares and forgets what was done. */
#define DID(expected)                                                                              \
    do {                                                                                           \
        CHECK_STREQ(did, expected);                                                                \
        did[0] = '\0';                                                                             \
    } while (0)

static void forget_steps(void) {
    did[0] = '\0';
}

static void begin(run_mode_t mode) {
    now = 1000;
    save_works = true;
    light_owes = "";
    broken[0] = '\0';
    forget_steps();
    core_init(&core, &OPS, NULL, mode, START_APP, LOCKEM, 7, ME);
}

static void line(const char *text) {
    char copy[PROTO_LINE_MAX + 64];
    snprintf(copy, sizeof copy, "%s", text);
    core_line(&core, now, copy);
}

static void tick(void) {
    core_tick(&core, now);
}

static void wait_ms(int64_t ms) {
    int64_t end = now + ms;
    for (;;) {
        int64_t next = core_tick(&core, now);
        if (next < 0 || next > end) break;
        now = next > now ? next : now + 1;
    }
    now = end;
    tick();
}

/* Android answers all commands, one after another. */
static void android_answers(void) {
    while (core.running) {
        bool fails = !strcmp(core.current.package, broken);
        core_ran(&core, now, fails ? RAN_FAILED : RAN_OK, fails ? "no\n" : NULL);
    }
}

static void connect_app(void) {
    tick();
    core_called(&core, now, CALL_OK);
    line("hello 1 8");
}

/* An app in the given state is connected, and nothing is remembered of how it got there. */
static void ready(run_mode_t mode, const char *held, const char *arm) {
    begin(mode);
    core_start(&core, now, true);
    connect_app();
    line("config 5 " LOCK_COMBO " " UNLOCK_COMBO " 1 never 2");
    line("chosen app.a");
    line("chosen app.b");
    if (held) line(held);
    line(arm);
    forget_steps();
}

static void click(int key) {
    now += 100;
    core_key(&core, now, key, true);
    now += 100;
    core_key(&core, now, key, false);
}

static void type(int key) {
    for (int i = 0; i < 3; i++) click(key);
}

/* ---- sessions ---- */

static void test_greeting_has_everything_the_app_must_know(void) {
    begin(MODE_IS_LIGHT);
    CHECK(apps_add(&core.held, "app.a"));
    core.alone = (alone_t){true, "00000000000000d1", 3, CAUSE_COMBO};
    core_start(&core, now, true);
    tick();
    DID("call");
    core_called(&core, now, CALL_OK);
    DID("> hello 1 7 light app " ME
        "; > held app.a; > alone 00000000000000d1 3 combo; > ready 0 1");
    /* Nothing counts before the app has greeted us. */
    line("arm 1 lock");
    DID("> bye protocol; hang up");
}

static void test_silent_app_is_left_and_called_again_ever_more_rarely(void) {
    begin(MODE_IS_LIGHT);
    core_start(&core, now, true);
    tick();
    core_called(&core, now, CALL_OK);
    forget_steps();
    wait_ms(HELLO_TIMEOUT_MS);
    DID("hang up");
    wait_ms(999);
    DID("");
    wait_ms(1);
    DID("call");
    static const int64_t delays[] = {5000, 30000, 300000, 900000, 900000};
    for (int i = 0; i < 5; i++) {
        core_called(&core, now, CALL_FAILED);
        wait_ms(delays[i] - 1);
        DID("");
        wait_ms(1);
        DID("call");
    }
}

static void test_root_does_not_keep_the_app_in_memory(void) {
    ready(MODE_IS_ROOT, NULL, "arm 1 lock");
    core_session_lost(&core, now);
    wait_ms(24 * 3600 * 1000);
    DID("");
    type(VOLUME_UP);
    tick();
    DID("buzz; hold; save; call");
}

static void test_repeats_nothing_from_an_old_session(void) {
    ready(MODE_IS_LIGHT, NULL, "arm 1 lock");
    line("hide 1 app.a");
    DID("save; hide app.a");
    core_session_lost(&core, now);
    wait_ms(2000);
    DID(""); /* the command still runs, so nobody is called */
    core_ran(&core, now, RAN_OK, NULL);
    tick();
    DID("call");
    core_called(&core, now, CALL_OK);
    DID("> hello 1 7 light app " ME "; > held app.a; > ready 5 1");
}

static void test_broken_lines_end_the_session_and_keep_the_list(void) {
    static const char *const bad[] = {
        "hide 0 app.a",
        "hide 1 app-a",
        "hide 1",
        "show 1 app.a x",
        "hide 4294967296 a",
        "arm 1 later",
        "arm -1 lock",
        "ack " ME " 0",
        "ack x 1",
        "feed",
        "feed loud",
        "held 9app",
        "config 1 - - 2 never 0",
        "config 1 - - 1 never 1001",
        "config 1 115c - 1 never 0",
        "config 1 - - 1 sometimes 0",
        "chosen app.a",
        "hello 1 8",
        "bye",
        "do 0 x",
        "show  1 app.a",
        "",
    };
    for (size_t i = 0; i < sizeof bad / sizeof bad[0]; i++) {
        ready(MODE_IS_LIGHT, "held app.a", "arm 1 unlock");
        line(bad[i]);
        DID("> bye protocol; hang up");
        CHECK(core.held.count == 1);
        CHECK(core.config.revision == 5 && core.target == LISTEN_UNLOCK);
    }
    ready(MODE_IS_LIGHT, "held app.a", "arm 1 unlock");
    core_line_broken(&core, now);
    DID("> bye protocol; hang up");
}

static void test_unknown_words_are_ignored(void) {
    ready(MODE_IS_LIGHT, NULL, "arm 1 lock");
    line("sing 1 2 3 4 5 6 7 8 9");
    DID("");
    line("do 3 something");
    DID("> result 3 failed");
}

static void test_settings_are_taken_whole_or_not_at_all(void) {
    ready(MODE_IS_LIGHT, NULL, "arm 1 lock");
    line("config 6 " LOCK_COMBO " - 0 screen-off 2");
    line("chosen app.x");
    CHECK(core.config.revision == 5 && apps_have(&core.chosen, "app.b"));
    line("arm 2 lock"); /* instead of the second app */
    DID("> bye protocol; hang up");
    CHECK(core.config.revision == 5 && core.chosen.count == 2);

    ready(MODE_IS_LIGHT, NULL, "arm 1 lock");
    line("config 6 " LOCK_COMBO " - 0 screen-off 1");
    DID("");
    line("chosen app.x");
    DID("save");
    CHECK(core.config.revision == 6 && core.chosen.count == 1);
    line("config 7 - - 0 never 0");
    DID("save");
    CHECK(core.config.revision == 7 && core.chosen.count == 0);
}

static void test_app_of_another_version_can_only_return(void) {
    begin(MODE_IS_LIGHT);
    CHECK(apps_add(&core.held, "app.a"));
    core_start(&core, now, true);
    tick();
    core_called(&core, now, CALL_OK);
    line("hello 2 9");
    forget_steps();
    line("config what ever"); /* may mean anything there */
    line("arm 1 unlock");
    line("hide 1 app.b");
    DID("");
    CHECK(core.held.count == 1);
    line("show 2 app.a");
    android_answers();
    DID("show app.a; save; > result 2 ok");
    CHECK(core.held.count == 0);
}

/* ---- hiding and returning ---- */

static void test_app_is_on_disk_before_it_is_hidden(void) {
    ready(MODE_IS_LIGHT, NULL, "arm 1 none");
    line("hide 1 app.a");
    DID("save; hide app.a");
    core_ran(&core, now, RAN_OK, "text is only for failures");
    DID("> result 1 ok");
    CHECK(apps_have(&core.held, "app.a"));
}

static void test_nothing_is_hidden_without_a_record(void) {
    ready(MODE_IS_LIGHT, NULL, "arm 1 none");
    save_works = false;
    line("hide 1 app.a");
    DID("save fails; > result 1 failed");
    CHECK(core.held.count == 0);
    line("show 2 app.a"); /* returning never depends on the disk */
    android_answers();
    DID("show app.a; save fails; > result 2 ok");
}

static void test_nothing_is_hidden_before_arm_in_every_session(void) {
    ready(MODE_IS_LIGHT, NULL, "arm 1 none");
    core_session_lost(&core, now);
    wait_ms(1000);
    connect_app();
    forget_steps();
    line("hide 1 app.a");
    DID("> result 1 failed");
    line("arm 1 none");
    line("hide 2 app.a");
    DID("save; hide app.a");
}

static void test_full_hides_and_returns_nothing(void) {
    ready(MODE_IS_FULL, NULL, "arm 1 lock");
    line("hide 1 app.a");
    line("show 2 app.a");
    DID("> result 1 failed; > result 2 failed");
}

static void test_what_leaves_the_list(void) {
    static const struct {
        bool hide;
        run_result_t result;
        const char *answer;
        bool stays;
    } cases[] = {
        {true, RAN_OK, "ok", true},          {true, RAN_GONE, "gone", false},
        {true, RAN_FAILED, "failed", true},  {true, RAN_UNKNOWN, "unknown", true},
        {false, RAN_OK, "ok", false},        {false, RAN_GONE, "gone", false},
        {false, RAN_FAILED, "failed", true}, {false, RAN_UNKNOWN, "unknown", true},
    };
    for (size_t i = 0; i < sizeof cases / sizeof cases[0]; i++) {
        ready(MODE_IS_LIGHT, "held app.a", "arm 1 none");
        line(cases[i].hide ? "hide 1 app.a" : "show 1 app.a");
        forget_steps();
        core_ran(&core, now, cases[i].result, NULL);
        char expected[64];
        snprintf(expected, sizeof expected, "%s> result 1 %s", cases[i].stays ? "" : "save; ",
                 cases[i].answer);
        DID(expected);
        CHECK(apps_have(&core.held, "app.a") == cases[i].stays);
    }
}

static void test_commands_go_one_by_one(void) {
    ready(MODE_IS_LIGHT, NULL, "arm 1 none");
    line("hide 1 app.a");
    line("hide 2 app.b");
    DID("save; hide app.a; save");
    core_ran(&core, now, RAN_FAILED, " why\n");
    DID("> result 1 failed why; hide app.b");
    core_ran(&core, now, RAN_OK, NULL);
    DID("> result 2 ok");
    for (int i = 0; i < CORE_QUEUE + 1; i++) line("show 3 app.a");
    forget_steps();
    line("show 4 app.a");
    DID("> result 4 failed");
}

static void test_the_list_is_never_cut(void) {
    begin(MODE_IS_LIGHT);
    for (int i = 0; i < PROTO_HELD_LIMIT; i++) {
        char name[32];
        snprintf(name, sizeof name, "app.n%d", i);
        CHECK(apps_add(&core.held, name));
    }
    core_start(&core, now, true);
    connect_app();
    line("arm 1 none");
    forget_steps();
    line("held one.more");
    DID("");
    line("hide 1 one.more");
    DID("save; > result 1 failed");
    line("hide 2 app.n7"); /* held already, so it needs no place */
    DID("save; hide app.n7");
    android_answers();
    forget_steps();
    line("show 3 one.more");
    android_answers();
    DID("show one.more; save; > result 3 ok");
    CHECK(core.held.count == PROTO_HELD_LIMIT);
}

/* ---- combos ---- */

static void test_combo_is_sent_once_and_then_nobody_listens(void) {
    ready(MODE_IS_LIGHT, NULL, "arm 4 lock");
    type(VOLUME_UP);
    DID("buzz; > trigger " ME " 1 4 1600 lock combo; hold");
    type(VOLUME_UP);
    DID("");
    line("ack " ME " 1");
    type(VOLUME_UP);
    DID("");
    line("arm 5 unlock");
    type(VOLUME_UP);
    DID("");
    type(VOLUME_DOWN);
    DID("buzz; > trigger " ME " 2 5 4000 unlock combo; hold");
}

static void test_repeated_arm_does_not_spoil_a_combo(void) {
    ready(MODE_IS_LIGHT, NULL, "arm 1 lock");
    click(VOLUME_UP);
    click(VOLUME_UP);
    line("arm 2 lock");
    click(VOLUME_UP);
    DID("buzz; > trigger " ME " 1 2 1600 lock combo; hold");
}

static void test_both_and_which_one_wins(void) {
    static const struct {
        const char *lock;
        const char *unlock;
        int presses;
        const char *winner;
    } cases[] = {
        {"115c,115c,115c", "115c,115c,115c", 3, "unlock"},
        {"115c,115c,115c", "114c,114c,114c", 3, "lock"},
        {"114c,115c,115c,115c", "115c,115c,115c", 3, "unlock"},
    };
    for (size_t i = 0; i < sizeof cases / sizeof cases[0]; i++) {
        ready(MODE_IS_LIGHT, NULL, "arm 1 both");
        char text[PROTO_LINE_MAX];
        snprintf(text, sizeof text, "config 6 %s %s 0 never 0", cases[i].lock, cases[i].unlock);
        line(text);
        forget_steps();
        for (int press = 0; press < cases[i].presses; press++) click(VOLUME_UP);
        snprintf(text, sizeof text, "> trigger " ME " 1 1 1600 %s combo; hold", cases[i].winner);
        DID(text);
    }
    /* Both end with the same press: the longer one was meant, and nothing else happens. */
    static const struct {
        const char *combos;
        const char *winner;
    } suffixes[] = {
        {"114c,115c,115c,115c 115c,115c,115c", "lock"},
        {"115c,115c,115c 114c,115c,115c,115c", "unlock"},
    };
    for (size_t i = 0; i < sizeof suffixes / sizeof suffixes[0]; i++) {
        ready(MODE_IS_LIGHT, NULL, "arm 1 both");
        char text[PROTO_LINE_MAX];
        snprintf(text, sizeof text, "config 6 %s 0 never 0", suffixes[i].combos);
        line(text);
        forget_steps();
        click(VOLUME_DOWN);
        type(VOLUME_UP);
        snprintf(text, sizeof text, "> trigger " ME " 1 1 1800 %s combo; hold", suffixes[i].winner);
        DID(text);
    }
}

static void test_combo_works_without_a_session(void) {
    ready(MODE_IS_LIGHT, NULL, "arm 4 lock");
    core_session_lost(&core, now);
    type(VOLUME_UP);
    tick();
    DID("buzz; hold; call");
    core_called(&core, now, CALL_OK);
    forget_steps();
    line("hello 1 8");
    DID("> trigger " ME " 1 4 1600 lock combo");
    line("ack " ME " 1");
    wait_ms(ALONE_AFTER_MS);
    DID("");
}

static void test_deaf_session_is_replaced(void) {
    ready(MODE_IS_LIGHT, "held app.a", "arm 4 unlock");
    type(VOLUME_DOWN);
    forget_steps();
    wait_ms(ACK_TIMEOUT_MS);
    DID("hang up; call");
    core_called(&core, now, CALL_OK);
    forget_steps();
    line("hello 1 8");
    DID("> trigger " ME " 1 4 1600 unlock combo");
    /* The app arms the daemon in every session, and may do it before it sees the trigger. */
    line("arm 4 unlock");
    type(VOLUME_DOWN);
    DID("");
    line("ack " ME " 1");
    type(VOLUME_DOWN);
    DID("buzz; > trigger " ME " 2 4 3800 unlock combo; hold");
}

static void test_late_lock_is_forgotten(void) {
    ready(MODE_IS_LIGHT, NULL, "arm 4 both");
    core_session_lost(&core, now);
    type(VOLUME_UP);
    wait_ms(ALONE_AFTER_MS);
    CHECK(!core.trigger.active && core.target == LISTEN_BOTH);
    forget_steps();
    type(VOLUME_DOWN);
    CHECK(core.trigger.active && !core.trigger.lock);
}

static void test_old_key_state_does_not_count_after_lost_events(void) {
    ready(MODE_IS_LIGHT, NULL, "arm 1 lock");
    click(VOLUME_UP);
    click(VOLUME_UP);
    core_keys_lost(&core);
    click(VOLUME_UP);
    DID("");
    core_keys_present(&core, false);
    core_keys_present(&core, false);
    core_keys_present(&core, true);
    DID("> keys 0; > keys 1");
}

static void test_no_vibration_when_it_is_off(void) {
    ready(MODE_IS_LIGHT, NULL, "arm 1 lock");
    line("config 6 " LOCK_COMBO " - 0 never 0");
    forget_steps();
    type(VOLUME_UP);
    DID("> trigger " ME " 1 1 1600 lock combo; hold");
}

/* ---- returning without the app ---- */

static void test_daemon_returns_the_apps_alone(void) {
    ready(MODE_IS_LIGHT, "held app.a", "arm 4 unlock");
    line("held app.b");
    line("arm 4 unlock");
    core_session_lost(&core, now);
    type(VOLUME_DOWN);
    forget_steps();
    now = 1600 + ALONE_AFTER_MS - 1;
    core.call_at = -1; /* calls are tested elsewhere */
    tick();
    DID("");
    strcpy(broken, "app.a");
    now++;
    tick();
    DID("save; show app.a");
    android_answers();
    tick();
    DID("show app.b; save; call");
    CHECK(core.held.count == 1 && apps_have(&core.held, "app.a"));
    core_called(&core, now, CALL_OK);
    DID("> hello 1 7 light app " ME "; > held app.a; > alone " ME " 2 combo; > ready 5 1");
}

static void alone_with_a_rest(void) {
    ready(MODE_IS_LIGHT, "held app.a", "arm 4 unlock");
    strcpy(broken, "app.a");
    core_session_lost(&core, now);
    type(VOLUME_DOWN);
    now += ALONE_AFTER_MS;
    tick();
    android_answers();
    forget_steps();
}

static void test_app_cannot_hide_until_it_knows_about_the_return(void) {
    alone_with_a_rest();
    connect_app();
    line("arm 5 lock");
    forget_steps();
    line("hide 1 app.b");
    DID("> result 1 failed");
    line("ack " ME " 1"); /* of the trigger, not of this */
    line("hide 2 app.b");
    DID("> result 2 failed");
    line("ack " ME " 2");
    line("hide 3 app.b");
    DID("save; save; hide app.b");
}

static void test_rest_is_returned_by_one_more_combo(void) {
    alone_with_a_rest();
    broken[0] = '\0';
    type(VOLUME_DOWN);
    now += ALONE_AFTER_MS;
    core.call_at = -1;
    tick();
    android_answers();
    CHECK(core.held.count == 0);
    CHECK(strstr(did, "show app.a; save"));
    /* Nothing is left, so nothing is listened to until the app says so. */
    forget_steps();
    type(VOLUME_DOWN);
    DID("");
}

static void test_hidden_lockem_is_not_waited_for_and_comes_first(void) {
    ready(MODE_IS_ROOT, "held app.a", "arm 4 unlock");
    line("held " LOCKEM);
    line("arm 4 unlock");
    forget_steps();
    type(VOLUME_DOWN);
    DID("buzz; hang up; save; show " LOCKEM);
    android_answers();
    tick();
    DID("save; show app.a; save; call");
    CHECK(core.held.count == 0);
}

static void test_lockem_that_does_not_come_back_does_not_stop_the_rest(void) {
    ready(MODE_IS_ROOT, "held app.a", "arm 4 unlock");
    line("held " LOCKEM);
    line("held app.b");
    line("arm 4 unlock");
    strcpy(broken, LOCKEM);
    type(VOLUME_DOWN);
    android_answers();
    CHECK(core.held.count == 1 && apps_have(&core.held, LOCKEM));
}

static void test_disk_does_not_stop_the_return(void) {
    ready(MODE_IS_LIGHT, "held app.a", "arm 4 unlock");
    save_works = false;
    core_session_lost(&core, now);
    type(VOLUME_DOWN);
    now += ALONE_AFTER_MS;
    tick();
    android_answers();
    CHECK(core.held.count == 0 && core.alone.active);
}

static void test_full_keeps_calling_the_app(void) {
    ready(MODE_IS_FULL, NULL, "arm 4 unlock");
    core_session_lost(&core, now);
    type(VOLUME_DOWN);
    int calls = 0;
    int64_t last = now + 400000;
    while (now < last) {
        forget_steps();
        wait_ms(100);
        if (strstr(did, "call")) {
            calls++;
            core_called(&core, now, CALL_FAILED);
        }
        CHECK(!strstr(did, "show"));
    }
    CHECK(calls >= 10 && calls <= 30);
    CHECK(!core.trigger.active && core.target == LISTEN_UNLOCK);
}

static void test_next_daemon_goes_on(void) {
    /* The target on disk is none: the previous one stopped between a trigger and `arm`. */
    begin(MODE_IS_ROOT);
    CHECK(apps_add(&core.held, "app.a"));
    core.config = (config_t){true, 5, LOCK_COMBO, UNLOCK_COMBO, true, AUTO_IS_NEVER};
    core.start = START_BOOT;
    core_start(&core, now, true);
    tick();
    DID("call");
    core_called(&core, now, CALL_FAILED);
    type(VOLUME_DOWN);
    DID("buzz; hold; save");
    /* After a clean boot the app is not started for nothing. */
    begin(MODE_IS_ROOT);
    CHECK(apps_add(&core.held, "app.a"));
    core.target = LISTEN_UNLOCK;
    core.start = START_BOOT;
    core_start(&core, now, true);
    wait_ms(3600 * 1000);
    DID("");
}

/* ---- another Lockem, or none ---- */

static void test_lockem_is_gone(void) {
    begin(MODE_IS_LIGHT);
    CHECK(apps_add(&core.held, "app.a"));
    core_start(&core, now, true);
    tick();
    forget_steps();
    core_called(&core, now, CALL_GONE);
    DID("show app.a");
    android_answers();
    DID("save; forget; leave 0");
}

static void test_rest_is_not_forgotten_when_lockem_is_gone(void) {
    begin(MODE_IS_LIGHT);
    CHECK(apps_add(&core.held, "app.a") && apps_add(&core.held, "app.b"));
    strcpy(broken, "app.a");
    core_start(&core, now, true);
    tick();
    forget_steps();
    core_called(&core, now, CALL_GONE);
    android_answers();
    DID("show app.a; show app.b; save; leave 0");
    CHECK(core.held.count == 1 && apps_have(&core.held, "app.a"));
}

static void test_untrusted_lockem_gets_no_answer(void) {
    begin(MODE_IS_LIGHT);
    CHECK(apps_add(&core.held, "app.a"));
    CHECK(apps_add(&core.held, "app.b"));
    strcpy(broken, "app.a");
    core_start(&core, now, true);
    tick();
    forget_steps();
    core_called(&core, now, CALL_UNTRUSTED);
    android_answers();
    DID("show app.a; show app.b; save; leave 3");
}

static void test_goodbyes(void) {
    static const struct {
        const char *line;
        const char *all_back;
        const char *one_stays;
    } cases[] = {
        {"bye mode", "show app.a; save; > bye mode; leave 0", "show app.a; > held app.a; > stay 1"},
        {"bye reset", "show app.a; save; forget; > bye reset; leave 0",
         "show app.a; > held app.a; > stay 1"},
        {"bye reset-force", "show app.a; save; forget; > bye reset-force; leave 0",
         "show app.a; forget; > bye reset-force; leave 0"},
    };
    for (size_t i = 0; i < sizeof cases / sizeof cases[0]; i++) {
        ready(MODE_IS_LIGHT, "held app.a", "arm 1 unlock");
        line(cases[i].line);
        android_answers();
        DID(cases[i].all_back);
        ready(MODE_IS_LIGHT, "held app.a", "arm 1 unlock");
        strcpy(broken, "app.a");
        line(cases[i].line);
        android_answers();
        DID(cases[i].one_stays);
    }
    /* It stays and works. */
    ready(MODE_IS_LIGHT, "held app.a", "arm 1 unlock");
    strcpy(broken, "app.a");
    line("bye reset");
    android_answers();
    forget_steps();
    type(VOLUME_DOWN);
    DID("buzz; > trigger " ME " 1 1 1600 unlock combo; hold");

    static const char *const others[] = {"bye busy", "bye replaced", "bye upgrade", "bye protocol"};
    for (size_t i = 0; i < sizeof others / sizeof others[0]; i++) {
        ready(MODE_IS_LIGHT, "held app.a", "arm 1 unlock");
        line(others[i]);
        DID("hang up");
        wait_ms(1000);
        DID("call");
    }
}

static void test_goodbye_during_other_commands(void) {
    ready(MODE_IS_LIGHT, "held app.a", "arm 1 unlock");
    line("show 1 app.b");
    line("show 2 app.c");
    line("bye reset");
    android_answers();
    CHECK(core.held.count == 0);
    CHECK(strstr(did, "> bye reset; leave 0"));
}

/* ---- the command from a computer ---- */

static void test_recover_asks_the_app_for_its_present_list(void) {
    ready(MODE_IS_LIGHT, "held app.a", "arm 1 lock");
    line("config 6 - - 1 never 1");
    line("chosen app.c");
    forget_steps();
    core_wake(&core, now, true);
    DID("> trigger " ME " 1 1 1000 unlock computer; hold");
    /* The last list may be old, so nothing of it is held before Lockem has answered. */
    CHECK(core.held.count == 1);
    line("held app.d");
    line("show 1 app.e");
    line("ack " ME " 1");
    DID("save; show app.e; recovered");
    CHECK(core.held.count == 2 && !apps_have(&core.held, "app.c"));
    CHECK(core.targets_from == LIST_APP && core.targets.count == 3);
    CHECK(apps_have(&core.targets, "app.a") && apps_have(&core.targets, "app.d") &&
          apps_have(&core.targets, "app.e"));
}

static void test_recover_uses_the_last_list_when_nobody_answers(void) {
    ready(MODE_IS_LIGHT, NULL, "arm 1 lock");
    core_session_lost(&core, now);
    core_wake(&core, now, true);
    now += ALONE_AFTER_MS;
    core.call_at = -1;
    forget_steps();
    tick();
    android_answers();
    DID("save; show app.a; save; show app.b; save; recovered");
    CHECK(core.targets_from == LIST_COPY && core.targets.count == 2);
    /* Lockem hears about it later, and a second request starts over. */
    core_wake(&core, now, true);
    CHECK(core.trigger.active && core.alone.active);
}

static void test_recover_without_any_list(void) {
    begin(MODE_IS_LIGHT);
    CHECK(apps_add(&core.held, "app.a"));
    core_start(&core, now, true);
    core_wake(&core, now, true);
    now += ALONE_AFTER_MS;
    tick();
    android_answers();
    CHECK(strstr(did, "show app.a; save; recovered"));
    CHECK(core.targets_from == LIST_NONE && core.targets.count == 1);
}

/* Lockem has lost its data, does not know its mode any more and sends every daemon away. */
static void test_recover_comes_before_the_goodbye(void) {
    begin(MODE_IS_LIGHT);
    CHECK(apps_add(&core.chosen, "app.b"));
    core.chosen_known = true;
    core.start = START_COMPUTER;
    core_start(&core, now, true);
    core_wake(&core, now, true);
    tick();
    core_called(&core, now, CALL_OK);
    forget_steps();
    line("bye mode");
    DID("save; show app.b");
    android_answers();
    DID("save; recovered; > bye mode; leave 0");
    CHECK(core.targets_from == LIST_COPY && apps_have(&core.targets, "app.b"));
}

static void test_recover_waits_for_the_return_that_runs(void) {
    ready(MODE_IS_LIGHT, "held app.a", "arm 1 unlock");
    core_session_lost(&core, now);
    type(VOLUME_DOWN);
    now += ALONE_AFTER_MS;
    tick();
    core_wake(&core, now, true);
    CHECK(!core.trigger.active);
    android_answers();
    tick();
    CHECK(core.trigger.active && !strcmp(core.trigger.cause, CAUSE_COMPUTER));
}

/* ---- who finishes the return ---- */

static void test_app_that_dies_after_ack_is_called_at_once(void) {
    static const run_mode_t modes[] = {MODE_IS_LIGHT, MODE_IS_ROOT};
    for (int i = 0; i < 2; i++) {
        ready(modes[i], "held app.a", "arm 1 unlock");
        type(VOLUME_DOWN);
        line("ack " ME " 1");
        now += 2 * ALONE_AFTER_MS;
        forget_steps();
        tick();
        DID(""); /* the app has taken over */
        core_session_lost(&core, now);
        tick();
        DID("call");
        core_called(&core, now, CALL_FAILED);
        forget_steps();
        type(VOLUME_DOWN);
        CHECK(strstr(did, "buzz")); /* and the person can ask again */
    }
}

static void test_app_of_another_version_arms_only_the_way_back(void) {
    ready(MODE_IS_LIGHT, "held app.a", "arm 1 lock");
    core_session_lost(&core, now);
    wait_ms(1000);
    core_called(&core, now, CALL_OK);
    line("hello 2 9");
    line("arm 2 lock");
    forget_steps();
    type(VOLUME_UP);
    DID("");
    line("arm 2 both");
    type(VOLUME_UP);
    DID("");
    type(VOLUME_DOWN);
    CHECK(strstr(did, "unlock combo"));
}

static void test_busy_app_is_called_again_in_root_too(void) {
    begin(MODE_IS_ROOT);
    core_start(&core, now, true);
    tick();
    core_called(&core, now, CALL_OK);
    forget_steps();
    line("bye busy"); /* instead of a greeting */
    DID("hang up");
    wait_ms(1000);
    DID("call");
    core_called(&core, now, CALL_OK);
    forget_steps();
    line("bye mode");
    DID("> bye mode; leave 0");
}

/* ---- the screen ---- */

static void ready_for_auto(const char *when) {
    ready(MODE_IS_LIGHT, NULL, "arm 1 lock");
    char text[128];
    snprintf(text, sizeof text, "config 6 " LOCK_COMBO " - 1 %s 0", when);
    line(text);
    forget_steps();
}

static void test_screen_off_locks_once(void) {
    ready_for_auto("screen-off");
    CHECK(core_wants_screen(&core));
    core_screen(&core, now, 0, true);
    core_screen(&core, now, 10, false);
    DID("> trigger " ME " 1 1 1000 lock auto; hold"); /* without vibration */
    line("ack " ME " 1");
    line("arm 1 lock"); /* refused */
    core_screen(&core, now, 20, false);
    CHECK(core.trigger.active == false);
}

static void test_start_in_the_dark_does_not_lock(void) {
    ready_for_auto("screen-off");
    core_screen(&core, now, 0, false);
    core_screen(&core, now, 10, false);
    DID("");
    core_screen(&core, now, 20, true);
    core_screen(&core, now, 30, false);
    DID("> trigger " ME " 1 1 1000 lock auto; hold");
}

static void test_five_minutes_include_sleep(void) {
    ready_for_auto("five-minutes-off");
    core_screen(&core, now, 0, true);
    core_screen(&core, now, 1000, false);
    core_screen(&core, now, 300999, false);
    DID("");
    core_screen(&core, now, 301000, false);
    DID("> trigger " ME " 1 1 1000 lock auto; hold");
}

static void test_auto_lock_only_while_everything_is_in_view(void) {
    ready_for_auto("screen-off");
    line("arm 2 both");
    CHECK(!core_wants_screen(&core));
    core_screen(&core, now, 0, true);
    core_screen(&core, now, 10, false);
    DID("");
    ready(MODE_IS_LIGHT, NULL, "arm 1 lock");
    CHECK(!core_wants_screen(&core)); /* never */
}

/* ---- recording ---- */

static void test_keys_go_to_the_app_only_while_it_asks(void) {
    ready(MODE_IS_LIGHT, NULL, "arm 1 none");
    click(VOLUME_UP);
    DID("");
    line("feed watch");
    core_key(&core, 5000, VOLUME_UP, true);
    core_key(&core, 5100, VOLUME_UP, false);
    core_key(&core, 5200, 30, true);
    DID("> key 5000 115 1; > key 5100 115 0");
    line("feed off");
    click(VOLUME_UP);
    DID("");
}

static void test_grab_ends_when_the_app_stops_asking(void) {
    ready(MODE_IS_LIGHT, NULL, "arm 1 none");
    line("feed grab");
    DID("grab");
    wait_ms(GRAB_RENEW_MS);
    line("feed grab");
    wait_ms(GRAB_LEASE_MS - 1);
    DID("");
    wait_ms(1);
    DID("release");

    line("feed grab");
    core_session_lost(&core, now);
    DID("grab; release");
}

static void test_combo_works_while_keys_are_grabbed(void) {
    ready(MODE_IS_LIGHT, NULL, "arm 1 lock");
    line("feed grab");
    type(VOLUME_UP);
    CHECK(strstr(did, "> trigger"));
}

static void test_debts_are_saved_when_the_session_breaks(void) {
    ready(MODE_IS_LIGHT, NULL, "arm 4 lock");
    line("held app.a");
    forget_steps();
    core_session_lost(&core, now);
    CHECK(strstr(did, "save") != NULL);
}

static void test_nobody_sleeps_through_the_five_minutes(void) {
    ready_for_auto("five-minutes-off");
    core_screen(&core, now, 0, true);
    core_screen(&core, now, 1000, false);
    /* The phone slept all this time, and a person has just turned the screen on. */
    core_screen(&core, now, 301000, true);
    CHECK(core.trigger.active && core.trigger.lock);

    ready_for_auto("five-minutes-off");
    core_screen(&core, now, 1000, false);
    core_screen(&core, now, 300999, true);
    core_screen(&core, now, 301000, true);
    CHECK(!core.trigger.active);
}

static void test_damaged_file_is_kept_until_the_app_sends_its_list(void) {
    begin(MODE_IS_LIGHT);
    core.damaged = true;
    core_start(&core, now, true);
    connect_app();
    forget_steps();
    line("bye reset");
    DID("> stay 0");
    line("config 5 " LOCK_COMBO " " UNLOCK_COMBO " 1 never 0");
    line("bye reset");
    DID("save; forget; > bye reset; leave 0");
}

static void test_full_stays_for_the_apps_of_light(void) {
    ready(MODE_IS_FULL, NULL, "arm 4 lock");
    line("feed grab");
    light_owes = "app.b";
    forget_steps();
    line("bye reset");
    DID("release; forget fails; > held app.b; > stay 1");
    light_owes = "";
    line("bye reset");
    DID("forget; > bye reset; leave 0");
}

/* ---- volume down after a boot ---- */

static void boot(const char *held, int64_t down_after, int64_t down_for) {
    begin(MODE_IS_ROOT);
    if (held) CHECK(apps_add(&core.held, held));
    core.target = held ? LISTEN_UNLOCK : LISTEN_LOCK;
    core.config = (config_t){true, 5, LOCK_COMBO, UNLOCK_COMBO, true, AUTO_IS_NEVER};
    core.start = START_BOOT;
    core_start(&core, now, true);
    core_boot_window(&core, now, "boot-1", down_after < 0);
    CHECK_STREQ(core.boot_id, "boot-1");
    forget_steps();
    if (down_after >= 0) {
        wait_ms(down_after);
        core_key(&core, now, VOLUME_DOWN, true);
    }
    wait_ms(down_for);
    core_key(&core, now, VOLUME_DOWN, false);
}

static void test_volume_down_after_a_boot_returns_everything(void) {
    boot("app.a", 1000, BOOT_KEY_HOLD_MS);
    DID("buzz; hold; save; call");
    CHECK_STREQ(core.trigger.cause, CAUSE_BOOT_KEY);
    boot("app.a", -1, BOOT_KEY_HOLD_MS); /* held since before the window */
    CHECK(core.trigger.active);
    boot("app.a", 1000, BOOT_KEY_HOLD_MS - 1);
    CHECK(!core.trigger.active);
    /* Only the beginning has to be in time. */
    boot("app.a", 5000, BOOT_KEY_HOLD_MS);
    CHECK(core.trigger.active);
    boot("app.a", 5000, BOOT_KEY_HOLD_MS - 1);
    CHECK(!core.trigger.active);
    core_key(&core, now, VOLUME_DOWN, true); /* once more, but too late */
    wait_ms(BOOT_KEY_HOLD_MS);
    CHECK(!core.trigger.active);
    boot("app.a", BOOT_KEY_WINDOW_MS + 1, BOOT_KEY_HOLD_MS);
    CHECK(!core.trigger.active);
    boot(NULL, 1000, BOOT_KEY_HOLD_MS); /* everything is in view */
    CHECK(!core.trigger.active);
    /* Once for every boot. */
    boot("app.a", 1000, 1);
    core_boot_window(&core, now, "boot-1", true);
    wait_ms(BOOT_KEY_HOLD_MS);
    CHECK(!core.trigger.active);
}

int main(void) {
    RUN(test_greeting_has_everything_the_app_must_know);
    RUN(test_silent_app_is_left_and_called_again_ever_more_rarely);
    RUN(test_root_does_not_keep_the_app_in_memory);
    RUN(test_repeats_nothing_from_an_old_session);
    RUN(test_broken_lines_end_the_session_and_keep_the_list);
    RUN(test_unknown_words_are_ignored);
    RUN(test_settings_are_taken_whole_or_not_at_all);
    RUN(test_app_of_another_version_can_only_return);
    RUN(test_app_is_on_disk_before_it_is_hidden);
    RUN(test_nothing_is_hidden_without_a_record);
    RUN(test_nothing_is_hidden_before_arm_in_every_session);
    RUN(test_full_hides_and_returns_nothing);
    RUN(test_what_leaves_the_list);
    RUN(test_commands_go_one_by_one);
    RUN(test_the_list_is_never_cut);
    RUN(test_combo_is_sent_once_and_then_nobody_listens);
    RUN(test_repeated_arm_does_not_spoil_a_combo);
    RUN(test_both_and_which_one_wins);
    RUN(test_combo_works_without_a_session);
    RUN(test_deaf_session_is_replaced);
    RUN(test_late_lock_is_forgotten);
    RUN(test_old_key_state_does_not_count_after_lost_events);
    RUN(test_no_vibration_when_it_is_off);
    RUN(test_daemon_returns_the_apps_alone);
    RUN(test_app_cannot_hide_until_it_knows_about_the_return);
    RUN(test_rest_is_returned_by_one_more_combo);
    RUN(test_hidden_lockem_is_not_waited_for_and_comes_first);
    RUN(test_lockem_that_does_not_come_back_does_not_stop_the_rest);
    RUN(test_disk_does_not_stop_the_return);
    RUN(test_full_keeps_calling_the_app);
    RUN(test_next_daemon_goes_on);
    RUN(test_lockem_is_gone);
    RUN(test_rest_is_not_forgotten_when_lockem_is_gone);
    RUN(test_untrusted_lockem_gets_no_answer);
    RUN(test_goodbyes);
    RUN(test_goodbye_during_other_commands);
    RUN(test_recover_asks_the_app_for_its_present_list);
    RUN(test_recover_uses_the_last_list_when_nobody_answers);
    RUN(test_recover_without_any_list);
    RUN(test_recover_comes_before_the_goodbye);
    RUN(test_recover_waits_for_the_return_that_runs);
    RUN(test_app_that_dies_after_ack_is_called_at_once);
    RUN(test_app_of_another_version_arms_only_the_way_back);
    RUN(test_busy_app_is_called_again_in_root_too);
    RUN(test_screen_off_locks_once);
    RUN(test_start_in_the_dark_does_not_lock);
    RUN(test_five_minutes_include_sleep);
    RUN(test_auto_lock_only_while_everything_is_in_view);
    RUN(test_keys_go_to_the_app_only_while_it_asks);
    RUN(test_grab_ends_when_the_app_stops_asking);
    RUN(test_combo_works_while_keys_are_grabbed);
    RUN(test_debts_are_saved_when_the_session_breaks);
    RUN(test_nobody_sleeps_through_the_five_minutes);
    RUN(test_damaged_file_is_kept_until_the_app_sends_its_list);
    RUN(test_full_stays_for_the_apps_of_light);
    RUN(test_volume_down_after_a_boot_returns_everything);
    TEST_SUMMARY();
    return TEST_EXIT();
}
