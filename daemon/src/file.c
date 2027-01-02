#include "file.h"
#include "protocol.h"
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

/* Exactly these, also the setuid, setgid and sticky bits. */
static bool mode_fits(const char *name, mode_t mode) {
    size_t length = strlen(name);
    /* A copy that was cut off may have the last mode already. Nobody reads it. */
    if (length > 4 && !strcmp(name + length - 4, ".new"))
        return mode == 0600 || mode == 0400 || mode == 0700;
    return mode == (!strcmp(name, FILE_COURIER) ? 0400 : !strcmp(name, FILE_PROGRAM) ? 0700 : 0600);
}

static int refuse(int fd) {
    if (fd >= 0) close(fd);
    errno = EPERM;
    return -1;
}

int file_open(int folder, const char *name, int flags) {
    /* Without O_NONBLOCK a pipe in place of the file would stop us here. */
    int fd = openat(folder, name, flags | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK, 0600);
    struct stat info;
    if (fd < 0) return fd;
    bool ours = fstat(fd, &info) == 0 && S_ISREG(info.st_mode) && info.st_uid == getuid() &&
                info.st_nlink == 1 && mode_fits(name, info.st_mode & 07777);
    return ours ? fd : refuse(fd);
}

int folder_open(int parent, const char *name) {
    int fd = openat(parent, name, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    struct stat info;
    if (fd < 0) return fd;
    bool ours = fstat(fd, &info) == 0 && info.st_uid == getuid() && (info.st_mode & 07777) == 0700;
    return ours ? fd : refuse(fd);
}

bool folder_clean(int folder) {
    int again = openat(folder, ".", O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    DIR *entries = again < 0 ? NULL : fdopendir(again);
    if (!entries) {
        if (again >= 0) close(again);
        return false;
    }
    bool clean = true;
    for (struct dirent *entry; clean && (entry = readdir(entries));) {
        if (!strcmp(entry->d_name, ".") || !strcmp(entry->d_name, "..")) continue;
        int fd = file_open(folder, entry->d_name, O_RDONLY);
        clean = fd >= 0 || errno == ENOENT; /* deleted in between */
        if (fd >= 0) close(fd);
    }
    closedir(entries);
    return clean;
}
