#!/system/bin/sh
# Echo Show camera slider as a power switch: cover closed = screen off, open = screen on.
# SW_CAMERA_LENS_COVER: 1 = cover closed, 0 = open. Installed by Claude Code (2026-12-05).
while true; do
  DEV=$(getevent -pl 2>/dev/null | grep -B1 -m1 'gpio-keys' | head -1 | sed 's/.*: //')
  [ -z "$DEV" ] && { sleep 5; continue; }
  getevent -l "$DEV" 2>/dev/null | while read -r line; do
    case "$line" in
      *SW_CAMERA_LENS_COVER*00000001) input keyevent KEYCODE_SLEEP ;;
      *SW_CAMERA_LENS_COVER*00000000) input keyevent KEYCODE_WAKEUP ;;
    esac
  done
  sleep 2
done
