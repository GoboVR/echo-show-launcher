# Echo Show Launcher

![License: GPL--3.0](https://img.shields.io/badge/license-GPL--3.0-blue)
![Platform: Android 11](https://img.shields.io/badge/platform-Android%2011%20(LineageOS%2018.1)-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/made%20with-Kotlin-7F52B2?logo=kotlin&logoColor=white)
![AI-assisted](https://img.shields.io/badge/AI--assisted-Codebuff-blue)
![Last commit](https://img.shields.io/github/last-commit/GoboVR/echo-show-launcher)

> [!WARNING]
> **AI-assisted.** This project was written with an AI coding assistant and only lightly reviewed by a human.
> It is a home-screen (launcher) app meant for an unlocked Echo Show 5 (2nd gen) running LineageOS 18.1. It can replace the device's home screen and load web pages,
> so read the code first and try it on a spare device before you rely on it.

> [!WARNING]
> **Data use.** The Home panel streams 1080p aerial videos continuously, and they are very large (gigabytes per day). Only use it on an unlimited Wi-Fi plan. To turn the video off, long-press the Home panel and switch off "Aerial video background" (the screen then shows only the clock and uses no video data).

This program is free software under the GNU General Public License v3.0 (see [License](#license)).

A small, light launcher for an Echo Show 5 (960x480, 32-bit ARM, about 1 GB RAM). Swipe left/right between pages. Only the pages that can work with your setup are shown, and you can switch any of them off:

1. **Home**: muted looping aerial videos with a big clock, running timers (with time left) and the next alarm. A light sensor picks day/dusk/night; at night the screen can go black with a dim red clock. A red bar shows at the top while the hardware mic-mute switch is on. A long press on the clock opens the settings for the video (on or off, Apple or Amazon sources), the video at night, and the brightness (follow the room light, or one fixed level).
2. **Weather**: current conditions, the next 24 hours and 5 days from Open-Meteo (no API key), for your Home Assistant home location or coordinates you enter.
3. **Calendar** (needs Home Assistant): today and the next days from the Home Assistant calendars you choose.
4. **Controls** (needs Home Assistant): big tiles for the lights, switches, scenes and scripts you choose (tap to toggle or run, long-press a light for brightness).
5. **Ring View** (needs Home Assistant): shows the last snapshot (or loads one with **Snapshot**) and stays light until you tap **Connect to ring**. Then it plays the live door camera (Home Assistant Ring integration live camera over WebRTC, like the Ring View dashboard card), with mute, hold **Talk** for two-way audio (needs Home Assistant Labs → Two-way audio) and **Disconnect**. While connecting or when live fails, the snapshot refreshes every 5 seconds. When the Ring doorbell rings (or a chosen motion entity fires), a full-screen door view opens and the Show can say "Someone is at the front door".
6. **Timers and alarms**: quick timers (1/5/10/15/30 min or custom) and repeating alarms, set by touch. They ring with a looping sound and a full-screen Stop/Snooze screen, and survive reboots.
7. **Scores** (needs Home Assistant): a card for every [ESPN Team Tracker](https://github.com/vasqued2/ha-teamtracker) sensor in your Home Assistant (live score, clock, record, kickoff). New team sensors show up automatically.
8. **Calculator**: a large-key calculator with brackets, and the running result shown before you press `=`.
9. **Apps**: every launchable app on the device, except the ones you hide.
10. **Browser**: a small WebView browser with domain-level ad blocking (a bundled blocklist plus hiding of common empty ad slots). Pressing X asks whether to keep the tab (more RAM) or discard it.

## Setup

Nothing about your home is stored in the app's code: everything below is stored only on the device.

1. Install the app and make it the home app (see [Install](#install)).
2. On the Echo, long-press the clock screen. The dialog shows an address like `http://192.168.1.50:8929` and a 6-digit code.
3. Open that address on a phone or computer on the same network and enter the code. The setup page lets you:
   - connect **Home Assistant** (its URL and a long-lived access token from your HA profile; the token is checked before it is saved),
   - turn pages on or off and change their order (↑/↓ buttons; Home stays first and Browser stays last),
   - choose the **Controls** tiles from your Home Assistant lights, switches, scenes and scripts (names and emoji are editable),
   - choose which Home Assistant **calendars** to show,
   - pick the **Ring View** entities: live camera, snapshot camera, take-snapshot button, doorbell ding entity, optional motion entity and last activity sensor, and turn the doorbell popup, spoken announcement and two-way talk on or off,
   - set **Phone presence** (Bluetooth beacon UUID, major, minor, enter and leave RSSI thresholds, smoothing and timing) and see the live scan state, raw and smoothed RSSI,
   - set weather units and an optional manual location,
   - hide apps from the Apps page.

The setup code stops other devices on your network from changing the settings. The page and the code are plain HTTP on your LAN, so only use it on a network you trust.

### Optional: push the Home Assistant link with adb instead

Put `{"url":"http://HA_IP:8123","token":"<long-lived token>"}` in `/sdcard/Android/data/app.echoshow/files/ha.json` and restart the app. It is read once and deleted.

### Voice and automations

Once Home Assistant is linked, the Echo listens on the Home Assistant WebSocket for these events, so automations and voice sentences can control it:

`echoshow_timer` (`seconds` or `minutes`, optional `label`), `echoshow_timer_cancel`, `echoshow_alarm` (`time: "HH:MM"`, optional `days` bitmask, `label`), `echoshow_alarm_cancel`, `echoshow_stop`.

Ready-made voice automations for timers, alarms (with labels), cancelling alarms and stopping (including "stop", "shut up" and "turn off the timer") are in [`docs/home-assistant-voice-automations.yaml`](docs/home-assistant-voice-automations.yaml).

The clock screen has four quick buttons: **Ask** (listen now, no wake word), **Type** (an on-screen keyboard for typed commands, answered by Home Assistant), **Recent** (the last five completed questions; tap "Ask again"; cancelled or dropped requests have no answer and are not kept there) and **Stop** (silence a ringing timer or alarm). A smaller example: `set a timer for {minutes} minutes` fires event `echoshow_timer` with `seconds: "{{ trigger.slots.minutes|int * 60 }}"`.

### Ring View and doorbell

The Ring View page copies what the Ring View dashboard card does, using the Ring entities you pick in the setup page. Opening the page starts nothing: no WebView, no live connection, no Ring request. It shows the last snapshot if the app has one, and **Snapshot** loads a new one. Tap **Connect to ring** to start live view; **Disconnect** stops it and frees the WebView. Opening the page from jarvis or Home Assistant (see [Open a page from jarvis](#open-a-page-from-jarvis)) connects live automatically.

- **Live view**: the Home Assistant **Ring integration live view camera** (for example `camera.<door>_live_view`). That camera is **WebRTC only**: Home Assistant reports no HLS stream for it (`camera/stream` answers "does not support streaming"), so ExoPlayer or a plain video view cannot play it. The page plays it in a WebView with the same Home Assistant WebRTC offer flow as the dashboard card (`camera/webrtc/get_client_config`, `camera/webrtc/offer`, `camera/webrtc/candidate`). The page connects only from the local device, and the token is passed from the app, not written to a file. Leaving the page stops the live session (Ring battery).
- **Snapshot**: the ring-mqtt snapshot camera (`camera.<door>_snapshot`) is shown behind the video and as the fallback if live fails. **Snapshot** presses the take-snapshot button (or asks Home Assistant to update the snapshot camera) and loads a new image. While connected and not live, the snapshot refreshes every 5 seconds.
- **Two-way audio**: hold **Talk**. The live view offers a full-duplex audio path; the ring-view dashboard does the same. The app needs the microphone permission, which the Show asks for and Android grants once. Home Assistant only reports two-way audio when **Settings → System → Labs → Two-way audio** is turned on. Without it the Talk button still sends a microphone offer, but talking is not guaranteed.
- **Mute** mutes the live sound; **Last activity** uses the Ring last activity sensor.

**Doorbell alert**: the app already listens on the Home Assistant WebSocket. When the ding entity you chose changes (`binary_sensor` turns `on`, or the `event` entity gets a new state), it starts a foreground alert: a full-screen door image (snapshot camera, refreshed), a **Talk** button (opens the Ring View page and starts live) and **Dismiss**. If you also pick a motion entity (for example `event.front_door_camera_motion` or `binary_sensor.front_door_camera_motion`), motion opens the same alert, so someone coming or going is shown even when nobody presses the doorbell. Leave the motion picker on **none** to use the doorbell only. If the screen is off, the alert wakes it (`turnScreenOn` plus a full-screen-intent notification). The Show also says "Someone is at the front door" through Android text-to-speech; if no speech engine works it plays the default notification sound. The alert closes after 45 seconds or when dismissed. Two config switches control the screen and the announcement.

You can also trigger the alert without the entity listener:

- `GET http://<echo-ip>:8929/doorbell` (the same no-password LAN server as timers),
- or fire the Home Assistant event `echoshow_doorbell`; the app listens for it. Example automation (fires the event through the app's HTTP server instead):

```yaml
# configuration.yaml
rest_command:
  echoshow_doorbell:
    url: http://<echo-ip>:8929/doorbell

# automations.yaml
alias: Echo Show doorbell alert
trigger:
  - trigger: state
    entity_id: binary_sensor.front_door_camera_ding
    to: "on"
action:
  - action: rest_command.echoshow_doorbell
```

### Phone presence (Bluetooth)

The app can scan Bluetooth LE for an iBeacon from the **Home Assistant companion app's BLE transmitter** on a phone and report when that phone is close to the Echo. Signal strength is the range filter: a phone across the house gives a weak signal and does not count.

**On the phone (Home Assistant companion app):** open **Settings → Companion app → Manage sensors → BLE Transmitter**, enable it, and set it to beacon type **iBeacon** with the values below. For reliable detection set **Transmit power** to **High** and **Advertise mode** to **Low latency** (or 3 Hz). Leave "Transmit only when on home network" on if you want it only at home. The defaults in the app are:

| Setting | Value |
|---|---|
| Beacon type | iBeacon |
| UUID | `a1b2c3d4-e5f6-4a7b-8c9d-0e1f2a3b4c5d` |
| Major | `1` |
| Minor | `1` |

You can change these in the setup page under **Phone presence (Bluetooth)**, then set the same values on the phone.

**In the app:** the setup page has **Phone presence (Bluetooth)** with on/off, room name, UUID, major, minor, **Enter threshold** (default `-58` dBm), **Leave threshold** (default `-68` dBm), **Average RSSI over** (default 2 s), **Stay above enter for** (default 1 s), **Below leave for** (default 5 s) and **No beacon: leave after** (default 10 s). Keep the phone near the Echo and read the live status line on the setup page (the clock screen is kept clean and does not show presence): it shows the current state, the raw and smoothed (average) RSSI and both thresholds, for example `IN ROOM · raw RSSI -44 dBm, smoothed RSSI -44 dBm (1 samples in 2s)`. Watch the numbers at different distances to tune the thresholds.

**Report to Home Assistant:** one event per state change, sent with the Home Assistant token saved in the app:

- Event name: `echoshow_presence`
- Payload: `{"room":"gobo","present":true,"rssi":-38}` when the phone is in the room, and `{"room":"gobo","present":false,"rssi":-62}` when it leaves. `rssi` is the smoothed RSSI in dBm, `room` is the room name from the setup page.

How it decides: raw iBeacon RSSI jumps a lot (for example -41 to -65 dBm in the same spot), so the app averages the readings from the last **Average RSSI over** seconds (default 2 s) and decides from that smoothed value. Stronger means a higher number: `-20` is very strong, `-46` to `-48` is in the room, `-56` is at the door, `-70` and below is far away. When the smoothed value reaches **Enter threshold** (`-58` dBm by default), the app waits **Stay above enter for** seconds (default 1 s) and then reports `present: true` (about 1 to 2 packets, so walking in triggers it almost at once). During the wait the value may dip into the band between the two thresholds (hysteresis); reaching the leave threshold or losing the beacon restarts the wait. When `present` is true, the app reports `present: false` after the smoothed value stays at or below **Leave threshold** (`-68` dBm by default, which must be lower than the enter threshold) for **Below leave for** seconds (default 5 s), or when no beacon has been seen for **No beacon: leave after** seconds (default 10 s). The gap between the thresholds stops flapping. When no packet arrives, the last smoothed value is kept and shown as is. It scans only while the app's background service runs and when the location permission is granted.

To test in the room: keep the phone near the Echo and watch the status line on the setup page under **Phone presence**. The raw number will jump (for example -41 to -65 dBm); the average should settle around -46 to -48 dBm. With the defaults (`-58` enter, `-68` leave), the state should become "in room" within about 1 to 2 seconds after you walk in, and stay there while the raw number jumps. To test leaving: take the phone to another room and watch the average fall to `-68` or below; the state should become "not in room" after about 5 seconds (or 10 seconds after the beacon is gone). If it flips to "in room" too easily from outside the room, raise the enter threshold (for example `-52`); if it does not trigger when you walk in, lower the enter threshold (for example `-62`, with leave a little lower, such as `-72`).

Example Home Assistant automation (change the action to yours):

```yaml
alias: Gobo is in his room
trigger:
  - trigger: event
    event_type: echoshow_presence
    event_data:
      room: gobo
      present: true
action:
  - action: scene.turn_on
    target:
      entity_id: scene.make_it_bright
```

The scan looks after itself: if a running scan gets no results at all for 25 seconds (Android can silently stop a long-running scan), the app stops it and starts a fresh one, keeping the current room state, and it restarts the scan when Bluetooth is turned off and back on. The setup page shows the scan status (Bluetooth on, permission, scanning, results seen, beacon matches, scan restarts, last RSSI, last event sent), and `GET http://<echo-ip>:8929/status` includes the same presence block without a code. On Android 11 the app also needs the **location permission** and location turned on for a Bluetooth LE scan; the app asks for it and `adb shell pm grant app.echoshow android.permission.ACCESS_FINE_LOCATION` grants it without the dialog.

### Open a page from jarvis

Jarvis or Home Assistant can bring the Echo Show to any enabled page:

- **HTTP** (the app's server on port 8929, no password): `GET http://<echo-ip>:8929/page?name=<page>`. Page ids: `home`, `weather`, `calendar`, `controls`, `ring`, `timers`, `scores`, `calc`, `apps`, `browser`. The full label or short label also works (for example `name=Ring%20View`). `GET /open?page=<page>` is the same.
- **Home Assistant event**: fire event `echoshow_page` with `{"page": "ring"}` (or `"name"`). The app listens on its Home Assistant WebSocket.

Opening `ring` from either way also presses **Connect to ring** (starts live view) and tries to get microphone permission for Talk.

```bash
# from jarvis
curl 'http://<echo-ip>:8929/page?name=ring'
curl 'http://<echo-ip>:8929/page?name=weather'
```

### Timer/alarm HTTP API

The app also runs a small HTTP server on port 8929 (no password: anyone on your LAN can use it, so never expose it to the internet):

```
GET /timer?seconds=300&label=pasta      (or minutes=5)
GET /timer/cancel?id=<id>|all
GET /alarm?time=07:30&days=weekdays&label=work   (days: mon,tue,... / weekdays / weekends / daily; omit for once)
GET /alarm/delete?id=<id>      GET /alarm/enable?id=<id>&on=false
GET /status                    GET /stop   (silence a ringing alarm)
GET /doorbell   (show the door view and announce the doorbell)
GET /page?name=ring   (open a page; ring also starts live view; /open?page=... is the same)
```

## Voice assistant, music speaker and games

### Voice assistant (off by default)

The Echo is an **ESPHome voice satellite**. Turn it on in the setup page and Home Assistant discovers it (ESPHome integration, port 6053); add it there like any ESP32 satellite.

- The wake word (Hey Jarvis, Okay Nabu, Alexa or Hey Mycroft, also selectable in Home Assistant) is detected on the Echo with [openWakeWord](https://github.com/dscripka/openWakeWord) and ONNX Runtime; nothing leaves the Echo before it.
- Your speech then streams to your Home Assistant Assist pipeline and the answer plays on the Echo.
- Home Assistant can also send announcements and start conversations, voice timers appear on the Echo's own timer list, and a Home Assistant media player controls the volume.
- The hardware mic switch always disables it. It needs the microphone permission, and the Echo's microphone is quiet, so there is a "Microphone gain" setting.
- Saying the wake word while it is talking interrupts it. Tapping the screen while it is listening, thinking or answering stops it at once and aborts the request in Home Assistant, so it does not run (the app sends an abort; it does not send the end of the audio, which would let Home Assistant process it).
- Short noise from the microphone (a tap or bump with less than 240 ms of speech) and silence with no speech are dropped on the Echo: no audio is sent to Home Assistant and the request is cancelled.
- Follow-up questions (Home Assistant asking for more after a reply) are ignored unless you turn on "Keep listening after Jarvis asks a question".
- When another Assist satellite (for example an Echo Dot running EchoMuse) hears the same wake word, the Show waits briefly, sees that the other satellite started a turn, and stays quiet with no chime and no error (turn "Stay quiet when another Echo heard the wake word too" off to disable this).
- The setup page also has a live wake-word test.

Tip: if your assistant keeps asking questions, tell it in its prompt not to unless it truly needs to.

### Music speaker

The Echo shows up as a [Sendspin](https://www.music-assistant.io) player (for example in Music Assistant) on port 8928. While it plays, the clock screen shows the cover art, title, artist and previous/play/stop/next buttons.

The volume buttons and a Home Assistant / Music Assistant volume change show an on-screen slider on the clock screen.

### Games

See [`games/`](games/README.md) for patches that make old Android games fill the screen (bring your own APKs). Put the APKs in `games/` and run `patch-game.sh` (Linux/macOS) or `patch-game.bat` (Windows): it lists the APKs and you choose one; it finds the game by the file's SHA-256, so the name does not matter.

Setting this up with an AI assistant? See [`CLAUDE.md`](CLAUDE.md).

## Build

Android SDK (platform 35), JDK 17, Gradle wrapper included. Create `local.properties` with `sdk.dir=...`, then:

```
./gradlew assembleRelease
```

The APK is `app/build/outputs/apk/release/app-release.apk`. The release build is signed with the debug key (sideloading only). If you only want to install the launcher, you do not need to build it: take `app-release.apk` from the [releases](https://github.com/GoboVR/echo-show-launcher/releases).

## Install

You need:

- an unlocked Echo Show 5 (2nd gen, `cronos`) running LineageOS 18.1 (Android 11). Unlocking and flashing are not part of this repository;
- `adb` on a computer, with the Echo connected by USB or over the network;
- the APK: build it (see [Build](#build)) or download `app-release.apk` from the [releases](https://github.com/GoboVR/echo-show-launcher/releases).

On the computer, connect the Echo and allow the key on its screen:

```
adb devices                              # the Echo must say "device", not "unauthorized"
adb connect 192.168.1.50:5555            # only for network adb; once over USB run: adb tcpip 5555
```

### Root

The launcher itself needs **no root**. It installs and runs as a normal app. The clock, the pages, timers, Home Assistant, voice and music all work without root.

Root is needed only for the three optional helpers below, and you have two ways to get it:

- **Rooted debugging** on a userdebug or eng LineageOS build: `adb root` gives a root shell and `adb remount` makes `/system` writable. This is the way tested on the Echo; the installer runs `adb unroot` when it is done, and you should also turn Rooted debugging off in Developer options.
- **A root manager** (Magisk, KernelSU, APatch and similar) on a user build: `adb root` does not work, but `su` does, so the script runs the same setup through `su`. `/system` must be writable for that (your root manager's remount); if it is not, the script says so and stops. The first `su` may show a prompt on the Echo's screen: allow it.

### One command

With the Echo on `adb`, from the repository root:

```
bash device/install.sh                          # app/build/outputs/apk/release/app-release.apk
bash device/install.sh path/to/app-release.apk  # another APK
```

It does this:

1. installs the APK (`adb install -r`, so your settings stay on an update),
2. grants the microphone permission (voice assistant),
3. makes the launcher the home app (`--no-home` skips this, `--no-helpers` stops here),
4. gets root: `adb root` and `adb remount`, or `su` from a root manager,
5. runs [`device/install-root.sh`](device/install-root.sh) as root, which copies `camcover`, `powerctl` and `closeapps` to `/system/bin` and `/system/etc/init`,
6. changes `key 116   POWER` to `key 116   BUTTON_16` in `/system/usr/keylayout/Generic.kl`, with `Generic.kl.bak` next to it,
7. reboots the Echo.

**Windows and macOS.** Instead of typing the command, double-click the file for your computer: `device\install.bat` on Windows, `device\install.command` on macOS. Both use the APK next to them, the APK you drop on them, or the build output, and they keep the window open so you can read the result. On macOS, if the system blocks the file, right-click it and choose Open.

**Before you run it:** turn on **USB debugging** and **Rooted debugging** in the Echo's Developer options. `device/install.sh` and `device/install.bat` show this warning first and wait for Enter (or a key on Windows); `--yes` skips the wait in `install.sh`. When the install is done, the script turns root off (`adb unroot`) and reboots, and then reminds you to turn **Rooted debugging** off in Developer options. `device/install.command` runs `device/install.sh`, so it shows the same warning.

**Echo Show 5 (1st gen) is not supported.** Its bootloader unlock is patched in Fire OS 6575.1 and later, so this project is only for the 2nd gen (`cronos`).

If neither `adb root` nor `su` works, the script stops after step 3 and says so: the launcher still works, the helpers are left out. If `adb remount` fails, run `adb disable-verity`, reboot the Echo, and run the script again. If `/system` is read-only, the script stops at step 5 and says so.

### Done by hand

Without the script:

```
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell cmd package set-home-activity app.echoshow/.MainActivity
```

For the helpers, see [Root helpers](#root-helpers-optional-need-root).

## Third-party data

- `assets/aerial/*.json`: video lists in the format used by the AerialViews app (direct links to Apple and Amazon aerial videos; the videos belong to their owners and are streamed, not bundled).
- `res/raw/apple_root_ca.pem`: Apple root CA, trusted only for `sylvan.apple.com` so Apple's video host works.
- `assets/adblock/hosts.txt`: domains merged from the StevenBlack hosts list and the Peter Lowe ad server list, with parent-covered entries removed.
- `app/src/main/assets/wakeword/`: openWakeWord feature models and wake-word models. The pre-trained wake-word models from openWakeWord are licensed **CC BY-NC-SA 4.0 (non-commercial)**; the `ok_nabu` model comes from the microWakeWord project. Check their licences before using this commercially.

## Root helpers (optional, need root)

`device/` holds three tiny init services. [`device/install.sh`](device/install.sh) copies them with root; to do it yourself, first get a root shell:

- rooted debugging: `adb root && adb remount`;
- root manager: put `su -c` in front of each command that writes to `/system`, for example `adb shell "su -c 'cp /sdcard/camcover.sh /system/bin/camcover.sh'"`.

Then:

```
for f in camcover powerctl closeapps; do
  adb push device/$f.sh /system/bin/$f.sh
  adb push device/$f.rc /system/etc/init/$f.rc
done
adb shell 'chmod 755 /system/bin/camcover.sh /system/bin/powerctl.sh /system/bin/closeapps.sh'
adb shell 'chmod 644 /system/etc/init/camcover.rc /system/etc/init/powerctl.rc /system/etc/init/closeapps.rc'
adb reboot
```

What they do:

- `camcover`: the Show's camera slider acts as a screen power switch (closed = screen off, open = on).
- `powerctl`: makes the launcher's power button work (restart / power off). Without it the button shows a message and does nothing.
- `closeapps`: when the launcher is shown, force-stops every other launchable app (the launcher writes the package list to `Android/data/app.echoshow/files/closeapps`). The Show has about 1 GB RAM.

Optional noise suppression: the Show ships Android's WebRTC pre-processing library (`/vendor/lib/soundfx/libaudiopreprocessing.so`) but leaves it switched off. To let the voice assistant use it, back up `/vendor/etc/audio_effects.xml`, then (with `adb root && adb remount`) add `<library name="pre_processing" path="libaudiopreprocessing.so"/>` inside `<libraries>` and `<effect name="agc" library="pre_processing" uuid="aa8130e0-66fc-11e0-bad0-0002a5d5c51b"/>` and `<effect name="ns" library="pre_processing" uuid="c06c8400-8e06-11e0-9cb6-0002a5d5c51b"/>` inside `<effects>`, and reboot. It removes steady noise (fans, hum), not other people's voices. Do not run `dumpsys media.audio_flinger` on the Show: it crashes the audio driver and all sound stays dead until a reboot.

`device/install.sh` also stops the mute button from sleeping the screen: it changes `key 116   POWER` to `key 116   BUTTON_16` in `/system/usr/keylayout/Generic.kl` and keeps `Generic.kl.bak`. Any valid key name that does nothing works; an unknown name such as `F24` makes Android reject the whole file and the volume buttons stop working.

## License

This launcher is free software under the **GNU General Public License v3.0** (see [`LICENSE`](LICENSE)). The source of this app is this repository. If you pass a modified build to someone, give them its source under the same licence.

Copyright (C) 2026 GoboVR.
