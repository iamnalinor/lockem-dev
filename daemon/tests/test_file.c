/* What counts as our own file, on a real folder. */
#include "file.h"
#include "test.h"
#include <errno.h>
#include <fcntl.h>
#include <stdlib.h>
#include <sys/stat.h>
#include <unistd.h>

static char path[] = "/tmp/lockem-file-XXXXXX";
static int folder;

static void write_new(const char *name) {
    int fd = file_open(folder, name, O_WRONLY | O_CREAT);
    CHECK(fd >= 0);
    close(fd);
}

static void check_refused(const char *name) {
    errno = 0;
    CHECK(file_open(folder, name, O_RDONLY) < 0 && errno != ENOENT && errno != 0);
    CHECK(file_open(folder, name, O_WRONLY | O_CREAT) < 0);
    CHECK(!folder_clean(folder));
    CHECK(unlinkat(folder, name, 0) == 0);
    CHECK(folder_clean(folder));
}

static void test_own_file(void) {
    CHECK(file_open(folder, "state", O_RDONLY) < 0 && errno == ENOENT);
    write_new("state");
    int fd = file_open(folder, "state", O_RDONLY);
    CHECK(fd >= 0);
    close(fd);
    CHECK(folder_clean(folder));
    CHECK(unlinkat(folder, "state", 0) == 0);
}

static void test_others_may_not_touch_it(void) {
    static const mode_t modes[] = {0640,  0604,  0620,  0602, 0610, 0601,
                                   04600, 02600, 01600, 0400, 0700, 0200};
    for (size_t i = 0; i < sizeof modes / sizeof modes[0]; i++) {
        write_new("state");
        CHECK(fchmodat(folder, "state", modes[i], 0) == 0);
        check_refused("state");
    }
}

static void test_copies_have_modes_of_their_own(void) {
    static const struct {
        const char *name;
        mode_t good, bad;
    } copies[] = {{"courier.apk", 0400, 0600}, {"lockemd", 0700, 0600}, {"lockemd", 0700, 04700}};
    for (size_t i = 0; i < sizeof copies / sizeof copies[0]; i++) {
        int fd = openat(folder, copies[i].name, O_WRONLY | O_CREAT, 0600);
        CHECK(fd >= 0 && fchmod(fd, copies[i].good) == 0);
        CHECK(folder_clean(folder));
        CHECK(fchmod(fd, copies[i].bad) == 0);
        close(fd);
        CHECK(!folder_clean(folder));
        CHECK(unlinkat(folder, copies[i].name, 0) == 0);
    }
    /* Cut off between its last byte and its name. */
    write_new("courier.apk.new");
    CHECK(fchmodat(folder, "courier.apk.new", 0400, 0) == 0 && folder_clean(folder));
    CHECK(unlinkat(folder, "courier.apk.new", 0) == 0);
}

static void test_links(void) {
    write_new("real");
    CHECK(symlinkat("real", folder, "state") == 0);
    check_refused("state");
    CHECK(symlinkat("nowhere", folder, "state") == 0);
    check_refused("state");
    CHECK(linkat(folder, "real", folder, "state", 0) == 0);
    check_refused("state");
    CHECK(unlinkat(folder, "real", 0) == 0);
}

static void test_not_a_file(void) {
    CHECK(mkfifoat(folder, "state", 0600) == 0);
    check_refused("state");
    CHECK(mkdirat(folder, "state", 0700) == 0);
    CHECK(file_open(folder, "state", O_RDONLY) < 0 && errno == EPERM);
    CHECK(!folder_clean(folder));
    CHECK(unlinkat(folder, "state", AT_REMOVEDIR) == 0);
}

static void test_folders(void) {
    CHECK(folder_open(folder, "home") < 0 && errno == ENOENT);
    CHECK(mkdirat(folder, "home", 0700) == 0);
    int fd = folder_open(folder, "home");
    CHECK(fd >= 0);
    close(fd);
    CHECK(fchmodat(folder, "home", 0770, 0) == 0);
    CHECK(folder_open(folder, "home") < 0 && errno == EPERM);
    CHECK(fchmodat(folder, "home", 01700, 0) == 0);
    CHECK(folder_open(folder, "home") < 0 && errno == EPERM);
    CHECK(symlinkat("home", folder, "link") == 0);
    CHECK(folder_open(folder, "link") < 0 && errno != ENOENT);
    CHECK(unlinkat(folder, "link", 0) == 0);
    CHECK(unlinkat(folder, "home", AT_REMOVEDIR) == 0);
}

int main(void) {
    umask(077);
    CHECK(mkdtemp(path) != NULL);
    folder = open(path, O_RDONLY | O_DIRECTORY);
    RUN(test_own_file);
    RUN(test_others_may_not_touch_it);
    RUN(test_copies_have_modes_of_their_own);
    RUN(test_links);
    RUN(test_not_a_file);
    RUN(test_folders);
    close(folder);
    CHECK(rmdir(path) == 0);
    TEST_SUMMARY();
    return TEST_EXIT();
}
