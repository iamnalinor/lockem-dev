#include "pkgname.h"

/* PROTO_PACKAGE_MAX without the terminator. */
enum { PKG_LEN_MAX = 255 };

static int is_letter(char ch) {
    return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z');
}

static int is_digit(char ch) {
    return ch >= '0' && ch <= '9';
}

int pkg_valid(const char *pkg) {
    if (!pkg || !is_letter(pkg[0])) return 0;
    int length = 1;
    for (; pkg[length]; length++) {
        char ch = pkg[length];
        if (length >= PKG_LEN_MAX) return 0;
        if (!(is_letter(ch) || is_digit(ch) || ch == '.' || ch == '_')) return 0;
    }
    return 1;
}
