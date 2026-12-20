#!/usr/bin/env bash
# Install Echo Show Launcher on an Echo Show 5 (2nd gen, Android 11) and set it up.
#
#   bash device/install.sh [APK] [--yes] [--no-home] [--no-helpers]
#
# Turn on USB debugging and Rooted debugging on the Echo before you run this.
# The app needs no root. The three helpers in device/ need root: `adb root`
# (rooted debugging) or `su` from Magisk, KernelSU or APatch.
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
apk=app/build/outputs/apk/release/app-release.apk
do_home=1
do_helpers=1
assume_yes=0
stage=/data/local/tmp/echoshow-install

for arg in "$@"; do
  case $arg in
    -h|--help)
      sed -n '2,8p' "$0" | sed 's/^# \{0,1\}//'
      exit 0 ;;
    --yes) assume_yes=1 ;;
    --no-home) do_home=0 ;;
    --no-helpers) do_helpers=0 ;;
    -*)
      echo "unknown option: $arg" >&2
      exit 2 ;;
    *)
      apk=$arg ;;
  esac
done

step() { printf '\n== %s\n' "$*"; }
die() { printf 'error: %s\n' "$*" >&2; exit 1; }

cat <<'EOF'

  Echo Show Launcher installer (Echo Show 5, 2nd gen, Android 11)

  BEFORE YOU CONTINUE, on the Echo:
    1. Open Settings > System > Developer options.
       (If Developer options is hidden: Settings > System > About, tap Build number 7 times.)
    2. Turn ON "USB debugging".
    3. Turn ON "Rooted debugging".
    4. Connect the Echo by USB (or on the computer run: adb connect <echo-ip>:5555).
    5. Allow the key on the Echo's screen when the question appears.

  This installs the app, makes it the home app, adds the 3 root helpers,
  then reboots the Echo. At the end it tells you to turn Rooted debugging off.

EOF
if [ "$assume_yes" = 0 ] && [ -t 0 ]; then
  printf 'Press Enter when USB debugging and Rooted debugging are ON (Ctrl+C stops): '
  read -r _ || true
fi

command -v adb >/dev/null || die "adb is not on PATH"
[ "$(adb get-state 2>/dev/null)" = device ] ||
  die "no device. Connect the Echo (adb connect <ip>:5555) and allow the key on its screen."
[ -f "$apk" ] || die "no APK at $apk (build it first: ./gradlew assembleRelease, or put app-release.apk next to this script)"

device=$(adb shell getprop ro.product.device 2>/dev/null | tr -d '\r')
[ "$device" = cronos ] || echo "warning: ro.product.device is '$device', not 'cronos'; continuing."
android=$(adb shell getprop ro.build.version.release 2>/dev/null | tr -d '\r')
[ "$android" = 11 ] || echo "warning: Android version is '$android', not 11; this installer is made for Android 11."

step "Installing $apk"
adb install -r "$apk"

step "Microphone permission (voice assistant)"
adb shell pm grant app.echoshow android.permission.RECORD_AUDIO ||
  echo "   not granted; the voice assistant stays off."

if [ "$do_home" = 1 ]; then
  step "Home app: app.echoshow"
  adb shell cmd package set-home-activity app.echoshow/.MainActivity
fi

if [ "$do_helpers" = 0 ]; then
  echo
  echo "Done (helpers skipped)."
  exit 0
fi

step "Root"
use_su=0
if adb root 2>&1 | grep -q "cannot run as root"; then
  if adb shell "su -c 'id'" 2>/dev/null | tr -d '\r' | grep -q '^uid=0'; then
    use_su=1
    echo "   adb root does not work on this build; using su (root manager)."
  else
    echo "No root: Rooted debugging is off and su is not available."
    echo "Turn ON Rooted debugging in Developer options, then run this installer again."
    echo "The launcher is installed and set as home. The three helpers are not installed."
    exit 1
  fi
else
  adb wait-for-device
  echo "   adb root works (rooted debugging)."
  out=$(adb remount 2>&1 || true)
  printf '%s\n' "$out"
  case $out in
    *"remount succeeded"*) ;;
    *)
      echo "remount failed. Try: adb disable-verity, reboot the Echo, then run this script again."
      exit 1 ;;
  esac
fi

step "Copying the helpers to the Echo"
adb shell "rm -rf $stage; mkdir -p $stage"
adb push "$here/install-root.sh" "$stage/install-root.sh" >/dev/null
for h in camcover powerctl closeapps; do
  adb push "$here/$h.sh" "$stage/$h.sh" >/dev/null
  adb push "$here/$h.rc" "$stage/$h.rc" >/dev/null
done

step "Installing the helpers (writes /system)"
if [ "$use_su" = 1 ]; then
  adb shell "su -c 'sh $stage/install-root.sh $stage'" ||
    die "the helper install failed (see the message above)."
else
  adb shell "sh $stage/install-root.sh $stage" ||
    die "the helper install failed (see the message above)."
fi
adb shell "rm -rf $stage"

step "Turning root off and rebooting"
if [ "$use_su" = 0 ]; then
  adb unroot >/dev/null 2>&1 || true
fi
adb reboot
echo
echo "Done. The Echo is rebooting."
echo
echo "IMPORTANT: turn OFF Rooted debugging now."
echo "  On the Echo: Settings > System > Developer options > Rooted debugging > OFF."
echo "  Or on the computer: adb unroot"
echo "  Turn off USB debugging too when you are done."
