@echo off
rem Double-click on Windows to patch and sign an old Android game for the Echo Show.
rem It finds .apk files in this folder, lets you pick one, and applies that game's recipe.
rem The game is found by the SHA-256 of the file, so its name does not matter.
rem Needs Python 3 and the Android SDK build-tools (zipalign, apksigner) plus a JDK (keytool) on PATH.
setlocal EnableDelayedExpansion
title Echo Show game patcher
set "DIR=%~dp0"
if "%DIR:~-1%"=="\" set "DIR=%DIR:~0,-1%"
cd /d "%DIR%" || goto :fail
set "TOOLS=%DIR%\tools"
set "T=%DIR%\.patch-tmp"

rem --- the APK: dropped on this file, or pick from the list
set "APK="
if not "%~1"=="" set "APK=%~1"
if defined APK if not exist "%APK%" set "APK=%DIR%\%~1"
if defined APK if exist "%APK%" goto :haveapk
if not "%~1"=="" goto :noinput

set "COUNT=0"
echo APK files in %DIR%:
for %%F in ("%DIR%\*.apk") do (
  set /a COUNT+=1
  set "APK!COUNT!=%%~nxF"
  echo   !COUNT!^) %%~nxF
)
if %COUNT%==0 goto :noapk
set "N="
set /p "N=Choose a number: "
if not defined N goto :noinput
echo !N!| findstr /r "^[0-9][0-9]*$" >nul || goto :noinput
set "APK="
for %%A in ("!N!") do set "APK=!APK%%~A!"
if not defined APK goto :noinput
set "APK=%DIR%\%APK%"

:haveapk
for %%F in ("%APK%") do set "BASE=%%~nxF"

rem --- SHA-256 of the chosen file
if exist "%T%" rmdir /s /q "%T%"
mkdir "%T%" || goto :fail
certutil -hashfile "%APK%" SHA256 > "%T%\hash.txt" || goto :cleanupfail
set "GOT="
for /f "tokens=*" %%H in ('findstr /r "^[0-9a-fA-F][0-9a-fA-F]*$" "%T%\hash.txt"') do set "GOT=%%H"
set "GOT=%GOT: =%"

rem Original SHA-256 -> recipe. Keep in sync with the table in README.md.
set "RECIPE="
if /i "%GOT%"=="a3e6958ce2100966f4e207778e4cdbe72788214148c7f4bfd042ba365498deb3" set "RECIPE=flappybird"
if /i "%GOT%"=="84c1aef882c7439307bc452a647c5f2c898b5b34ac376042961741c619d08632" set "RECIPE=angrybirds"
if /i "%GOT%"=="d8669c60dcdaaae6200ae79d4eeacc2693078d7e22a089941af3fb9fcfe6b0d6" set "RECIPE=angrybirds-rio"
if /i "%GOT%"=="16c2aad0a1f6a665cfe7103b58529761a3103beafe7eff7047d78861dea5bd28" set "RECIPE=angrybirds-seasons"
if /i "%GOT%"=="c824a006f0e5631686152c5474119adc81b96b963dd36807afa45358ca9545ad" set "RECIPE=angrybirds-space"
if /i "%GOT%"=="b42cdda7e01f7d2a2afa69f6b8c4ac94188deeba8a058d814176b3ca5233614b" set "RECIPE=bad-piggies"
if /i "%GOT%"=="b542fd20cf1c87251b27502b3a8adc8ab5999fe36c5237d413f80375b5cac740" set "RECIPE=cut-the-rope"
if /i "%GOT%"=="c3382c5dee05b24d67af8622e99b61a67b1eaa8edd6b779ea8c4df1c7a6c383d" set "RECIPE=fruit-ninja"
if /i "%GOT%"=="9294d016754cf7a421bfc48984afba91ea7957a57e28a0f93b03de3ee7592c00" set "RECIPE=jetpack-joyride"
if not defined RECIPE goto :unknown

rem --- Python 3
set "PY="
where python >nul 2>&1
if not errorlevel 1 set "PY=python"
if defined PY goto :havepy
where py >nul 2>&1
if not errorlevel 1 set "PY=py -3"
if not defined PY goto :nopython
:havepy

rem --- Android SDK build-tools: on PATH, or in the usual SDK folders
where zipalign >nul 2>&1
if errorlevel 1 goto :findsdk
where apksigner >nul 2>&1
if not errorlevel 1 goto :toolsok
:findsdk
set "BT="
if defined ANDROID_HOME if exist "%ANDROID_HOME%\build-tools" call :findbt "%ANDROID_HOME%"
if not defined BT if defined ANDROID_SDK_ROOT if exist "%ANDROID_SDK_ROOT%\build-tools" call :findbt "%ANDROID_SDK_ROOT%"
if not defined BT if exist "%LOCALAPPDATA%\Android\Sdk\build-tools" call :findbt "%LOCALAPPDATA%\Android\Sdk"
if defined BT set "PATH=%BT%;%PATH%"
where zipalign >nul 2>&1 || goto :notools
where apksigner >nul 2>&1 || goto :notools
:toolsok

rem --- debug signing key (made on first run)
set "KS=%USERPROFILE%\.android\debug.keystore"
if exist "%KS%" goto :havekey
where keytool >nul 2>&1 || goto :nokeytool
keytool -genkeypair -keystore "%KS%" -storepass android -keypass android -alias androiddebugkey -dname "CN=Android Debug,O=Android,C=US" -keyalg RSA -keysize 2048 -validity 10000
if errorlevel 1 goto :fail
:havekey

set "OUT=%DIR%\%RECIPE%-patched.apk"
if exist "%OUT%" del "%OUT%"
echo Patching "%BASE%" (%RECIPE%) ...
if "%RECIPE%"=="flappybird" goto :r_flappybird
if "%RECIPE%"=="angrybirds" goto :r_angrybirds
if "%RECIPE%"=="cut-the-rope" goto :r_cuttherope

rem --- manifest-only games
%PY% "%TOOLS%\add_max_aspect.py" "%APK%" "%T%\1.apk" 2.4 || goto :cleanupfail
call :sign "%T%\1.apk" "%OUT%" || goto :cleanupfail
goto :done

:r_flappybird
%PY% "%TOOLS%\dexpatch.py" flappybird "%APK%" "%T%\1.apk" || goto :cleanupfail
%PY% "%TOOLS%\set_landscape.py" "%T%\1.apk" "%T%\2.apk" || goto :cleanupfail
%PY% "%TOOLS%\set_target_sdk.py" "%T%\2.apk" "%T%\3.apk" 26 || goto :cleanupfail
call :sign "%T%\3.apk" "%OUT%" || goto :cleanupfail
goto :done

:r_angrybirds
%PY% "%TOOLS%\dexpatch.py" angrybirds "%APK%" "%T%\1.apk" || goto :cleanupfail
%PY% "%TOOLS%\set_target_sdk.py" "%T%\1.apk" "%T%\2.apk" 26 || goto :cleanupfail
%PY% "%TOOLS%\add_max_aspect.py" "%T%\2.apk" "%T%\3.apk" 2.4 || goto :cleanupfail
call :sign "%T%\3.apk" "%OUT%" || goto :cleanupfail
goto :done

:r_cuttherope
%PY% "%TOOLS%\add_max_aspect.py" "%APK%" "%T%\1.apk" 2.4 || goto :cleanupfail
%PY% "%TOOLS%\set_landscape.py" "%T%\1.apk" "%T%\2.apk" || goto :cleanupfail
call :sign "%T%\2.apk" "%OUT%" || goto :cleanupfail

:done
if exist "%T%" rmdir /s /q "%T%"
echo.
echo Done: %OUT%
echo Uninstall the original game first ^(this wipes its saved data^), then install:
echo   adb install --no-incremental -g "%OUT%"
pause
exit /b 0

:sign
zipalign -f -p 4 "%~1" "%~2.aligned" || exit /b 1
apksigner sign --ks "%KS%" --ks-pass pass:android --key-pass pass:android --out "%~2" "%~2.aligned" || exit /b 1
del "%~2.aligned" "%~2.idsig" >nul 2>&1
exit /b 0

:findbt
for /f "delims=" %%V in ('dir /b /ad /on "%~1\build-tools"') do set "BT=%~1\build-tools\%%V"
exit /b

:noapk
echo.
echo No .apk files in %DIR%.
echo Put your downloaded APK files here and run this again.
pause
exit /b 1

:noinput
echo.
echo No valid choice.
pause
exit /b 1

:unknown
echo.
echo Not a known game APK: %BASE%
echo   SHA-256: %GOT%
echo It does not match any game in the table in README.md.
echo Download the right version from APKMirror ^(see README.md^) and try again.
goto :cleanupfail

:nopython
echo.
echo Python 3 was not found. Install Python 3 and run this again.
pause
exit /b 1

:notools
echo.
echo zipalign or apksigner was not found. Install the Android SDK build-tools and add them to PATH.
pause
exit /b 1

:nokeytool
echo.
echo keytool was not found. Install a JDK 17 and add it to PATH.
pause
exit /b 1

:cleanupfail
if exist "%T%" rmdir /s /q "%T%"
:fail
echo.
echo Something failed. Read the message above.
pause
exit /b 1
