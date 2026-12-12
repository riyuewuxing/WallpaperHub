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
adb shell am start -W -S -n com.wallpaperhub/.MainActivity | tee out/launch.txt
sleep 5
adb exec-out screencap -p > out/empty.png
adb shell am force-stop com.wallpaperhub
adb shell am instrument -w -e synthetic yes -e class com.wallpaperhub.CloudProbe com.wallpaperhub.test/androidx.test.runner.AndroidJUnitRunner | tee out/realProbe.log
adb logcat -d -s WPH_TRACE WPH_QA > out/trace.txt
grep -E 'WPH_QA|frame_progress|player_error' out/trace.txt | tail -210
adb logcat -b crash -d > out/crash.log
grep -q 'OK (2 tests)' out/realProbe.log || echo 'instrumentation failed' > out/fail.txt
adb shell am instrument -w -e class com.wallpaperhub.PublicFixture com.wallpaperhub.test/androidx.test.runner.AndroidJUnitRunner | tee out/fixture.log
grep -q 'OK (1 test)' out/fixture.log
timeout 360s python3 .qa/inspect.py
find out -name '*.png' -exec sha256sum {} + > out/frames.sha256
python3 - <<'PY'
import glob
import struct
import hashlib
from PIL import Image
def test(f):
    i=Image.open(f)
    w,h=i.size
    crop=i.crop((w//4,h//4,3*w//4,3*h//4))
    return hashlib.sha256(crop.tobytes()).hexdigest()
v=list(map(test,sorted(glob.glob('out/video-*.png'))))
print('system preview, center with controls excluded',v)
open('out/preview-center-hashes.txt','w').write('\n'.join(v))
assert len(v)==6 and len(set(v))>=4
PY
test ! -s out/fail.txt
