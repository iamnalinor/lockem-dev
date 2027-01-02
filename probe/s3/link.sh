install app; install stranger
D=$(libdir probe.app)lib/x86_64/liblabd.so
APK=$(libdir probe.app)base.apk
s ls -lZ "$D"
bg(){ timeout 100 adb shell -T "$@" </dev/null >"out/$log" 2>&1 & }
s logcat -G 4M; s logcat -c

title 'daemon listens, apps dial'
s mkdir -p /data/local/tmp/lab; s chmod 0711 /data/local/tmp/lab
log=abs.log bg "$D serve abs lab.d 90"
log=fs.log bg "$D serve fs /data/local/tmp/lab/s 90"
log=tcp.log bg "$D serve tcp 47002 90"
for f in abs fs tcp; do await 10 grep -q listen "out/$f.log"; done
echo '-- control: shell dials the same servers'
for a in 'abs lab.d' 'fs /data/local/tmp/lab/s' 'tcp 47002'; do s "$D dial $a"; done
for p in app stranger; do for a in abs,lab.d fs,/data/local/tmp/lab/s tcp,47002; do op $p "dial,$a"; done; done
echo '-- closed port and missing name'; op app dial,tcp,47999; op app dial,abs,lab.missing
echo '-- daemon side'; tail -n +1 out/abs.log out/fs.log out/tcp.log
avc

title 'app listens, shell dials'
op app listen,lab.a
echo '-- control: the same process dials its own servers'
s am start -W -n probe.app/lab.L >/dev/null
for a in 'abs lab.a' 'fs /data/data/probe.app/files/s' 'tcp 47010'; do s "$D dial $a"; done
op stranger dial,abs,lab.a
lab | grep 'app accepted' || echo 'app accepted nothing'
avc

title 'abstract name squatting'
op stranger listen,lab.d2
s "$D serve abs lab.d2 2" || true

title 'provider: shell and a stranger'
s content call --uri content://probe.app.open --method hello
s content call --uri content://probe.app.guard --method hello || true
for p in app stranger; do op $p call,probe.app.open; op $p call,probe.app.guard; done
lab | grep 'provider hello'

title 'daemon wakes the app process through the provider'
s am force-stop probe.app; s pidof probe.app || echo 'app process gone'
s content call --uri content://probe.app.guard --method hello
s pidof probe.app
lab | tail -1

title 'binder handed through the guarded provider'
log=binder.log bg "CLASSPATH=$APK app_process /system/bin lab.Helper binder probe.app.guard 14"
await 10 grep -q 'daemon binder got' out/binder.log || true
await 5 has 'app to daemon binder' || true
s am force-stop probe.app
await 10 grep -q 'noticed app death' out/binder.log || true
cat out/binder.log; lab | grep -E 'provider binder|binder' | tail -3
echo '-- and the reverse: the daemon dies first'
log=binder2.log bg "CLASSPATH=$APK app_process /system/bin lab.Helper binder probe.app.guard 20"
await 10 grep -q 'daemon binder got' out/binder2.log || true
s "kill -9 \$(sed 's/.*pid=\([0-9]*\) result.*/\1/' <<< '$(grep -o 'helper binder pid=[0-9]* result' out/binder2.log)')"
await 10 has 'app noticed daemon binder death' && echo 'app noticed'
avc

title 'native daemon hands a connected socket through the guarded provider'
log=hand.log bg "$D handoff $APK probe.app.guard"
await 15 has 'app reads handed fd' || true
s am force-stop probe.app
await 10 grep -q 'handoff end' out/hand.log || true
cat out/hand.log; lab | grep -E 'handed fd|provider fd' | tail -3
avc

title 'who can look inside the daemon'
log=secret.log bg "LAB_ENV=x $D serve abs lab.secret 60"
await 10 s 'pidof liblabd.so' >/dev/null
await 10 grep -q listen out/secret.log
P=$(s "ps -A -o PID,ARGS" | awk '/serve abs lab.secret/ && !/sh -c/ {print $1; exit}')
echo "target $P"; s "$D peek $P"
op app "proc,$P"
avc
