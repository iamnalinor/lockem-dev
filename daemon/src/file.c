#include "file.h"
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

static bool ours(int fd, mode_t type) {
    struct stat info;
    if (fstat(fd, &info) != 0) return false;
    bool one_name = type == S_IFDIR || info.st_nlink == 1;
    return (info.st_mode & S_IFMT) == type && info.st_uid == getuid() &&
           !(info.st_mode & (S_IRWXG | S_IRWXO)) && one_name;
}

static int checked(int fd, mode_t type) {
    if (fd < 0 || ours(fd, type)) return fd;
    close(fd);
    errno = EPERM;
    return -1;
}

int file_open(int folder, const char *name, int flags) {
    /* Without O_NONBLOCK a pipe in place of the file would stop us here. */
    int fd = openat(folder, name, flags | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK, 0600);
    return checked(fd, S_IFREG);
}

int folder_open(int parent, const char *name) {
    return checked(openat(parent, name, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC), S_IFDIR);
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
