#!/usr/bin/env bash
# Builds the Unicode-typing IME used by the Android store-shots driver into $1 (default .local/store-shots/shotsime.apk).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
repo="$(git -C "$here" rev-parse --show-toplevel)"
out="${1:-$repo/.local/store-shots/shotsime.apk}"
sdk="${ANDROID_SDK_ROOT:-/opt/android-sdk}"; bt=$(ls -d "$sdk"/build-tools/* | tail -1)
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
"$bt/aapt2" compile --dir "$here/res" -o "$tmp/res.zip"
"$bt/aapt2" link -o "$tmp/base.apk" -I "$sdk/platforms/android-36/android.jar" --manifest "$here/AndroidManifest.xml" \
    --min-sdk-version 23 --target-sdk-version 34 "$tmp/res.zip"
mkdir "$tmp/classes"
javac -source 8 -target 8 -cp "$sdk/platforms/android-36/android.jar" -d "$tmp/classes" "$here"/src/org/andbible/shotsime/*.java \
    > "$tmp/javac.log" 2>&1 || { grep -v warning "$tmp/javac.log" >&2; echo "build.sh: javac failed" >&2; exit 1; }
"$bt/d8" --lib "$sdk/platforms/android-36/android.jar" --output "$tmp" "$tmp"/classes/org/andbible/shotsime/*.class
(cd "$tmp" && cp base.apk unsigned.apk && zip -q -j unsigned.apk classes.dex)
"$bt/zipalign" -f 4 "$tmp/unsigned.apk" "$tmp/aligned.apk"
ks="$tmp/debug.jks"; keytool -genkeypair -keystore "$ks" -storepass android -keypass android -alias k -dname CN=shots \
    -keyalg RSA -keysize 2048 -validity 3650 >/dev/null 2>&1
"$bt/apksigner" sign --ks "$ks" --ks-pass pass:android --out "$out" "$tmp/aligned.apk"
echo "$out"
