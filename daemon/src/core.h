#ifndef LOCKEM_CORE_H
#define LOCKEM_CORE_H

/* What the daemon decides, without any system calls: they are in core_ops_t. Times are
   CLOCK_MONOTONIC in milliseconds and never go back. */
#include "combo.h"
#include "protocol.h"
#include <stdbool.h>
#include <stdint.h>

typedef enum { SESSION_NONE, SESSION_CALLING, SESSION_GREETED, SESSION_OPEN } core_session_t;

typedef enum { RETURN_NONE, RETURN_ALONE, RETURN_BYE, RETURN_ORPHAN } return_reason_t;

typedef enum { FEED_IS_OFF, FEED_IS_WATCH, FEED_IS_GRAB } feed_t;

typedef struct {
    int count;
    char names[PROTO_HELD_LIMIT][PROTO_PACKAGE_MAX];
} app_list_t;

bool apps_have(const app_list_t *apps, const char *package);
/* True when the app is in the list now. */
bool apps_add(app_list_t *apps, const char *package);

typedef enum { MODE_IS_FULL, MODE_IS_LIGHT, MODE_IS_ROOT } run_mode_t;
typedef enum { LISTEN_NONE, LISTEN_LOCK, LISTEN_UNLOCK, LISTEN_BOTH } listen_t;
typedef enum { AUTO_IS_NEVER, AUTO_IS_SCREEN_OFF, AUTO_IS_FIVE_MINUTES } auto_lock_t;

typedef enum {
    CALL_OK,        /* the app has the other end of the socket */
    CALL_FAILED,    /* nobody answered, or Android did not */
    CALL_GONE,      /* Lockem is not installed */
    CALL_UNTRUSTED, /* the installed app is not the one we trust */
} call_result_t;

typedef enum { RAN_OK, RAN_GONE, RAN_FAILED, RAN_UNKNOWN } run_result_t;

/* None of these may call back into the core. */
typedef struct {
    void (*send)(void *context, const char *line); /* without LF */
    void (*hang_up)(void *context);                /* after the lines that were sent */
    void (*call)(void *context);                   /* ends with core_called */
    void (*hold)(void *context, bool on);          /* keeps the app's process running */
    void (*buzz)(void *context);
    void (*run)(void *context, bool hide, const char *package); /* ends with core_ran */
    void (*grab)(void *context, bool on);
    bool (*save)(void *context); /* the state file, see state.h */
    /* Deletes all the daemon's files. Full first returns what Light has left in them. When not
       everything came back, nothing is deleted, `left` gets the apps that are known, and it is
       false. */
    bool (*forget)(void *context, app_list_t *left);
    void (*recovered)(void *context); /* write down the targets and delete FILE_RECOVER */
    void (*leave)(void *context, int exit_code);
} core_ops_t;

typedef struct {
    bool known;
    int64_t revision;
    char lock_text[PROTO_COMBO_MAX]; /* "-" when there is none */
    char unlock_text[PROTO_COMBO_MAX];
    bool vibrate;
    auto_lock_t auto_lock;
} config_t;

/* Where the list of a command from a computer came from. */
typedef enum { LIST_NONE, LIST_COPY, LIST_APP } list_source_t;

typedef struct {
    bool active;
    char daemon[PROTO_DAEMON_MAX];
    int64_t sequence;
    char cause[16];
} alone_t;

typedef struct {
    bool active;
    int64_t sequence;
    int64_t turn;
    int64_t ms;
    bool lock;
    char cause[16];
    listen_t target_before;
    int64_t act_at; /* without an ack: return alone, give up, or in full call again */
    int calls_left; /* in full */
    bool rearmed;   /* `arm` came after the trigger */
} trigger_t;

typedef struct {
    int64_t id; /* 0: the daemon's own return */
    bool hide;
    char package[PROTO_PACKAGE_MAX];
} command_t;

#define CORE_QUEUE 16
#define CORE_LOGS 16

typedef struct {
    const core_ops_t *ops;
    void *context;

    run_mode_t mode;
    const char *start; /* START_* */
    const char *package;
    int64_t version_code;
    int64_t protocol; /* PROTO_VERSION, tests use another one */
    char daemon[PROTO_DAEMON_MAX];
    int64_t sequence;

    /* What the state file keeps. */
    app_list_t held;
    app_list_t chosen;
    bool chosen_known; /* an empty list is a list too */
    config_t config;
    int64_t installed; /* root: the installation of Lockem that sent the settings, 0 unknown */
    int64_t turn;
    listen_t target;
    alone_t alone;
    char boot_id[40]; /* root: the last boot that had its volume window */
    bool damaged;     /* the file was, and somebody may be missing in `held`. Until the app sends
                         its own list, the file is not written and not deleted */

    core_session_t session;
    bool app_speaks_ours;
    bool armed;              /* since this session began */
    bool owes_arm;           /* the app took over and has not said what is next */
    bool sent_away;          /* another daemon still returns its apps */
    int64_t session_ends_at; /* without an answer, -1 when nothing is expected */
    int64_t call_at;         /* -1 when no call is planned */
    int calls_failed;
    config_t new_config;
    app_list_t new_chosen;
    int chosen_left;   /* -1 when no config is being received */
    bool held_unsaved; /* `held` lines came, and the file does not have them yet */

    trigger_t trigger;

    return_reason_t returning;
    int return_next;
    bool return_self_done;
    char bye[16];
    int orphan_exit;
    bool recover_waits; /* until the return that runs already ends */
    bool recover_runs;  /* the daemon itself returns for it, and has not answered yet */
    /* What the command from a computer has to see come back. */
    app_list_t targets;
    list_source_t targets_from;

    command_t queue[CORE_QUEUE];
    int queued;
    bool running;
    command_t current;

    listen_t listening;
    combo_recognizer_t lock_recognizer;
    combo_recognizer_t unlock_recognizer;
    combo_t lock_combo;
    combo_t unlock_combo;
    bool has_lock_combo;
    bool has_unlock_combo;

    feed_t feed;
    int64_t grab_ends_at;
    bool has_keys;

    bool screen_known;
    bool screen_on;
    bool auto_done; /* once for every time the screen goes off */
    int64_t screen_off_at;

    int64_t window_ends_at; /* volume down after a boot, -1 when closed */
    int64_t down_since;     /* -1 when volume down is up */

    char logs[CORE_LOGS][96];
    int log_count;
} core_t;

/* Everything but what the state file keeps, which the caller fills in before core_start. */
void core_init(core_t *core, const core_ops_t *ops, void *context, run_mode_t mode,
               const char *start, const char *package, int64_t version_code, const char *daemon);
void core_start(core_t *core, int64_t now, bool has_keys);

void core_called(core_t *core, int64_t now, call_result_t result);
/* A line from the app without its LF, which is changed in place. */
void core_line(core_t *core, int64_t now, char *line);
/* A line too long or with a byte that is not allowed. */
void core_line_broken(core_t *core, int64_t now);
void core_session_lost(core_t *core, int64_t now);

void core_ran(core_t *core, int64_t now, run_result_t result, const char *text);

void core_key(core_t *core, int64_t now, int key, bool down);
void core_keys_lost(core_t *core);
void core_keys_present(core_t *core, bool present);

/* `boottime` also counts while the phone sleeps. */
void core_screen(core_t *core, int64_t now, int64_t boottime, bool on);
/* True when the daemon has to know whether the screen is on. */
bool core_wants_screen(const core_t *core);

/* The phone was unlocked for the first time after this boot. */
void core_boot_window(core_t *core, int64_t now, const char *boot_id, bool volume_down_held);

/* SIGNAL_WAKE. */
void core_wake(core_t *core, int64_t now, bool recover);

void core_log(core_t *core, char level, const char *event, int code);

/* Does what is due and returns when to come back, -1 when nothing is planned. */
int64_t core_tick(core_t *core, int64_t now);

/* A combo or auto-lock as if it just happened. False when the daemon does not listen to it. */
bool core_request(core_t *core, int64_t now, bool lock, const char *cause);

#endif
