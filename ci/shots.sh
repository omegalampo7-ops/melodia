#!/bin/bash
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
$ADB shell mkdir -p /sdcard/Music >/dev/null 2>&1
for f in app/src/test/resources/fx/*.wav; do $ADB push "$f" /sdcard/Music/ >/dev/null 2>&1; done
$ADB shell cmd media_scanner scan /sdcard/Music >/dev/null 2>&1 || true
for f in $(ls app/src/test/resources/fx/*.wav | xargs -n1 basename); do
  $ADB shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file:///sdcard/Music/$f" >/dev/null 2>&1
done
sleep 3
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
shot() { $ADB exec-out screencap -p > $OUT/$1.png; echo "SHOT $1" >> $OUT/tour.log; }
$ADB shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
sleep 20
shot 01-home
tapText "افحص مكتبتي" 6
shot 02-scanning
sleep 45
shot 03-library
tapText "chords_C_major" 8
shot 04-results
tapText "نفس الإيقاع" 6
shot 05-mode-tempo
$ADB shell input keyevent KEYCODE_BACK; sleep 3
tapText "EN" 5
shot 06-english
$ADB shell cmd connectivity airplane-mode enable >/dev/null 2>&1
$ADB shell svc wifi disable >/dev/null 2>&1; sleep 2
tapText "Scan my music" 6
sleep 30
shot 07-offline-scan
$ADB shell cmd connectivity airplane-mode disable >/dev/null 2>&1
$ADB shell svc wifi enable >/dev/null 2>&1
$ADB logcat -d | grep -iE "AndroidRuntime|melodia" | tail -40 > $OUT/log.txt
$ADB logcat -d | grep -i "FATAL EXCEPTION" | tail -5 > $OUT/crash.txt
echo "=== TOUR LOG ===" >&3; cat $OUT/tour.log >&3
cd $GITHUB_WORKSPACE
git config user.name "ci"; git config user.email "ci@example.com"
git checkout --orphan shots-out; git rm -rf . >/dev/null 2>&1; git clean -fdx >/dev/null 2>&1
cp $OUT/* . ; git add -A; git commit -qm shots
git push -f origin shots-out > $OUT/push.log 2>&1
echo "PUSH EXIT $?" >&3; cat $OUT/push.log >&3
