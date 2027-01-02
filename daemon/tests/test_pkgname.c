/* Unit tests for the package-name injection guard. */
#include "pkgname.h"
#include "test.h"

static void test_valid_accepts(void) {
    CHECK(pkg_valid("com.foo.bar"));
    CHECK(pkg_valid("com.foo_bar.v2"));
    CHECK(pkg_valid("a"));
    CHECK(pkg_valid("A.B.C_1.9"));
    CHECK(pkg_valid("org.chromium.chrome"));
}

static void test_valid_rejects(void) {
    CHECK(!pkg_valid(NULL));
    CHECK(!pkg_valid(""));
    CHECK(!pkg_valid("com.foo;rm -rf /")); /* command separator */
    CHECK(!pkg_valid("com.foo bar"));      /* space */
    CHECK(!pkg_valid("com.foo$(id)"));     /* command substitution */
    CHECK(!pkg_valid("com.foo`id`"));      /* backticks */
    CHECK(!pkg_valid("com.foo|bar"));      /* pipe */
    CHECK(!pkg_valid("com.foo&bar"));      /* background */
    CHECK(!pkg_valid("com.foo>out"));      /* redirect */
    CHECK(!pkg_valid("com.foo\nbar"));     /* newline */
    CHECK(!pkg_valid("com.foo'bar"));      /* quote */
    CHECK(!pkg_valid("com.foo\"bar"));     /* dquote */
    CHECK(!pkg_valid("com/foo"));          /* slash */
    CHECK(!pkg_valid("com-foo"));          /* hyphen is not valid in an app id */
    CHECK(!pkg_valid("café.app"));         /* non-ASCII */
}

static void test_byte_corpus(void) {
    char pkg[] = "com.a.demo";
    for (int i = 1; i <= 255; i++) {
        pkg[4] = (char)i;
        int valid = (i >= 'a' && i <= 'z') || (i >= 'A' && i <= 'Z') || (i >= '0' && i <= '9') ||
                    i == '_' || i == '.';
        CHECK(pkg_valid(pkg) == valid);
    }
}

int main(void) {
    RUN(test_byte_corpus);
    RUN(test_valid_accepts);
    RUN(test_valid_rejects);
    TEST_SUMMARY();
    return TEST_EXIT();
}
