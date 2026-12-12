set -euo pipefail
mkdir -p out
echo "public test runner $GITHUB_SHA" | tee out/platform.txt
if ! test -e /dev/kvm; then echo KVM-unavailable; exit 23; fi
sudo setfacl -m "u:$USER:rw" /dev/kvm
export PATH=$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$PATH
export ANDROID_USER_HOME="$HOME/.android"
export ANDROID_EMULATOR_HOME="$ANDROID_USER_HOME"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
mkdir -p "$ANDROID_AVD_HOME"
IMAGE="system-images;android-$API;google_apis;x86_64"
sdkmanager "$IMAGE" "emulator" "platform-tools"
echo no | avdmanager create avd --name v2test --package "$IMAGE" -d pixel_6
if ! test -f "$ANDROID_AVD_HOME/v2test.ini"; then
  ini="$(find "$HOME" -name v2test.ini -print -quit)"
  test -n "$ini" || { avdmanager list avd; exit 41; }
  export ANDROID_AVD_HOME="$(dirname "$ini")"
fi
avdmanager list avd
emulator -list-avds
# Dedicated disposable profile, not a change to user or Android display settings.
cfg="$ANDROID_AVD_HOME/v2test.avd/config.ini"
sed -i -E '/^(hw.lcd.(density|width|height)|skin.(path|name|dynamic)) *=/d' "$cfg"
printf '\nhw.lcd.density=320\nhw.lcd.width=720\nhw.lcd.height=1280\nskin.dynamic=yes\nskin.name=720x1280\nskin.path=720x1280\n' >> "$cfg"
emulator -avd v2test -no-window -no-audio -no-snapshot -no-boot-anim -gpu swiftshader_indirect -skin 720x1280 -dpi-device 320 -cores 2 -memory 3072 -camera-back none -camera-front none >out/boot.log 2>&1 &
pid=$!
trap 'adb emu kill || true' EXIT
sleep 8
kill -0 "$pid" || { tail -50 out/boot.log; exit 43; }
timeout 240s adb wait-for-device
timeout 240s bash -c 'until [[ "$(adb shell getprop sys.boot_completed | tr -d "\r")" = "1" ]]; do sleep 2; done'
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell getprop ro.build.fingerprint | tee -a out/platform.txt
adb shell wm size | tee -a out/platform.txt
adb shell wm density | tee -a out/platform.txt
grep "720x1280" out/platform.txt && grep "320" out/platform.txt || exit 62
install_pair() {
  adb install -r "$1"/app/build/outputs/apk/debug/app-debug.apk
  adb install -r "$1"/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
  adb shell dumpsys package com.wallpaperhub | grep -E 'version(Name|Code)' | head
}
find app/build/outputs -name '*.apk' -exec sha256sum {} + | tee out/apps.sha256
install_pair .
adb shell getprop ro.hardware | tee -a out/platform.txt
adb shell am start -W -S -n com.wallpaperhub/.MainActivity | tee out/launch.txt
sleep 5
adb exec-out screencap -p > out/empty.png
adb shell am force-stop com.wallpaperhub
adb shell am instrument -w -e class com.wallpaperhub.PublicFixture com.wallpaperhub.test/androidx.test.runner.AndroidJUnitRunner | tee out/fixture.log
grep -q 'OK (1 test)' out/fixture.log
for method in liveControls pages configurations; do
  timeout 350s adb shell am instrument -w -e synthetic yes -e class "com.wallpaperhub.UiJourney#$method" com.wallpaperhub.test/androidx.test.runner.AndroidJUnitRunner | tee "out/$method.log" || echo "$method timeout" >>out/fail.txt
  grep -q 'OK (1 test)' "out/$method.log" || echo "$method failed" >>out/fail.txt
  adb shell am force-stop com.wallpaperhub
  adb pull /sdcard/Android/media/com.wallpaperhub/qa/. out >/dev/null 2>&1 || true
done
adb pull /sdcard/Android/media/com.wallpaperhub/qa/. out || echo "screens not exported" >>out/fail.txt
adb logcat -b crash -d > out/crash.log
adb logcat -d -s WPH_UI WPH_TRACE AndroidRuntime > out/trace.txt
grep 'WPH_UI' out/trace.txt | tail -65 || true
find out -name '*.png' -exec sha256sum {} + > out/frames.sha256
test ! -s out/fail.txt

for tag in 01 05 06 07 10 11 12 14 15 16 17 20 24 25 26 27 28 29 30 31 32 41 42 43 45 46 47;do
 test -n "$(find out -name "$tag*.png" -size +1k -print -quit)" || exit 71
done
test "$(find out -name '*.png' -size +1k | wc -l)" -ge 44
test "$(grep -c '^occurrences' out/controls.txt)" -eq 5
if grep -E 'Process: com.wallpaperhub|>>> com.wallpaperhub' out/crash.log;then exit 72;fi
