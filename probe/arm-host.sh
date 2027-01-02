# Does ARM64 Android boot on a hosted ARM runner? $1 is the QEMU CPU model for the run without KVM.
set -euo pipefail
cpu=$1
limit=1230 # seconds for the boot itself; the job has 30 minutes
w=$RUNNER_TEMP/cf
if [[ ${2:-} != boot ]]; then
script=$(realpath "$0")
echo "== host"
uname -mr; nproc; free -m | sed -n 2p; df -h / | tail -1
sudo modprobe kvm || echo "modprobe kvm: refused"
if [[ -e /dev/kvm ]]; then ls -l /dev/kvm; else echo "/dev/kvm: absent"; fi
sudo dmesg | grep -iE 'kvm|hyp mode|EL2|CPU features.*Virt' | head || true
for m in vhost_vsock vhost_net binder_linux; do
  if sudo modprobe "$m"; then echo "module $m: loaded"; else echo "module $m: absent"; fi
done
echo "== Google's emulator packages for Linux"
curl -fsS https://dl.google.com/android/repository/repository2-3.xml | grep -oE 'emulator[-_]linux_[a-z0-9]+' | sort | uniq -c
echo "== packages"
w=$RUNNER_TEMP/cf; mkdir -p "$w/qemu" "$w/img"; cd "$w"
curl -fsSLo cf.deb https://us-apt.pkg.dev/projects/android-cuttlefish-artifacts/pool/android-cuttlefish/cuttlefish-base_1.60.2_arm64_2a31b6eccaf8dd93ca672468b95159cd.deb
echo '1f3ad04e18f95370ba70afec32896d929c1a7b046e997f2eb41d73587a9116c5  cf.deb' | sha256sum -c
# Package indexes were updated in the container step.
sudo DEBIAN_FRONTEND=noninteractive apt-get install -yqq ./cf.deb qemu-system-arm adb >apt.log 2>&1 || { tail -40 apt.log; exit 1; }
qemu-system-aarch64 --version | head -1
for g in kvm cvdnetwork render; do sudo groupadd -rf "$g"; sudo usermod -aG "$g" "$USER"; done
ls -l /dev/vhost*
sudo chgrp cvdnetwork /dev/vhost-vsock /dev/vhost-net
sudo chmod g+rw /dev/vhost-vsock /dev/vhost-net
exec sudo -u "$USER" env RUNNER_TEMP="$RUNNER_TEMP" bash "$script" "$cpu" boot
fi
cd "$w"
for g in kvm cvdnetwork render; do
  id -Gn | tr ' ' '\n' | grep -Fx "$g"
done
timeout 10 cvd setup </dev/null || true
cat >qemu/qemu-system-aarch64 <<W
#!/bin/bash
a=(); p=
for x in "\$@"; do
  case \$p in -accel) x=tcg,thread=multi,tb-size=1024;; -cpu) x=$cpu;; esac
  a+=("\$x"); p=\$x
done
if [[ " \${a[*]} " == *" -accel "* ]]; then echo "TCG cpu=$cpu" >>"$w/started"; fi
exec /usr/bin/qemu-system-aarch64 "\${a[@]}"
W
chmod +x qemu/qemu-system-aarch64
echo "== image"
export HOME=$w
cvd version || true
time cvd fetch --default_build=aosp-android-latest-release/aosp_cf_arm64_only_phone-userdebug --target_directory="$w/img" 2>&1 | tail -15
ls img | head -40
echo "== boot, cpu=$cpu"
start=$SECONDS
cvd create --host_path="$w/img" --product_path="$w/img" --vm_manager=qemu_cli --qemu_binary_dir="$w/qemu" \
  --gpu_mode=guest_swiftshader --start_webrtc=false --enable_tap_devices=false --enable_wifi=false --enable_modem_simulator=false \
  --enable_audio=false --enable_host_bluetooth=false --netsim=false --enable_host_nfc=false \
  --enable_host_uwb=false --netsim_uwb=false --enable_bootanimation=false --cpus=4 --memory_mb=6144 \
  --boot_timeout_secs=$limit --report_anonymous_usage_stats=n --daemon=true >create.log 2>&1 &
pid=$!
adb=$(command -v adb); ok=; next=60
logfile() { find "$w" /tmp /var/tmp /home/runner -name "$1" -size +0 -print -quit 2>/dev/null || true; }
klog() { logfile kernel.log; }
"$adb" start-server
target=127.0.0.1:6520
while ((SECONDS-start < limit)); do
  timeout 3 "$adb" connect "$target" >/dev/null 2>&1 || true
  if [[ $(timeout 10 "$adb" -s "$target" shell getprop sys.boot_completed 2>/dev/null || :) == 1 ]]; then ok=1; break; fi
  if [[ -n $pid ]] && ! kill -0 "$pid" 2>/dev/null; then
    rc=0; wait "$pid" || rc=$?; echo "cvd create exited with $rc after $((SECONDS-start))s"; pid=
    if ((rc)); then break; fi
  fi
  if ((SECONDS-start >= next)); then
    k=$(klog); echo "+$((SECONDS-start))s ${k:+$(tail -1 "$k" | tr -d '\r' | cut -c1-160)}"; next=$((next+60))
  fi
  sleep 3
done
elapsed=$((SECONDS-start))
if [[ $ok ]]; then
  echo "sys.boot_completed=1 after ${elapsed}s"
  abi=$("$adb" -s "$target" shell getprop ro.product.cpu.abi)
  echo "ro.product.cpu.abi=$abi"
  [[ $abi == arm64-v8a ]] || exit 1
  "$adb" -s "$target" shell 'uname -m; getprop ro.build.version.release; pidof system_server; cat /proc/uptime'
else
  echo "RESULT: boot not completed after ${elapsed}s"
fi
cat started || true
for log in create.log "$(logfile launcher.log)" "$(klog)"; do
  [[ -s $log ]] || continue
  echo "== ${log##*/}"
  grep -Ei 'Linux version|Machine model|panic|Oops|boot_completed|error|failed|fatal|qemu-system|invalid|unknown flag' "$log" | tail -40 | cut -c1-300 || true
  tail -50 "$log" | cut -c1-300
done
[[ $ok ]]
