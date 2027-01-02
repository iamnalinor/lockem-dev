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

for a in t acct l1 l2 l3; do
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

# Build version 2 of l1 (same package & signature, versionCode=2) for app update persistence check.
O=out/work/l1_v2; mkdir -p "$O"
sed 's/versionCode="1"/versionCode="2"/; s/versionName="1.0"/versionName="2.0"/' apps/l1/AndroidManifest.xml > "$O/AndroidManifest.xml"
"$B/aapt2" link -o "$O/u.apk" -I "$J" --manifest "$O/AndroidManifest.xml" out/work/l1/res.zip
(cd out/work/l1/d && zip -q ../../l1_v2/u.apk classes.dex)
"$B/zipalign" -f 4 "$O/u.apk" "$O/a.apk"
"$B/apksigner" sign --ks out/work/key.jks --ks-pass pass:throwaway --out "out/l1_v2.apk" "$O/a.apk"

mkdir -p out/work/stub out/work/rm out/work/res out/work/sql out/work/rmd out/work/resd out/work/sqld
javac -nowarn --release 11 -cp "$J" -d out/work/stub $(find dex/stub -name '*.java')
javac -nowarn --release 11 -cp "out/work/stub:$J" -d out/work/rm dex/Rm.java
javac -nowarn --release 11 -cp "$J" -d out/work/res dex/Res.java
javac -nowarn --release 11 -cp "$J" -d out/work/sql dex/Sql.java
"$B/d8" --min-api 30 --lib "$J" --classpath out/work/stub --output out/work/rmd out/work/rm/*.class
"$B/d8" --min-api 30 --lib "$J" --output out/work/resd out/work/res/*.class
"$B/d8" --min-api 30 --lib "$J" --output out/work/sqld out/work/sql/*.class
(cd out/work/rmd && zip -q ../../rm.jar classes.dex)
(cd out/work/resd && zip -q ../../res.jar classes.dex)
(cd out/work/sqld && zip -q ../../sql.jar classes.dex)
ls -l out/*.apk out/*.jar
