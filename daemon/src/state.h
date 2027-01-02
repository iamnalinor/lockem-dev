#ifndef LOCKEM_STATE_H
#define LOCKEM_STATE_H

/* FILE_STATE: what a daemon still has to return, for the next one. */
#include "core.h"

typedef enum {
    STATE_MISSING,
    STATE_READ,
    STATE_OLD,     /* the file was damaged. What the copy before it holds and may have missed is in
                      `held` */
    STATE_DAMAGED, /* nobody knows what is missing. `held` has what could be read */
    STATE_REFUSED, /* one of them is not our file, see file.h */
} state_result_t;

uint32_t crc32_of(const void *data, size_t size);

/* The folder is a file descriptor, so a daemon that outlived its folder cannot write elsewhere. */
bool state_save(const core_t *core, int folder);

/* Fills in the part of the core that the file keeps. Unless it returns STATE_READ, the daemon only
   returns apps: the target is unlock. */
state_result_t state_load(core_t *core, int folder);

/* FILE_TARGETS. */
bool targets_save(const core_t *core, int folder);
bool targets_load(int folder, app_list_t *targets, list_source_t *from);

#endif
