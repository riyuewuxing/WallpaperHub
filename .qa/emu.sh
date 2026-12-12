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
IMAGE="system-images;android-35;google_apis;x86_64"
sdkmanager "$IMAGE" "emulator" "platform-tools"
echo no | avdmanager create avd --name v2test --package "$IMAGE" -d pixel_6
if ! test -f "$ANDROID_AVD_HOME/v2test.ini"; then
  ini="$(find "$HOME" -name v2test.ini -print -quit)"
  test -n "$ini" || { avdmanager list avd; exit 41; }
  export ANDROID_AVD_HOME="$(dirname "$ini")"
fi
avdmanager list avd
emulator -list-avds
emulator -avd v2test -no-window -no-audio -no-snapshot -no-boot-anim -gpu swiftshader_indirect -cores 2 -memory 3072 -camera-back none -camera-front none >out/boot.log 2>&1 &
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
install_pair() {
  adb install -r "$1"/app/build/outputs/apk/debug/app-debug.apk
  adb install -r "$1"/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
  adb shell dumpsys package com.wallpaperhub | grep -E 'version(Name|Code)' | head
}
install_pair _old
adb shell am instrument -w -e class com.wallpaperhub.PublicFixture com.wallpaperhub.test/androidx.test.runner.AndroidJUnitRunner | tee out/fixture.log
grep -q 'OK (1 test)' out/fixture.log
python3 .qa/compare.py old
adb shell am force-stop com.wallpaperhub
install_pair .
exercise() {
  timeout 120s adb shell am instrument -w -e synthetic yes -e class "com.wallpaperhub.V2DeviceContract#$1" com.wallpaperhub.test/androidx.test.runner.AndroidJUnitRunner | tee "out/$1.log" || echo "timeout: $1" >> out/failures.txt
  grep -q 'OK (1 test)' "out/$1.log" || echo "test failed: $1" >> out/failures.txt
  adb shell am force-stop com.wallpaperhub
}
exercise inspectUpgrade
python3 .qa/compare.py candidate
exercise weightedMixedPlan
exercise afterProcessRestart
adb shell am start -W -S -n com.wallpaperhub/.MainActivity
sleep 4
adb exec-out screencap -p >out/restart.png
adb logcat -d -s WPH_TRACE >out/order.log
adb shell am force-stop com.wallpaperhub
adb logcat -b crash -d > out/crash.log
adb shell dumpsys meminfo com.wallpaperhub >out/mem.txt || true
adb install -r app/build/outputs/apk/benchmark/app-benchmark.apk
adb install -r "$(find benchmark/build/outputs -name '*.apk' | head -1)"
adb shell pm list instrumentation | tee out/instrument.txt
timeout 1020s adb shell am instrument -w -e androidx.benchmark.suppressErrors EMULATOR com.wallpaperhub.benchmark/androidx.test.runner.AndroidJUnitRunner | tee out/bench.txt || echo "benchmark failed or timed out" >> out/failures.txt
adb pull /sdcard/Android/media/com.wallpaperhub.benchmark/ out/benchmark >/dev/null 2>&1 || true
grep -q 'OK (2 tests)' out/bench.txt || echo 'benchmark failed' >> out/failures.txt
test ! -s out/failures.txt
