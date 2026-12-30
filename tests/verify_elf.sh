#!/usr/bin/env bash
# Validate the actual Android executables, either staged or in the release ZIP.
set -euo pipefail
export LC_ALL=C

fail() { echo "$1: $2" >&2; exit 1; }

verify() {
  local file=$1 machine=$2 header segments dynamic align line lib loads=0 libc=0
  header=$(readelf -hW "$file") || fail "$file" 'readelf failed'
  segments=$(readelf -lW "$file") || fail "$file" 'readelf failed'
  dynamic=$(readelf -dW "$file") || fail "$file" 'readelf failed'

  grep -Eq '^ +Class: +ELF64$' <<< "$header" || fail "$file" 'expected ELF64'
  grep -Eq "^ +Machine: +$machine$" <<< "$header" || fail "$file" "expected $machine"
  grep -Eq '^ +Type: +DYN( |$)' <<< "$header" || fail "$file" 'expected DYN'
  grep -Eq '\(FLAGS_1\).* PIE( |$)' <<< "$dynamic" || fail "$file" 'missing FLAGS_1 PIE'
  grep -Eq '^ +\[Requesting program interpreter: /system/bin/linker64\]$' <<< "$segments" ||
    fail "$file" 'expected /system/bin/linker64'

  while read -r line; do
    [[ $line == LOAD\ * ]] || continue
    align=${line##* }
    if [[ ! $align =~ ^0x[0-9a-fA-F]+$ ]] || (( align < 0x4000 )); then
      fail "$file" "bad PT_LOAD alignment $align (minimum 0x4000)"
    fi
    (( ++loads ))
  done <<< "$segments"
  (( loads )) || fail "$file" 'missing PT_LOAD'

  while read -r line; do
    [[ $line == *'(NEEDED)'* ]] || continue
    lib=${line#*'['}
    case ${lib%']'} in
      libc.so) libc=1 ;;
      liblog.so|libm.so|libdl.so) ;;
      *) fail "$file" "unexpected DT_NEEDED: $line" ;;
    esac
  done <<< "$dynamic"
  (( libc )) || fail "$file" 'missing DT_NEEDED libc.so'
  echo "PASS: $machine Android PIE, linker64, 16 KB pages and dependencies"
}

[[ $# == 2 ]] || fail "$0" 'usage: verify_elf.sh --zip module.zip | arm64-bin x86_64-bin'
if [[ $1 == --zip ]]; then
  tmp=$(mktemp -d)
  trap 'rm -rf "$tmp"' EXIT
  unzip -q "$2" bin/lockemd-arm64 bin/lockemd-x86_64 -d "$tmp"
  set -- "$tmp/bin/lockemd-arm64" "$tmp/bin/lockemd-x86_64"
fi
verify "$1" AArch64
verify "$2" 'Advanced Micro Devices X86-64'
