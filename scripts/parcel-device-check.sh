#!/usr/bin/env bash
set -euo pipefail
app=org.handancampus.app.parcelpilot
mkdir -p evidence
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
adb install -r android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell svc wifi disable
adb shell svc data disable
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell am instrument -w -r -e class org.handancampus.app.life.ParcelDeviceTest "$app.test/androidx.test.runner.AndroidJUnitRunner" | tee evidence/device-result.txt
for state in empty settings imported; do
  if adb shell run-as "$app" ls "cache/parcel-test-$state.png" >/dev/null 2>&1; then
    adb exec-out run-as "$app" cat "cache/parcel-test-$state.png" >"evidence/$state.png"
  fi
done
grep -Eq 'OK \(1 test\)' evidence/device-result.txt
test -s evidence/imported.png

if [[ ${PARCEL_LIVE_RUYI:-0} == 1 ]]; then
  adb shell svc wifi enable
  adb shell svc data enable
  for attempt in $(seq 1 15); do
    if adb shell dumpsys connectivity | grep 'VALIDATED' >/dev/null; then break; fi
    sleep 1
  done
  adb shell am instrument -w -r -e liveRuyi true -e class org.handancampus.app.life.RuyiChallengeDeviceTest "$app.test/androidx.test.runner.AndroidJUnitRunner" | tee evidence/ruyi-challenge.txt
fi
