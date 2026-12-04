#!/bin/bash
# Verification tour for Melodia 0.7: install the published release APK and run three searches.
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

# Install the published 0.7 release APK, not a local build.
APK=/tmp/melodia-v2.apk
WANT=33acf443453b9acdd782a52e9334d71d75ba68ac6cec881d1bd8a597a0d2da9b
for try in 1 2 3 4 5; do
  curl -fsSL --retry 5 --retry-all-errors --retry-delay 5 --max-time 300 -o $APK \
    https://github.com/omegalampo7-ops/melodia-v2/releases/download/v2.1-test/melodia-2.1-test.apk && break
  echo "download try $try failed"; rm -f $APK; sleep 10
done
GOT=$(sha256sum $APK | cut -d' ' -f1)
echo "APK sha256: $GOT"
if [ "$GOT" = "$WANT" ]; then
  echo "SHA256 OK: matches 1.5..."
else
  echo "SHA256 MISMATCH: wanted $WANT got $GOT"
  echo "REFUSING to install: the downloaded APK is not the build under test." >&3
  exit 1
fi
ls -l $APK
$ADB install -r $APK
$ADB push ci/probe.mp3 /sdcard/Download/melodia-probe.mp3
$ADB shell pm grant $PKG android.permission.READ_MEDIA_AUDIO >/dev/null 2>&1
$ADB shell pm grant $PKG android.permission.RECORD_AUDIO >/dev/null 2>&1
$ADB shell dumpsys package $PKG | grep -E 'versionCode|versionName' | head -3 >> $OUT/tour.log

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
hideKb() {
  for i in 1 2 3; do
    if ! $ADB shell dumpsys input_method 2>/dev/null | grep -q 'mInputShown=true'; then return 0; fi
    $ADB shell input keyevent KEYCODE_BACK; sleep 1
  done
}
clearField() {
  $ADB shell input tap 540 460 >/dev/null 2>&1; sleep 1
  $ADB shell input keyevent KEYCODE_MOVE_END >/dev/null 2>&1
  $ADB shell input keyevent 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 >/dev/null 2>&1
  sleep 1
}
typeWords() {
  local first=1
  for w in "$@"; do
    if [ $first -eq 0 ]; then $ADB shell input keyevent 62; sleep 0.2; fi
    $ADB shell input text "$w"; first=0
  done
  sleep 1
}

listdump() {
  dump
  python3 - "$1" <<'PY' >> $OUT/lists.txt
import sys, xml.etree.ElementTree as ET
label = sys.argv[1]
try:
    root = ET.parse('/tmp/ui.xml').getroot()
except Exception:
    print(label + ' :: DUMP-FAILED'); raise SystemExit
texts = []
for n in root.iter('node'):
    t = (n.get('text') or '').strip()
    if t:
        texts.append(t)
print(label + ' :: ' + ' | '.join(texts))
PY
}

FIND=( "دوّر" "دور" "Find" )
tapFind() { for n in "${FIND[@]}"; do tapText "$n" 0.8 && return 0; done; echo "MISS-ALL FIND" >> $OUT/tour.log; return 1; }

$ADB shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
sleep 20
hideKb; sleep 2
shot 01-home

SEED="Ramin Djawadi Light of the Seven"

# Three searches in one session
for i in 1 2 3; do
  clearField
  typeWords $SEED
  hideKb; sleep 2
  tapFind
  if [ "$i" = "1" ]; then sleep 8; tapText "▶" 2; sleep 12; fi
  sleep 55
  shot 1-session1-run$i
  listdump "session1-run$i"
done

# Force stop and relaunch, then three more
$ADB shell am force-stop $PKG
sleep 3
$ADB shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
sleep 18
hideKb; sleep 2
shot 2-relaunched
for i in 1 2 3; do
  clearField
  typeWords $SEED
  hideKb; sleep 2
  tapFind
  sleep 15
  shot 2-session2-run$i
  listdump "session2-run$i"
done

# A different seed, to show the cache does not freeze the app on one song
clearField
typeWords Daft Punk Get Lucky
hideKb; sleep 2
tapFind
sleep 55
shot 3-other-seed
listdump "other-seed"

$ADB logcat -d > $OUT/logcat-full.txt
$ADB logcat -d | grep -iE "AndroidRuntime|melodia" | tail -80 > $OUT/log.txt
$ADB logcat -d | grep -iE "codec|omx|allocate|failed|deezer|dzcdn" | tail -400 > $OUT/codec.txt
$ADB logcat -d | grep -E "Melodia" | tail -300 > $OUT/playback.txt
$ADB shell dumpsys media.audio_flinger > $OUT/audio_flinger.txt 2>&1
$ADB logcat -d | grep -i "FATAL EXCEPTION" | tail -5 > $OUT/crash.txt
echo "=== TOUR LOG ===" >&3; cat $OUT/tour.log >&3
cd $GITHUB_WORKSPACE
git config user.name "ci"; git config user.email "ci@example.com"
: > $OUT/answers.txt
run_q() {
  $ADB shell am force-stop $PKG
  $ADB shell am start -n $PKG/com.melodia.MainActivity --es q "$1" >/dev/null 2>&1
  sleep 14
  echo "### $1" >> $OUT/answers.txt
  $ADB logcat -d -s Melodia:I | grep -E "answer q=|row |no match|artist path|track path" | tail -12 >> $OUT/answers.txt
}
run_q "Ramin Djawadi Light of the Seven"
run_q "احمد مكي"
run_q "Daft Punk"
run_q "نسيني الدنيا"
run_q "عمرو دياب"
run_q "حمادة هلال"
run_q "فيروز"
run_q "رامي صبري"
run_q "بشرة خير"
$ADB shell am force-stop $PKG
$ADB shell am start -n $PKG/com.melodia.MainActivity --es q "احمد مكي" >/dev/null 2>&1
sleep 14
$ADB shell uiautomator dump /sdcard/win.xml >/dev/null 2>&1
$ADB shell cat /sdcard/win.xml > $OUT/screen-ahmed.xml 2>&1
$ADB exec-out screencap -p > $OUT/screen-ahmed.png
$ADB logcat -d > $OUT/logcat-full.txt 2>&1

git checkout --orphan shots-out; git rm -rf . >/dev/null 2>&1; git clean -fdx >/dev/null 2>&1
cp $OUT/* . ; git add -A; git commit -qm shots
git push -f origin shots-out > $OUT/push.log 2>&1
echo "PUSH EXIT $?" >&3; cat $OUT/push.log >&3

