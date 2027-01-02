#!/usr/bin/env bash
# Build and run the host C unit tests with ASan + UBSan (gcc or clang).
set -eu

HERE="$(cd "$(dirname "$0")" && pwd)"
SRC="$HERE/../src"
CC="${CC:-gcc}"
CFLAGS=(-std=c11 -D_GNU_SOURCE -Wall -Wextra -Wshadow -Wconversion -Werror -g
  -fsanitize=address -fsanitize=undefined -fno-sanitize-recover=all -I "$SRC")

echo "- compiler: $($CC --version | head -n1)"

BIN_DIR="$(mktemp -d)"
trap 'rm -rf "$BIN_DIR"' EXIT
names=()
jobs=()

# One test program: test_NAME.c with the sources it needs, then flags. All of them run at once.
check() {
  local name="$1"
  shift
  local sources=()
  while [[ $# -gt 0 && $1 != -* ]]; do
    sources+=("$SRC/$1.c")
    shift
  done
  {
    "$CC" "${CFLAGS[@]}" "$HERE/test_$name.c" "${sources[@]}" "$@" -o "$BIN_DIR/$name" && "$BIN_DIR/$name"
  } >"$BIN_DIR/$name.log" 2>&1 &
  names+=("$name")
  jobs+=($!)
}

check pkgname pkgname
check protocol pkgname
check targets combo
check message message
check file file
check guard guard
check state state file core message combo pkgname
check core core message combo pkgname
check android android core message combo pkgname
check keys keys -Wl,--wrap=ioctl '-DINPUT_FOLDER="input"'
# The daemon itself, so its main has another name.
program=(-include "$HERE/program_config.h" -DLOCKEM_VERSION_CODE=1)
"$CC" "${CFLAGS[@]}" "${program[@]}" -Dmain=lockem_main -c "$SRC/main.c" -o "$BIN_DIR/main.o"
check program state file core message combo pkgname android guard home job keys "${program[@]}" "$BIN_DIR/main.o"

status=0
for i in "${!jobs[@]}"; do
  echo "== ${names[$i]}"
  wait "${jobs[$i]}" || status=1
  cat "$BIN_DIR/${names[$i]}.log"
done
exit "$status"
