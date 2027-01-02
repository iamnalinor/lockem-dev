set -eu
[[ $(adb shell getprop ro.boot.qemu) == 1 ]]
adb shell uname -r
adb shell getprop ro.product.cpu.abi
start=$SECONDS
curl --max-time 45 -fsSL https://github.com/tiann/KernelSU/releases/download/v3.3.2/lkm-x86_64-android14-6.1_kernelsu.ko -o ksu.ko
echo 'ef73f2b7b5bae3a2b239ff3f35c3d4bc6f6fb8dc3a778905afaa75f889da7966  ksu.ko' | sha256sum -c
readelf -h ksu.ko | grep Machine
readelf -p .modinfo ksu.ko | grep vermagic
adb shell 'cat /proc/sys/kernel/modules_disabled; head -2 /proc/modules'
echo "Compatibility check $((SECONDS-start)) seconds"
