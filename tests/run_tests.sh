#!/usr/bin/env bash
# Build and run the host unit tests with ASan + UBSan. Pure host build (gcc or clang),
# no NDK/device needed — this is what the CI `test` job runs.
set -eu

HERE="$(cd "$(dirname "$0")" && pwd)"
SRC="$HERE/../src"
CC="${CC:-gcc}"
CFLAGS="-std=c11 -D_GNU_SOURCE -Wall -Wextra -Werror -g -fsanitize=address,undefined -fno-sanitize-recover=all"

echo "- compiler: $($CC --version | head -n1)"

build_and_run() {
  out="$1"; shift
  # CFLAGS is intentionally word-split into separate args
  # shellcheck disable=SC2086
  "$CC" $CFLAGS -I "$SRC" "$@" -o "$out"
  "$out"
}

ACT_DIR="$(mktemp -d)"
trap 'rm -rf "$ACT_DIR"' EXIT

build_and_run "$HERE/run_pattern" "$HERE/test_pattern.c" "$SRC/pattern.c" "$SRC/config.c" "$SRC/util.c"
build_and_run "$HERE/run_pkgname" "$HERE/test_pkgname.c" "$SRC/pkgname.c"
build_and_run "$HERE/run_config" "-DLOCKEM_DIR=\"$ACT_DIR\"" "$HERE/test_config.c" "$SRC/config.c" "$SRC/util.c"
build_and_run "$HERE/run_autolock" "$HERE/test_autolock.c" "$SRC/autolock.c"

build_and_run "$HERE/run_reminders" "-DLOCKEM_DIR=\"$ACT_DIR\"" "$HERE/test_reminders.c" \
  "$SRC/reminders.c" "$SRC/util.c"

# actions.c against fake pm/am/settings/cmd/su in a throwaway LOCKEM_DIR
build_and_run "$HERE/run_actions" "-DLOCKEM_DIR=\"$ACT_DIR\"" '-DLOCKEM_BIN="lockemd"' "$HERE/test_actions.c" \
  "$SRC/actions.c" "$SRC/notifications.c" "$SRC/reminders.c" "$SRC/config.c" "$SRC/util.c" "$SRC/pkgname.c"

build_and_run "$HERE/run_daemon" "-DLOCKEM_DIR=\"$ACT_DIR\"" '-DLOCKEM_BIN="lockemd"' "$HERE/test_daemon.c" \
  "$SRC/input.c" "$SRC/config.c" "$SRC/pattern.c" "$SRC/actions.c" "$SRC/notifications.c" "$SRC/reminders.c" "$SRC/autolock.c" \
  "$SRC/pkgname.c" "$SRC/util.c" -Wl,--wrap=ioctl,--wrap=rename

bash "$HERE/test_scripts.sh"
node --check "$HERE/../webroot/strip.js"
node --check "$HERE/../webroot/app.js"
node "$HERE/test_webui.js"
