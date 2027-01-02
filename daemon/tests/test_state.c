/* The file with what has to be returned, on a real folder. */
#include "state.h"
#include "test.h"
#include <fcntl.h>
#include <stdlib.h>
#include <sys/stat.h>
#include <unistd.h>

static core_t core;
static int folder;
static char path[] = "/tmp/lockem-state-XXXXXX";
static const core_ops_t no_ops;

static void begin(run_mode_t mode) {
    core_init(&core, &no_ops, NULL, mode, START_APP, "app.lockem", 7, "0123456789abcdef");
}

static void clean_folder(void) {
    unlinkat(folder, "state", 0);
    unlinkat(folder, "state.old", 0);
    unlinkat(folder, "state.new", 0);
}

static void read_raw(const char *name, char *out, size_t size) {
    int fd = openat(folder, name, O_RDONLY);
    ssize_t got = fd < 0 ? 0 : read(fd, out, size - 1);
    out[got > 0 ? got : 0] = '\0';
    if (fd >= 0) close(fd);
}

static void write_raw(const char *name, const char *text) {
    int fd = openat(folder, name, O_WRONLY | O_CREAT | O_TRUNC, 0600);
    CHECK(write(fd, text, strlen(text)) == (ssize_t)strlen(text));
    close(fd);
}

static void fill(void) {
    CHECK(apps_add(&core.held, "app.a"));
    CHECK(apps_add(&core.held, "app.b"));
    CHECK(apps_add(&core.chosen, "app.c"));
    core.alone = (alone_t){true, "00000000000000d1", 3, CAUSE_COMBO};
    core.config = (config_t){true, 12, "115c,115c,115c", "-", true, AUTO_IS_SCREEN_OFF};
    core.turn = 9;
    core.target = LISTEN_BOTH;
    strcpy(core.boot_id, "boot-1");
}

static void test_crc(void) {
    CHECK(crc32_of("123456789", 9) == 0xcbf43926);
    CHECK(crc32_of("", 0) == 0);
}

static void test_root_keeps_everything(void) {
    clean_folder();
    begin(MODE_IS_ROOT);
    fill();
    CHECK(state_save(&core, folder));
    begin(MODE_IS_ROOT);
    CHECK(state_load(&core, folder) == STATE_READ);
    CHECK(core.held.count == 2 && apps_have(&core.held, "app.a") && apps_have(&core.held, "app.b"));
    CHECK(core.chosen.count == 1 && apps_have(&core.chosen, "app.c"));
    CHECK(core.alone.active && core.alone.sequence == 3);
    CHECK_STREQ(core.alone.daemon, "00000000000000d1");
    CHECK_STREQ(core.alone.cause, CAUSE_COMBO);
    CHECK(core.config.known && core.config.revision == 12 && core.config.vibrate);
    CHECK(core.config.auto_lock == AUTO_IS_SCREEN_OFF);
    CHECK_STREQ(core.config.lock_text, "115c,115c,115c");
    CHECK_STREQ(core.config.unlock_text, "-");
    CHECK(core.turn == 9 && core.target == LISTEN_BOTH);
    CHECK_STREQ(core.boot_id, "boot-1");
    struct stat info;
    CHECK(fstatat(folder, "state", &info, 0) == 0 && (info.st_mode & 0777) == 0600);
}

/* Anyone with a cable can read what shell can. */
static void test_light_writes_no_combos(void) {
    clean_folder();
    begin(MODE_IS_LIGHT);
    fill();
    CHECK(state_save(&core, folder));
    char text[2048];
    read_raw("state", text, sizeof text);
    CHECK(strstr(text, "held app.a\n") && strstr(text, "chosen app.c\n"));
    CHECK(strstr(text, "alone 00000000000000d1 3 combo\n"));
    CHECK(!strstr(text, "115c") && !strstr(text, "arm") && !strstr(text, "config"));
}

static void test_missing_is_not_damaged(void) {
    clean_folder();
    begin(MODE_IS_LIGHT);
    CHECK(state_load(&core, folder) == STATE_MISSING);
    CHECK(core.held.count == 0 && core.target == LISTEN_NONE);
}

static void test_any_damage_is_seen(void) {
    clean_folder();
    begin(MODE_IS_ROOT);
    fill();
    CHECK(state_save(&core, folder));
    char good[2048];
    read_raw("state", good, sizeof good);
    size_t size = strlen(good);
    int missed = 0;
    for (size_t i = 0; i < size; i++) {
        char bad[2048];
        strcpy(bad, good);
        bad[i] = bad[i] == 'x' ? 'y' : 'x';
        write_raw("state", bad);
        if (state_load(&core, folder) != STATE_DAMAGED) missed++;
        bad[i] = '\0'; /* torn */
        write_raw("state", bad);
        if (state_load(&core, folder) != STATE_DAMAGED) missed++;
    }
    CHECK(missed == 0);
}

static void test_damaged_file_falls_back_to_the_copy_and_only_returns(void) {
    clean_folder();
    begin(MODE_IS_ROOT);
    CHECK(apps_add(&core.chosen, "app.b"));
    core.chosen_known = true;
    CHECK(apps_add(&core.held, "app.a")); /* not one of the chosen */
    core.target = LISTEN_LOCK;
    CHECK(state_save(&core, folder));
    /* app.b is missing in the previous file as held, but it is there. */
    CHECK(apps_add(&core.held, "app.b"));
    CHECK(state_save(&core, folder));
    write_raw("state", "held app.b\n");
    begin(MODE_IS_ROOT);
    CHECK(state_load(&core, folder) == STATE_OLD);
    CHECK(core.held.count == 2 && apps_have(&core.held, "app.a") && apps_have(&core.held, "app.b"));
    CHECK(core.target == LISTEN_UNLOCK);
    /* Writing over the damaged file leaves the good copy alone until there is a better one. */
    CHECK(state_save(&core, folder));
    write_raw("state", "");
    CHECK(state_load(&core, folder) == STATE_OLD && core.held.count == 2);
}

/* Lockem itself or the app of the trial: the previous file cannot know it. */
static void test_app_that_nobody_chose_is_in_both_files(void) {
    clean_folder();
    begin(MODE_IS_LIGHT);
    core.chosen_known = true;
    CHECK(state_save(&core, folder));
    CHECK(apps_add(&core.held, "app.lockem"));
    CHECK(state_save(&core, folder));
    write_raw("state", "");
    begin(MODE_IS_LIGHT);
    CHECK(state_load(&core, folder) == STATE_OLD && apps_have(&core.held, "app.lockem"));
}

static void test_copy_without_the_chosen_apps_is_not_enough(void) {
    clean_folder();
    begin(MODE_IS_LIGHT);
    CHECK(apps_add(&core.held, "app.a"));
    CHECK(state_save(&core, folder) && state_save(&core, folder));
    write_raw("state", "");
    begin(MODE_IS_LIGHT);
    CHECK(state_load(&core, folder) == STATE_DAMAGED && apps_have(&core.held, "app.a"));
}

static void test_reads_the_file_of_a_newer_daemon(void) {
    clean_folder();
    char text[256] = "held app.a\nsomething new 1 2 3\n";
    snprintf(text + strlen(text), 64, "end 2 %08x\n", (unsigned)crc32_of(text, strlen(text)));
    write_raw("state", text);
    begin(MODE_IS_LIGHT);
    CHECK(state_load(&core, folder) == STATE_READ);
    CHECK(core.held.count == 1);
}

static void test_failed_write_keeps_the_previous_file(void) {
    clean_folder();
    begin(MODE_IS_LIGHT);
    CHECK(apps_add(&core.held, "app.a"));
    CHECK(state_save(&core, folder));
    CHECK(mkdirat(folder, "state.new", 0700) == 0); /* in the way of the new file */
    CHECK(apps_add(&core.held, "app.b"));
    CHECK(!state_save(&core, folder));
    CHECK(unlinkat(folder, "state.new", AT_REMOVEDIR) == 0);
    CHECK(state_load(&core, folder) == STATE_READ && core.held.count == 1);
}

static void test_two_full_lists_fit(void) {
    clean_folder();
    begin(MODE_IS_LIGHT);
    char name[PROTO_PACKAGE_MAX];
    memset(name, 'a', sizeof name - 1);
    name[sizeof name - 1] = '\0';
    for (int i = 0; i < PROTO_HELD_LIMIT; i++) {
        snprintf(name + 250, 6, "%05d", i);
        CHECK(apps_add(&core.held, name));
        if (i < PROTO_HELD_MAX) CHECK(apps_add(&core.chosen, name));
    }
    CHECK(!apps_add(&core.held, "one.more"));
    CHECK(apps_add(&core.held, name)); /* is there already */
    CHECK(state_save(&core, folder));
    CHECK(state_load(&core, folder) == STATE_READ);
    CHECK(core.held.count == PROTO_HELD_LIMIT && core.chosen.count == PROTO_HELD_MAX);
}

static void test_empty_list_is_known(void) {
    static const run_mode_t modes[] = {MODE_IS_LIGHT, MODE_IS_ROOT};
    for (int i = 0; i < 2; i++) {
        clean_folder();
        begin(modes[i]);
        CHECK(state_save(&core, folder));
        CHECK(state_load(&core, folder) == STATE_READ && !core.chosen_known);
        core.chosen_known = true;
        CHECK(state_save(&core, folder));
        begin(modes[i]);
        CHECK(state_load(&core, folder) == STATE_READ && core.chosen_known);
    }
}

static void test_strange_files_are_not_an_empty_list(void) {
    static const char *const names[] = {"state", "state.old"};
    for (int i = 0; i < 2; i++) {
        clean_folder();
        begin(MODE_IS_LIGHT);
        CHECK(apps_add(&core.held, "app.a"));
        CHECK(state_save(&core, folder) && state_save(&core, folder));
        CHECK(fchmodat(folder, names[i], 0644, 0) == 0);
        CHECK(state_load(&core, folder) == STATE_REFUSED);
        CHECK(!state_save(&core, folder));
        struct stat info;
        CHECK(fstatat(folder, names[i], &info, 0) == 0 && (info.st_mode & 0777) == 0644);
    }
}

static void test_targets(void) {
    clean_folder();
    begin(MODE_IS_LIGHT);
    static app_list_t targets;
    list_source_t from = LIST_NONE;
    CHECK(!targets_load(folder, &targets, &from));
    core.targets_from = LIST_COPY;
    CHECK(apps_add(&core.targets, "app.a") && apps_add(&core.targets, "app.b"));
    CHECK(targets_save(&core, folder));
    CHECK(targets_load(folder, &targets, &from));
    CHECK(from == LIST_COPY && targets.count == 2 && apps_have(&targets, "app.b"));
    write_raw("targets", "from 1\nheld app.a\n");
    CHECK(!targets_load(folder, &targets, &from));
    CHECK(unlinkat(folder, "targets", 0) == 0);
}

int main(void) {
    CHECK(mkdtemp(path) != NULL);
    folder = open(path, O_RDONLY | O_DIRECTORY);
    CHECK(folder >= 0);
    RUN(test_crc);
    RUN(test_root_keeps_everything);
    RUN(test_light_writes_no_combos);
    RUN(test_missing_is_not_damaged);
    RUN(test_any_damage_is_seen);
    RUN(test_damaged_file_falls_back_to_the_copy_and_only_returns);
    RUN(test_app_that_nobody_chose_is_in_both_files);
    RUN(test_copy_without_the_chosen_apps_is_not_enough);
    RUN(test_reads_the_file_of_a_newer_daemon);
    RUN(test_failed_write_keeps_the_previous_file);
    RUN(test_two_full_lists_fit);
    RUN(test_empty_list_is_known);
    RUN(test_strange_files_are_not_an_empty_list);
    RUN(test_targets);
    clean_folder();
    close(folder);
    CHECK(rmdir(path) == 0);
    TEST_SUMMARY();
    return TEST_EXIT();
}
