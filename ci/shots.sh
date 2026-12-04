#!/bin/bash
# Store listing tour. Boots an emulator, builds the debug APK, and captures the
# ten frames a store listing needs: real online results, a nonsense query, the
# no-network state and the English UI. Output lands on shots-out.
#
# This lives on its own branch, not on main: main's ci/shots.sh belongs to the
# verification tour that the app work iterates on.
# Run: Actions > Screenshots > Run workflow > branch store-shots-tour.
set +e
PKG=com.melodia.app
OUT=/tmp/shots; mkdir -p $OUT
exec 3>&1
exec > $OUT/script.log 2>&1
sudo apt-get install -y libpulse0 libnss3 libxkbfile1 libgl1 >/dev/null 2>&1
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules
sudo udevadm control --reload-rules; sudo udevadm trigger --name-match=kvm
export ANDROID_SDK_ROOT=$ANDROID_HOME
export ANDROID_AVD_HOME=$HOME/.android/avd; mkdir -p $ANDROID_AVD_HOME
SDKM=$ANDROID_HOME/cmdline-tools/latest/bin
yes | $SDKM/sdkmanager --licenses >/dev/null 2>&1
timeout 600 $SDKM/sdkmanager "emulator" "platform-tools" "system-images;android-34;google_apis;x86_64" 2>&1 | tail -2
echo no | $SDKM/avdmanager create avd -n t -k "system-images;android-34;google_apis;x86_64" -d pixel_6 --force
nohup $ANDROID_HOME/emulator/emulator -avd t -no-window -no-audio -gpu swiftshader_indirect -no-snapshot -no-boot-anim > $OUT/emu.log 2>&1 &
ADB=$ANDROID_HOME/platform-tools/adb
timeout 120 $ADB wait-for-device
for i in $(seq 1 60); do [ "$($ADB shell getprop sys.boot_completed | tr -d '\r')" = "1" ] && break; sleep 4; done
sleep 5
./gradlew assembleDebug -q --console=plain >> $OUT/rebuild.log 2>&1
$ADB install -r app/build/outputs/apk/debug/*.apk
$ADB shell pm grant $PKG android.permission.READ_MEDIA_AUDIO >/dev/null 2>&1
$ADB shell pm grant $PKG android.permission.RECORD_AUDIO >/dev/null 2>&1
dump() { rm -f /tmp/ui.xml; for i in 1 2 3; do $ADB shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; $ADB pull /sdcard/ui.xml /tmp/ui.xml >/dev/null 2>&1; [ -s /tmp/ui.xml ] && break; sleep 2; done; }
tapText() {
  dump
  local coords
  coords=$(python3 - "$1" <<'PY'
import sys, re, xml.etree.ElementTree as ET
needle = sys.argv[1].lower()
try: root = ET.parse('/tmp/ui.xml').getroot()
except Exception:
    print(''); raise SystemExit
for node in root.iter('node'):
    for attr in ('text', 'content-desc'):
        if needle in (node.get(attr) or '').lower():
            b = [int(x) for x in re.findall(r'\d+', node.get('bounds', '[0,0][0,0]'))]
            print((b[0] + b[2]) // 2, (b[1] + b[3]) // 2); raise SystemExit
print('')
PY
)
  if [ -z "$coords" ]; then echo "MISS $1" >> $OUT/tour.log; return 1; fi
  echo "TAP $1 -> $coords" >> $OUT/tour.log
  $ADB shell input tap $coords; sleep ${2:-4}
}
# try several needles in order; first that resolves wins
tapAny() {
  local wait="${@: -1}"
  local needles=("${@:1:$#-1}")
  for n in "${needles[@]}"; do tapText "$n" "$wait" && return 0; done
  echo "MISS-ALL ${needles[*]}" >> $OUT/tour.log; return 1
}
shot() { $ADB exec-out screencap -p > $OUT/$1.png; echo "SHOT $1" >> $OUT/tour.log; }
# hide the soft keyboard only if it is actually shown, so BACK never navigates away
hideKb() {
  for i in 1 2 3; do
    if ! $ADB shell dumpsys input_method 2>/dev/null | grep -q 'mInputShown=true'; then echo "KB already hidden" >> $OUT/tour.log; return 0; fi
    $ADB shell input keyevent KEYCODE_BACK; sleep 1
  done
  echo "KB hidden" >> $OUT/tour.log
}
clearField() { $ADB shell input keyevent KEYCODE_MOVE_END >/dev/null 2>&1; $ADB shell input keyevent 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 >/dev/null 2>&1; sleep 1; }
typeQ() { $ADB shell input text "$1"; sleep 1; }
FIND=( "دوّر" "دور" "Find" )
$ADB shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
sleep 20
hideKb; sleep 2
shot 01-home

# ONLINE PATH: a real, well-known song, searched over the network
$ADB shell input text "Light"; $ADB shell input keyevent 62
$ADB shell input text "of"; $ADB shell input keyevent 62
$ADB shell input text "the"; $ADB shell input keyevent 62
$ADB shell input text "Seven"; sleep 1
hideKb; sleep 2
shot 02-query-typed
tapAny "${FIND[@]}" 0.8
shot 03-loading-start
sleep 3; shot 04-loading-counter
sleep 6; shot 05-first-results
sleep 25; shot 06-results-mid
sleep 30; shot 07-results-final
$ADB shell dumpsys input_method >/dev/null 2>&1

# FAILURE STATE 1: nonsense query, still online
clearField
typeQ "zzqx%sqjv%sqwzz"
hideKb; sleep 2
tapAny "${FIND[@]}" 0.8
sleep 25; shot 08-nonsense-query

# FAILURE STATE 2: no network
$ADB shell cmd connectivity airplane-mode enable >/dev/null 2>&1
$ADB shell svc wifi disable >/dev/null 2>&1
sleep 4
clearField
$ADB shell input text "Light"; $ADB shell input keyevent 62
$ADB shell input text "of"; $ADB shell input keyevent 62
$ADB shell input text "the"; $ADB shell input keyevent 62
$ADB shell input text "Seven"; sleep 1
hideKb; sleep 2
tapAny "${FIND[@]}" 0.8
sleep 25; shot 09-no-network
$ADB shell cmd connectivity airplane-mode disable >/dev/null 2>&1
$ADB shell svc wifi enable >/dev/null 2>&1
sleep 4

# English UI on the results screen
tapAny "EN" 5
hideKb; sleep 1
shot 10-english
$ADB logcat -d | grep -iE "AndroidRuntime|melodia" | tail -40 > $OUT/log.txt
$ADB logcat -d | grep -i "FATAL EXCEPTION" | tail -5 > $OUT/crash.txt
echo "=== TOUR LOG ===" >&3; cat $OUT/tour.log >&3
cd $GITHUB_WORKSPACE
git config user.name "ci"; git config user.email "ci@example.com"
git checkout --orphan shots-out; git rm -rf . >/dev/null 2>&1; git clean -fdx >/dev/null 2>&1
cp $OUT/* . ; git add -A; git commit -qm shots
git push -f origin shots-out > $OUT/push.log 2>&1
echo "PUSH EXIT $?" >&3; cat $OUT/push.log >&3
