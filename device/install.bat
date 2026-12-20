@echo off
rem Double-click on Windows to install Echo Show Launcher on the Echo (Show 5, 2nd gen, Android 11).
rem Turn on USB debugging and Rooted debugging on the Echo first.
rem It finds adb, picks the APK next to this file (or the one you drop on it),
rem installs it, sets the home app, and adds the root helpers when root is there.
setlocal
title Echo Show Launcher install
cd /d "%~dp0"

set "PKG=app.echoshow"
set "STAGE=/data/local/tmp/echoshow-install"
set "OUT=%TEMP%\echoshow-install.txt"

echo.
echo   Echo Show Launcher installer (Echo Show 5, 2nd gen, Android 11)
echo.
echo   BEFORE YOU CONTINUE, on the Echo:
echo     1. Open Settings ^> System ^> Developer options.
echo        ^(If Developer options is hidden: Settings ^> System ^> About^, tap Build number 7 times.^)
echo     2. Turn ON "USB debugging".
echo     3. Turn ON "Rooted debugging".
echo     4. Connect the Echo by USB ^(or on the computer run: adb connect ^<echo-ip^>:5555^).
echo     5. Allow the key on the Echo's screen when the question appears.
echo.
echo   This installs the app, makes it the home app, adds the 3 root helpers,
echo   then reboots the Echo. At the end it tells you to turn Rooted debugging off.
echo.
pause

rem --- the APK: dropped on this file, next to it, or the build output
set "APK=%~1"
if "%APK%"=="" if exist "%~dp0app-release.apk" set "APK=%~dp0app-release.apk"
if "%APK%"=="" if exist "%~dp0..\app\build\outputs\apk\release\app-release.apk" set "APK=%~dp0..\app\build\outputs\apk\release\app-release.apk"
if "%APK%"=="" goto :noapk
if not exist "%APK%" goto :noapk

rem --- adb: on PATH, or where the Android SDK usually puts it
where adb >nul 2>&1
if errorlevel 1 if exist "%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" set "PATH=%LOCALAPPDATA%\Android\Sdk\platform-tools;%PATH%"
where adb >nul 2>&1
if errorlevel 1 goto :noadb

adb get-state 2>nul | findstr /x "device" >nul
if errorlevel 1 goto :nodevice

echo.
echo == Installing %APK%
adb install -r "%APK%"
if errorlevel 1 goto :failed

echo.
echo == Microphone permission (voice assistant)
adb shell pm grant %PKG% android.permission.RECORD_AUDIO >nul 2>&1

echo.
echo == Home app: %PKG%
adb shell cmd package set-home-activity %PKG%/.MainActivity

echo.
echo == Root
set "USESU=0"
adb root > "%OUT%" 2>&1
findstr /c:"cannot run as root" "%OUT%" >nul
if errorlevel 1 (
  echo    adb root works ^(rooted debugging^).
  adb wait-for-device
  adb remount > "%OUT%" 2>&1
  type "%OUT%"
  findstr /i /c:"remount succeeded" "%OUT%" >nul
  if errorlevel 1 goto :noreMount
) else (
  adb shell "su -c 'id'" > "%OUT%" 2>&1
  findstr /c:"uid=0" "%OUT%" >nul
  if errorlevel 1 goto :noroot
  set "USESU=1"
  echo    adb root does not work on this build; using su ^(root manager^).
)

echo.
echo == Copying the helpers to the Echo
adb shell "rm -rf %STAGE%; mkdir -p %STAGE%" >nul 2>&1
adb push "%~dp0install-root.sh" "%STAGE%/install-root.sh" >nul
for %%h in (camcover powerctl closeapps) do (
  adb push "%~dp0%%h.sh" "%STAGE%/%%h.sh" >nul
  adb push "%~dp0%%h.rc" "%STAGE%/%%h.rc" >nul
)

echo.
echo == Installing the helpers (writes /system)
if "%USESU%"=="1" (
  adb shell "su -c 'sh %STAGE%/install-root.sh %STAGE%'"
) else (
  adb shell "sh %STAGE%/install-root.sh %STAGE%"
)
if errorlevel 1 goto :failed
adb shell "rm -rf %STAGE%" >nul 2>&1

echo.
echo == Turning root off and rebooting
if "%USESU%"=="0" adb unroot >nul 2>&1
adb reboot
del "%OUT%" >nul 2>&1
echo.
echo Done. The Echo is rebooting.
echo.
echo IMPORTANT: turn OFF Rooted debugging now.
echo   On the Echo: Settings ^> System ^> Developer options ^> Rooted debugging ^> OFF.
echo   Or on the computer: adb unroot
echo   Turn off USB debugging too when you are done.
pause
exit /b 0

:noapk
echo.
echo No APK found. Put app-release.apk next to this file, drop the APK on this file,
echo or build it first: gradlew assembleRelease
pause
exit /b 1

:noadb
echo.
echo adb was not found. Install the Android platform tools and add them to PATH.
pause
exit /b 1

:nodevice
echo.
echo No device. Connect the Echo by USB, or run: adb connect ^<echo-ip^>:5555
echo Allow the key on the Echo's screen, then run this file again.
pause
exit /b 1

:noroot
echo No root: Rooted debugging is off and su is not available.
echo Turn ON Rooted debugging in Developer options, then run this installer again.
echo The launcher is installed and set as home. The three helpers are not installed.
pause
exit /b 1

:noreMount
echo remount failed. Try: adb disable-verity, reboot the Echo, then run this script again.
pause
exit /b 1

:failed
echo.
echo Something failed. Read the message above.
pause
exit /b 1
