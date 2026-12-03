#!/usr/bin/env bash
# Build on Windows with Git Bash. Pass --build or --build-unsigned to skip optional ADB installation.
set -euo pipefail
cd "$(dirname "$0")"
# Stop Git Bash rewriting TV paths like /data/local/tmp into C:/Program Files/Git/...
export MSYS_NO_PATHCONV=1
JDK="${JAVA_HOME:-/c/Program Files/Android/Android Studio/jbr}"
export PATH="$(cygpath -u "$JDK")/bin:$PATH"
# Windows form, because MSYS_NO_PATHCONV stops Git Bash converting it for d8.bat / apksigner.bat.
export JAVA_HOME="$(cygpath -w "$JDK")"
SDK="${ANDROID_HOME:-$LOCALAPPDATA/Android/Sdk}"
BT="$SDK/build-tools/${BUILD_TOOLS:-36.0.0}"
JAR="$SDK/platforms/${PLATFORM:-android-36}/android.jar"
MIN_SDK="${MIN_SDK:-21}"
PY=../tools/venv/Scripts/python
B=build

rm -rf "$B" && mkdir -p "$B/gen" "$B/classes" "$B/dex"
"$BT/aapt2.exe" compile --dir res -o "$B/res.zip"
"$BT/aapt2.exe" link -o "$B/base.apk" -I "$JAR" --manifest AndroidManifest.xml --java "$B/gen" \
  -A assets --min-sdk-version "$MIN_SDK" --target-sdk-version 34 "$B/res.zip"
javac -encoding UTF-8 -nowarn -Xlint:-options --release 11 -classpath "$JAR" -d "$B/classes" \
  $(find src "$B/gen" -name '*.java')
"$BT/d8.bat" --min-api "$MIN_SDK" --lib "$JAR" --output "$B/dex" $(find "$B/classes" -name '*.class')
"$PY" -I -c "import sys, zipfile; z = zipfile.ZipFile(sys.argv[1], 'a'); z.write(sys.argv[2], 'classes.dex'); z.close()" \
  "$B/base.apk" "$B/dex/classes.dex"
"$BT/zipalign.exe" -f 4 "$B/base.apk" "$B/aligned.apk"
if [ "${1:-}" = "--build-unsigned" ]; then
  mv "$B/aligned.apk" "$B/tvhome-unsigned.apk"
  exit 0
fi
[ -f debug.keystore ] || { echo "Existing launcher signing key required: launcher/debug.keystore" >&2; exit 1; }
export TVHOME_STORE_PASSWORD="${TVHOME_STORE_PASSWORD:-android}"
export TVHOME_KEY_PASSWORD="${TVHOME_KEY_PASSWORD:-$TVHOME_STORE_PASSWORD}"
"$BT/apksigner.bat" sign --ks debug.keystore --ks-key-alias "${TVHOME_KEY_ALIAS:-tvhome}" --ks-pass env:TVHOME_STORE_PASSWORD --key-pass env:TVHOME_KEY_PASSWORD --out "$B/tvhome.apk" "$B/aligned.apk"
echo "built $B/tvhome.apk ($(wc -c < "$B/tvhome.apk") bytes)"
[ "${1:-}" = "--build" ] && exit 0

# Android 7 toolbox has no md5sum, so --push-b64 can't verify; use ADB sync push and compare sizes.
"$PY" -I ../tools/tv.py --push "$B/tvhome.apk" /data/local/tmp/tvhome.apk
printf '%s\n' \
  "pm install -r /data/local/tmp/tvhome.apk" \
  "rm -f /data/local/tmp/tvhome.apk" \
  | "$PY" -I ../tools/tv.py --batch
echo "Installed. Open the launcher from the apps list."
