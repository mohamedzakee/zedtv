#!/bin/bash
# Drives ZED.TV on an Android TV emulator with remote-control keys and saves screenshots.
set -x
OUT=screens; mkdir -p $OUT
PKG=com.zakee.zedtv
key() { for k in "$@"; do adb shell input keyevent "$k"; sleep 0.7; done; }
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }
adb shell settings put global window_animation_scale 1
adb logcat -c || true
adb install -r "$1"
adb shell am start -W -n $PKG/.MainActivity
sleep 8;  shot 01-home-early
sleep 22; shot 02-home
key DPAD_UP; sleep 1; shot 02b-update-button; key DPAD_DOWN
key DPAD_RIGHT DPAD_RIGHT; sleep 9; shot 03-home-moved
key DPAD_DOWN; sleep 9; shot 04-second-row
key DPAD_DOWN DPAD_DOWN; sleep 9; shot 05-row-sri-lanka
key DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN; sleep 9; shot 06-last-row
key DPAD_CENTER; sleep 2; shot 07-player-tuning
sleep 9; key DPAD_CENTER; sleep 1; shot 08-player-info
sleep 7; shot 09-player-clean
key DPAD_LEFT; sleep 2; shot 10-player-list
key DPAD_RIGHT; sleep 1; key KEYCODE_4 KEYCODE_7; shot 11-player-number; sleep 5; shot 12-player-switched; adb shell input keyevent DPAD_DOWN; sleep 0.3; shot 12a-tuning; sleep 9; shot 12aa-guide
sleep 4; key KEYCODE_2 KEYCODE_5; sleep 24; shot 12b-player-not-working
key BACK; sleep 3; shot 13-home-return
key MENU; sleep 2; shot 14-info
adb logcat -d -s AndroidRuntime:E ExoPlayerImplInternal:E ZedTV:V > $OUT/log.txt || true
adb shell dumpsys gfxinfo $PKG | head -40 > $OUT/gfx.txt || true
exit 0
