#!/system/bin/sh
# Echo Show: restart / power off when the launcher asks (it writes "reboot" or "poweroff" to this file).
# The launcher's power button needs this; the app itself has no permission to reboot.
F=/data/media/0/Android/data/app.echoshow/files/powerctl
while true; do
  if [ -f "$F" ]; then
    A=$(cat "$F"); rm -f "$F"
    case "$A" in
      reboot) reboot ;;
      poweroff) reboot -p ;;
    esac
  fi
  sleep 1
done
