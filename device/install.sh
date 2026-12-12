#!/usr/bin/env bash
# Install Echo Show Launcher on an Echo Show 5 (2nd gen) and set it up.
#
#   bash device/install.sh [APK] [--no-home] [--no-helpers]
#
# The app needs no root. The three helpers in device/ need root: `adb root`
# (a userdebug or eng build) or `su` from Magisk, KernelSU or APatch.
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
apk=app/build/outputs/apk/release/app-release.apk
do_home=1
do_helpers=1
stage=/data/local/tmp/echoshow-install

for arg in "$@"; do
  case $arg in
    -h|--help)
      sed -n '2,7p' "$0" | sed 's/^# \{0,1\}//'
      exit 0 ;;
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

command -v adb >/dev/null || die "adb is not on PATH"
[ "$(adb get-state 2>/dev/null)" = device ] ||
  die "no device. Connect the Echo (adb connect <ip>:5555) and allow the key on its screen."
[ -f "$apk" ] || die "no APK at $apk (build it first: ./gradlew assembleRelease)"

device=$(adb shell getprop ro.product.device 2>/dev/null | tr -d '\r')
[ "$device" = cronos ] || echo "warning: ro.product.device is '$device', not 'cronos'; continuing."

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
    echo "No root: adb root does not work and su is not available."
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

step "Rebooting"
adb reboot
echo "Done."
