#ifndef LOCKEM_FILE_H
#define LOCKEM_FILE_H

/* Files that only this user may have touched. Anything else in our folder means that somebody was
   there, so nothing of it is read, run, repaired or replaced. */
#include <stdbool.h>

/* openat for a plain file of ours with one name, closed to everybody else. A new one is created
   only with O_CREAT. -1 with ENOENT when there is none, with another error when it is not ours. */
int file_open(int folder, const char *name, int flags);

/* A folder of ours. -1 as above. */
int folder_open(int parent, const char *name);
/* True when every object in the folder passes the same check. */
bool folder_clean(int folder);

#endif
