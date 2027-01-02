set -eu
cd probe
B=$ANDROID_HOME/build-tools/$(ls "$ANDROID_HOME/build-tools" | sort -V | tail -1)
J=$ANDROID_HOME/platforms/android-36/android.jar
mkdir -p out/c out/d
javac --release 11 -cp "$J" -d out/c *.java
"$B/d8" --min-api 30 --lib "$J" --output out/d $(find out/c -name '*.class')
for pkg in owner peer; do
  mkdir -p out/$pkg
  sed "s/package=\"probe.owner/package=\"probe.$pkg/;s/android:authorities=\"probe.owner.identity\" android:exported/android:authorities=\"probe.$pkg.identity\" android:exported/" AndroidManifest.xml >out/$pkg/AndroidManifest.xml
  "$B/aapt2" compile --dir ../context/emulator-checks/apps/t/res -o out/res.zip
  "$B/aapt2" link -I "$J" --manifest out/$pkg/AndroidManifest.xml -o out/$pkg/u.apk out/res.zip
  (cd out/d && zip -q ../$pkg/u.apk classes.dex)
  "$B/zipalign" -f 4 out/$pkg/u.apk out/$pkg/a.apk
  keytool -genkeypair -keystore out/$pkg/k -storepass disposable -keypass disposable -alias k -keyalg RSA -keysize 2048 -validity 2 -dname CN=$pkg
  "$B/apksigner" sign --ks out/$pkg/k --ks-pass pass:disposable --out out/$pkg.apk out/$pkg/a.apk
done
