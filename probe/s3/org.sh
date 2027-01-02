# The single-space method from context/emulator-checks/org.sh, with SystemUI's own message list as evidence.
bash ../../context/emulator-checks/build.sh >/dev/null
X=../../context/emulator-checks/out
adb install -r $X/t.apk | tail -1; adb push $X/res.jar /data/local/tmp/res.jar >/dev/null
s dumpsys account | head -12
if ! s dpm set-device-owner probe.t/.D 2>&1 | head -3 | tee out/dpm.log | grep -q Success; then
  cat out/dpm.log; echo 'refused; accounts now:'; s dumpsys account | head -20
fi
cat out/dpm.log; s dpm list-owners
s locksettings set-pin 1234
# A charging message shares the rotating line with the disclosure, so take it out of the picture.
s dumpsys battery unplug
mkdir -p out/shots
look(){
  echo "-- $1"; s input keyevent KEYCODE_SLEEP
  await 10 sh -c 'timeout 10 adb shell dumpsys power </dev/null | grep -qE "mWakefulness=(Asleep|Dozing)"' || true
  s input keyevent KEYCODE_WAKEUP
  await 10 sh -c 'timeout 10 adb shell dumpsys window policy </dev/null | grep -q "showing=true"' || true
  s dumpsys activity service com.android.systemui/.SystemUIService >out/sysui.txt 2>/dev/null || true
  grep -A14 -iE 'KeyguardIndicationController( state)?:|KeyguardIndicationRotate|indication messages' out/sysui.txt | grep -iE 'disclosure|managed|organi|message|type|text' | head -20 || echo 'no indication dump'
  local i; for i in 1 2 3 4; do s rm -f /data/local/tmp/u.xml; s uiautomator dump /data/local/tmp/u.xml >/dev/null 2>&1 || true
    s cat /data/local/tmp/u.xml 2>/dev/null | grep -oE 'text="[^"]+"' | tr '\n' ' ' | sed "s/^/  dump $i: /"; echo; done
  adb exec-out screencap -p >"out/shots/$1.png"
  echo "systemui pid $(s pidof com.android.systemui); crashes: $(s logcat -d -b crash | grep -c 'FATAL' || true)"
}
title before; look 1-before
title 'single space set by shell'; s 'CLASSPATH=/data/local/tmp/res.jar app_process /system/bin Res set'; look 2-space
title 'after reboot'; adb reboot; adb wait-for-disconnect || true; timeout 120 adb wait-for-device
timeout 120 adb shell 'until [ "$(getprop sys.boot_completed)" = 1 ]; do sleep 1; done'
await 60 sh -c 'timeout 10 adb shell dumpsys window policy </dev/null | grep -q "showing=true"' || true
s dumpsys battery unplug; look 3-reboot
title 'control: reset brings the line back'; s 'CLASSPATH=/data/local/tmp/res.jar app_process /system/bin Res reset'; look 4-reset
