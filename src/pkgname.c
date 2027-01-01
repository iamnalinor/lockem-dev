#include "pkgname.h"
#include <ctype.h>

int pkg_valid(const char *pkg) {
    if (!pkg || !pkg[0]) return 0;
    for (const char *p = pkg; *p; p++) {
        unsigned char ch = (unsigned char)*p;
        if (!(isalnum(ch) || ch == '.' || ch == '_')) return 0;
    }
    return 1;
}
