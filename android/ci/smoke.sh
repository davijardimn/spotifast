#!/usr/bin/env bash
set -euo pipefail
apk=${1:?path to APK}
adb shell getprop ro.product.cpu.abilist
adb install -r "$apk"
app=me.paolino.spotifast
adb shell am start -W -n "$app/.PlayerActivity"
for _ in {1..15}; do
    adb shell uiautomator dump /sdcard/spotifast.xml >/dev/null 2>&1 || true
    if adb shell cat /sdcard/spotifast.xml | grep -q 'Abrir áudio'; then
        adb shell pidof "$app"
        adb shell dumpsys activity services "$app" > service-state.txt
        grep PlaybackService service-state.txt
        adb install -r tests/*-androidTest.apk
        adb shell am instrument -w me.paolino.spotifast.test/androidx.test.runner.AndroidJUnitRunner | tee instrumentation.txt
        grep -F 'OK (1 test)' instrumentation.txt
        exit 0
    fi
    sleep 1
done
adb logcat -b crash -d
exit 1
