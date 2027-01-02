#ifndef LOCKEM_HOME_H
#define LOCKEM_HOME_H

/* The daemon's own folder, which only shell or root can open: whom it trusts, and its copies. */
#include "core.h"
#include <sys/types.h>

#define HOME_PATH_MAX 512
#define CERTIFICATE_SIZE 65 /* SHA-256 in hex */

typedef struct {
    bool root;
    const char *package;
    char path[HOME_PATH_MAX];
    char courier[HOME_PATH_MAX];
    int folder;                         /* -1 when there is none: nobody has run `trust` */
    char certificate[CERTIFICATE_SIZE]; /* empty when nobody is trusted */
    char apk[HOME_PATH_MAX];            /* the copies were made from it */
} home_t;

void home_open(home_t *home, const char *package);

/* Trusts the Lockem this program came with. False when Android did not confirm it or the copies
   cannot be written. Apps that the previous one held are returned first. */
bool home_trust(home_t *home);

/* Asks Android about the installed app. CALL_OK also renews the copies after an update. */
call_result_t home_verify(home_t *home);

/* Takes the lock that the only daemon holds as long as it or any of its commands live. Returns a
   descriptor, or -1 when another daemon has it: then *pid and *version say which one. */
int home_lock(const home_t *home, pid_t *pid, int64_t *version);
void home_lock_sign(int lock, int64_t version);
/* The process is one of ours, and not another one that got the same number later. */
bool home_is_daemon(const home_t *home, pid_t pid);
/* Its program was replaced by an update. */
bool home_is_outdated(pid_t pid);

bool home_recover_wanted(const home_t *home);
bool home_recover_ask(const home_t *home);
void home_recover_done(const home_t *home);

void home_delete(home_t *home);

#endif
