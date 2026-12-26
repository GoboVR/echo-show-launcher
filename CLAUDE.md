# Setting up Echo Show Launcher with Claude Code

This file is for an AI coding assistant (Claude Code) that is asked to set this project up for a person. Follow it as an interview plus an inspection: ask, look at what already exists, then act. Don't assume anything about the person's home; every value (URLs, entity names, calendars) comes from them or from their own Home Assistant.

## Ground rules
- Ask before anything outward-facing or hard to undo: flashing or unlocking the device, installing an app, changing the default home app, enabling root debugging, sending data anywhere.
- Treat tokens as secrets. Never print a Home Assistant token, put it in a command line, a log, a commit or a file in this repo. Read it from where the person keeps it, or have them paste it into the setup page themselves.
- Never write personal details (emails, names, IPs, entity or light names, calendars, team names) into this repo. Configuration lives only on the device.
- Builds are heavy: prefer a normal desktop or laptop, and run them in the background with output sent to a log file.

## 1. Interview (ask these, one short group at a time)
1. **Device**: Is it an Echo Show 5 (2nd gen, codename `cronos`)? Is it already unlocked and running LineageOS 18.1 (Android 11)? If not, stop: unlocking and flashing are outside this repo and can brick the device. Point them to the community guides and a verified backup first.
2. **Computer**: Which machine will build (needs JDK 17, Android SDK platform 35, USB or network `adb` access to the Echo)?
3. **Home Assistant**: Do you use it? What is its address? Do you want the Scores, Calendar and Controls pages and voice? Which long-lived access token will be used (a dedicated one for the Echo is better)?
4. **Voice assistant**: Wanted? Which wake word (Hey Jarvis, Okay Nabu, Alexa, Hey Mycroft)? The Echo becomes an ESPHome device in Home Assistant, which they must add under Settings, Devices (and choose the pipeline there). Remind them that the hardware mic switch always disables it.
5. **Music**: Do you use Music Assistant? Should the Echo appear as a Sendspin speaker, and with what name?
6. **Extras**: Aerial video background (uses a lot of data; unlimited Wi-Fi only)? Weather units and location? Apps to hide? The optional root helpers (camera cover as screen switch, closing other apps)?

## 2. Inspect what already exists (read-only first)
- `adb devices`: is the Echo listed and authorized? `adb shell getprop ro.product.device ro.build.version.release ro.product.cpu.abi` should say `cronos`, `11`, `armeabi-v7a`.
- `adb shell pm list packages app.echoshow`: is the launcher already installed? `adb shell cmd package resolve-activity -a android.intent.action.MAIN -c android.intent.category.HOME` shows the current home app.
- If the app is installed, its setup page is at `http://<echo-ip>:8929` (the code is in the long-press dialog on the clock screen). `GET /status` shows timers and alarms without a code.
- Home Assistant: with the person's token, `GET <ha-url>/api/` (should answer `API running`) and `GET /api/states` to list lights, switches, scenes, scripts, calendars (`calendar.*`) and team sensors. Summarize them back to the person and let them choose; don't pick for them.
- Check free memory on the Echo (`adb shell dumpsys meminfo`) before enabling the voice assistant: it adds roughly 50 MB.

## 3. Build and install
```
echo "sdk.dir=/path/to/Android/Sdk" > local.properties
./gradlew assembleRelease            # log to a file, run in the background
bash device/install.sh               # installs, sets home, adds the root helpers with adb root or su
```
`device/install.sh` needs root only for the helpers: it tries `adb root` and falls back to `su` (Magisk, KernelSU, APatch), which also needs `/system` to be writable. The parts it skips by hand:
```
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell pm grant app.echoshow android.permission.RECORD_AUDIO     # only if voice is wanted
adb shell cmd package set-home-activity app.echoshow/.MainActivity  # only after the person agrees
```
The release APK is signed with the debug key (sideloading only). If the build fails with missing classes at runtime after minification, check `app/proguard-rules.pro` (ONNX Runtime, Ktor and the Sendspin classes must be kept).

## 4. Configure
Open the setup page (or use the API with the header `X-Setup-Code: <code>`): `GET/POST /api/config`, `POST /api/ha` (url + token, tested before saving), `GET /api/ha/entities`, `GET /api/apps`, `POST /api/assist` (start listening now), `GET /api/miclevel` (microphone test), `GET /api/presence` (BLE phone presence scan status). Walk the person through: Home Assistant, pages, Controls tiles, calendars, weather, voice and music, hidden apps. The long-press dialog on the Echo shows the address and code. A new pairing code can be generated with `POST /api/newcode`.

## 5. Verify, then report
- Clock screen shows; swipe through the enabled pages.
- Timer: `GET /timer?seconds=60`, then `GET /stop` if it rings.
- Controls tile toggles the right device; calendar shows events; scores appear if team sensors exist.
- Music Assistant lists the Echo as a player and the now-playing card appears on the clock screen while it plays.
- Voice: the Echo must be added in Home Assistant (ESPHome discovery, mDNS `_esphomelib._tcp`). Say the wake word and a short command; confirm the spoken answer plays. If it never triggers, raise Microphone gain or Sensitivity and read `adb logcat -s VoiceSatellite` (it logs the best wake-word score every few seconds).
- Volume buttons: if they do nothing, run `adb shell dumpsys input | grep KeyLayoutFile`; an empty value means `/system/usr/keylayout/Generic.kl` failed to parse (use only valid key names, never `F24`).
- Report plainly what works, what you could not test, and anything the person must still do (for example turning root debugging back off if it was enabled).

## Tips for the setup session
- When changing settings through `/api/config`, the GET reply is `{config, ha, pages}`: send back only the `config` part, never the whole reply (that once wiped a person's tiles and calendars). Read the current config first and change only what was asked.
- For network adb: with USB once, `adb tcpip 5555` and `adb shell setprop persist.adb.tcp.port 5555`; ask before enabling it and before authorizing any key.

## Voice gotchas (learned the hard way)
- The `VoiceAssistantRequest` (ESPHome message 90) must include `audio_settings` with `volume_multiplier = 1.0`. Left unset, Home Assistant 2026.12 reads 0.0 (digital silence) and the speech-to-text answers "You" to everything. The wake word still works, so it looks like a mic problem; it isn't.
- Test voice without anyone speaking: have Home Assistant play a text-to-speech phrase through the Echo's media player ("Hey Jarvis, what time is it?"), then read the run with `assist_pipeline/pipeline_debug/list|get` over the WebSocket. Never record or listen to a person's voice while debugging.
- `adb logcat -s VoiceSatellite` shows the wake score every few seconds and a per-turn line (`turn audio: ...`), numbers only.
- To cancel a running Assist turn on the Home Assistant side, send `VoiceAssistantRequest` (message 90) with `start=false` (an empty payload). Sending only `VoiceAssistantAudio` with `end=true` (message 106) tells Home Assistant the request is complete and it will run it. The app's `cancel()` sends the abort.
- The Echo buffers microphone audio until the endpointer hears at least 240 ms of speech; short taps/noise and silence are aborted with `start=false` and never sent as audio.
- A saved Microphone gain keeps its value after an update; change it on the setup page.

## Things that are not obvious
- Hardware: 32-bit ARM, about 1 GB RAM, 960x480. Keep memory in mind; don't add heavy libraries.
- Everything stays on the LAN: the HTTP server on port 8929 and Sendspin on 8928 have no internet exposure and must never be forwarded.
- The old `/timer`, `/alarm`, `/status`, `/stop` routes need no code; `/api/*` routes do.
- Voice-assistant timers depend on the person's Home Assistant automations firing the `echoshow_timer` event (see README); don't promise they work until tested.
