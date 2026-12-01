#!/usr/bin/env bash
set -euo pipefail
apk=${1:?path to APK}
adb shell getprop ro.product.cpu.abilist
adb install -r "$apk"
adb install -r tests/*-androidTest.apk
if ! adb shell am instrument -w me.paolino.spotifast.test/androidx.test.runner.AndroidJUnitRunner | tee instrumentation.txt ||
   ! grep -F 'OK (2 tests)' instrumentation.txt; then
    adb logcat -b crash -d
    exit 1
fi
