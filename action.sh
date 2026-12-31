#!/system/bin/sh
# lockem action.sh — open the lockem WebUI config page.
#
# The root manager (Magisk/KernelSU/APatch) runs this when you tap the module's
# "Action" button. Magisk and APatch do not render a module's webroot themselves,
# so this hands off to a standalone WebUI app — KsuWebUI Standalone or WebUI X
# (MMRL). If neither is installed it fetches KsuWebUI Standalone, falling back to
# opening its releases page in a browser.
#
MODID=lockem
KSUWEBUI=io.github.a13e300.ksuwebui
WEBUIX=com.dergoogler.mmrl.wx
VERSION=v1.0-59
URL="https://github.com/KOWX712/KsuWebUIStandalone/releases/download/$VERSION/KsuWebUI-$VERSION-release.apk"
SHA256=fc41e78215c18b21bfa0a675952137ffc52f9844f929bc80070a0f163f637034
RELEASES=https://github.com/KOWX712/KsuWebUIStandalone/releases/latest

open_ksuwebui() {
  timeout 15 am start -n "$KSUWEBUI/.WebUIActivity" -e id "$MODID" >/dev/null 2>&1
}

open_webuix() {
  timeout 15 am start -n "$WEBUIX/.ui.activity.webui.WebUIActivity" -e MOD_ID "$MODID" >/dev/null 2>&1
}

# Already have a renderer? Prefer KsuWebUI, then WebUI X.
if timeout 15 pm path "$KSUWEBUI" >/dev/null 2>&1; then
  echo "- opening lockem WebUI in KsuWebUI"
  open_ksuwebui
  exit 0
fi
if timeout 15 pm path "$WEBUIX" >/dev/null 2>&1; then
  echo "- opening lockem WebUI in WebUI X"
  open_webuix
  exit 0
fi

# Keep the verified file private. Stream it to PackageManager, which cannot
# open /data/adb itself. Never install a different asset on a failed check.
echo "- fetching KsuWebUI Standalone $VERSION"
ok=0
APK=$(mktemp /data/adb/lockem/webui.XXXXXX) || APK=
if [ -n "$APK" ]; then
  trap 'rm -f "$APK"' EXIT
  if timeout 60 busybox wget -qO "$APK" "$URL" 2>/dev/null; then
    sum=$(sha256sum "$APK" 2>/dev/null || busybox sha256sum "$APK" 2>/dev/null) || sum=
    if [ "${sum%% *}" = "$SHA256" ]; then
      size=$(wc -c < "$APK" | tr -d '[:space:]')
      # Binder checks access to the underlying stdin file. Pass a pipe, never the /data/adb fd.
      busybox cat "$APK" | timeout 60 pm install -r -S "$size" >/dev/null 2>&1 && ok=1
    else
      echo "- APK verification failed"
    fi
  fi
  rm -f "$APK"
  trap - EXIT
fi

if [ "$ok" = 1 ] && timeout 15 pm path "$KSUWEBUI" >/dev/null 2>&1; then
  echo "- installed KsuWebUI; opening lockem WebUI"
  open_ksuwebui
else
  echo "- could not auto-install; opening the KsuWebUI releases page"
  echo "  install it, then tap Action again"
  timeout 15 am start -a android.intent.action.VIEW -d "$RELEASES" >/dev/null 2>&1
fi
