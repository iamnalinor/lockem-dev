#ifndef LOCKEM_ANDROID_H
#define LOCKEM_ANDROID_H

/* Commands of Android. Every function here waits for an answer, so the daemon calls them only in a
   child process (see job.h), and the short commands of the executable call them directly.

   Nothing goes through `sh`: every argument reaches the program as it is. */
#include "core.h"
#include <stdio.h>

typedef enum {
    APP_VISIBLE,
    APP_DISABLED, /* still in Android's settings */
    APP_HIDDEN,
    APP_DISABLED_AND_HIDDEN, /* what root does */
    APP_GONE,
    APP_UNKNOWN,
} app_state_t;

/* Reads what `dumpsys package <package>` printed. */
app_state_t app_state_read(FILE *in, const char *package);
app_state_t app_state(const char *package);

static inline bool app_out_of_view(app_state_t state) {
    return state == APP_DISABLED || state == APP_HIDDEN || state == APP_DISABLED_AND_HIDDEN;
}

/* Hides or returns an app and asks Android what came out of it. `text` gets Android's own answer
   when it refused. */
run_result_t app_set(run_mode_t mode, bool hide, const char *package, char text[PROTO_TEXT_MAX]);

/* Returns every app, Lockem first, and takes those that came back off the list. */
void apps_return(run_mode_t mode, const char *lockem, app_list_t *apps);

void vibrate(void);

/* 1 on, 0 off, -1 when Android did not say. The first one is quick and can be asked often. */
int screen_from_property(void);
int screen_from_dump(void);

bool user_unlocked(void);

/* The courier: what it printed goes to `out`, up to the first line end. Returns its exit code, -1
   when it did not run. The caller limits the time. */
int courier_run(const char *apk, const char *const *arguments, char *out, size_t size);

#define COURIER_IDENTITY "identity" /* <package>: prints the certificate, then as verify */
#define COURIER_VERIFY                                                                             \
    "verify"                    /* <package> <certificate>: prints the time of the installation    \
                                   and the APK */
#define COURIER_ATTACH "attach" /* <package> <certificate> <fd> */
#define COURIER_HOLD "hold"     /* <package> <certificate>, until it is killed */
#define COURIER_EXIT_UNTRUSTED 3
#define COURIER_EXIT_GONE 4

#endif
