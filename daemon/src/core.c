#include "core.h"
#include "message.h"
#include "pkgname.h"
#include <inttypes.h>
#include <stdarg.h>
#include <stdio.h>
#include <string.h>
#include <time.h>

#define SEQUENCE_MAX 4294967295
#define FIVE_MINUTES_MS (5 * 60 * 1000)
/* After the session ended. Then every 15 minutes. */
static const int64_t CALL_DELAYS_MS[] = {1000, 5000, 30000, 300000, 900000};
/* In full nobody but the app can return anything, so the daemon keeps calling it. */
enum { FULL_CALL_MS = 30000, FULL_CALLS = 10 };

static void return_step(core_t *core, int64_t now);

/* ---- lists ---- */

static int apps_find(const app_list_t *apps, const char *package) {
    for (int i = 0; i < apps->count; i++)
        if (!strcmp(apps->names[i], package)) return i;
    return -1;
}

bool apps_have(const app_list_t *apps, const char *package) {
    return apps_find(apps, package) >= 0;
}

bool apps_add(app_list_t *apps, const char *package) {
    if (apps_have(apps, package)) return true;
    if (apps->count == PROTO_HELD_LIMIT || strlen(package) >= PROTO_PACKAGE_MAX) return false;
    strcpy(apps->names[apps->count++], package);
    return true;
}

static void held_remove(core_t *core, const char *package) {
    int i = apps_find(&core->held, package);
    if (i < 0) return;
    core->held.count--;
    memmove(core->held.names[i], core->held.names[i + 1],
            (size_t)(core->held.count - i) * sizeof core->held.names[0]);
    /* The return goes through the list while it changes. */
    if (i < core->return_next) core->return_next--;
}

/* ---- talking ---- */

static void say(core_t *core, const char *format, ...) __attribute__((format(printf, 2, 3)));
static void say(core_t *core, const char *format, ...) {
    char line[PROTO_LINE_MAX];
    va_list arguments;
    va_start(arguments, format);
    vsnprintf(line, sizeof line, format, arguments);
    va_end(arguments);
    core->ops->send(core->context, line);
}

static bool connected(const core_t *core) {
    return core->session == SESSION_GREETED || core->session == SESSION_OPEN;
}

void core_log(core_t *core, char level, const char *event, int code) {
    char line[96];
    snprintf(line, sizeof line, MSG_LOG " %" PRId64 " %c %s %d", (int64_t)time(NULL), level, event,
             code);
    if (core->session == SESSION_OPEN) {
        core->ops->send(core->context, line);
        return;
    }
    /* The oldest ones are the cause, so a full list keeps them. */
    if (core->log_count < CORE_LOGS) strcpy(core->logs[core->log_count++], line);
}

static bool save(core_t *core) {
    if (core->mode == MODE_IS_FULL) return true;
    if (!core->damaged && core->ops->save(core->context)) return true;
    core_log(core, 'e', LOG_STATE_NOT_SAVED, 0);
    return false;
}

/* ---- listening ---- */

static listen_t wanted_target(const core_t *core) {
    if (core->trigger.active || core->returning != RETURN_NONE) return LISTEN_NONE;
    /* What the daemon could not return by itself is returned by one more combo. */
    if (core->alone.active) return core->held.count ? LISTEN_UNLOCK : LISTEN_NONE;
    /* Nobody but the daemon is there for the apps that are still hidden. */
    if (core->target == LISTEN_NONE && core->held.count && core->session != SESSION_OPEN)
        return LISTEN_UNLOCK;
    return core->target;
}

static void set_targets(core_t *core) {
    bool lock = core->listening == LISTEN_LOCK || core->listening == LISTEN_BOTH;
    bool unlock = core->listening == LISTEN_UNLOCK || core->listening == LISTEN_BOTH;
    combo_recognizer_set_target(&core->lock_recognizer,
                                lock && core->has_lock_combo ? &core->lock_combo : NULL);
    combo_recognizer_set_target(&core->unlock_recognizer,
                                unlock && core->has_unlock_combo ? &core->unlock_combo : NULL);
}

/* What was typed stays when nothing changes, so a repeated `arm` does not spoil a combo. */
static void listen_again(core_t *core) {
    listen_t target = wanted_target(core);
    if (target == core->listening) return;
    core->listening = target;
    /* Nobody looks at the screen until the next time. */
    if (target != LISTEN_LOCK) core->screen_known = false;
    set_targets(core);
}

static void read_combos(core_t *core) {
    const config_t *config = &core->config;
    core->has_lock_combo =
        combo_parse(config->lock_text, strlen(config->lock_text), &core->lock_combo);
    core->has_unlock_combo =
        combo_parse(config->unlock_text, strlen(config->unlock_text), &core->unlock_combo);
    set_targets(core);
}

static void set_feed(core_t *core, feed_t feed, int64_t now) {
    if (feed == FEED_IS_GRAB) core->grab_ends_at = now + GRAB_LEASE_MS;
    if ((core->feed == FEED_IS_GRAB) != (feed == FEED_IS_GRAB))
        core->ops->grab(core->context, feed == FEED_IS_GRAB);
    core->feed = feed;
}

/* ---- sessions ---- */

static void plan_call(core_t *core, int64_t at) {
    if (core->call_at < 0 || at < core->call_at) core->call_at = at;
}

/* Call the app now, or right after what keeps the daemon from it. */
static void call_soon(core_t *core, int64_t now) {
    if (core->session == SESSION_NONE) plan_call(core, now);
}

static void plan_next_call(core_t *core, int64_t now) {
    int last = (int)(sizeof CALL_DELAYS_MS / sizeof CALL_DELAYS_MS[0]) - 1;
    int64_t delay = CALL_DELAYS_MS[core->calls_failed < last ? core->calls_failed : last];
    core->calls_failed++;
    /* While a person waits for an answer. */
    if (core->trigger.active) {
        bool often = now < core->trigger.ms + ALONE_AFTER_MS;
        plan_call(core, often ? now + CALL_DELAYS_MS[0] : core->trigger.act_at);
        return;
    }
    bool unfinished = core->owes_arm || (core->target == LISTEN_NONE && core->held.count);
    /* In root the app is not kept in memory for nothing. */
    if (core->mode == MODE_IS_ROOT && !core->alone.active && !core->recover_waits && !unfinished &&
        !core->sent_away)
        return;
    plan_call(core, core->owes_arm && core->calls_failed == 1 ? now : now + delay);
}

static void end_session(core_t *core, int64_t now) {
    if (core->session == SESSION_NONE) return;
    if (core->held_unsaved) save(core);
    core->held_unsaved = false;
    core->session = SESSION_NONE;
    core->session_ends_at = -1;
    core->armed = false;
    core->chosen_left = -1;
    set_feed(core, FEED_IS_OFF, now);
    /* Commands that have not started are forgotten: for the app they end as unknown. */
    int kept = 0;
    for (int i = 0; i < core->queued; i++)
        if (!core->queue[i].id) core->queue[kept++] = core->queue[i];
    core->queued = kept;
    listen_again(core);
    plan_next_call(core, now);
}

static void hang_up(core_t *core, int64_t now) {
    if (connected(core)) core->ops->hang_up(core->context);
    end_session(core, now);
}

static void break_rules(core_t *core, int64_t now) {
    say(core, MSG_BYE " " BYE_PROTOCOL);
    hang_up(core, now);
}

void core_line_broken(core_t *core, int64_t now) {
    if (connected(core)) break_rules(core, now);
}

void core_session_lost(core_t *core, int64_t now) {
    if (connected(core)) end_session(core, now);
}

static const char *mode_word(run_mode_t mode) {
    return mode == MODE_IS_FULL ? MODE_FULL : mode == MODE_IS_LIGHT ? MODE_LIGHT : MODE_ROOT;
}

static void greet(core_t *core, int64_t now) {
    core->session = SESSION_GREETED;
    core->session_ends_at = now + HELLO_TIMEOUT_MS;
    say(core, MSG_HELLO " %" PRId64 " %" PRId64 " %s %s %s", core->protocol, core->version_code,
        mode_word(core->mode), core->start, core->daemon);
    for (int i = 0; i < core->held.count; i++) say(core, MSG_HELD " %s", core->held.names[i]);
    if (core->alone.active)
        say(core, MSG_ALONE " %s %" PRId64 " %s", core->alone.daemon, core->alone.sequence,
            core->alone.cause);
    say(core, MSG_READY " %" PRId64 " %d", core->config.revision, core->has_keys);
}

static void orphaned(core_t *core, int64_t now, int exit_code) {
    if (core->returning == RETURN_ORPHAN) return;
    if (exit_code == EXIT_UNTRUSTED) core_log(core, 'e', LOG_UNTRUSTED, 0);
    core->trigger.active = false;
    core->orphan_exit = exit_code;
    core->returning = RETURN_ORPHAN;
    core->return_next = 0;
    core->return_self_done = false;
    listen_again(core);
    return_step(core, now);
}

void core_called(core_t *core, int64_t now, call_result_t result) {
    if (core->session != SESSION_CALLING) return;
    if (result == CALL_OK) {
        greet(core, now);
        return;
    }
    end_session(core, now);
    if (result == CALL_GONE)
        orphaned(core, now, EXIT_STARTED);
    else if (result == CALL_UNTRUSTED)
        orphaned(core, now, EXIT_UNTRUSTED);
    else
        core_log(core, 'w', LOG_COURIER_FAILED, core->calls_failed);
}

/* ---- commands of Android's package manager, strictly one at a time ---- */

static void run_next(core_t *core) {
    if (core->running || !core->queued) return;
    core->current = core->queue[0];
    core->queued--;
    memmove(&core->queue[0], &core->queue[1], (size_t)core->queued * sizeof core->queue[0]);
    core->running = true;
    core->ops->run(core->context, core->current.hide, core->current.package);
}

static bool enqueue(core_t *core, int64_t id, bool hide, const char *package) {
    if (core->queued == CORE_QUEUE) return false;
    command_t *command = &core->queue[core->queued++];
    *command = (command_t){.id = id, .hide = hide};
    strcpy(command->package, package);
    run_next(core);
    return true;
}

static void command_hide(core_t *core, int64_t id, const char *package) {
    bool known = apps_have(&core->held, package);
    /* An app that the daemon has just returned is not hidden by an old command. */
    bool allowed = core->mode != MODE_IS_FULL && core->app_speaks_ours && core->armed &&
                   !core->alone.active && core->returning == RETURN_NONE &&
                   core->queued < CORE_QUEUE;
    if (allowed && !apps_add(&core->held, package)) {
        core_log(core, 'e', LOG_HELD_OVERFLOW, core->held.count);
        allowed = false;
    }
    if (allowed && !save(core)) {
        if (!known) held_remove(core, package);
        allowed = false;
    }
    if (!allowed || !enqueue(core, id, true, package))
        say(core, MSG_RESULT " %" PRId64 " " RESULT_FAILED, id);
}

void core_ran(core_t *core, int64_t now, run_result_t result, const char *text) {
    if (!core->running) return;
    core->running = false;
    command_t done = core->current;
    if (result == RAN_GONE || (result == RAN_OK && !done.hide)) {
        held_remove(core, done.package);
        save(core);
    }
    if (done.id && core->session == SESSION_OPEN) {
        static const char *const words[] = {[RAN_OK] = RESULT_OK,
                                            [RAN_GONE] = RESULT_GONE,
                                            [RAN_FAILED] = RESULT_FAILED,
                                            [RAN_UNKNOWN] = RESULT_UNKNOWN};
        char clean[PROTO_TEXT_MAX] = "";
        if (text && result != RAN_OK) text_clean(text, clean);
        say(core, MSG_RESULT " %" PRId64 " %s%s%s", done.id, words[result], clean[0] ? " " : "",
            clean);
    }
    if (!done.id && core->returning != RETURN_NONE) {
        if (!strcmp(done.package, core->package) && !core->return_self_done)
            core->return_self_done = true;
        else if (core->return_next < core->held.count &&
                 !strcmp(core->held.names[core->return_next], done.package))
            core->return_next++; /* it did not come back */
    }
    return_step(core, now);
    run_next(core);
}

/* ---- returning without the app ---- */

static void add_all(core_t *core, app_list_t *to, const app_list_t *from) {
    for (int i = 0; i < from->count; i++)
        if (!apps_add(to, from->names[i])) core_log(core, 'e', LOG_HELD_OVERFLOW, to->count);
}

/* Lockem has not answered, so its last list is the best one there is. */
static void recover_from_copy(core_t *core) {
    add_all(core, &core->held, &core->chosen);
    add_all(core, &core->targets, &core->held);
    core->targets_from = core->chosen_known ? LIST_COPY : LIST_NONE;
    core->recover_runs = true;
}

static void finish_recover(core_t *core) {
    if (core->recover_runs) core->ops->recovered(core->context);
    core->recover_runs = false;
}

static void finish_alone(core_t *core, int64_t now) {
    finish_recover(core);
    core_log(core, 'w', LOG_ACTED_ALONE, core->held.count);
    core->calls_failed = 0;
    listen_again(core);
    call_soon(core, now);
}

static void stay(core_t *core, int64_t now, const app_list_t *left) {
    if (core->session == SESSION_OPEN) {
        for (int i = 0; i < left->count; i++) say(core, MSG_HELD " %s", left->names[i]);
        say(core, MSG_STAY " %d", left->count);
    }
    listen_again(core);
    call_soon(core, now);
}

static void finish_bye(core_t *core, int64_t now) {
    static app_list_t left;
    bool reset = strcmp(core->bye, BYE_MODE) != 0;
    bool forced = !strcmp(core->bye, BYE_RESET_FORCE);
    finish_recover(core);
    if (!forced && (core->held.count || (reset && core->damaged))) {
        stay(core, now, &core->held);
        return;
    }
    left.count = 0;
    if (reset && !core->ops->forget(core->context, &left)) {
        stay(core, now, &left);
        return;
    }
    if (connected(core)) say(core, MSG_BYE " %s", core->bye);
    core->ops->leave(core->context, EXIT_STARTED);
}

static void finish_return(core_t *core, int64_t now) {
    return_reason_t reason = core->returning;
    core->returning = RETURN_NONE;
    if (reason == RETURN_ALONE) {
        finish_alone(core, now);
    } else if (reason == RETURN_BYE) {
        finish_bye(core, now);
    } else {
        /* Another signature may still become ours again, so only an app that is gone is forgotten.
         */
        static app_list_t left;
        if (core->orphan_exit == EXIT_STARTED && !core->held.count && !core->damaged)
            core->ops->forget(core->context, &left);
        core->ops->leave(core->context, core->orphan_exit);
    }
}

/* Lockem first: if everything stops here, the one who can go on is in view. */
static void return_step(core_t *core, int64_t now) {
    if (core->returning == RETURN_NONE) return;
    for (int i = 0; i < core->queued; i++)
        if (!core->queue[i].id) return;
    if (core->running && !core->current.id) return;
    bool can = core->mode != MODE_IS_FULL;
    if (can && !core->return_self_done) {
        if (apps_have(&core->held, core->package) && enqueue(core, 0, false, core->package)) return;
        core->return_self_done = true;
    }
    if (can && core->return_next < core->held.count) {
        enqueue(core, 0, false, core->held.names[core->return_next]);
        return;
    }
    finish_return(core, now);
}

static void begin_return(core_t *core, int64_t now, return_reason_t reason) {
    core->returning = reason;
    core->return_next = 0;
    core->return_self_done = false;
    listen_again(core);
    return_step(core, now);
}

static int64_t next_sequence(core_t *core) {
    if (core->sequence >= SEQUENCE_MAX) core->sequence = 0;
    return ++core->sequence;
}

static void act_alone(core_t *core, int64_t now, const char *cause) {
    if (!strcmp(cause, CAUSE_COMPUTER)) recover_from_copy(core);
    core->trigger.active = false;
    core->target = LISTEN_NONE;
    core->alone = (alone_t){.active = true, .sequence = next_sequence(core)};
    strcpy(core->alone.daemon, core->daemon);
    snprintf(core->alone.cause, sizeof core->alone.cause, "%s", cause);
    /* `alone` is a part of the greeting, so the app learns about it in a new session. */
    hang_up(core, now);
    /* Nothing is lost when this fails: after a crash the app hides nothing by itself. */
    save(core);
    begin_return(core, now, RETURN_ALONE);
}

/* ---- triggers ---- */

static void send_trigger(core_t *core) {
    const trigger_t *trigger = &core->trigger;
    say(core, MSG_TRIGGER " %s %" PRId64 " %" PRId64 " %" PRId64 " %s %s", core->daemon,
        trigger->sequence, trigger->turn, trigger->ms, trigger->lock ? TARGET_LOCK : TARGET_UNLOCK,
        trigger->cause);
}

static void begin_trigger(core_t *core, int64_t now, bool lock, const char *cause) {
    bool by_hand = !strcmp(cause, CAUSE_COMBO) || !strcmp(cause, CAUSE_BOOT_KEY);
    /* Before anything else: a person waits for it. */
    if (by_hand && (core->config.vibrate || !core->config.known)) core->ops->buzz(core->context);
    core->trigger = (trigger_t){
        .active = true,
        .sequence = next_sequence(core),
        .turn = core->turn,
        .ms = now,
        .lock = lock,
        .target_before = core->target,
        .act_at = now + ALONE_AFTER_MS,
        .calls_left = FULL_CALLS,
    };
    snprintf(core->trigger.cause, sizeof core->trigger.cause, "%s", cause);
    if (!strcmp(cause, CAUSE_COMPUTER)) core->targets = core->held;
    core->target = LISTEN_NONE;
    listen_again(core);
    bool lockem_hidden = apps_have(&core->held, core->package);
    if (!lock && lockem_hidden && core->mode != MODE_IS_FULL) {
        act_alone(core, now, cause);
        return;
    }
    if (core->session == SESSION_OPEN) {
        send_trigger(core);
        core->session_ends_at = now + ACK_TIMEOUT_MS;
    }
    core->ops->hold(core->context, true);
    core->calls_failed = 0;
    call_soon(core, now);
    if (core->mode == MODE_IS_ROOT) save(core);
}

bool core_request(core_t *core, int64_t now, bool lock, const char *cause) {
    bool listens;
    if (!strcmp(cause, CAUSE_AUTO))
        listens = lock && core->listening == LISTEN_LOCK;
    else if (!strcmp(cause, CAUSE_COMBO))
        listens = core->listening == LISTEN_BOTH ||
                  core->listening == (lock ? LISTEN_LOCK : LISTEN_UNLOCK);
    else
        listens = !lock;
    if (listens) begin_trigger(core, now, lock, cause);
    return listens;
}

static void give_up_trigger(core_t *core) {
    if (!core->trigger.rearmed) core->target = core->trigger.target_before;
    core->trigger.active = false;
    core->ops->hold(core->context, false);
    listen_again(core);
    if (core->mode == MODE_IS_ROOT) save(core);
}

static void trigger_is_late(core_t *core, int64_t now) {
    trigger_t *trigger = &core->trigger;
    if (!trigger->lock && core->mode != MODE_IS_FULL) {
        act_alone(core, now, trigger->cause);
    } else if (!trigger->lock && trigger->calls_left-- > 0) {
        trigger->act_at = now + FULL_CALL_MS;
        core->ops->hold(core->context, true);
        call_soon(core, now);
    } else {
        give_up_trigger(core);
    }
}

/* ---- the command from a computer ---- */

static bool recovering(const core_t *core) {
    return core->trigger.active && !strcmp(core->trigger.cause, CAUSE_COMPUTER);
}

/* Asks Lockem first: only it knows the present list. */
static void recover_now(core_t *core, int64_t now) {
    if (!core->recover_waits || core->returning != RETURN_NONE) return;
    core->recover_waits = false;
    if (!recovering(core)) begin_trigger(core, now, false, CAUSE_COMPUTER);
}

void core_wake(core_t *core, int64_t now, bool recover) {
    core->calls_failed = 0;
    if (recover && core->mode != MODE_IS_FULL) {
        core->recover_waits = true;
        recover_now(core, now);
    }
    call_soon(core, now);
}

/* ---- messages from the app ---- */

static bool config_begins(core_t *core, const message_t *message) {
    static const char *const autos[] = {[AUTO_IS_NEVER] = AUTO_NEVER,
                                        [AUTO_IS_SCREEN_OFF] = AUTO_SCREEN_OFF,
                                        [AUTO_IS_FIVE_MINUTES] = AUTO_FIVE_MINUTES_OFF};
    const char *const *field = message->fields;
    config_t *config = &core->new_config;
    int64_t vibrate, count;
    *config = (config_t){.known = true};
    if (message->count != 6 || !number_read(field[0], 0, INT64_MAX, &config->revision) ||
        !number_read(field[3], 0, 1, &vibrate) || !number_read(field[5], 0, PROTO_HELD_MAX, &count))
        return false;
    for (int i = 0; i < 2; i++) {
        combo_t combo;
        const char *text = field[1 + i];
        if (strcmp(text, "-") != 0 && !combo_parse(text, strlen(text), &combo)) return false;
        if (strlen(text) >= PROTO_COMBO_MAX) return false;
        strcpy(i ? config->unlock_text : config->lock_text, text);
    }
    int found = -1;
    for (int i = 0; i < 3; i++)
        if (!strcmp(field[4], autos[i])) found = i;
    if (found < 0) return false;
    config->auto_lock = (auto_lock_t)found;
    config->vibrate = vibrate == 1;
    core->new_chosen.count = 0;
    core->chosen_left = (int)count;
    return true;
}

static void config_ends(core_t *core) {
    core->chosen_left = -1;
    /* The screen is judged by other rules now. */
    if (core->config.auto_lock != core->new_config.auto_lock) core->screen_known = false;
    core->damaged = false;
    core->config = core->new_config;
    core->chosen = core->new_chosen;
    core->chosen_known = true;
    read_combos(core);
    save(core);
}

static bool listen_read(const char *word, listen_t *out) {
    static const char *const words[] = {[LISTEN_NONE] = TARGET_NONE,
                                        [LISTEN_LOCK] = TARGET_LOCK,
                                        [LISTEN_UNLOCK] = TARGET_UNLOCK,
                                        [LISTEN_BOTH] = TARGET_BOTH};
    for (int i = 0; i < 4; i++) {
        if (strcmp(word, words[i]) != 0) continue;
        *out = (listen_t)i;
        return true;
    }
    return false;
}

static bool on_arm(core_t *core, const message_t *message) {
    int64_t turn;
    listen_t target;
    if (message->count != 2 || !number_read(message->fields[0], 0, INT64_MAX, &turn) ||
        !listen_read(message->fields[1], &target))
        return false;
    /* An app of another version may only return. */
    if (!core->app_speaks_ours)
        target = target == LISTEN_LOCK   ? LISTEN_NONE
                 : target == LISTEN_BOTH ? LISTEN_UNLOCK
                                         : target;
    bool changed = turn != core->turn || target != core->target;
    core->armed = true;
    core->owes_arm = false;
    core->turn = turn;
    core->target = target;
    if (core->trigger.active)
        core->trigger.rearmed = true;
    else
        core->ops->hold(core->context, false);
    listen_again(core);
    if (changed && core->mode == MODE_IS_ROOT) save(core);
    return true;
}

static bool on_ack(core_t *core, const message_t *message) {
    int64_t sequence;
    if (message->count != 2 || !daemon_valid(message->fields[0]) ||
        !number_read(message->fields[1], 1, SEQUENCE_MAX, &sequence))
        return false;
    trigger_t *trigger = &core->trigger;
    if (trigger->active && sequence == trigger->sequence &&
        !strcmp(message->fields[0], core->daemon)) {
        if (recovering(core)) {
            add_all(core, &core->targets, &core->held);
            core->targets_from = LIST_APP;
            core->ops->recovered(core->context);
        }
        trigger->active = false;
        core->owes_arm = true;
        core->session_ends_at = -1;
        listen_again(core);
    }
    if (core->alone.active && sequence == core->alone.sequence &&
        !strcmp(message->fields[0], core->alone.daemon)) {
        core->alone.active = false;
        /* The app goes on with what is left. */
        if (core->returning == RETURN_ALONE) {
            core->returning = RETURN_NONE;
            finish_recover(core);
        }
        core->owes_arm = true;
        save(core);
        listen_again(core);
    }
    return true;
}

static bool on_bye(core_t *core, int64_t now, const message_t *message) {
    if (message->count != 1) return false;
    const char *reason = message->fields[0];
    if (!strcmp(reason, BYE_MODE) || !strcmp(reason, BYE_RESET) ||
        !strcmp(reason, BYE_RESET_FORCE)) {
        strcpy(core->bye, reason);
        /* The return may take long, and nobody would hold the keys meanwhile. */
        set_feed(core, FEED_IS_OFF, now);
        /* An app that has lost its data sends everybody away and knows nothing of what is hidden.
         */
        if (core->mode != MODE_IS_FULL && (core->recover_waits || recovering(core))) {
            if (!recovering(core)) core->targets = core->held;
            core->recover_waits = false;
            recover_from_copy(core);
            save(core);
        }
        core->trigger.active = false;
        begin_return(core, now, RETURN_BYE);
        return true;
    }
    core->sent_away = !strcmp(reason, BYE_BUSY);
    hang_up(core, now);
    return true;
}

static bool on_feed(core_t *core, int64_t now, const message_t *message) {
    if (message->count != 1) return false;
    const char *word = message->fields[0];
    if (!strcmp(word, FEED_OFF))
        set_feed(core, FEED_IS_OFF, now);
    else if (!strcmp(word, FEED_WATCH))
        set_feed(core, FEED_IS_WATCH, now);
    else if (!strcmp(word, FEED_GRAB))
        set_feed(core, FEED_IS_GRAB, now);
    else
        return false;
    return true;
}

static bool on_held(core_t *core, const message_t *message) {
    if (message->count != 1 || !pkg_valid(message->fields[0])) return false;
    if (recovering(core)) apps_add(&core->targets, message->fields[0]);
    if (core->mode == MODE_IS_FULL || apps_have(&core->held, message->fields[0])) return true;
    if (!apps_add(&core->held, message->fields[0]))
        core_log(core, 'e', LOG_HELD_OVERFLOW, core->held.count);
    /* The app sends the whole list before `arm`, which saves it in one go. */
    core->held_unsaved = true;
    return true;
}

static bool on_command(core_t *core, const message_t *message, bool hide) {
    int64_t id;
    if (message->count != 2 || !number_read(message->fields[0], 1, SEQUENCE_MAX, &id) ||
        !pkg_valid(message->fields[1]))
        return false;
    if (!hide && recovering(core)) apps_add(&core->targets, message->fields[1]);
    if (hide)
        command_hide(core, id, message->fields[1]);
    else if (core->mode == MODE_IS_FULL || !enqueue(core, id, false, message->fields[1]))
        say(core, MSG_RESULT " %" PRId64 " " RESULT_FAILED, id);
    return true;
}

static bool on_hello(core_t *core, int64_t now, const message_t *message) {
    int64_t protocol, version;
    if (message->count != 2 || !number_read(message->fields[0], 0, INT32_MAX, &protocol) ||
        !number_read(message->fields[1], 0, INT32_MAX, &version))
        return false;
    core->session = SESSION_OPEN;
    core->session_ends_at = -1;
    core->app_speaks_ours = protocol == core->protocol;
    core->sent_away = false;
    listen_again(core);
    core->calls_failed = 0;
    core->call_at = -1;
    int count = core->log_count;
    core->log_count = 0;
    if (core->app_speaks_ours)
        for (int i = 0; i < count; i++) core->ops->send(core->context, core->logs[i]);
    if (core->trigger.active) send_trigger(core);
    (void)now;
    return true;
}

static bool on_chosen(core_t *core, const message_t *message) {
    if (core->chosen_left <= 0 || message->count != 1 || !pkg_valid(message->fields[0]))
        return false;
    apps_add(&core->new_chosen, message->fields[0]);
    if (--core->chosen_left == 0) config_ends(core);
    return true;
}

/* Words of this version. An app of another one may mean something else by them. */
static bool on_ours(core_t *core, int64_t now, const message_t *message) {
    const char *word = message->word;
    int64_t id;
    if (!strcmp(word, MSG_CONFIG)) {
        if (!config_begins(core, message)) return false;
        if (!core->chosen_left) config_ends(core);
        return true;
    }
    if (!strcmp(word, MSG_CHOSEN)) return on_chosen(core, message);
    if (!strcmp(word, MSG_HIDE)) return on_command(core, message, true);
    if (!strcmp(word, MSG_FEED)) return on_feed(core, now, message);
    if (!strcmp(word, MSG_DO)) {
        if (message->count != 2 || !number_read(message->fields[0], 1, SEQUENCE_MAX, &id))
            return false;
        say(core, MSG_RESULT " %" PRId64 " " RESULT_FAILED, id);
    }
    return true;
}

static bool on_message(core_t *core, int64_t now, const message_t *message) {
    const char *word = message->word;
    /* An app that does not want us says so at once. */
    if (core->session != SESSION_OPEN && !strcmp(word, MSG_BYE)) return on_bye(core, now, message);
    if (core->session != SESSION_OPEN)
        return !strcmp(word, MSG_HELLO) && on_hello(core, now, message);
    if (!strcmp(word, MSG_HELLO)) return false;
    if (core->chosen_left > 0 && strcmp(word, MSG_CHOSEN) != 0) return false;
    if (!strcmp(word, MSG_HELD)) return on_held(core, message);
    if (core->held_unsaved) {
        core->held_unsaved = false;
        save(core);
    }
    if (!strcmp(word, MSG_ARM)) return on_arm(core, message);
    if (!strcmp(word, MSG_ACK)) return on_ack(core, message);
    if (!strcmp(word, MSG_SHOW)) return on_command(core, message, false);
    if (!strcmp(word, MSG_BYE)) return on_bye(core, now, message);
    return !core->app_speaks_ours || on_ours(core, now, message);
}

void core_line(core_t *core, int64_t now, char *line) {
    message_t message;
    if (!connected(core)) return;
    if (!message_read(line, &message) || !on_message(core, now, &message)) break_rules(core, now);
}

/* ---- keys and the screen ---- */

static void volume_down_changed(core_t *core, int64_t now, bool down) {
    if (!down)
        core->down_since = -1;
    else if (core->down_since < 0)
        core->down_since = now;
}

void core_key(core_t *core, int64_t now, int key, bool down) {
    if (key != COMBO_KEY_VOLUMEDOWN && key != COMBO_KEY_VOLUMEUP && key != COMBO_KEY_POWER) return;
    if (key == COMBO_KEY_VOLUMEDOWN) volume_down_changed(core, now, down);
    if (core->feed != FEED_IS_OFF && core->session == SESSION_OPEN)
        say(core, MSG_KEY " %" PRId64 " %d %d", now, key, down);
    bool lock = combo_recognizer_feed(&core->lock_recognizer, now, key, down) == COMBO_EVENT_MATCH;
    bool unlock =
        combo_recognizer_feed(&core->unlock_recognizer, now, key, down) == COMBO_EVENT_MATCH;
    /* Both at once: the longer one wins, and equal ones mean unlock. */
    if (lock && unlock) lock = core->lock_combo.len > core->unlock_combo.len;
    if (lock || unlock) core_request(core, now, lock, CAUSE_COMBO);
}

void core_keys_lost(core_t *core) {
    core->down_since = -1;
    combo_recognizer_reset(&core->lock_recognizer);
    combo_recognizer_reset(&core->unlock_recognizer);
}

void core_keys_present(core_t *core, bool present) {
    if (present == core->has_keys) return;
    core->has_keys = present;
    core_keys_lost(core);
    if (connected(core)) say(core, MSG_KEYS " %d", present);
}

bool core_wants_screen(const core_t *core) {
    return core->config.auto_lock != AUTO_IS_NEVER && core->listening == LISTEN_LOCK;
}

void core_screen(core_t *core, int64_t now, int64_t boottime, bool on) {
    bool known = core->screen_known;
    bool was_on = core->screen_on;
    core->screen_known = true;
    core->screen_on = on;
    /* The phone slept, and the screen went on right after: it was off all that time. */
    if (on && (!known || was_on)) return;
    if (!known || was_on) {
        core->screen_off_at = boottime;
        /* A daemon that starts in the dark does not know when the screen went off. */
        core->auto_done = !known && core->config.auto_lock == AUTO_IS_SCREEN_OFF;
    }
    if (core->auto_done) return;
    int64_t wait = core->config.auto_lock == AUTO_IS_FIVE_MINUTES ? FIVE_MINUTES_MS : 0;
    if (core->config.auto_lock == AUTO_IS_NEVER || boottime - core->screen_off_at < wait) return;
    core->auto_done = core_request(core, now, true, CAUSE_AUTO);
}

void core_boot_window(core_t *core, int64_t now, const char *boot_id, bool volume_down_held) {
    if (!strcmp(core->boot_id, boot_id)) return;
    snprintf(core->boot_id, sizeof core->boot_id, "%s", boot_id);
    save(core);
    bool locked = core->held.count || core->target == LISTEN_UNLOCK || core->target == LISTEN_BOTH;
    if (!locked) return;
    core->window_ends_at = now + BOOT_KEY_WINDOW_MS;
    volume_down_changed(core, now, volume_down_held);
}

/* ---- time ---- */

static bool due(int64_t at, int64_t now) {
    return at >= 0 && now >= at;
}

static void earlier(int64_t *next, int64_t at) {
    if (at >= 0 && (*next < 0 || at < *next)) *next = at;
}

/* A press that began in time may end later. */
static int64_t window_check_at(const core_t *core) {
    bool in_time = core->down_since >= 0 && core->down_since <= core->window_ends_at;
    return in_time ? core->down_since + BOOT_KEY_HOLD_MS : core->window_ends_at;
}

static void check_window(core_t *core, int64_t now) {
    if (core->window_ends_at < 0) return;
    int64_t at = window_check_at(core);
    if (now < at) return;
    bool held = core->down_since >= 0 && core->down_since <= core->window_ends_at;
    core->window_ends_at = -1;
    if (held) core_request(core, now, false, CAUSE_BOOT_KEY);
}

int64_t core_tick(core_t *core, int64_t now) {
    if (core->feed == FEED_IS_GRAB && due(core->grab_ends_at, now))
        set_feed(core, FEED_IS_OFF, now);
    if (due(core->session_ends_at, now)) {
        hang_up(core, now);
        if (core->trigger.active) call_soon(core, now);
    }
    if (core->trigger.active && due(core->trigger.act_at, now)) trigger_is_late(core, now);
    check_window(core, now);
    recover_now(core, now);
    bool free = core->session == SESSION_NONE && !core->running && !core->queued &&
                core->returning == RETURN_NONE;
    if (free && due(core->call_at, now)) {
        core->call_at = -1;
        core->session = SESSION_CALLING;
        core->ops->call(core->context);
    }

    int64_t next = -1;
    if (core->feed == FEED_IS_GRAB) earlier(&next, core->grab_ends_at);
    earlier(&next, core->session_ends_at);
    if (core->trigger.active) earlier(&next, core->trigger.act_at);
    if (core->window_ends_at >= 0) earlier(&next, window_check_at(core));
    if (free) earlier(&next, core->call_at);
    return next;
}

/* ---- the beginning ---- */

void core_init(core_t *core, const core_ops_t *ops, void *context, run_mode_t mode,
               const char *start, const char *package, int64_t version_code, const char *daemon) {
    memset(core, 0, sizeof *core);
    core->ops = ops;
    core->context = context;
    core->mode = mode;
    core->start = start;
    core->package = package;
    core->version_code = version_code;
    core->protocol = PROTO_VERSION;
    strcpy(core->daemon, daemon);
    strcpy(core->config.lock_text, "-");
    strcpy(core->config.unlock_text, "-");
    core->chosen_left = -1;
    core->session_ends_at = core->call_at = core->window_ends_at = core->down_since = -1;
    combo_recognizer_init(&core->lock_recognizer);
    combo_recognizer_init(&core->unlock_recognizer);
}

void core_start(core_t *core, int64_t now, bool has_keys) {
    core->has_keys = has_keys;
    core_log(core, 'i', LOG_STARTED, core->held.count);
    /* The previous daemon stopped between a trigger and the next `arm`. */
    bool interrupted = core->target == LISTEN_NONE && core->held.count;
    if (interrupted) core->target = LISTEN_UNLOCK;
    read_combos(core);
    listen_again(core);
    bool boot_only = core->mode == MODE_IS_ROOT && !strcmp(core->start, START_BOOT);
    if (!boot_only || interrupted || core->alone.active) call_soon(core, now);
}
