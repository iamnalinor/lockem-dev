#!/usr/bin/env bash
# Entry point: probe/run.sh <check>. Output is also kept in probe/logs/.
set -u
here=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$here/logs"
bash "$here/$1.sh" 2>&1 | tee "$here/logs/$1.log"
