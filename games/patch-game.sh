#!/bin/sh
# Looks for .apk files in this folder, lets you pick one, patches it and signs it.
# Run it with no argument (menu) or give a file name: ./patch-game.sh file.apk
# The game is found by the SHA-256 of the file, so its name does not matter.
# Needs Python 3 and the Android SDK build-tools (zipalign, apksigner) plus a JDK (keytool) on PATH.
DIR=$(cd "$(dirname "$0")" && pwd) || exit 1
cd "$DIR" || exit 1

if [ $# -ge 1 ]; then
  APK="$1"
  [ -f "$APK" ] || APK="$DIR/$1"
  [ -f "$APK" ] || { echo "No such file: $1"; exit 1; }
else
  set --
  for f in *.apk; do
    [ -f "$f" ] || continue
    case "$f" in *-patched.apk) continue ;; esac
    set -- "$@" "$f"
  done
  if [ $# -eq 0 ]; then
    echo "No .apk files in $DIR."
    echo "Put your downloaded APK files here and run this again."
    exit 1
  fi
  echo "APK files in $DIR:"
  i=0
  for f in "$@"; do
    i=$((i + 1))
    printf '  %d) %s\n' "$i" "$f"
  done
  printf 'Choose a number: '
  read -r n
  case "$n" in ''|*[!0-9]*) echo "Not a number."; exit 1 ;; esac
  eval "APK=\${$n}"
  [ -n "$APK" ] || { echo "No such number."; exit 1; }
  APK="$DIR/$APK"
fi
BASE=$(basename "$APK")

if command -v sha256sum >/dev/null 2>&1; then
  GOT=$(sha256sum "$APK" | cut -d' ' -f1)
else
  GOT=$(shasum -a 256 "$APK" | cut -d' ' -f1)
fi

# Original SHA-256 -> recipe. Keep in sync with the table in README.md.
case "$GOT" in
  a3e6958ce2100966f4e207778e4cdbe72788214148c7f4bfd042ba365498deb3) RECIPE=flappybird ;;
  84c1aef882c7439307bc452a647c5f2c898b5b34ac376042961741c619d08632) RECIPE=angrybirds ;;
  d8669c60dcdaaae6200ae79d4eeacc2693078d7e22a089941af3fb9fcfe6b0d6) RECIPE=angrybirds-rio ;;
  16c2aad0a1f6a665cfe7103b58529761a3103beafe7eff7047d78861dea5bd28) RECIPE=angrybirds-seasons ;;
  c824a006f0e5631686152c5474119adc81b96b963dd36807afa45358ca9545ad) RECIPE=angrybirds-space ;;
  b42cdda7e01f7d2a2afa69f6b8c4ac94188deeba8a058d814176b3ca5233614b) RECIPE=bad-piggies ;;
  b542fd20cf1c87251b27502b3a8adc8ab5999fe36c5237d413f80375b5cac740) RECIPE=cut-the-rope ;;
  c3382c5dee05b24d67af8622e99b61a67b1eaa8edd6b779ea8c4df1c7a6c383d) RECIPE=fruit-ninja ;;
  9294d016754cf7a421bfc48984afba91ea7957a57e28a0f93b03de3ee7592c00) RECIPE=jetpack-joyride ;;
  *)
    echo "Not a known game APK: $BASE"
    echo "  SHA-256: $GOT"
    echo "It does not match any game in the table in README.md."
    echo "Download the right version from APKMirror (see README.md) and try again."
    exit 1 ;;
esac

PY=
for p in python3 python; do
  if command -v "$p" >/dev/null 2>&1; then PY=$p; break; fi
done
[ -n "$PY" ] || { echo "Python 3 was not found. Install Python 3 and run this again."; exit 1; }

if ! command -v zipalign >/dev/null 2>&1 || ! command -v apksigner >/dev/null 2>&1; then
  for sdk in "$ANDROID_HOME" "$ANDROID_SDK_ROOT" "$HOME/Android/Sdk" "$HOME/Library/Android/sdk"; do
    [ -n "$sdk" ] && [ -d "$sdk/build-tools" ] || continue
    bt=$(ls -1 "$sdk/build-tools" 2>/dev/null | sort -V | tail -n 1)
    [ -n "$bt" ] || continue
    PATH="$sdk/build-tools/$bt:$PATH"
    export PATH
    break
  done
fi
command -v zipalign >/dev/null 2>&1 || { echo "zipalign was not found. Install the Android SDK build-tools and add them to PATH."; exit 1; }
command -v apksigner >/dev/null 2>&1 || { echo "apksigner was not found. Install the Android SDK build-tools and add them to PATH."; exit 1; }

TOOLS="$DIR/tools"
T="$DIR/.patch-tmp"
rm -rf "$T"
mkdir -p "$T"
trap 'rm -rf "$T"' EXIT
OUT="$DIR/$RECIPE-patched.apk"

echo "Patching $BASE ($RECIPE) ..."
case "$RECIPE" in
  flappybird)
    "$PY" "$TOOLS/dexpatch.py" flappybird "$APK" "$T/1.apk" &&
    "$PY" "$TOOLS/set_landscape.py" "$T/1.apk" "$T/2.apk" &&
    "$PY" "$TOOLS/set_target_sdk.py" "$T/2.apk" "$T/3.apk" 26 &&
    sh "$TOOLS/sign.sh" "$T/3.apk" "$OUT" || exit 1 ;;
  angrybirds)
    "$PY" "$TOOLS/dexpatch.py" angrybirds "$APK" "$T/1.apk" &&
    "$PY" "$TOOLS/set_target_sdk.py" "$T/1.apk" "$T/2.apk" 26 &&
    "$PY" "$TOOLS/add_max_aspect.py" "$T/2.apk" "$T/3.apk" 2.4 &&
    sh "$TOOLS/sign.sh" "$T/3.apk" "$OUT" || exit 1 ;;
  cut-the-rope)
    "$PY" "$TOOLS/add_max_aspect.py" "$APK" "$T/1.apk" 2.4 &&
    "$PY" "$TOOLS/set_landscape.py" "$T/1.apk" "$T/2.apk" &&
    sh "$TOOLS/sign.sh" "$T/2.apk" "$OUT" || exit 1 ;;
  *)
    "$PY" "$TOOLS/add_max_aspect.py" "$APK" "$T/1.apk" 2.4 &&
    sh "$TOOLS/sign.sh" "$T/1.apk" "$OUT" || exit 1 ;;
esac

echo
echo "Done: $OUT"
echo "Uninstall the original game first (this wipes its saved data), then install:"
echo "  adb install --no-incremental -g \"$OUT\""
