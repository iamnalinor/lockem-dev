#ifndef LOCKEM_GUARD_H
#define LOCKEM_GUARD_H

/* Kills this process when it does not say that it is alive, and so gives the keys back to Android.
   alarm(2) cannot do it while the process is stopped, so this is another process. */
#include <stdbool.h>

/* Starts it or says that we are alive. False when nobody watches: then the keys must go back. */
bool guard_feed(int seconds);
/* Poll it without any events: it reports an error when the other process is gone. -1 without one.
 */
int guard_fd(void);
void guard_stop(void);

#endif
