install app
s logcat -G 4M; s logcat -c
s settings put secure camera_double_tap_power_gesture_disabled 1
D=$(libdir probe.app)lib/x86_64/liblabd.so
mkfifo out/keys; exec 7<>out/keys
timeout 400 adb shell -T "$D keysrc" <out/keys >out/src.log 2>&1 &
await 10 grep -qE 'keysrc ready|errno' out/src.log; cat out/src.log
await 10 sh -c 'timeout 10 adb shell dumpsys input </dev/null | grep -q lab-keys' && echo 'Android sees the lab-keys device'
s getevent -pl | grep -E 'add device|name:|VOLUME|POWER' || true
op app idle
sent=0; k(){ sent=$((sent+1)); echo "$1 $2" >&7; until (( $(grep -c ' sent ' out/src.log) >= sent )); do sleep 0.02; done; }
press(){ k d "$1"; k u "$1"; }
count(){ lab | grep -cE "key $1 action=$2" || true; }
awake(){ s dumpsys power | grep -o 'mWakefulness=[A-Z][a-z]*' | head -1; }
is(){ [[ $(awake) == "mWakefulness=$1" ]]; }
vol(){ s dumpsys audio | sed -n '/- STREAM_MUSIC/,/Devices/p' | grep -oE 'streamVolume:[0-9]+|Current: [^,]*(, [0-9]+ \([a-z_]+\): [0-9]+)*' | head -1; }
# The marker goes through the same dispatcher after the keys under test, so "no key" is an ordered fact.
m=0; marker(){ m=$((m+1)); local b; b=$(count 142 0); s input keyevent 142; await 10 more 142 "$b"; }
more(){ (( $(count "$1" 0) > $2 )); }
show(){ echo "app saw up=$(count 24 0)/$(count 24 1) down=$(count 25 0)/$(count 25 1) markers=$(count 142 0) | $(awake) | volume $(vol)"; }
try(){ # presses volume up, volume down, then power; reports what Android did
  echo "-- $1"; show
  press 115; press 115; press 114; marker; show
  press 116
  if [[ $2 == free ]]; then
    await 10 is Asleep && echo 'power key put the screen to sleep'
    press 116; await 10 is Awake && echo 'power key woke the screen'
    s wm dismiss-keyguard; await 10 sh -c 'timeout 10 adb shell dumpsys window </dev/null | grep mCurrentFocus | grep -q probe.app' || true
  else marker; show; fi
}
start(){ timeout 150 adb shell -T "$D grab $1 $2" </dev/null >"out/$3" 2>&1 & await 10 grep -q 'grab ready' "out/$3"; G=$(sed -n 's/.*grab ready pid=\([0-9]*\).*/\1/p' "out/$3"); }
title 'control: nobody grabs'; try ungrabbed free
title 'control: a passive reader does not take the keys'
start watch 0 watch.log; press 115; marker; show; s kill -9 "$G"; cat out/watch.log
title 'grabbed'; start own 0 g1.log; cat out/g1.log
echo '-- a second reader during the grab'; W1=$G; start watch 0 second.log; W2=$G; G=$W1
try grabbed held
echo '-- grabber received'; grep key out/g1.log; echo "-- second reader received $(grep -c ' key ' out/second.log || true) events"; s kill -9 "$W2"
title 'released by EVIOCGRAB 0, process still alive'; s kill -USR1 "$G"; await 10 grep -q 'toggled held=0' out/g1.log; try released free; s kill -0 "$G" && echo 'grabber alive'
s kill -9 "$G"
title 'SIGKILL during the grab'; start own 0 g2.log; press 115; marker; show; s kill -9 "$G"; await 10 sh -c "! timeout 10 adb shell kill -0 $G 2>/dev/null </dev/null"; try killed free
title 'SIGKILL while a key is down inside the grab'
start own 0 g3.log; show; k d 115; await 10 grep -q 'key 115 value 1' out/g3.log; s kill -9 "$G"; k u 115; marker; show; press 115; marker; show
title 'grab taken while a key is already down (no marker here: it would reset key repeat)'
start watch 0 g4.log; b=$(count 24 0); k d 115; await 10 more 24 "$b"; s kill -USR1 "$G"; await 10 grep -q 'toggled held=1' out/g4.log
k u 115; await 10 grep -q 'key 115 value 0' out/g4.log; echo 'key is physically up, grabber took the release'; show; sleep 3; echo 'three seconds later'; show
s kill -9 "$G"; sleep 3; echo 'three seconds after the grabber died'; show; press 115; sleep 2; echo 'after one full press'; show; sleep 2; echo 'two seconds later'; show
title 'a stopped process keeps the grab; an alarm ends it'
start own 12 g5.log; s kill -STOP "$G"; b=$(count 24 0); press 115; marker; show
s kill -CONT "$G"; await 20 sh -c "! timeout 10 adb shell kill -0 $G 2>/dev/null </dev/null" && echo 'alarm ended the grabber'; press 115; marker; show
title "the emulator's own keys"
start all 0 g6.log; cat out/g6.log
adb emu event send EV_KEY:KEY_VOLUMEUP:1 || true; adb emu event send EV_KEY:KEY_VOLUMEUP:0 || true; marker; show; tail -3 out/g6.log
s kill -9 "$G"; adb emu event send EV_KEY:KEY_VOLUMEUP:1 || true; adb emu event send EV_KEY:KEY_VOLUMEUP:0 || true; marker; show
avc 'shell|labd'
