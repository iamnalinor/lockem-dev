#include "home.h"
#include "android.h"
#include "file.h"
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
/* Opens the folder above ours, which belongs to Android, and in root also our own one in it. */
static int open_parent(const home_t *home, bool make) {
    char path[HOME_PATH_MAX];
    snprintf(path, sizeof path, "%.*s", (int)(home->name - home->path - 1), home->path);
    char *ours = home->root ? strrchr(path, '/') : NULL;
    if (ours) *ours++ = '\0';
    int above = open(path, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    if (above < 0 || !ours) return above;
    if (make) mkdirat(above, ours, 0700);
    int parent = folder_open(above, ours);
    int error = errno;
    close(above);
    errno = error;
    return parent;
}

static size_t read_small(int folder, const char *name, char *out, size_t size) {
    int fd = file_open(folder, name, O_RDONLY);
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
    home->name = strrchr(home->path, '/') + 1;
    home->parent = open_parent(home, false);
    home->folder = home->parent < 0 ? -1 : folder_open(home->parent, home->name);
    home->refused = home->folder < 0 && errno != ENOENT;
    if (home->folder < 0) return;
    home->refused = !folder_clean(home->folder);
    if (!home->refused) read_signer(home);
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
    int out = file_open(folder, temporary, O_WRONLY | O_CREAT | O_EXCL);
    bool good = out >= 0;
    while (good) {
        ssize_t got = read(in, buffer, sizeof buffer);
        if (got < 0 && errno == EINTR) continue;
        good = got >= 0;
        if (got <= 0) break;
        good = write_all(out, buffer, (size_t)got);
    }
    close(in);
    good = good && fchmod(out, mode) == 0;
    return out >= 0 && commit(folder, out, temporary, name, good);
}

/* The last thing written, so whoever finds a signer finds the copies too. */
static bool write_signer(const home_t *home) {
    char text[CERTIFICATE_SIZE + HOME_PATH_MAX];
    int size = snprintf(text, sizeof text, "%s\n%s\n", home->certificate, home->apk);
    unlinkat(home->folder, FILE_SIGNER ".new", 0);
    int fd = file_open(home->folder, FILE_SIGNER ".new", O_WRONLY | O_CREAT | O_EXCL);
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

bool home_make(home_t *home) {
    if (home->folder >= 0) return true;
    if (home->parent < 0) home->parent = open_parent(home, true);
    if (home->parent < 0) return false;
    if (mkdirat(home->parent, home->name, 0700) && errno != EEXIST) return false;
    home->folder = folder_open(home->parent, home->name);
    return home->folder >= 0;
}

/* `<time of the installation> <APK>` */
static bool read_installed(char *text, home_t *out) {
    char *space = strchr(text, ' ');
    if (!space || space[1] != '/') return false;
    *space = '\0';
    snprintf(out->apk, sizeof out->apk, "%s", space + 1);
    return number_read(text, 1, INT64_MAX, &out->installed);
}

bool home_identify(const home_t *home, home_t *found) {
    char apk[HOME_PATH_MAX], answer[CERTIFICATE_SIZE + HOME_PATH_MAX];
    *found = *home;
    if (!own_apk(apk)) return false;
    const char *const arguments[] = {COURIER_IDENTITY, home->package, NULL};
    if (courier_run(apk, arguments, answer, sizeof answer) != 0) return false;
    char *space = strchr(answer, ' ');
    if (!space) return false;
    *space = '\0';
    if (!certificate_valid(answer) || !read_installed(space + 1, found)) return false;
    strcpy(found->certificate, answer);
    /* Another copy of Lockem, for example an old one that Android has not deleted yet. */
    return !strcmp(found->apk, apk);
}

static void take(home_t *home, const home_t *found) {
    strcpy(home->certificate, found->certificate);
    strcpy(home->apk, found->apk);
    home->installed = found->installed;
}

bool home_trust(home_t *home, const home_t *found) {
    /* Halfway nobody is trusted, rather than the previous one with another courier. */
    unlinkat(home->folder, FILE_SIGNER, 0);
    unlinkat(home->folder, FILE_STATE ".old", 0);
    unlinkat(home->folder, FILE_STATE, 0);
    take(home, found);
    return copy_all(home) && write_signer(home);
}

bool home_renew(home_t *home, const home_t *found) {
    read_signer(home);
    if (strcmp(home->certificate, found->certificate) != 0) return false;
    home->installed = found->installed;
    if (!strcmp(home->apk, found->apk)) return true;
    /* Every installation has a path of its own, so nobody can swap the file in between. The old
       copies still work, so a full disk is not a reason to stop. */
    if (copy_all(found) && write_signer(found)) take(home, found);
    return true;
}

call_result_t home_verify(const home_t *home, home_t *found) {
    char answer[HOME_PATH_MAX];
    *found = *home;
    if (home->folder < 0 || !home->certificate[0]) return CALL_UNTRUSTED;
    const char *const arguments[] = {COURIER_VERIFY, home->package, home->certificate, NULL};
    int code = courier_run(home->courier, arguments, answer, sizeof answer);
    if (code == COURIER_EXIT_UNTRUSTED) return CALL_UNTRUSTED;
    if (code == COURIER_EXIT_GONE) return CALL_GONE;
    return code == 0 && read_installed(answer, found) ? CALL_OK : CALL_FAILED;
}

/* ---- one daemon ---- */

static const char *const MODES[] = {
    [MODE_IS_FULL] = MODE_FULL, [MODE_IS_LIGHT] = MODE_LIGHT, [MODE_IS_ROOT] = MODE_ROOT};

bool home_is_deleted(const home_t *home) {
    struct stat info;
    return fstat(home->folder, &info) != 0 || info.st_nlink == 0;
}

int home_lock(const home_t *home, owner_t *owner) {
    struct stat info;
    *owner = (owner_t){.version = -1};
    int fd = file_open(home->folder, FILE_LOCK, O_RDWR | O_CREAT);
    if (fd < 0) return -1;
    if (flock(fd, LOCK_EX | LOCK_NB) == 0) {
        /* Not the file that the previous one has just deleted. */
        if (fstat(fd, &info) == 0 && info.st_nlink == 1) return fd;
        close(fd);
        return -1;
    }
    char text[64];
    ssize_t got = pread(fd, text, sizeof text - 1, 0);
    close(fd);
    text[got > 0 ? got : 0] = '\0';
    text[strcspn(text, "\n")] = '\0';
    char *rest = text;
    /* A later version may write more words. */
    const char *pid = strsep(&rest, " "), *version = strsep(&rest, " "), *mode = strsep(&rest, " ");
    int64_t number;
    if (!mode || !number_read(pid, 2, INT32_MAX, &number)) return -1; /* it has just started */
    owner->pid = (pid_t)number;
    if (!number_read(version, 0, INT32_MAX, &owner->version)) owner->version = -1;
    for (int i = MODE_IS_FULL; i <= MODE_IS_ROOT; i++) {
        if (strcmp(mode, MODES[i]) != 0) continue;
        owner->mode = (run_mode_t)i;
        owner->known = true;
    }
    return -1;
}

void home_lock_sign(int lock, int64_t version, run_mode_t mode) {
    char text[64];
    int size =
        snprintf(text, sizeof text, "%d %" PRId64 " %s\n", (int)getpid(), version, MODES[mode]);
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
    if (unlinkat(home->folder, FILE_TARGETS, 0) && errno != ENOENT) return false;
    int fd = file_open(home->folder, FILE_RECOVER, O_WRONLY | O_CREAT);
    return fd >= 0 && close(fd) == 0;
}

bool home_recover_read(const home_t *home, app_list_t *targets, list_source_t *from) {
    if (home_recover_wanted(home) || !targets_load(home->folder, targets, from)) return false;
    unlinkat(home->folder, FILE_TARGETS, 0);
    return true;
}

void home_recover_done(const home_t *home) {
    unlinkat(home->folder, FILE_RECOVER, 0);
}

void home_delete(home_t *home) {
    /* The list after the rest: if it stops halfway, nobody who is still hidden is forgotten. The
       lock at the very end, because after that somebody else may begin. */
    static const char *const names[] = {FILE_SIGNER,
                                        FILE_SIGNER ".new",
                                        FILE_COURIER,
                                        FILE_COURIER ".new",
                                        FILE_PROGRAM,
                                        FILE_PROGRAM ".new",
                                        FILE_RECOVER,
                                        FILE_TARGETS,
                                        FILE_TARGETS ".new",
                                        FILE_STATE ".new",
                                        FILE_STATE ".old.new",
                                        FILE_STATE ".old",
                                        FILE_STATE,
                                        FILE_LOCK};
    if (home->folder < 0) return;
    for (size_t i = 0; i < sizeof names / sizeof names[0]; i++) unlinkat(home->folder, names[i], 0);
    unlinkat(home->parent, home->name, AT_REMOVEDIR);
    home->certificate[0] = '\0';
}
