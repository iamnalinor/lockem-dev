install app
s settings put global verifier_verify_adb_installs 0
if [[ $image == google_apis && -z $(s getprop ro.adb.secure) ]]; then
  # This image leaves the property unset, and an unset ro. property can be written once. The host key goes in first.
  adb root >/dev/null; sleep 2; timeout 60 adb wait-for-device
  adb push ~/.android/adbkey.pub /data/misc/adb/adb_keys | tail -1
  s 'chown system:shell /data/misc/adb/adb_keys; chmod 640 /data/misc/adb/adb_keys; restorecon /data/misc/adb/adb_keys; setprop ro.adb.secure 1'
  echo "last byte of the host key: $(s 'tail -c 1 /data/misc/adb/adb_keys | od -An -c')"
  adb unroot >/dev/null; sleep 2; timeout 60 adb wait-for-device; s id -u
fi
echo "image $image ro.adb.secure=$(s getprop ro.adb.secure)"
echo "configfs=$(s getprop sys.usb.configfs) controller=$(s getprop sys.usb.controller)"; echo '-- USB gadget HAL'; s service list | grep -i gadget || echo '  no AIDL service'; s lshal 2>/dev/null | grep -i gadget || echo '  no HIDL service'
s logcat -G 8M; s logcat -c
s pm grant probe.app android.permission.WRITE_SECURE_SETTINGS
s settings put global development_settings_enabled 1
dump(){ s rm -f /data/local/tmp/u.xml; s uiautomator dump /data/local/tmp/u.xml >/dev/null 2>&1 || true; s cat /data/local/tmp/u.xml >out/u.xml 2>/dev/null || true; }
ui(){ python3 -I ui.py out/u.xml "$@"; }
tap(){ local xy; dump; xy=$(ui tap "$1"); [[ -n $xy ]] && s input tap $xy; }
# The page scrolls itself to the row, and its neighbour is the USB debugging switch: tap only once the row stands still.
steady(){ local a= b=x; until [[ $a == "$b" ]]; do b=$a; dump; a=$(ui tap "$1"); done; [[ -n $a ]] && s input tap $a; }
switches(){ echo "adb_enabled=$(s settings get global adb_enabled) adb_wifi_enabled=$(s settings get global adb_wifi_enabled) tls_server=$(s getprop persist.adb.tls_server.enable) tls_port=$(s getprop service.adb.tls.port)"; }
connected(){ s cmd wifi status | grep -q 'Wifi is connected'; }
ports(){ echo "adbd listens on: $(s cat /proc/net/tcp /proc/net/tcp6 | awk '$4=="0A" && ($8==2000 || $8==0){print $2}' | sed 's/.*://' | while read -r h; do printf '%d ' $((16#$h)); done)"; }
notes(){ s dumpsys notification --noredact | grep -iE 'NotificationRecord.*pkg=android|android.title=' | grep -iE 'debug|adb' || echo '  no debugging notification'; }
allow(){ # accepts "Always allow on this network"
  await 20 offered || { echo 'no network dialog'; ui text; return 0; }
  ui text
  # The dialog may still be sliding in: act only on a layout that stopped moving.
  local c= p=x; until [[ $c == "$p" ]]; do p=$c; dump; c=$(ui check); done
  [[ -n $c ]] && s input tap $c; dump; echo "box still unchecked: $(ui check)"
  await 10 tap 'Allow' || { ui text; s dumpsys window | grep mCurrentFocus; }; }
offered(){ dump; [[ -n $(ui tap Allow) ]]; }
tls(){ local p; p=$(s getprop service.adb.tls.port); [[ -n $p && $p != 0 && $p != -1 ]]; }

title 'wireless debugging on'
s svc wifi enable; await 40 connected; s cmd wifi status | grep -oE 'SSID: [^,]*' | head -1
# SystemUI closes its question on any Wi-Fi network event, so ask once the network has settled.
validated(){ s dumpsys connectivity | grep -qE 'WIFI.*VALIDATED'; }
await 40 validated
s logcat -b events -c; switches; s settings put global adb_wifi_enabled 1; allow
# Play images drop and rejoin Wi-Fi by themselves soon after boot, and the question closes with it. Ask again only when the log shows that.
if [[ $(s settings get global adb_wifi_enabled) == 0 ]] && s logcat -d | grep -q CTRL-EVENT-DISCONNECTED; then
  echo 'NOTE Wi-Fi dropped while the question was open, asking once more'; s logcat -d -v time | grep CTRL-EVENT-DISCONNECTED | tail -2
  await 40 connected; await 40 validated; s settings put global adb_wifi_enabled 1; allow
fi
echo '-- who opened and closed the question'; s logcat -d -b events | grep -iE 'WifiDebugging' | cut -c1-200 | tail -12
echo '-- Wi-Fi around it'; s logcat -d -v time | grep -iE 'AdbDebugging|AdbService|CTRL-EVENT|WifiDebugging' | tail -12
sleep 1; switches
s getprop | grep -iE 'adb|mdns' || true

title 'control: connect before pairing'
W=60 op app adb,connect

title 'pairing dialog'
pairing(){
  s am start -W -a android.settings.DEVICE_INFO_SETTINGS >/dev/null; sleep 2  # any SettingsActivity page enables the developer page on resume
  s am force-stop com.android.settings
  s am start -W -a android.settings.APPLICATION_DEVELOPMENT_SETTINGS --es :settings:fragment_args_key toggle_adb_wireless | grep -E 'Status|Activity|Error'
  local i; for i in 1 2 3 4 5 6 7 8 9 10 11 12; do
    if steady 'Wireless debugging'; then break; fi
    s input swipe 160 500 160 200 300
  done
  await 30 pairrow || { dump; ui text; s dumpsys window | grep mCurrentFocus; s logcat -d -b crash | tail -25; return 1; }
  await 15 code || { ui text; return 1; }
}
pairrow(){ tap 'Pair device with pairing code' && return; s input swipe 160 500 160 250 300; return 1; }
code(){ dump; read -r CODE ADDR <<<"$(ui pair)" || true; [[ $CODE =~ ^[0-9]{6}$ ]]; }
bcast(){ serial=$((serial+1)); local b; b=$(lab | wc -l); s am broadcast -f 0x20 -n probe.app/lab.R --es op "$1" --es nonce "n$serial" >/dev/null; await 50 has "done n$serial" || true; lab | tail -n +$((b+1)) | sed 's/^/  [app] /'; }
pairing && { echo "dialog shows a six-digit code and $ADDR"
  echo '-- control: wrong code'; bcast "adb,pair,$(printf %06d $(( (10#$CODE + 1) % 1000000 )))"
  dump; ui text; }
echo '-- right code in the same dialog'; bcast "adb,pair,$CODE"; dump; ui text
lab | grep -q 'adb: pair=true' || pairing && ! lab | grep -q 'adb: pair=true' && { echo "second dialog at $ADDR"; bcast "adb,pair,$CODE"; dump; ui text; }

title 'connect and run a command'
W=60 op app adb,connect
if ! lab | grep 'adb: connect result' | tail -1 | grep -q true; then
  echo '-- refused after a good pairing: same again with a second key, which the first one leaves on a line of its own'
  op app adb,newkey; s am force-stop probe.app  # libadb keeps the first key's SSLContext in a static field
  W=40 op app adb,connect
  pairing && { echo "third dialog at $ADDR"; bcast "adb,pair,$CODE"; }
  W=60 op app adb,connect
fi
echo '-- notification while connected'; notes

echo '-- what the framework and adbd say about keys'; s ls -lZ /data/misc/adb 2>&1 | tail -4; s logcat -d | grep -iE 'writing key|adb_keys|Pairing succeeded|avc.*adb' | sed -E 's/(key=.{12})[^ ]*/\1.../' | cut -c1-200 | tail -12
title 'start the daemon and disconnect'
op app adb,open; notes
W=40 op app adb,close
await 10 sh -c '! timeout 10 adb shell dumpsys notification --noredact </dev/null | grep -qi "wireless debugging connected"' && echo '-- notification after disconnect'; notes
s ps -A -o PID,PPID,USER,LABEL,ARGS | grep 'beat' | grep -v grep || true
P=$(s pidof liblabd.so | tr -d '\r'); s cat "/proc/$P/cgroup" || true
title 'start and disconnect at once'
s kill -9 "$P"; W=50 op app adb,burst; notes

title 'hangup race between the daemon and its launching shell'
W=90 op app adb,race

title 'which switches kill it'
W=70 op app adb,usb0; switches
W=70 op app adb,wifi0; switches
W=50 op app adb,dev0
title 'Wi-Fi lost, USB debugging on'
( sleep 4; s svc wifi disable ) & W=40 op app adb,state,20; switches
s svc wifi enable; await 40 connected; sleep 1; switches
echo '-- after the network is back, nothing touched'; W=30 op app adb,state,8; ports; W=40 op app adb,connect; op app adb,close
s settings put global adb_wifi_enabled 1; echo '-- after switching it on again'; ports; W=40 op app adb,connect; op app adb,close; switches; ports; W=190 op app adb,again; op app adb,close; ports
title 'control: both switches off'
W=70 op app adb,both0; timeout 60 adb wait-for-device; switches
echo '-- framework log'; s logcat -d -s AdbService:D AdbDebuggingManager:D | grep -iE 'setAdbEnabled|wifi|disconnect|network' | grep -v 'socket disconnected' | tail -40

if [[ $image == google_apis ]]; then
  echo '-- fields per line of adb_keys; a healthy line has two'; adb root >/dev/null; sleep 2; timeout 60 adb wait-for-device
  s "awk '{print NR, NF}' /data/misc/adb/adb_keys"
fi
if [[ $image == default ]]; then
  echo '-- what stopped adbd, kernel log'
  adb root >/dev/null; sleep 2; timeout 60 adb wait-for-device
  s dmesg | grep -E "init: .*(adbd|sys.usb.config)" | tail -60
fi
