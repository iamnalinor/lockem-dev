# Builds probe.app and probe.stranger (different keys). "adb" adds the wireless debugging client.
set -euo pipefail
cd "$(dirname "$0")"
B=$ANDROID_HOME/build-tools/$(ls "$ANDROID_HOME/build-tools" | sort -V | tail -1)
J=$ANDROID_HOME/platforms/android-36/android.jar
test -s "$J"
N=${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-$ANDROID_HOME/ndk/$(ls "$ANDROID_HOME/ndk" | sort -V | tail -1)}}
mkdir -p out/c out/d out/l out/n/lib/x86_64
"$N/toolchains/llvm/prebuilt/linux-x86_64/bin/x86_64-linux-android30-clang" -Wall -Wextra -Werror -O2 -o out/n/lib/x86_64/liblabd.so labd.c
libs=()
if [[ ${1:-} == adb ]]; then
  (cd out/l
  jp=https://jitpack.io/com/github/MuntashirAkon mc=https://repo1.maven.org/maven2
  curl -fsSLO "$jp/libadb-android/3.1.1/libadb-android-3.1.1.aar"
  curl -fsSLO "$jp/spake2-java/spake2-android/2.2.1/spake2-android-2.2.1.aar"
  curl -fsSLO "$mc/org/bouncycastle/bcprov-jdk15to18/1.81/bcprov-jdk15to18-1.81.jar"
  curl -fsSLO "$mc/org/conscrypt/conscrypt-android/2.5.3/conscrypt-android-2.5.3.aar"
  sha256sum -c <<'H'
0ef9c4d9536719aaa1c92a7c694d87981fa9d4d64dd9479cc322a08aebbc651e  bcprov-jdk15to18-1.81.jar
551ae4e301c571760d1791e647db6ed1dcb10d34dcae7aa12b67f220f2ce98d1  conscrypt-android-2.5.3.aar
e6fcb495a20a507ca4a125afc9c554e838a84b3a15fbcc29f7deafd0f88bbb58  libadb-android-3.1.1.aar
8798fb6c04b5d53a6307ed9481e9afe563227abd4e8b9e917c8514fa850071bb  spake2-android-2.2.1.aar
H
  for a in libadb-android-3.1.1 spake2-android-2.2.1 conscrypt-android-2.5.3; do unzip -p "$a.aar" classes.jar >"$a.jar"; done
  unzip -p spake2-android-2.2.1.aar jni/x86_64/libspake2.so >../n/lib/x86_64/libspake2.so
  unzip -p conscrypt-android-2.5.3.aar jni/x86_64/libconscrypt_jni.so >../n/lib/x86_64/libconscrypt_jni.so)
  libs=(out/l/*.jar)
fi
cp=$J$(printf ':%s' ${libs[@]+"${libs[@]}"})
src=(app/lab/*.java); if (( ${#libs[@]} )); then src+=(adb/lab/*.java); fi
javac -nowarn --release 11 -cp "$cp" -d out/c "${src[@]}"
"$B/d8" --min-api 30 --lib "$J" --output out/d $(find out/c -name '*.class') ${libs[@]+"${libs[@]}"}
for p in app stranger; do
  mkdir -p "out/$p"
  sed "s/PKG/probe.$p/" AndroidManifest.xml >"out/$p/AndroidManifest.xml"
  "$B/aapt2" link -I "$J" --manifest "out/$p/AndroidManifest.xml" -o "out/$p/u.apk"
  (cd out/d && zip -q "../$p/u.apk" classes*.dex)
  (cd out/n && zip -qr "../$p/u.apk" lib)
  "$B/zipalign" -f 4 "out/$p/u.apk" "out/$p/a.apk"
  keytool -genkeypair -keystore "out/$p/k" -storepass disposable -keypass disposable -alias k -keyalg RSA -keysize 2048 -validity 2 -dname "CN=$p" 2>/dev/null
  "$B/apksigner" sign --ks "out/$p/k" --ks-pass pass:disposable --out "out/$p.apk" "out/$p/a.apk"
done
ls -l out/*.apk
