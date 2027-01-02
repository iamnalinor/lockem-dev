#include "home.h"
#include "android.h"
#include "message.h"
#include "state.h"
#include <errno.h>
#include <fcntl.h>
#include <inttypes.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <unistd.h>

#define PROGRAM_NAME "liblockemd.so" /* in the APK */

/* A folder of ours and nobody else's: /data/local/tmp is writable for every shell command. */
static int open_folder(const char *path) {
    struct stat info;
    int fd = open(path, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    if (fd >= 0 && (fstat(fd, &info) || info.st_uid != getuid() || (info.st_mode & 077))) {
        close(fd);
        fd = -1;
    }
    return fd;
}

static size_t read_small(int folder, const char *name, char *out, size_t size) {
    int fd = openat(folder, name, O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    ssize_t got = fd < 0 ? 0 : read(fd, out, size - 1);
    if (fd >= 0) close(fd);
    out[got > 0 ? got : 0] = '\0';
    return got > 0 ? (size_t)got : 0;
}

static bool certificate_valid(const char *text) {
    size_t length = strlen(text);
    return length == CERTIFICATE_SIZE - 1 && strspn(text, "0123456789abcdef") == length;
}

static void read_signer(home_t *home) {
    char text[CERTIFICATE_SIZE + HOME_PATH_MAX];
    home->certificate[0] = home->apk[0] = '\0';
    if (!read_small(home->folder, FILE_SIGNER, text, sizeof text)) return;
    char *rest = text;
    const char *certificate = strsep(&rest, "\n");
    const char *apk = strsep(&rest, "\n");
    if (!certificate_valid(certificate)) return;
    strcpy(home->certificate, certificate);
    if (apk) snprintf(home->apk, sizeof home->apk, "%s", apk);
}

void home_open(home_t *home, const char *package) {
    memset(home, 0, sizeof *home);
    home->root = getuid() == 0;
    home->package = package;
    snprintf(home->path, sizeof home->path, home->root ? ROOT_DIR : SHELL_DIR, package);
    snprintf(home->courier, sizeof home->courier, "%.480s/" FILE_COURIER, home->path);
    home->folder = open_folder(home->path);
    if (home->folder >= 0) read_signer(home);
}

/* ---- copies ---- */

/* The new file takes its place only when it is complete. */
static bool commit(int folder, int fd, const char *temporary, const char *name, bool good) {
    good = good && fsync(fd) == 0;
    good = close(fd) == 0 && good;
    good = good && renameat(folder, temporary, folder, name) == 0;
    if (!good) unlinkat(folder, temporary, 0);
    return good;
}

static bool write_all(int fd, const char *data, size_t size) {
    while (size) {
        ssize_t written = write(fd, data, size);
        if (written < 0 && errno == EINTR) continue;
        if (written <= 0) return false;
        data += written;
        size -= (size_t)written;
    }
    return true;
}

static bool copy(int folder, const char *from, const char *name, mode_t mode) {
    char temporary[64], buffer[65536];
    snprintf(temporary, sizeof temporary, "%.32s.new", name);
    int in = open(from, O_RDONLY | O_CLOEXEC);
    if (in < 0) return false;
    unlinkat(folder, temporary, 0);
    int out = openat(folder, temporary, O_WRONLY | O_CREAT | O_EXCL | O_CLOEXEC, mode);
    bool good = out >= 0;
    while (good) {
        ssize_t got = read(in, buffer, sizeof buffer);
        if (got < 0 && errno == EINTR) continue;
        good = got >= 0;
        if (got <= 0) break;
        good = write_all(out, buffer, (size_t)got);
    }
    close(in);
    return out >= 0 && commit(folder, out, temporary, name, good);
}

/* The last thing written, so whoever finds a signer finds the copies too. */
static bool write_signer(const home_t *home) {
    char text[CERTIFICATE_SIZE + HOME_PATH_MAX];
    int size = snprintf(text, sizeof text, "%s\n%s\n", home->certificate, home->apk);
    int fd =
        openat(home->folder, FILE_SIGNER ".new", O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
    return fd >= 0 &&
           commit(home->folder, fd, FILE_SIGNER ".new", FILE_SIGNER,
                  write_all(fd, text, (size_t)size)) &&
           fsync(home->folder) == 0;
}

/* Android keeps the unpacked program at <folder of base.apk>/lib/<abi>/. */
static bool copy_all(const home_t *home) {
    /* Android refuses to load code from a file that can be written to. */
    if (!copy(home->folder, home->apk, FILE_COURIER, 0400)) return false;
    if (!home->root) return true;
#if defined(__aarch64__)
    static const char abi[] = "arm64";
#else
    static const char abi[] = "x86_64";
#endif
    char program[HOME_PATH_MAX + 64];
    const char *name = strrchr(home->apk, '/');
    if (!name) return false;
    snprintf(program, sizeof program, "%.*s/lib/%s/" PROGRAM_NAME, (int)(name - home->apk),
             home->apk, abi);
    return copy(home->folder, program, FILE_PROGRAM, 0700);
}

/* ---- trust ---- */

/* The APK this program was unpacked from. */
static bool own_apk(char out[HOME_PATH_MAX]) {
    char path[HOME_PATH_MAX];
    ssize_t size = readlink("/proc/self/exe", path, sizeof path - 1);
    if (size <= 0) return false;
    path[size] = '\0';
    for (int i = 0; i < 3; i++) {
        char *slash = strrchr(path, '/');
        if (!slash) return false;
        *slash = '\0';
    }
    snprintf(out, HOME_PATH_MAX, "%.480s/base.apk", path);
    return true;
}

static bool make_folder(home_t *home) {
    char parent[] = "/data/adb/lockem";
    if (home->root && mkdir(parent, 0700) && errno != EEXIST) return false;
    if (mkdir(home->path, 0700) && errno != EEXIST) return false;
    home->folder = open_folder(home->path);
    return home->folder >= 0;
}

static void return_held(const home_t *home) {
    static core_t core;
    core.mode = home->root ? MODE_IS_ROOT : MODE_IS_LIGHT;
    state_load(&core, home->folder);
    if (!core.held.count) return;
    apps_return(core.mode, home->package, &core.held);
    state_save(&core, home->folder);
}

bool home_trust(home_t *home) {
    char apk[HOME_PATH_MAX], answer[CERTIFICATE_SIZE + HOME_PATH_MAX];
    if (!own_apk(apk)) return false;
    const char *const arguments[] = {COURIER_IDENTITY, home->package, NULL};
    if (courier_run(apk, arguments, answer, sizeof answer) != 0) return false;
    char *space = strchr(answer, ' ');
    if (!space) return false;
    *space = '\0';
    /* Another copy of Lockem, for example an old one that Android has not deleted yet. */
    if (!certificate_valid(answer) || strcmp(space + 1, apk) != 0) return false;
    if (home->folder < 0 && !make_folder(home)) return false;
    if (strcmp(home->certificate, answer) != 0) return_held(home);
    strcpy(home->certificate, answer);
    strcpy(home->apk, apk);
    return copy_all(home) && write_signer(home);
}

call_result_t home_verify(home_t *home) {
    char answer[HOME_PATH_MAX];
    if (home->folder < 0 || !home->certificate[0]) return CALL_UNTRUSTED;
    const char *const arguments[] = {COURIER_VERIFY, home->package, home->certificate, NULL};
    int code = courier_run(home->courier, arguments, answer, sizeof answer);
    if (code == COURIER_EXIT_UNTRUSTED) return CALL_UNTRUSTED;
    if (code == COURIER_EXIT_GONE) return CALL_GONE;
    if (code != 0 || answer[0] != '/') return CALL_FAILED;
    if (!strcmp(answer, home->apk)) return CALL_OK;
    /* Every installation has a path of its own, so nobody can swap the file in between. */
    home_t updated = *home;
    strcpy(updated.apk, answer);
    /* The old copies still work, so a full disk is not a reason to stop. */
    if (copy_all(&updated) && write_signer(&updated)) *home = updated;
    return CALL_OK;
}

/* ---- one daemon ---- */

int home_lock(const home_t *home, pid_t *pid, int64_t *version) {
    *pid = 0;
    *version = -1;
    int fd = openat(home->folder, FILE_LOCK, O_RDWR | O_CREAT | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (fd < 0) return -1;
    if (flock(fd, LOCK_EX | LOCK_NB) == 0) return fd;
    char text[64];
    ssize_t got = pread(fd, text, sizeof text - 1, 0);
    close(fd);
    text[got > 0 ? got : 0] = '\0';
    char *space = strchr(text, ' ');
    int64_t number;
    if (!space) return -1; /* it has just started */
    *space = '\0';
    space[1 + strcspn(space + 1, "\n")] = '\0';
    if (!number_read(text, 2, INT32_MAX, &number)) return -1;
    *pid = (pid_t)number;
    if (!number_read(space + 1, 0, INT32_MAX, version)) *version = -1;
    return -1;
}

void home_lock_sign(int lock, int64_t version) {
    char text[64];
    int size = snprintf(text, sizeof text, "%d %" PRId64 "\n", (int)getpid(), version);
    if (ftruncate(lock, 0) || pwrite(lock, text, (size_t)size, 0) != size)
        fprintf(stderr, "cannot write the lock file\n");
}

static bool program_of(pid_t pid, char *out, size_t size) {
    char path[64];
    snprintf(path, sizeof path, "/proc/%d/exe", (int)pid);
    ssize_t got = readlink(path, out, size - 1);
    out[got > 0 ? got : 0] = '\0';
    return got > 0;
}

bool home_is_daemon(const home_t *home, pid_t pid) {
    char path[64], program[HOME_PATH_MAX];
    struct stat info;
    (void)home;
    snprintf(path, sizeof path, "/proc/%d", (int)pid);
    if (pid < 2 || stat(path, &info) || info.st_uid != getuid()) return false;
    if (!program_of(pid, program, sizeof program)) return false;
    const char *name = strrchr(program, '/');
    return name && (!strncmp(name + 1, PROGRAM_NAME, sizeof PROGRAM_NAME - 1) ||
                    !strncmp(name + 1, FILE_PROGRAM, sizeof FILE_PROGRAM - 1));
}

bool home_is_outdated(pid_t pid) {
    char program[HOME_PATH_MAX];
    return program_of(pid, program, sizeof program) && strstr(program, " (deleted)");
}

/* ---- the command from a computer ---- */

bool home_recover_wanted(const home_t *home) {
    return faccessat(home->folder, FILE_RECOVER, F_OK, 0) == 0;
}

bool home_recover_ask(const home_t *home) {
    int fd = openat(home->folder, FILE_RECOVER, O_WRONLY | O_CREAT | O_CLOEXEC | O_NOFOLLOW, 0600);
    return fd >= 0 && close(fd) == 0;
}

void home_recover_done(const home_t *home) {
    unlinkat(home->folder, FILE_RECOVER, 0);
}

void home_delete(home_t *home) {
    static const char *const names[] = {FILE_SIGNER,  FILE_STATE,        FILE_STATE ".old",
                                        FILE_COURIER, FILE_STATE ".new", FILE_PROGRAM,
                                        FILE_RECOVER, FILE_LOCK};
    if (home->folder < 0) return;
    for (size_t i = 0; i < sizeof names / sizeof names[0]; i++) unlinkat(home->folder, names[i], 0);
    rmdir(home->path);
    home->certificate[0] = '\0';
}
