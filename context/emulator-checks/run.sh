#!/usr/bin/env bash
# Entry point: probe/run.sh <check> [args...]. Output is also kept in probe/logs/.
set -u
here=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$here/logs"
name=$1; shift
bash "$here/$name.sh" "$@" 2>&1 | tee "$here/logs/$name${1:+-$1}.log"
