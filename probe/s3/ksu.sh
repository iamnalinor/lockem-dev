u=https://github.com/tiann/KernelSU/releases/download/v3.3.2
for f in ksud-x86_64-linux-android ksuinit-x86_64 lkm-x86_64-android14-6.1_kernelsu.ko; do curl -fsSL --retry 3 "$u/$f" -o "out/$f"; done
(cd out && sha256sum -c <<'H'
efe250dcf0bd2db4b49dcc376bfed343f1a0116d047a8ec621ee782f5a5651c1  ksud-x86_64-linux-android
4a5256b5207893dbc88be26fca0f53a41e7c19f029a636b791a049b65e24c764  ksuinit-x86_64
ef73f2b7b5bae3a2b239ff3f35c3d4bc6f6fb8dc3a778905afaa75f889da7966  lkm-x86_64-android14-6.1_kernelsu.ko
H
) || exit 1
look(){
  s uname -r; echo '-- as shell'; s id; s "/system/bin/su -c 'id; cat /proc/self/attr/current'"; echo "su exit=$?"
  adb root >/dev/null; sleep 2; timeout 60 adb wait-for-device
  echo '-- as root'; s id -u; s 'grep -i kernelsu /proc/modules || echo "module not listed"'; s /data/adb/ksud debug version
  s dmesg | grep -iE 'kernelsu|ksu' | head -40
}
title 'control: stock ramdisk'
adb root >/dev/null; sleep 2; timeout 60 adb wait-for-device
adb push out/ksud-x86_64-linux-android /data/local/tmp/ksud | tail -1
s 'mkdir -p /data/adb && cp /data/local/tmp/ksud /data/adb/ksud && chmod 755 /data/adb/ksud && sync'
adb unroot >/dev/null; sleep 2; timeout 60 adb wait-for-device
look
title 'KernelSU ramdisk'
python3 -I ramdisk.py "$ANDROID_HOME/system-images/android-$api/default/x86_64/ramdisk.img" out/ksu.img out/ksuinit-x86_64 out/lkm-x86_64-android14-6.1_kernelsu.ko || exit 1
adb emu kill; wait "$pid"
launch -ramdisk "$PWD/out/ksu.img" -feature -SystemAsRoot -show-kernel -verbose
if await 240 up; then s getenforce; look; else echo 'did not boot'; grep -iE 'kernelsu|panic|Kernel|init:' boot.log | tail -60; fi
echo '-- which ramdisk the emulator used'; grep -iE 'ramdisk|initrd' boot.log | tail -8 | cut -c1-400
echo '-- kernel console'; grep -aiE 'Linux version|kernelsu|ksu|init\.real|unpack|initramfs|version magic|disagrees|Unknown symbol|module' boot.log | head -60 | cut -c1-250
echo '-- ring buffer start'; s dmesg | head -2
