#!/system/bin/sh
# Echo Show: force-stop other apps when the launcher asks (it writes package names to this file).
# Installed by Claude Code (2026-12-05). Only acts while the launcher is the foreground app.
F=/data/media/0/Android/data/app.echoshow/files/closeapps
while true; do
  if [ -f "$F" ]; then
    LIST=$(cat "$F"); rm -f "$F"
    if dumpsys activity activities | grep -q "mResumedActivity.*app.echoshow/"; then
      for p in $LIST; do am force-stop "$p"; done
    fi
  fi
  sleep 1
done
