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

# Slow internet: send the emulator through a speed-limited proxy, then watch how the app copes.
python3 android/ci/slow_proxy.py & PROXY=$!
limit() { echo "$1" > limit; echo "== limit $1 kbps at $(date +%T)" >> $OUT/notes.txt; }
limit 0
adb shell am force-stop $PKG
adb shell settings put global http_proxy 10.0.2.2:8899; sleep 2
adb shell am start -W -n $PKG/.MainActivity; sleep 15
tune() { n=$(python3 -c "
import re,sys
ids=[]
for i in re.findall(r'tvg-id=\"([^\"@]*)', open('tv.m3u',encoding='utf-8').read()):
    if i not in ids: ids.append(i)
print(ids.index('$1')+1)"); echo "== $1 is $n" >> $OUT/notes.txt; for d in $(echo $n | grep -o .); do adb shell input keyevent KEYCODE_$d; sleep 0.4; done; sleep 3; }
key DPAD_CENTER; sleep 3
tune TED.us; sleep 12; key DPAD_RIGHT; sleep 1; shot 20-quality-fast; key BACK
key DPAD_CENTER; sleep 1; shot 21-ted-fast
limit 1500
sleep 25; shot 22-ted-slowed; sleep 25; key DPAD_CENTER; sleep 1; shot 23-ted-slowed-later
tune AlJazeera.qa; sleep 3; shot 24-slow-new-channel; sleep 14; key DPAD_CENTER; sleep 1; shot 25-slow-new-channel-later
key DPAD_RIGHT; sleep 1; shot 26-quality-slow; key BACK
tune BBCNews.uk; sleep 20; key DPAD_CENTER; sleep 1; shot 26b-slow-bbc
tune CartoonNetwork.us; sleep 4; shot 27-slow-heavy; sleep 25; shot 28-slow-heavy-later; sleep 30; shot 29-slow-heavy-much-later
limit 500; tune AlJazeera.qa; sleep 30; key DPAD_CENTER; sleep 1; shot 29b-very-slow
limit 0; sleep 25; key DPAD_CENTER; sleep 1; shot 30-fast-again
tune TED.us; sleep 8; adb shell cmd connectivity airplane-mode enable; sleep 60; shot 31-no-internet
adb shell cmd connectivity airplane-mode disable; sleep 35; shot 32-internet-back
key BACK; sleep 3; key MENU; sleep 2; shot 33-info
adb logcat -d -s AndroidRuntime:E ExoPlayerImplInternal:E ZedTV:V DefaultBandwidthMeter:V > $OUT/log.txt || true
adb shell dumpsys gfxinfo $PKG | head -40 > $OUT/gfx.txt || true
kill $PROXY
exit 0
