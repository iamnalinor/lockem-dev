#ifndef LOCKEM_DEFS_H
#define LOCKEM_DEFS_H

#include <signal.h>
#include <stdio.h>
#include <stdint.h>

#ifndef LOCKEM_DIR /* overridable so host tests can run the action code in a temp dir */
#define LOCKEM_DIR "/data/adb/lockem"
#endif
#define CFG_FILE LOCKEM_DIR "/config"
#define PKG_FILE LOCKEM_DIR "/packages.list"
#define STATE_FILE LOCKEM_DIR "/state"
#define LOG_FILE LOCKEM_DIR "/lockem.log"
#define CTL_DIR LOCKEM_DIR "/ctl"
#define LIVE_EVENTS_FILE LOCKEM_DIR "/live_events"
#define REC_RESULT LOCKEM_DIR "/record_result"

#define PAUSED_FILE LOCKEM_DIR "/paused"
#define LOCKED_FILE LOCKEM_DIR "/locked"
#define UNLOCKING_FILE LOCKEM_DIR "/unlocking"
#define REMINDERS_FILE LOCKEM_DIR "/reminders"
#define DISABLE_FILE LOCKEM_DIR "/disable"
#define PATTERN_SIZE 1024
#define CONFIG_LINE_SIZE 2048

#define MAX_TOKENS 32
#define MAX_PKGS 256
#define MAX_INPUT_FDS 16
#define MAX_REC_EVENTS 256

/* pattern token types */
typedef enum { TOK_CLICK = 0, TOK_HOLD, TOK_PRESS, TOK_UNPRESS } tok_type;

typedef struct {
    tok_type type;
    int key; /* evdev key code */
} token_t;

typedef struct {
    token_t toks[MAX_TOKENS];
    int n;
} pattern_t;

typedef struct {
    /* packages */
    char pkgs[MAX_PKGS][160];
    int npkgs;

    /* axes / options */
    int opt_vibrate;
    int opt_combo_reminders;
    int opt_private_space;
    int opt_lockdown;
    int opt_disable_devopts;
    int opt_autolock_screenoff;
    int opt_autolock_timeout;
    int autolock_timeout_min;

    int hold_ms;
    int escape_key;
    int escape_window_sec;

    /* custom command (WebUI "Advanced"): run on lock/unlock, empty = none.
       Timing is fixed so the command wraps the built-in actions: the lock
       command runs after them, the unlock command before them. */
    char lock_cmd[512];
    char unlock_cmd[512];
    int lock_cmd_as_root;   /* 0 = shell (uid 2000), 1 = root */
    int unlock_cmd_as_root; /* 0 = shell (uid 2000), 1 = root */

    /* The WebUI can save new combos while the daemon is stopped. */
    int64_t lock_saved_at, unlock_saved_at;
    pattern_t lock_pat;
    pattern_t unlock_pat;
} config_t;

/* key name <-> code helpers (pattern.c) */
int key_from_name(const char *name);
const char *key_name(int code);

/* config.c */
int config_load(config_t *c);                                    /* returns 0 ok */
void config_apply_kv(config_t *c, const char *k, const char *v); /* one key=value pair */
int pattern_parse(const char *s, pattern_t *p);                  /* "click:KEY,hold:KEY" */
int pattern_to_string(const pattern_t *p, char *out, size_t outsz);

extern volatile sig_atomic_t g_stop;
int stop_requested(void);

/* util.c: 1 for a line, 0 at EOF, -1 for an oversized or binary line. */
int read_text_line(FILE *f, char *line, size_t size);

/* log (util.c) */
void log_init(void);
void log_msg(const char *fmt, ...);
void log_no_rotate(void);

/* actions.c */
int run_command(const char *cmd, const char *label, char *out, size_t size);
int run_command_cleanup(const char *cmd, char *out, size_t size, long *stop_deadline_ms,
                        int grace_ms);
int drop_to_shell(void);
int run_as_shell(const char *cmd, char *out, size_t size);
void verify_buzz(void);
int act_lock(const config_t *c);
void act_unlock(const config_t *c);
void act_unlock_emergency(const config_t *c);
int screen_awake(void);

#endif
