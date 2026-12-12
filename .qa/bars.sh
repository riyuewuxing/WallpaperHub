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
adb shell am instrument -w -e class com.wallpaperhub.PublicFixture com.wallpaperhub.test/androidx.test.runner.AndroidJUnitRunner | tee out/fixture.log
grep -q 'OK (1 test)' out/fixture.log
for method in ownWindowChrome; do
  timeout 350s adb shell am instrument -w -e synthetic yes -e class "com.wallpaperhub.UiJourney#$method" com.wallpaperhub.test/androidx.test.runner.AndroidJUnitRunner | tee "out/$method.log" || echo "$method timeout" >>out/fail.txt
  grep -q 'OK (1 test)' "out/$method.log" || echo "$method failed" >>out/fail.txt
  adb shell am force-stop com.wallpaperhub
  adb pull /sdcard/Android/data/com.wallpaperhub/files/qa/. out >/dev/null 2>&1 || true
done
adb pull /sdcard/Android/data/com.wallpaperhub/files/qa/. out || true
adb logcat -b crash -d > out/crash.log
adb logcat -d -s WPH_UI WPH_TRACE AndroidRuntime > out/trace.txt
grep 'WPH_UI' out/trace.txt | tail -65 || true
find out -name '*.png' -exec sha256sum {} + > out/frames.sha256
test ! -s out/fail.txt

if grep -E 'Process: com.wallpaperhub|>>> com.wallpaperhub' out/crash.log;then exit 72;fi
export API
python3 - <<'PY'
import os,glob
from PIL import Image
for key in ('01','02','03','04','05','06','07','08'):
    f,=glob.glob('out/'+key+'*.png')
    i=Image.open(f).convert('L');w,h=i.size
    statuses=i.crop((0,0,w,min(64,h))).getextrema()
    nav=i.crop((0,h-106,w,h)).getextrema()
    print('modal-proof',f,w,h,statuses,nav,flush=True)
    if os.environ['API']=='24' and key in ('04','05','07','08'):
        assert nav[1]-nav[0]>115,nav
        assert statuses[1]-statuses[0]>70,statuses
PY
