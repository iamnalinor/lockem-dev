/* Any bytes from the app: no crash, and no app is ever forgotten. */
#include "core.h"
#include <stdlib.h>
#include <string.h>

int LLVMFuzzerTestOneInput(const unsigned char *data, size_t size);

static core_t core;
static bool left, connected_now;
static int64_t now;

static void op_send(void *context, const char *line) {
    (void)context;
    if (strlen(line) >= PROTO_LINE_MAX) abort();
}

static void op_hang_up(void *context) {
    (void)context;
    connected_now = false;
}

static bool op_forget(void *context, app_list_t *names) {
    (void)context;
    (void)names;
    return true;
}

static void op_nothing(void *context) {
    (void)context;
}

static void op_switch(void *context, bool on) {
    (void)context;
    (void)on;
}

static void op_run(void *context, bool hide, const char *package) {
    (void)context;
    /* What is about to be hidden must be on the list. */
    if (hide && !apps_have(&core.held, package)) abort();
}

static bool op_save(void *context) {
    (void)context;
    return true;
}

static void op_leave(void *context, int code) {
    (void)context;
    (void)code;
    left = true;
}

static const core_ops_t OPS = {
    .send = op_send,
    .hang_up = op_hang_up,
    .call = op_nothing,
    .hold = op_switch,
    .buzz = op_nothing,
    .run = op_run,
    .grab = op_switch,
    .save = op_save,
    .forget = op_forget,
    .recovered = op_nothing,
    .leave = op_leave,
};

static void connect_app(void) {
    core_wake(&core, now, false);
    core_tick(&core, now);
    if (core.session != SESSION_CALLING) return;
    connected_now = true;
    core_called(&core, now, CALL_OK);
    char hello[] = "hello 1 7";
    core_line(&core, now, hello);
}

int LLVMFuzzerTestOneInput(const unsigned char *data, size_t size) {
    if (!size) return 0;
    run_mode_t mode = data[0] % 3 == 0   ? MODE_IS_FULL
                      : data[0] % 3 == 1 ? MODE_IS_LIGHT
                                         : MODE_IS_ROOT;
    left = connected_now = false;
    now = 1000;
    core_init(&core, &OPS, NULL, mode, START_APP, "app.lockem", 7, "00000000000000d1");
    if (mode != MODE_IS_FULL) apps_add(&core.held, "app.first");
    core_start(&core, now, true);
    connect_app();
    char line[PROTO_LINE_MAX];
    size_t used = 0;
    for (size_t i = 1; i < size && !left; i++) {
        now++;
        if (data[i] == '\0' || used == sizeof line - 1) {
            used = 0;
            if (connected_now) core_line_broken(&core, now);
        } else if (data[i] != '\n') {
            line[used++] = (char)data[i];
        } else {
            line[used] = '\0';
            used = 0;
            if (connected_now) core_line(&core, now, line);
            /* Android refuses everything, so nothing may leave the list. */
            if (!left && core.running) core_ran(&core, now, RAN_FAILED, line);
            if (!left) core_tick(&core, now);
            if (!left && !connected_now) connect_app();
        }
        if (!left && mode != MODE_IS_FULL && !apps_have(&core.held, "app.first")) abort();
    }
    return 0;
}
