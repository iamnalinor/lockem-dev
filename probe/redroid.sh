# A container checks userspace only. It shares the runner's kernel.
set -euo pipefail
sudo modprobe binder_linux devices=binder,hwbinder,vndbinder
sudo apt-get update -qq
sudo apt-get install -yqq adb >/dev/null
# redroid/redroid:14.0.0_64only-latest, linux/arm64
image=redroid/redroid@sha256:46478a567194aed24cd0877d4434a9e58b534d4aad30931eb21999a52f2ce131
docker pull "$image"
target=127.0.0.1:5555
adb start-server
trap 'docker rm -f android >/dev/null || true; adb kill-server || true' EXIT
start=$SECONDS
docker run -d --name android --privileged -p "$target":5555 "$image" \
  androidboot.use_memfd=true androidboot.redroid_gpu_mode=guest
while ((SECONDS-start < 150)); do
  timeout 3 adb connect "$target" >/dev/null 2>&1 || true
  if [[ $(timeout 4 adb -s "$target" shell getprop sys.boot_completed 2>/dev/null || :) == 1 ]]; then
    echo "sys.boot_completed=1 after $((SECONDS-start))s"
    abi=$(adb -s "$target" shell getprop ro.product.cpu.abi)
    echo "ro.product.cpu.abi=$abi"
    [[ $abi == arm64-v8a ]]
    adb -s "$target" shell 'uname -mr; getprop ro.build.version.release; pidof system_server; getenforce'
    exit 0
  fi
  sleep 1
done
docker logs android 2>&1 | tail -25
sudo dmesg | grep -i binder | tail -10
exit 1
