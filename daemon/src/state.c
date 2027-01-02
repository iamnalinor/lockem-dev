#include "state.h"
#include "file.h"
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
/* The installation that the settings came from. */
#define STATE_INSTALLED "installed"
/* How many `chosen` there are. Without it nobody has ever sent the list. */
#define STATE_LIST "list"
/* Only in FILE_TARGETS: list_source_t. */
#define TARGETS_FROM "from"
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
        if (core->installed) {
            fprintf(out, STATE_INSTALLED " %" PRId64 "\n", core->installed);
            lines++;
        }
        if (core->boot_id[0]) {
            fprintf(out, STATE_BOOT " %s\n", core->boot_id);
            lines++;
        }
    }
    if (core->chosen_known) {
        fprintf(out, STATE_LIST " %d\n", core->chosen.count);
        lines++;
    }
    for (int i = 0; i < core->chosen.count; i++, lines++)
        fprintf(out, MSG_CHOSEN " %s\n", core->chosen.names[i]);
    return lines;
}

/* The file takes its place only when all of it is on the disk. */
static bool replace_file(int folder, const char *name, const char *data, size_t size) {
    char temporary[32];
    snprintf(temporary, sizeof temporary, "%.24s.new", name);
    unlinkat(folder, temporary, 0);
    int fd = file_open(folder, temporary, O_WRONLY | O_CREAT | O_EXCL);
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
    good = close(fd) == 0 && good;
    good = good && renameat(folder, temporary, folder, name) == 0 && fsync(folder) == 0;
    if (!good) unlinkat(folder, temporary, 0);
    return good;
}

/* NULL when the file cannot be read: *error is ENOENT when there is none, EPERM when it is not
 * ours. */
static char *read_file(int folder, const char *name, size_t *size, int *error) {
    int fd = file_open(folder, name, O_RDONLY);
    *error = fd >= 0 ? 0 : errno == ENOENT ? ENOENT : EPERM;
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

typedef int (*lines_t)(const core_t *core, FILE *out);

/* The lines and the last one, which proves that they are all there. NULL without memory. */
static char *with_end(const core_t *core, lines_t write_these, size_t *size) {
    char *data = NULL;
    FILE *out = open_memstream(&data, size);
    if (!out) return NULL;
    int lines = write_these(core, out);
    if (fflush(out) == 0)
        fprintf(out, STATE_END " %d %08" PRIx32 "\n", lines, crc32_of(data, *size));
    bool good = !ferror(out);
    if (fclose(out) == 0 && good) return data;
    free(data);
    return NULL;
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
static bool read_line(core_t *core, char *line, int *listed) {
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
    if (!strcmp(word, STATE_LIST)) {
        int64_t count;
        if (message.count != 1 || !number_read(field[0], 0, PROTO_HELD_MAX, &count)) return false;
        core->chosen_known = true;
        *listed = (int)count;
        return true;
    }
    if (core->mode != MODE_IS_ROOT) return true;
    if (!strcmp(word, STATE_INSTALLED))
        return message.count == 1 && number_read(field[0], 0, INT64_MAX, &core->installed);
    if (!strcmp(word, MSG_CONFIG)) return read_config(core, &message);
    if (!strcmp(word, MSG_ARM)) return read_arm(core, &message);
    if (!strcmp(word, STATE_BOOT) && message.count == 1)
        snprintf(core->boot_id, sizeof core->boot_id, "%s", field[0]);
    return true;
}

static void clear(core_t *core) {
    core->held.count = core->chosen.count = 0;
    core->chosen_known = false;
    core->installed = 0;
    core->alone = (alone_t){0};
    core->config = (config_t){.lock_text = "-", .unlock_text = "-"};
    core->turn = 0;
    core->target = LISTEN_NONE;
    core->boot_id[0] = '\0';
}

/* Changes the data. */
static bool parse(core_t *core, char *data, size_t size) {
    bool good = data && check_end(data, size);
    clear(core);
    if (good) {
        char *rest = data;
        int listed = 0;
        for (char *line = strsep(&rest, "\n"); line && good; line = strsep(&rest, "\n"))
            if (*line) good = read_line(core, line, &listed);
        if (core->chosen_known && listed != core->chosen.count) good = false;
    }
    if (!good) clear(core);
    return good;
}

static bool load(core_t *core, int folder, const char *name, int *error) {
    size_t size = 0;
    char *data = read_file(folder, name, &size, error);
    bool good = parse(core, data, size);
    free(data);
    return good;
}

/* ---- writing ---- */

/* True when the file called `name` is whole and is enough to return everything that `core` holds:
   it may be the only one left. */
static bool is_enough(const core_t *core, int folder, const char *name) {
    static core_t other;
    int error;
    other.mode = core->mode;
    if (!load(&other, folder, name, &error)) return false;
    if (core->chosen_known && !other.chosen_known) return false;
    for (int i = 0; i < core->held.count; i++)
        if (!apps_have(&other.held, core->held.names[i]) &&
            !apps_have(&other.chosen, core->held.names[i]))
            return false;
    return true;
}

/* Somebody has touched it, so it is not ours to write either. */
static bool is_strange(int folder, const char *name) {
    int fd = file_open(folder, name, O_RDONLY);
    if (fd >= 0) close(fd);
    return fd < 0 && errno != ENOENT;
}

/* The previous file stays as a copy. When it is damaged, or does not know an app that is not one of
   the chosen, the copy is the new file itself. */
static bool keep_copy(const core_t *core, int folder, const char *data, size_t size) {
    int error;
    size_t before_size = 0;
    char *before = read_file(folder, FILE_STATE, &before_size, &error);
    bool good = !is_strange(folder, FILE_STATE) && !is_strange(folder, STATE_BEFORE);
    if (good && is_enough(core, folder, FILE_STATE))
        good = before && replace_file(folder, STATE_BEFORE, before, before_size);
    else if (good && !is_enough(core, folder, STATE_BEFORE))
        good = replace_file(folder, STATE_BEFORE, data, size);
    free(before);
    return good;
}

bool state_save(const core_t *core, int folder) {
    size_t size = 0;
    char *data = with_end(core, write_lines, &size);
    bool good =
        data && keep_copy(core, folder, data, size) && replace_file(folder, FILE_STATE, data, size);
    free(data);
    return good;
}

/* ---- reading ---- */

state_result_t state_load(core_t *core, int folder) {
    int error, error_before;
    /* Looked at first: a good file does not make a strange one next to it harmless. */
    bool before = load(core, folder, STATE_BEFORE, &error_before);
    bool good = error_before != EPERM && load(core, folder, FILE_STATE, &error);
    if (good) return STATE_READ;
    if (error_before == EPERM || error == EPERM) {
        clear(core);
        return STATE_REFUSED;
    }
    if (before) before = load(core, folder, STATE_BEFORE, &error_before);
    if (error == ENOENT && error_before == ENOENT) return STATE_MISSING;
    /* The copy is one step behind and nobody knows which one, so only the way back is open. An app
       that was hidden last is one of the chosen, see keep_copy. */
    core->target = LISTEN_UNLOCK;
    bool whole = before && core->chosen_known;
    for (int i = 0; i < core->chosen.count; i++)
        whole = apps_add(&core->held, core->chosen.names[i]) && whole;
    return whole ? STATE_OLD : STATE_DAMAGED;
}

/* ---- what the command from a computer waits for ---- */

static int write_targets(const core_t *core, FILE *out) {
    fprintf(out, TARGETS_FROM " %d\n", (int)core->targets_from);
    for (int i = 0; i < core->targets.count; i++)
        fprintf(out, MSG_HELD " %s\n", core->targets.names[i]);
    return core->targets.count + 1;
}

bool targets_save(const core_t *core, int folder) {
    size_t size = 0;
    char *data = with_end(core, write_targets, &size);
    bool good = data && replace_file(folder, FILE_TARGETS, data, size);
    free(data);
    return good;
}

static bool read_target(char *line, app_list_t *targets, list_source_t *from) {
    message_t message;
    int64_t source;
    if (!message_read(line, &message) || message.count != 1) return false;
    if (!strcmp(message.word, MSG_HELD))
        return pkg_valid(message.fields[0]) && apps_add(targets, message.fields[0]);
    if (strcmp(message.word, TARGETS_FROM) != 0 ||
        !number_read(message.fields[0], LIST_NONE, LIST_APP, &source))
        return false;
    *from = (list_source_t)source;
    return true;
}

bool targets_load(int folder, app_list_t *targets, list_source_t *from) {
    int error;
    size_t size;
    char *data = read_file(folder, FILE_TARGETS, &size, &error);
    bool good = data && check_end(data, size);
    targets->count = 0;
    char *rest = data;
    for (char *line = good ? strsep(&rest, "\n") : NULL; line && good; line = strsep(&rest, "\n"))
        if (*line) good = read_target(line, targets, from);
    free(data);
    return good;
}
