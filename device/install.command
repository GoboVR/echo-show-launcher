#!/bin/bash
# Double-click on macOS to install Echo Show Launcher on the Echo.
# It finds adb, picks the APK next to this file (or the one you drop on it),
# runs device/install.sh, and keeps the window open.
cd "$(dirname "$0")" || exit 1

apk="$1"
if [ -z "$apk" ] && [ -f app-release.apk ]; then apk="$PWD/app-release.apk"; fi
[ -n "$apk" ] || apk="$PWD/../app/build/outputs/apk/release/app-release.apk"

if ! command -v adb >/dev/null 2>&1; then
  for p in "$HOME/Library/Android/sdk/platform-tools" "/opt/homebrew/bin" "/usr/local/bin"; do
    [ -x "$p/adb" ] && PATH="$p:$PATH" && export PATH
  done
fi

bash ./install.sh "$apk"
status=$?

echo
if [ "$status" -ne 0 ]; then
  echo "The install did not finish. Read the message above."
fi
read -n 1 -s -r -p "Press any key to close this window."
echo
exit "$status"
