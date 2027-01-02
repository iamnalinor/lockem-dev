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
    bool refused;                       /* something in it is not ours, so nothing may be done */
    char certificate[CERTIFICATE_SIZE]; /* empty when nobody is trusted */
    char apk[HOME_PATH_MAX];            /* the copies were made from it */
    int64_t installed;                  /* when Lockem was installed, 0 when Android did not say.
                                           An update does not change it */
} home_t;

void home_open(home_t *home, const char *package);

/* Asks Android about the Lockem this program came with. False when it did not confirm it. */
bool home_identify(const home_t *home, home_t *found);
/* Trusts what home_identify has found. Only after everything that the previous one held is back:
   its list and settings are deleted. False when the copies cannot be written. */
bool home_trust(home_t *home, const home_t *found);

/* Asks Android about the installed app. CALL_OK also renews the copies after an update. */
call_result_t home_verify(home_t *home);

typedef struct {
    pid_t pid; /* 0 when it has not said yet */
    int64_t version;
    run_mode_t mode;
} owner_t;

/* Takes the lock that the only daemon holds as long as it or any of its commands live. Returns a
   descriptor, or -1 when another daemon has it: then *owner says which one. */
int home_lock(const home_t *home, owner_t *owner);
void home_lock_sign(int lock, int64_t version, run_mode_t mode);
/* The process is one of ours, and not another one that got the same number later. */
bool home_is_daemon(const home_t *home, pid_t pid);
/* Its program was replaced by an update. */
bool home_is_outdated(pid_t pid);

bool home_recover_wanted(const home_t *home);
bool home_recover_ask(const home_t *home);
void home_recover_done(const home_t *home);

void home_delete(home_t *home);

#endif
