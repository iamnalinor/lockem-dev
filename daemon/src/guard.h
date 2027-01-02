#ifndef LOCKEM_GUARD_H
#define LOCKEM_GUARD_H

/* Kills this process when it does not say that it is alive, and so gives the keys back to Android.
   alarm(2) cannot do it while the process is stopped, so this is another process. */
#include <stdbool.h>

/* Starts it or says that we are alive. */
void guard_feed(int seconds);
void guard_stop(void);

#endif
