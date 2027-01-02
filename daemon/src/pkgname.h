#ifndef LOCKEM_PKGNAME_H
#define LOCKEM_PKGNAME_H

/* Package-name gates, factored out of actions.c so they can be unit-tested
   without pulling in the shell action code. */

/* 1 if pkg is a well-formed package name: a letter, then up to 254 of [A-Za-z0-9._].
   This is both a sanity gate and a hard shell-injection guard, since package
   names flow into shell command strings. */
int pkg_valid(const char *pkg);

#endif
