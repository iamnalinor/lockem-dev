# Does ARM64 Android boot on a hosted ARM runner? $1 is the QEMU CPU model for the run without KVM.
set -euo pipefail
cpu=$1
limit=1380 # seconds for the boot itself; the job has 30 minutes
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
sudo apt-get update -qq
sudo DEBIAN_FRONTEND=noninteractive apt-get install -yqq ./cf.deb qemu-system-arm >apt.log 2>&1 || { tail -40 apt.log; exit 1; }
qemu-system-aarch64 --version | head -1
for g in kvm cvdnetwork render; do sudo groupadd -rf "$g"; sudo usermod -aG "$g" "$USER"; done
sudo chmod 666 /dev/vhost-vsock /dev/vhost-net || true
# Cuttlefish always asks for KVM when host and guest are both ARM64, so swap it for plain emulation.
if [[ -e /dev/kvm ]]; then sudo chmod 666 /dev/kvm; ln -s "$(command -v qemu-system-aarch64)" qemu/; else
cat >qemu/qemu-system-aarch64 <<W
#!/bin/bash
a=(); p=
for x in "\$@"; do
  case \$p in -accel) x=tcg,thread=multi,tb-size=1024;; -cpu) x=$cpu;; esac
  a+=("\$x"); p=\$x
done
exec /usr/bin/qemu-system-aarch64 "\${a[@]}"
W
chmod +x qemu/qemu-system-aarch64
fi
echo "== image"
export HOME=$w
cvd version || true
time cvd fetch --default_build=aosp-android-latest-release/aosp_cf_arm64_only_phone-userdebug --target_directory="$w/img" 2>&1 | tail -15
ls img | head -40
echo "== boot, cpu=$cpu"
start=$SECONDS
cvd create --host_path="$w/img" --product_path="$w/img" --vm_manager=qemu_cli --qemu_binary_dir="$w/qemu" \
  --gpu_mode=guest_swiftshader --start_webrtc=false --enable_wifi=false --enable_modem_simulator=false \
  --enable_audio=false --enable_host_bluetooth=false --netsim_bt=false --enable_host_nfc=false \
  --enable_host_uwb=false --netsim_uwb=false --enable_bootanimation=false --cpus=4 --memory_mb=6144 \
  --boot_timeout_secs=$limit --report_anonymous_usage_stats=n --daemon >create.log 2>&1 &
pid=$!
adb=$w/img/bin/adb; ok=; next=60
klog() { find "$w" /tmp /var/tmp -name kernel.log -size +0 2>/dev/null | head -1; }
while ((SECONDS-start < limit)); do
  if [[ $(timeout 10 "$adb" -s 0.0.0.0:6520 shell getprop sys.boot_completed 2>/dev/null || :) == 1 ]]; then ok=1; break; fi
  if [[ -n $pid ]] && ! kill -0 "$pid" 2>/dev/null; then
    rc=0; wait "$pid" || rc=$?; echo "cvd create exited with $rc after $((SECONDS-start))s"; pid=
    if ((rc)); then break; fi
  fi
  if ((SECONDS-start >= next)); then
    k=$(klog); echo "+$((SECONDS-start))s ${k:+$(tail -1 "$k" | tr -d '\r' | cut -c1-160)}"; next=$((next+60))
  fi
  sleep 3
done
if [[ $ok ]]; then
  echo "RESULT: boot completed in $((SECONDS-start))s"
  "$adb" -s 0.0.0.0:6520 shell 'uname -m; getprop ro.product.cpu.abi; getprop ro.build.version.release; getprop ro.build.fingerprint; getenforce; id; pidof system_server; cat /proc/uptime'
else
  echo "RESULT: boot not completed after $((SECONDS-start))s"
fi
echo "== evidence"
pgrep -af qemu-system-aarch64 | cut -c1-500 || echo "no qemu process"
tail -40 create.log
k=$(klog)
if [[ $k ]]; then
  d=$(dirname "$k"); ls -R "$d" | head -60
  grep -E 'Linux version|Machine model|CPU features|init: |VIRTUAL_DEVICE|panic|Oops|boot' "$k" | tr -d '\r' | cut -c1-200 | { head -20; echo ...; tail -40; }
  l=$(find "$w" /tmp /var/tmp -name launcher.log 2>/dev/null | head -1); if [[ $l ]]; then tail -60 "$l" | cut -c1-300; fi
fi
