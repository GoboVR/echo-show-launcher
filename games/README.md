# Games for the Echo Show

Old Android games work well on the Echo Show 5 (landscape touch screen, 32-bit ARM). This repo does **not** contain any game files or patched APKs: they belong to their owners. This folder only holds notes and, where a game needs one, a patch recipe that you apply to **your own copy** of the APK.

## Where to get the APKs

[APKMirror](https://www.apkmirror.com) is a good spot. It hosts original, signature-verified APKs and lists every old version. Pick a plain `APK` (not a bundle) for **armeabi-v7a** (or armeabi), and an old version: games from about 2012-2015 are the best fit for this 32-bit device and its roughly 1 GB of RAM.

Check the file you downloaded against the SHA-256 below before patching or installing, so you know it is the same file the recipe was made for.

## Known-good APKs (SHA-256)

| Game | Version | File | SHA-256 |
|---|---|---|---|
| Flappy Bird | 1.3 | `com.dotgears.flappybird-1.3-4-minAPI8.apk` | `a3e6958ce2100966f4e207778e4cdbe72788214148c7f4bfd042ba365498deb3` |
| Angry Birds | 4.2.0 | `com.rovio.angrybirds_4.2.0-4200_minAPI9(armeabi_armeabi-v7a_x86)(nodpi)_apkmirror.com.apk` | `84c1aef882c7439307bc452a647c5f2c898b5b34ac376042961741c619d08632` |
| Angry Birds Rio | 1.8.0 | `com.rovio.angrybirdsrio_1.8.0-1800_minAPI9(armeabi,armeabi-v7a,x86)(nodpi)_apkmirror.com.apk` | `d8669c60dcdaaae6200ae79d4eeacc2693078d7e22a089941af3fb9fcfe6b0d6` |
| Angry Birds Seasons | 3.2.0 | `com.rovio.angrybirdsseasons_3.2.0-3200_minAPI8(armeabi,armeabi-v7a,x86)(nodpi)_apkmirror.com.apk` | `16c2aad0a1f6a665cfe7103b58529761a3103beafe7eff7047d78861dea5bd28` |
| Angry Birds Space | 1.3.2 | `com.rovio.angrybirdsspace.ads_1.3.2-1320_minAPI8(armeabi,armeabi-v7a,x86)(nodpi)_apkmirror.com.apk` | `c824a006f0e5631686152c5474119adc81b96b963dd36807afa45358ca9545ad` |
| Bad Piggies | 1.6.0 | `com.rovio.BadPiggies_1.6.0-1602_minAPI9(armeabi-v7a,x86)(nodpi)_apkmirror.com.apk` | `b42cdda7e01f7d2a2afa69f6b8c4ac94188deeba8a058d814176b3ca5233614b` |
| Cut the Rope (ads build `com.zeptolab.ctr.ads`) | 2.2.1 | `com.zeptolab.ctr.ads_2.2.1-20_minAPI4(armeabi,x86)(nodpi)_apkmirror.com.apk` | `b542fd20cf1c87251b27502b3a8adc8ab5999fe36c5237d413f80375b5cac740` |
| Fruit Ninja | 1.9.5 | `com.halfbrick.fruitninja_1.9.5-109005_minAPI10(armeabi,armeabi-v7a,x86)(nodpi)_apkmirror.com.apk` | `c3382c5dee05b24d67af8622e99b61a67b1eaa8edd6b779ea8c4df1c7a6c383d` |
| Jetpack Joyride | 1.3.5 | `com.halfbrick.jetpackjoyride_1.3.5-1360_minAPI8(armeabi)(nodpi)_apkmirror.com.apk` | `9294d016754cf7a421bfc48984afba91ea7957a57e28a0f93b03de3ee7592c00` |

Check with `sha256sum <file>`. Hashes are of the original, unpatched downloads.

## Patches

### Easy way: `patch-game.sh` (Linux, macOS) and `patch-game.bat` (Windows)

Put your downloaded APKs in this `games/` folder, then double-click (or run) the script:
- `patch-game.sh` - on Linux/macOS run `./patch-game.sh`; with no argument it lists the APKs in this folder and you type the number of the one you want. You can also give a name: `./patch-game.sh <file.apk>`.
- `patch-game.bat` - on Windows double-click it; it lists the APKs in this folder and you type the number. You can also drop an APK on it.

The script finds the game by the **SHA-256** of the chosen file, so the file name does not matter: a renamed or differently named copy of a listed APK works, and a different version is refused. The hash must match one in the table above. The script runs the same commands as the recipes below, signs the result, and writes `<game>-patched.apk` in this folder (for example `angrybirds-patched.apk`). It needs Python 3, the Android SDK build-tools (`zipalign`, `apksigner`) and a JDK (`keytool`) on PATH; if `zipalign` and `apksigner` are not on PATH, it looks in the usual Android SDK folders. The patched file is signed with the debug key, so uninstall the original first (this wipes the game's saved data).

### By hand

Tools are in [`tools/`](tools) (Python 3 plus the Android SDK build-tools `zipalign` and `apksigner`). They only change the manifest or a few bytes of `classes.dex`, and each dex patch refuses to run unless the input APK has the SHA-256 listed above. Every recipe ends by signing with the debug key, so **uninstall the original first** (this wipes the game's saved data), then install with `adb install --no-incremental -g game.apk`.

| Tool | What it does |
|---|---|
| `add_max_aspect.py in out 2.4` | Adds `android.max_aspect = 2.4` to the manifest. Without it Android letterboxes old games to about 16:9, leaving black bars at the sides of the Echo's 960x480 screen. |
| `set_target_sdk.py in out 26` | Raises `targetSdkVersion`. Removes the "built for an older version of Android" popup. |
| `set_landscape.py in out` | Forces every activity to landscape in the manifest. |
| `dexpatch.py flappybird or angrybirds in out` | The two game-specific code patches described below. |
| `sign.sh in out` | zipalign and sign with the debug key. |

### Full width (manifest only): Angry Birds Rio, Seasons, Space, Fruit Ninja 1.9.5, Jetpack Joyride 1.3.5, Bad Piggies 1.6.0

```
python3 tools/add_max_aspect.py original.apk step.apk 2.4
tools/sign.sh step.apk game.apk
```
Bad Piggies still shows bars: the game draws its own frame inside the screen, so the manifest change does not help.

### Angry Birds 4.2.0 (`com.rovio.angrybirds_4.2.0-4200_minAPI9(armeabi_armeabi-v7a_x86)(nodpi)_apkmirror.com.apk`)

```
python3 tools/dexpatch.py angrybirds "com.rovio.angrybirds_4.2.0-4200_minAPI9(armeabi_armeabi-v7a_x86)(nodpi)_apkmirror.com.apk" a1.apk
python3 tools/set_target_sdk.py a1.apk a2.apk 26
python3 tools/add_max_aspect.py a2.apk a3.apk 2.4
tools/sign.sh a3.apk angrybirds.apk
```
Why: raising the target version to 26 is what lets the aspect setting apply, but then Android rejects the game's Google Play billing `bindService` call and the game crashes on start (the Echo has no Play Store). `dexpatch.py` replaces that call with nops and makes the "billing available" result false.

### Flappy Bird 1.3

```
python3 tools/dexpatch.py flappybird original.apk f1.apk
python3 tools/set_landscape.py f1.apk f2.apk
python3 tools/set_target_sdk.py f2.apk f3.apk 26
tools/sign.sh f3.apk flappybird.apk
```
Why: the game is built on AndEngine, which calls `setRequestedOrientation` in six places at start-up and forces portrait whatever the manifest says, so those six calls are replaced by nops. The game's scaling is "crop" (fills the width and cuts off the top and bottom), so one comparison is flipped to make it fit instead. It is a portrait game, so on the wide screen it is a narrow column in the middle with black bars.

### Cut the Rope 2.2.1

```
python3 tools/add_max_aspect.py original.apk c1.apk 2.4
python3 tools/set_landscape.py c1.apk c2.apk
tools/sign.sh c2.apk cuttherope.apk
```
It is a portrait game, so forcing landscape works but **some menus are stretched** (the game scales its screens to the new shape). Gameplay is fine.

## Tried and not used

- **Jetpack Joyride 1.7.1:** launches, then shows a forced "download the latest version" screen. Use 1.3.5.
- **Fruit Ninja 2.1.2 (and the Free build):** needs a separate data file normally supplied by Google Play. Use Classic 1.9.5.
- **System "force resizable" setting:** no effect on this ROM.

## Verified

Rebuilt from the original APKs listed above, the Flappy Bird and Angry Birds patches give a `classes.dex` and `AndroidManifest.xml` byte-identical to the ones running on the Echo. The manifest-only patches give an identical manifest (Bad Piggies and Cut the Rope match when read back with `aapt2`). I have only checked that the games start and how wide they draw, not played them through.

Do not commit APKs, patched APKs or unpacked game files.
