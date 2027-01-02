#!/usr/bin/env bash
# Builds the probe apps and dex helpers into probe/out with a throwaway key.
set -euo pipefail
cd "$(dirname "$0")"
sdk=${ANDROID_HOME:?}
B=$sdk/build-tools/$(find "$sdk/build-tools" -mindepth 1 -maxdepth 1 -printf '%f\n' | sort -V | tail -1)
J=$sdk/platforms/$(find "$sdk/platforms" -mindepth 1 -maxdepth 1 -printf '%f\n' | grep -E '^android-[0-9]+$' | sort -V | tail -1)/android.jar
rm -rf out; mkdir -p out/work
keytool -genkeypair -keystore out/work/key.jks -storepass throwaway -keypass throwaway -alias k \
  -keyalg RSA -keysize 2048 -validity 30 -dname CN=probe
ndk=""
if [ -n "${ANDROID_NDK_ROOT:-}" ] && [ -d "$ANDROID_NDK_ROOT" ]; then ndk=$ANDROID_NDK_ROOT
elif [ -n "${ANDROID_NDK_HOME:-}" ] && [ -d "$ANDROID_NDK_HOME" ]; then ndk=$ANDROID_NDK_HOME
elif [ -d "$sdk/ndk" ]; then ndk=$sdk/ndk/$(find "$sdk/ndk" -mindepth 1 -maxdepth 1 -printf '%f\n' | sort -V | tail -1)
fi

for a in t acct; do
  O=out/work/$a; mkdir -p "$O/c" "$O/d"
  "$B/aapt2" compile --dir "apps/$a/res" -o "$O/res.zip"
  "$B/aapt2" link -o "$O/u.apk" -I "$J" --manifest "apps/$a/AndroidManifest.xml" "$O/res.zip"
  javac -nowarn --release 11 -cp "$J" -d "$O/c" $(find "apps/$a/src" -name '*.java')
  "$B/d8" --min-api 30 --lib "$J" --output "$O/d" $(find "$O/c" -name '*.class')
  (cd "$O/d" && zip -q ../u.apk classes.dex)
  if [ "$a" = t ] && [ -n "$ndk" ]; then
    clang=$(find "$ndk/toolchains/llvm/prebuilt" -maxdepth 1 -mindepth 1 -printf '%p\n' | head -1)/bin/x86_64-linux-android30-clang
    if [ -x "$clang" ]; then
      "$clang" -static -O2 -o "$O/libnative.so" apps/t/jni/native.c
      mkdir -p "$O/jniLibs/lib/x86_64"
      cp "$O/libnative.so" "$O/jniLibs/lib/x86_64/libnative.so"
      (cd "$O/jniLibs" && zip -q ../u.apk lib/x86_64/libnative.so)
    else
      echo "no NDK clang found at $clang, skipping native helper" >&2
    fi
  fi
  "$B/zipalign" -f 4 "$O/u.apk" "$O/a.apk"
  "$B/apksigner" sign --ks out/work/key.jks --ks-pass pass:throwaway --out "out/$a.apk" "$O/a.apk"
done

# The alarm probe: one source, four packages, targetSdk 36 like Lockem. nx has no SCHEDULE_EXACT_ALARM in the
# manifest, nb no RECEIVE_BOOT_COMPLETED, nu declares USE_EXACT_ALARM instead.
O=out/work/n; mkdir -p "$O/c" "$O/d"
javac -nowarn --release 11 -cp "$J" -d "$O/c" $(find apps/n/src -name '*.java')
"$B/d8" --min-api 30 --lib "$J" --output "$O/d" $(find "$O/c" -name '*.class')
for v in n nx nb nu; do
  sed -e "s/\"probe\.n\"/\"probe.$v\"/" apps/n/AndroidManifest.xml > "$O/$v.xml"
  case $v in
    nx) sed -i '/permission\.SCHEDULE_EXACT_ALARM"/d' "$O/$v.xml" ;;
    nb) sed -i '/permission\.RECEIVE_BOOT_COMPLETED"/d' "$O/$v.xml" ;;
    nu) sed -i 's/permission\.SCHEDULE_EXACT_ALARM"/permission.USE_EXACT_ALARM"/' "$O/$v.xml" ;;
  esac
  "$B/aapt2" link -o "$O/$v-u.apk" -I "$J" --manifest "$O/$v.xml"
  (cd "$O/d" && zip -q "../$v-u.apk" classes.dex)
  "$B/zipalign" -f 4 "$O/$v-u.apk" "$O/$v-a.apk"
  "$B/apksigner" sign --ks out/work/key.jks --ks-pass pass:throwaway --out "out/$v.apk" "$O/$v-a.apk"
done

mkdir -p out/work/stub out/work/rm out/work/res out/work/rmd out/work/resd
javac -nowarn --release 11 -cp "$J" -d out/work/stub $(find dex/stub -name '*.java')
javac -nowarn --release 11 -cp "out/work/stub:$J" -d out/work/rm dex/Rm.java
javac -nowarn --release 11 -cp "$J" -d out/work/res dex/Res.java
"$B/d8" --min-api 30 --lib "$J" --classpath out/work/stub --output out/work/rmd out/work/rm/*.class
"$B/d8" --min-api 30 --lib "$J" --output out/work/resd out/work/res/*.class
(cd out/work/rmd && zip -q ../../rm.jar classes.dex)
(cd out/work/resd && zip -q ../../res.jar classes.dex)
ls -l out/*.apk out/*.jar
