#!/usr/bin/env bash
# Build and run the host C unit tests with ASan + UBSan (gcc or clang).
set -eu

HERE="$(cd "$(dirname "$0")" && pwd)"
SRC="$HERE/../src"
CC="${CC:-gcc}"
CFLAGS="-std=c11 -D_GNU_SOURCE -Wall -Wextra -Werror -g -fsanitize=address,undefined -fno-sanitize-recover=all"

echo "- compiler: $($CC --version | head -n1)"

ACT_DIR="$(mktemp -d)"
BIN_DIR="$(mktemp -d)"
trap 'rm -rf "$ACT_DIR" "$BIN_DIR"' EXIT

build_and_run() {
  local out="$1"
  shift
  # CFLAGS is intentionally word-split into separate args
  # shellcheck disable=SC2086
  "$CC" $CFLAGS -I "$SRC" "$@" -o "$out"
  "$out"
}

build_and_run "$BIN_DIR/run_pattern" \
  "$HERE/test_pattern.c" "$SRC/pattern.c" "$SRC/config.c" "$SRC/util.c"
build_and_run "$BIN_DIR/run_pkgname" \
  "$HERE/test_pkgname.c" "$SRC/pkgname.c"
build_and_run "$BIN_DIR/run_protocol" -Wshadow -Wconversion \
  "$HERE/test_protocol.c" "$SRC/pkgname.c"
build_and_run "$BIN_DIR/run_targets" -Wshadow -Wconversion \
  "$HERE/test_targets.c" "$SRC/combo.c"
build_and_run "$BIN_DIR/run_config" "-DLOCKEM_DIR=\"$ACT_DIR\"" \
  "$HERE/test_config.c" "$SRC/config.c" "$SRC/util.c"
build_and_run "$BIN_DIR/run_autolock" \
  "$HERE/test_autolock.c" "$SRC/autolock.c"

# actions.c against fake pm/am/settings/cmd/su in a throwaway LOCKEM_DIR
build_and_run "$BIN_DIR/run_actions" "-DLOCKEM_DIR=\"$ACT_DIR\"" \
  "$HERE/test_actions.c" "$SRC/actions.c" "$SRC/config.c" "$SRC/util.c" "$SRC/pkgname.c"

build_and_run "$BIN_DIR/run_daemon" "-DLOCKEM_DIR=\"$ACT_DIR\"" \
  "$HERE/test_daemon.c" "$SRC/input.c" "$SRC/config.c" "$SRC/pattern.c" "$SRC/actions.c" \
  "$SRC/autolock.c" "$SRC/pkgname.c" "$SRC/util.c" -Wl,--wrap=ioctl,--wrap=rename
