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
adb shell am start -a android.service.wallpaper.CHANGE_LIVE_WALLPAPER --ecn android.service.wallpaper.extra.LIVE_WALLPAPER_COMPONENT com.wallpaperhub/.wallpaper.VideoWallpaperService
for t in {1..45}; do
  if adb logcat -d -s WPH_TRACE | grep 'neutral_frame_drawn' >/dev/null; then echo "observed new engine after $t polls"; break; fi
  sleep 1
done
sleep 4
adb exec-out screencap -p > out/new-user-system-preview.png
adb logcat -d -s WPH_TRACE >out/neutral.txt
adb logcat -d -s WallpaperService VideoWallpaperService ActivityTaskManager ActivityManager AndroidRuntime | grep -E 'com.wallpaperhub|wallpaper|ANR|FATAL' | tail -65 > out/window.txt || true
adb shell dumpsys window windows | grep -E 'mCurrentFocus|mFocusedApp' >>out/window.txt || true
grep -q 'neutral_frame_drawn' out/neutral.txt || echo 'neutral frame event missing' >>out/fail.txt
if grep -q 'neutral_frame_drawn' out/neutral.txt;then
  sed -n '/event=application_create_start/h; /event=application_create_start/!H; $ { x; p; }' out/neutral.txt >out/cold-engine.txt
  if grep -qE 'event=playlist_sync_committed|event=plan_committed' out/cold-engine.txt; then echo 'preview rewrote plan' >>out/fail.txt; fi
fi
adb shell input keyevent BACK
adb shell am force-stop com.wallpaperhub
grep -q 'surface_missing_target_uri' out/neutral.txt || echo "new installation preview missing" >>out/fail.txt
if grep -q 'runtime_applied_committed' out/neutral.txt; then echo 'false frame receipt' >>out/fail.txt; fi
python3 - <<'PY' || echo 'neutral contrast' >>out/fail.txt
from PIL import Image,ImageStat
im=Image.open('out/new-user-system-preview.png').convert('L')
w,h=im.size
center=im.crop((w//4,h*2//5,3*w//4,3*h//5))
m=ImageStat.Stat(center)
print('neutral center',m.mean,m.stddev)
assert m.mean[0]>12 and m.stddev[0]>6
PY
adb shell am instrument -w -e class com.wallpaperhub.PublicFixture com.wallpaperhub.test/androidx.test.runner.AndroidJUnitRunner | tee out/fixture.log
grep -q 'OK (1 test)' out/fixture.log
for m in mediaAndProtectedDeletion repeatedTilesAndSourceChange relocateWithoutLosingPositions realPersistentCoordinator afterRealPersistentProcessDeath; do
  timeout 180s adb shell am instrument -w -e synthetic yes -e class "com.wallpaperhub.MediaContract#$m" com.wallpaperhub.test/androidx.test.runner.AndroidJUnitRunner | tee "out/$m.txt" || echo "$m timed out" >>out/fail.txt
  adb logcat -d -s WPH_EXTRA WPH_TRACE >out/$m.traces.txt
  grep -q 'OK (1 test)' "out/$m.txt" || echo "$m failed" >>out/fail.txt
  adb shell am force-stop com.wallpaperhub
done
adb logcat -d -s WPH_EXTRA > out/stats.txt
cat out/stats.txt
adb logcat -b crash -d >out/crash.log
test ! -s out/fail.txt
if grep -E "Process: com.wallpaperhub|>>> com.wallpaperhub" out/crash.log;then exit 73;fi
