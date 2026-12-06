#!/bin/sh
# Usage: sign.sh in.apk out.apk      Needs the Android SDK build-tools (zipalign, apksigner) and a JDK on PATH.
# Signs with the standard Android debug key (created if missing). Sideloading only. The signature differs from the
# original, so the game must be uninstalled first if the original is installed (that wipes its saved data).
set -e
KS=${KS:-$HOME/.android/debug.keystore}
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -storepass android -keypass android -alias androiddebugkey \
  -dname "CN=Android Debug,O=Android,C=US" -keyalg RSA -keysize 2048 -validity 10000
zipalign -f -p 4 "$1" "$2.aligned"
apksigner sign --ks "$KS" --ks-pass pass:android --key-pass pass:android --out "$2" "$2.aligned"
rm -f "$2.aligned" "$2.idsig"
