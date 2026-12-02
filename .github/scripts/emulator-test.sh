#!/usr/bin/env bash
# Installs the APK on the running emulator, starts it and runs the WebView test.
set -x
mkdir -p shots
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
{ echo "Android $(adb shell getprop ro.build.version.release)"; adb shell dumpsys package com.google.android.webview | grep -m1 versionName; adb shell wm size; } > shots/device.txt
adb logcat -c
adb shell am start -W -n eu.saier.mobile.concept/.MainActivity
sleep 8
timeout 900 node .github/scripts/webview-test.js
R=$?
timeout 60 adb logcat -d > shots/logcat.txt || echo "logcat not available (emulator gone?)" >> shots/results.txt
if grep -q "FATAL EXCEPTION" shots/logcat.txt; then echo "APP CRASHED (see logcat.txt)" | tee -a shots/results.txt; R=1; fi
cat shots/results.txt
exit $R
