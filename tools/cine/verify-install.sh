#!/usr/bin/env bash
# Isolated GitHub-hosted emulator only. No connected phone, credentials, or personal media.
set -euo pipefail
: "${RUNNER_TEMP:?}"
: "${ANDROID_HOME:?}"
: "${GITHUB_STEP_SUMMARY:?}"
test "${GITHUB_ACTIONS:-}" = true
apk=$1
original="$RUNNER_TEMP/Photon-1.29.5.apk"
sdk="$ANDROID_HOME/cmdline-tools/latest/bin"
tools="$ANDROID_HOME/build-tools/36.0.0"
image='system-images;android-35;google_apis;x86_64'
stock=com.hinnka.mycamera
cine=com.hinnka.mycamera.cine
adb=("$ANDROID_HOME/platform-tools/adb" -s emulator-5554)
curl --fail --silent --show-error --location --retry 3 --output "$original" \
  'https://github.com/bjzhou/PhotonCamera/releases/download/1.29.5/app-default-release.apk'
echo '7344b71dd19c29723a2fc9720ef9ee2c8c22e2afad3c961bf6cb60c92e10c0eb  '"$original" | sha256sum -c -
"$tools/apksigner" verify "$original"
"$tools/apksigner" verify "$apk"
"$tools/aapt" dump badging "$original" > "$RUNNER_TEMP/stock-info"
grep -F "package: name='$stock'" "$RUNNER_TEMP/stock-info"
"$tools/aapt" dump badging "$apk" > "$RUNNER_TEMP/cine-info"
grep -F "package: name='$cine'" "$RUNNER_TEMP/cine-info"
"$sdk/sdkmanager" --sdk_root="$ANDROID_HOME" --install "$image" 'platform-tools' 'emulator'
echo no | "$sdk/avdmanager" create avd -n cine35 -k "$image" --device pixel_5 --force
if [[ ! -w /dev/kvm ]]; then
  sudo chgrp "$(id -gn)" /dev/kvm
  sudo chmod g+rw /dev/kvm
fi
"$ANDROID_HOME/emulator/emulator" -avd cine35 -port 5554 -no-window -no-boot-anim \
  -no-snapshot -no-audio -gpu swiftshader -accel on -camera-back virtualscene \
  -memory 3072 -cores 2 > "$RUNNER_TEMP/emulator.log" 2>&1 &
emu=$!
cleanup() {
  result=$?
  if ((result)); then
    tail -50 "$RUNNER_TEMP/emulator.log"
    timeout 10 "${adb[@]}" logcat -b crash -d -t 60 || true
  fi
  timeout 10 "${adb[@]}" emu kill || kill "$emu" || true
}
trap cleanup EXIT
timeout 150 "${adb[@]}" wait-for-device
for attempt in {1..100}; do
  if [[ "$("${adb[@]}" shell getprop sys.boot_completed | tr -d '\r')" == 1 ]]; then break; fi
  kill -0 "$emu"
  sleep 2
done
test "$("${adb[@]}" shell getprop sys.boot_completed | tr -d '\r')" = 1
"${adb[@]}" shell getprop ro.product.cpu.abilist
"${adb[@]}" shell input keyevent KEYCODE_WAKEUP
"${adb[@]}" shell wm dismiss-keyguard
"${adb[@]}" install --no-incremental "$original"
"${adb[@]}" install --no-incremental "$apk"
for id in "$stock" "$cine"; do
  "${adb[@]}" shell pm path "$id" | grep -F 'package:'
done
echo 'Installed the official default 1.29.5 APK and the separate Cine APK together on Android 15.' >> "$GITHUB_STEP_SUMMARY"
"${adb[@]}" shell cmd package query-activities --brief -a android.intent.action.VIEW \
  -d content://local/test.cube -t application/x-cube > "$RUNNER_TEMP/cube-handlers"
cat "$RUNNER_TEMP/cube-handlers"
grep -F "$cine/" "$RUNNER_TEMP/cube-handlers"
grep -F "$stock/" "$RUNNER_TEMP/cube-handlers"
echo 'Both applications resolve .cube VIEW intents.' >> "$GITHUB_STEP_SUMMARY"
"${adb[@]}" shell am start -W -n "$cine/$stock.MainActivity" | tee "$RUNNER_TEMP/launch"
grep -F 'Status: ok' "$RUNNER_TEMP/launch"
sleep 8
"${adb[@]}" shell pidof "$cine"
echo 'Cine launcher started and the process remained alive for eight seconds.' >> "$GITHUB_STEP_SUMMARY"
