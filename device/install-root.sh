#!/system/bin/sh
# Runs on the Echo as root. Installs the three root helpers.
# Pushed and run by device/install.sh; do not run it by hand on another device.
stage=${1:-/data/local/tmp/echoshow-install}

mount -o rw,remount /system 2>/dev/null || true
if ! touch /system/.echoshow-write-test 2>/dev/null; then
  echo "  /system is read-only. Make it writable (adb root + adb remount, or your root"
  echo "  manager's remount), then run device/install.sh again."
  exit 1
fi
rm -f /system/.echoshow-write-test

for h in camcover powerctl closeapps; do
  cp "$stage/$h.sh" /system/bin/$h.sh || exit 1
  cp "$stage/$h.rc" /system/etc/init/$h.rc || exit 1
  chmod 755 /system/bin/$h.sh
  chmod 644 /system/etc/init/$h.rc
  echo "  $h"
done

f=/system/usr/keylayout/Generic.kl
[ -f "$f.bak" ] || cp "$f" "$f.bak"
sed -i "s/^key 116[[:space:]][[:space:]]*POWER/key 116   BUTTON_16/" "$f"
grep "^key 116" "$f"
