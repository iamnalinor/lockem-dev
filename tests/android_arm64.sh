#!/usr/bin/env bash
# Execute the actual Android PIE with Bionic in an isolated Linux container.
# No Android services or input devices are required for startup + emergency stop.
set -euo pipefail
module=$(realpath "${1:?module ZIP required}")
system=$(realpath "${2:?Android 9 ARM64 system image required}")
tmp=$(mktemp -d)
image=
cleanup() {
  # A killed Docker client can leave PID 1 running. Remove only our container.
  set +e
  if [[ -s $tmp/cid ]]; then docker rm -f "$(<"$tmp/cid")" >/dev/null 2>&1; fi
  if [[ -n $image ]]; then docker image rm "$image" >/dev/null; fi
  rm -rf "$tmp"
}
trap cleanup EXIT
cd "$tmp"
mkdir -p root/system/{bin,lib64} data
# The pinned Google image has an ext4 partition starting at sector 2048.
for file in bin/linker64 lib64/{libc,libdl,libm,liblog,libc++}.so; do
  debugfs -R "dump /system/$file root/system/$file" "$system?offset=1048576"
  test -s "root/system/$file"
done
unzip -p "$module" bin/lockemd-arm64 > root/lockemd
chmod 755 root/system/bin/linker64 root/lockemd
cmd=(/lockemd)
if [[ $(uname -m) != aarch64 ]]; then
  # Local x86_64 reproduction only. CI runs on a native ARM64 runner.
  cp "$(command -v qemu-aarch64-static)" root/qemu
  cmd=(/qemu /lockemd)
fi
image=$(tar -C root -cf - . | docker import -)
echo hold_ms=725 > data/config
echo org.example.demo > data/packages.list
# After reading config, the input_open retry loop checks this flag before sleeping.
touch data/disable
timeout -k 5 15 docker run --cidfile "$tmp/cid" --rm --network none --read-only --cap-drop=ALL \
  --user "$(id -u):$(id -g)" -v "$tmp/data:/data/adb/lockem" "$image" "${cmd[@]}"
grep -F 'config: 1 pkgs, hold_ms=725' data/lockem.log
echo 'PASS: packaged ARM64 daemon loaded config and honored disable'
