#!/usr/bin/env bash
# Build the launcher APK with the bare SDK tools (no Gradle) and install it on the TV as the home screen.
#   launcher/build-and-install.sh            build + install
#   launcher/build-and-install.sh --build    build only
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@17}"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"
BT="$SDK/build-tools/34.0.0"
JAR="$SDK/platforms/android-34/android.jar"
B=build

rm -rf "$B" && mkdir -p "$B/gen" "$B/classes" "$B/dex"
"$BT/aapt2" compile --dir res -o "$B/res.zip"
"$BT/aapt2" link -o "$B/base.apk" -I "$JAR" --manifest AndroidManifest.xml --java "$B/gen" \
  -A assets --min-sdk-version 21 --target-sdk-version 34 "$B/res.zip"
javac -encoding UTF-8 -nowarn -Xlint:-options --release 11 -classpath "$JAR" -d "$B/classes" \
  $(find src "$B/gen" -name '*.java')
"$BT/d8" --min-api 21 --lib "$JAR" --output "$B/dex" $(find "$B/classes" -name '*.class')
cp "$B/base.apk" "$B/unsigned.apk"
(cd "$B/dex" && zip -q -u ../unsigned.apk classes.dex)
"$BT/zipalign" -f 4 "$B/unsigned.apk" "$B/aligned.apk"
if [ "${1:-}" = "--build-unsigned" ]; then
  mv "$B/aligned.apk" "$B/tvhome-unsigned.apk"
  exit 0
fi
[ -f debug.keystore ] || { echo "Existing launcher signing key required: launcher/debug.keystore" >&2; exit 1; }
export TVHOME_STORE_PASSWORD="${TVHOME_STORE_PASSWORD:-android}"
export TVHOME_KEY_PASSWORD="${TVHOME_KEY_PASSWORD:-$TVHOME_STORE_PASSWORD}"
"$BT/apksigner" sign --ks debug.keystore --ks-key-alias "${TVHOME_KEY_ALIAS:-tvhome}" --ks-pass env:TVHOME_STORE_PASSWORD --key-pass env:TVHOME_KEY_PASSWORD --out "$B/tvhome.apk" "$B/aligned.apk"
echo "built $B/tvhome.apk ($(wc -c < "$B/tvhome.apk") bytes)"
[ "${1:-}" = "--build" ] && exit 0

PY=../tools/venv/bin/python
"$PY" -I ../tools/tv.py --push-b64 "$B/tvhome.apk" /data/local/tmp/tvhome.apk
printf '%s\n' \
  "pm install -r /data/local/tmp/tvhome.apk" \
  "rm -f /data/local/tmp/tvhome.apk" \
  | "$PY" -I ../tools/tv.py --batch
echo "Installed. Open the launcher from the apps list."
