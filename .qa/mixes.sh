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
echo no | avdmanager create avd --name v2test --package "$IMAGE" -d pixel_4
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
find app/build/outputs -name '*.apk' -exec sha256sum {} + | tee out/apps.sha256
install_pair .
adb shell getprop ro.hardware | tee -a out/platform.txt
# The new AVD may still be delivering its initial launcher transition after install.
adb shell am start -W -S -n com.wallpaperhub/.MainActivity | tee out/cold-start.txt
sleep 5
adb shell dumpsys window windows | grep -E 'mCurrentFocus|mFocusedApp' >out/windows.txt || true
adb shell am force-stop com.wallpaperhub
adb shell am instrument -w -e class com.wallpaperhub.PublicFixture com.wallpaperhub.test/androidx.test.runner.AndroidJUnitRunner | tee out/fixture.log
grep -q 'OK (1 test)' out/fixture.log
for m in libraryToMix browseOnly copyAvailability crashRecoveryAndCoverage rollbackOnWriteFailure seekAndLargeMix; do
  adb shell input keyevent KEYCODE_WAKEUP
  adb shell wm dismiss-keyguard
  timeout 350s adb shell am instrument -w -e synthetic yes -e class "com.wallpaperhub.MixJourney#$m" com.wallpaperhub.test/androidx.test.runner.AndroidJUnitRunner | tee "out/$m.txt" || echo "$m timed out" >>out/fail.txt
  grep -q 'OK (1 test)' "out/$m.txt" || echo "$m failed" >>out/fail.txt
  adb shell dumpsys window windows | grep -E "mCurrentFocus|mFocusedApp" >>out/windows.txt || true
  adb shell am force-stop com.wallpaperhub
  adb pull /sdcard/Android/media/com.wallpaperhub/qa/. out >/dev/null 2>&1 || true
done
adb pull /sdcard/Android/media/com.wallpaperhub/qa/. out || echo 'screens missing' >>out/fail.txt
adb logcat -b crash -d >out/crash.log
adb logcat -d -s WPH_UI WPH_TRACE AndroidRuntime >out/trace.log
if test -e out/controls.txt;then cat out/controls.txt;fi
find out -name '*.png' -exec sha256sum {} + > out/frames.sha256
python3 - <<'PY'
from PIL import Image
from pathlib import Path
import math
shots=sorted(Path("out").glob("*.png"))
if shots:
    sheet=Image.new('RGB',(5*205,math.ceil(len(shots)/5)*430),'#d8d9da')
    for i,p in enumerate(shots):
        im=Image.open(p).convert("RGB")
        im.thumbnail((200,425))
        sheet.paste(im,(i%5*205,i//5*430))
    sheet.save("out/sheet.jpg",quality=95)
PY
test ! -s out/fail.txt
test "$(find out -name '*.png' -size +1k | wc -l)" -ge 25
test "$(grep -c '^snapshot:' out/controls.txt)" -eq 8
if grep -E 'Process: com.wallpaperhub|>>> com.wallpaperhub' out/crash.log;then exit 72;fi
