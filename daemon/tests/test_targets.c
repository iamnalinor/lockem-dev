/* What happens to the presses that go on after a combo fired. The daemon keeps one recognizer for
   every combo it listens to; here they are driven the same way: after a match both targets are
   none, and the app chooses the next one later. */
#include "combo.h"
#include "test.h"
#include <string.h>

enum { LOCK, UNLOCK, COUNT };

static combo_recognizer_t recognizers[COUNT];
static combo_t combos[COUNT];
static int64_t now;

static void arm(bool lock, bool unlock) {
    combo_recognizer_set_target(&recognizers[LOCK], lock ? &combos[LOCK] : NULL);
    combo_recognizer_set_target(&recognizers[UNLOCK], unlock ? &combos[UNLOCK] : NULL);
}

static void setup(const char *lock, const char *unlock) {
    CHECK(combo_parse(lock, strlen(lock), &combos[LOCK]));
    CHECK(combo_parse(unlock, strlen(unlock), &combos[UNLOCK]));
    for (int i = 0; i < COUNT; i++) combo_recognizer_init(&recognizers[i]);
    now = 1000;
}

/* Returns the combo that matched, or COUNT. */
static int feed(bool down) {
    int matched = COUNT;
    now += 100;
    for (int i = 0; i < COUNT; i++) {
        combo_event_t event = combo_recognizer_feed(&recognizers[i], now, COMBO_KEY_VOLUMEUP, down);
        if (event == COMBO_EVENT_MATCH) matched = i;
    }
    if (matched != COUNT) arm(false, false);
    return matched;
}

static int click(void) {
    CHECK(feed(true) == COUNT);
    return feed(false);
}

static void test_short_tail_does_nothing(void) {
    setup("115c,115c,115c,115c,115c,115c", "115c,115c,115c");
    arm(true, true);
    CHECK(click() == COUNT);
    CHECK(click() == COUNT);
    CHECK(click() == UNLOCK);
    arm(true, false); /* unlocked now */
    for (int i = 0; i < 3; i++) CHECK(click() == COUNT);
    /* Presses after the new target count like any others. */
    CHECK(click() == COUNT);
    CHECK(click() == COUNT);
    CHECK(click() == LOCK);
}

static void test_tail_with_a_whole_combo_fires_again(void) {
    setup("115c,115c,115c", "115c,115c,115c");
    arm(true, false);
    CHECK(click() == COUNT);
    CHECK(click() == COUNT);
    CHECK(click() == LOCK);
    arm(false, true); /* locked before the fourth press */
    CHECK(click() == COUNT);
    CHECK(click() == COUNT);
    CHECK(click() == UNLOCK);
}

static void test_presses_before_the_new_target_do_not_count(void) {
    setup("115c,115c,115c", "115c,115c,115c");
    arm(true, false);
    for (int i = 0; i < 2; i++) CHECK(click() == COUNT);
    CHECK(click() == LOCK);
    CHECK(click() == COUNT); /* apps are being hidden, nobody listens */
    arm(false, true);
    for (int i = 0; i < 2; i++) CHECK(click() == COUNT);
    CHECK(click() == UNLOCK);
}

static void test_key_held_over_the_new_target_does_not_count(void) {
    setup("115c,115c,115c", "115c,115c,115c");
    arm(true, false);
    for (int i = 0; i < 2; i++) CHECK(click() == COUNT);
    CHECK(click() == LOCK);
    CHECK(feed(true) == COUNT);
    arm(false, true);
    CHECK(feed(false) == COUNT);
    for (int i = 0; i < 2; i++) CHECK(click() == COUNT);
    CHECK(click() == UNLOCK);
}

int main(void) {
    RUN(test_short_tail_does_nothing);
    RUN(test_tail_with_a_whole_combo_fires_again);
    RUN(test_presses_before_the_new_target_do_not_count);
    RUN(test_key_held_over_the_new_target_does_not_count);
    TEST_SUMMARY();
    return TEST_EXIT();
}
