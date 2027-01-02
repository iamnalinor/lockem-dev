#include "state.h"
#include "message.h"
#include "pkgname.h"
#include <errno.h>
#include <fcntl.h>
#include <inttypes.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

/* Bigger than two full lists. */
enum {
    FILE_MAX = (PROTO_HELD_LIMIT + PROTO_HELD_MAX) * (PROTO_PACKAGE_MAX + 8) + 4 * PROTO_LINE_MAX
};
/* Only in this file, root: the boot that already had its volume window. */
#define STATE_BOOT "boot"
#define STATE_NEW FILE_STATE ".new"
#define STATE_BEFORE FILE_STATE ".old"

uint32_t crc32_of(const void *data, size_t size) {
    const unsigned char *bytes = data;
    uint32_t crc = 0xffffffff;
    for (size_t i = 0; i < size; i++) {
        crc ^= bytes[i];
        for (int bit = 0; bit < 8; bit++) crc = (crc >> 1) ^ (crc & 1 ? 0xedb88320 : 0);
    }
    return ~crc;
}

static const char *target_word(listen_t target) {
    return target == LISTEN_LOCK     ? TARGET_LOCK
           : target == LISTEN_UNLOCK ? TARGET_UNLOCK
           : target == LISTEN_BOTH   ? TARGET_BOTH
                                     : TARGET_NONE;
}

static const char *auto_word(auto_lock_t auto_lock) {
    return auto_lock == AUTO_IS_SCREEN_OFF     ? AUTO_SCREEN_OFF
           : auto_lock == AUTO_IS_FIVE_MINUTES ? AUTO_FIVE_MINUTES_OFF
                                               : AUTO_NEVER;
}

/* Returns the number of lines. */
static int write_lines(const core_t *core, FILE *out) {
    int lines = 0;
    for (int i = 0; i < core->held.count; i++, lines++)
        fprintf(out, MSG_HELD " %s\n", core->held.names[i]);
    if (core->alone.active) {
        fprintf(out, MSG_ALONE " %s %" PRId64 " %s\n", core->alone.daemon, core->alone.sequence,
                core->alone.cause);
        lines++;
    }
    if (core->mode == MODE_IS_ROOT) {
        if (core->config.known) {
            const config_t *config = &core->config;
            fprintf(out, MSG_CONFIG " %" PRId64 " %s %s %d %s %d\n", config->revision,
                    config->lock_text, config->unlock_text, config->vibrate,
                    auto_word(config->auto_lock), core->chosen.count);
            lines++;
        }
        fprintf(out, MSG_ARM " %" PRId64 " %s\n", core->turn, target_word(core->target));
        lines++;
        if (core->boot_id[0]) {
            fprintf(out, STATE_BOOT " %s\n", core->boot_id);
            lines++;
        }
    }
    for (int i = 0; i < core->chosen.count; i++, lines++)
        fprintf(out, MSG_CHOSEN " %s\n", core->chosen.names[i]);
    return lines;
}

static bool write_file(int folder, const char *name, const char *data, size_t size) {
    int fd = openat(folder, name, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (fd < 0) return false;
    bool good = true;
    while (size && good) {
        ssize_t written = write(fd, data, size);
        if (written < 0 && errno == EINTR) continue;
        good = written > 0;
        if (!good) break;
        data += written;
        size -= (size_t)written;
    }
    good = good && fsync(fd) == 0;
    return close(fd) == 0 && good;
}

/* NULL when the file cannot be read. *missing: there is no such file. */
static char *read_file(int folder, const char *name, size_t *size, bool *missing) {
    int fd = openat(folder, name, O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    *missing = fd < 0 && errno == ENOENT;
    if (fd < 0) return NULL;
    struct stat info;
    char *data = NULL;
    *size = 0;
    if (fstat(fd, &info) == 0 && S_ISREG(info.st_mode) && info.st_size <= FILE_MAX)
        data = malloc((size_t)info.st_size + 1);
    while (data && *size < (size_t)info.st_size) {
        ssize_t got = read(fd, data + *size, (size_t)info.st_size - *size);
        if (got < 0 && errno == EINTR) continue;
        if (got <= 0) break;
        *size += (size_t)got;
    }
    close(fd);
    if (data) data[*size] = '\0';
    return data;
}

bool state_save(const core_t *core, int folder) {
    char *data = NULL;
    size_t size = 0;
    FILE *out = open_memstream(&data, &size);
    if (!out) return false;
    int lines = write_lines(core, out);
    if (fflush(out) == 0)
        fprintf(out, STATE_END " %d %08" PRIx32 "\n", lines, crc32_of(data, size));
    bool good = !ferror(out);
    good = fclose(out) == 0 && good && write_file(folder, STATE_NEW, data, size);
    free(data);

    bool missing;
    size_t before_size;
    char *before = read_file(folder, FILE_STATE, &before_size, &missing);
    if (good && before) good = write_file(folder, STATE_BEFORE, before, before_size);
    free(before);

    good = good && renameat(folder, STATE_NEW, folder, FILE_STATE) == 0 && fsync(folder) == 0;
    if (!good) unlinkat(folder, STATE_NEW, 0);
    return good;
}

/* Cuts off the last line and checks the rest against it. */
static bool check_end(char *data, size_t size) {
    if (!size || data[size - 1] != '\n' || strlen(data) != size) return false;
    data[size - 1] = '\0';
    char *end = strrchr(data, '\n');
    end = end ? end + 1 : data;
    char copy[64];
    if (strlen(end) >= sizeof copy) return false;
    strcpy(copy, end);
    *end = '\0';
    int lines = 0;
    for (const char *p = data; *p; p++) lines += *p == '\n';
    char expected[64];
    snprintf(expected, sizeof expected, STATE_END " %d %08" PRIx32, lines,
             crc32_of(data, strlen(data)));
    return !strcmp(copy, expected);
}

static bool read_config(core_t *core, const message_t *message) {
    const char *const *field = message->fields;
    int64_t vibrate;
    if (message->count != 6 || !number_read(field[0], 0, INT64_MAX, &core->config.revision) ||
        !number_read(field[3], 0, 1, &vibrate) || strlen(field[1]) >= PROTO_COMBO_MAX ||
        strlen(field[2]) >= PROTO_COMBO_MAX)
        return false;
    strcpy(core->config.lock_text, field[1]);
    strcpy(core->config.unlock_text, field[2]);
    core->config.vibrate = vibrate == 1;
    core->config.auto_lock = !strcmp(field[4], AUTO_SCREEN_OFF)         ? AUTO_IS_SCREEN_OFF
                             : !strcmp(field[4], AUTO_FIVE_MINUTES_OFF) ? AUTO_IS_FIVE_MINUTES
                                                                        : AUTO_IS_NEVER;
    core->config.known = true;
    return true;
}

static bool read_arm(core_t *core, const message_t *message) {
    if (message->count != 2 || !number_read(message->fields[0], 0, INT64_MAX, &core->turn))
        return false;
    const char *word = message->fields[1];
    for (int target = LISTEN_NONE; target <= LISTEN_BOTH; target++)
        if (!strcmp(word, target_word((listen_t)target))) core->target = (listen_t)target;
    return true;
}

/* Words of a newer daemon are skipped: what has to be returned has the same words in all. */
static bool read_line(core_t *core, char *line) {
    message_t message;
    if (!message_read(line, &message)) return false;
    const char *word = message.word;
    const char *const *field = message.fields;
    if (!strcmp(word, MSG_HELD))
        return message.count == 1 && pkg_valid(field[0]) && apps_add(&core->held, field[0]);
    if (!strcmp(word, MSG_CHOSEN))
        return message.count == 1 && pkg_valid(field[0]) && apps_add(&core->chosen, field[0]);
    if (!strcmp(word, MSG_ALONE)) {
        if (message.count != 3 || !daemon_valid(field[0]) ||
            !number_read(field[1], 1, 4294967295, &core->alone.sequence))
            return false;
        strcpy(core->alone.daemon, field[0]);
        snprintf(core->alone.cause, sizeof core->alone.cause, "%s", field[2]);
        core->alone.active = true;
        return true;
    }
    if (core->mode != MODE_IS_ROOT) return true;
    if (!strcmp(word, MSG_CONFIG)) return read_config(core, &message);
    if (!strcmp(word, MSG_ARM)) return read_arm(core, &message);
    if (!strcmp(word, STATE_BOOT) && message.count == 1)
        snprintf(core->boot_id, sizeof core->boot_id, "%s", field[0]);
    return true;
}

static void clear(core_t *core) {
    core->held.count = core->chosen.count = 0;
    core->alone = (alone_t){0};
    core->config = (config_t){.lock_text = "-", .unlock_text = "-"};
    core->turn = 0;
    core->target = LISTEN_NONE;
    core->boot_id[0] = '\0';
}

static bool load(core_t *core, int folder, const char *name, bool *missing) {
    size_t size;
    char *data = read_file(folder, name, &size, missing);
    bool good = data && check_end(data, size);
    clear(core);
    if (good) {
        char *rest = data;
        for (char *line = strsep(&rest, "\n"); line && good; line = strsep(&rest, "\n"))
            if (*line) good = read_line(core, line);
    }
    free(data);
    if (!good) clear(core);
    return good;
}

state_result_t state_load(core_t *core, int folder) {
    bool missing, missing_before;
    if (load(core, folder, FILE_STATE, &missing)) return STATE_READ;
    bool before = load(core, folder, STATE_BEFORE, &missing_before);
    if (missing && missing_before) return STATE_MISSING;
    /* The copy is one step behind and nobody knows which one, so only the way back is open. */
    core->target = LISTEN_UNLOCK;
    return before ? STATE_OLD : STATE_DAMAGED;
}
