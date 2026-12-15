#!/bin/bash

# Copyright (c) 2026 OMEGA Song (أوميجا سونج). All rights reserved.
# This file is part of Melodia, proprietary software.
# Copying, modification or distribution without written permission is prohibited.
# See the LICENSE file in the repository root. Contact: omegasong9@gmail.com

# Query-only verification tour: install the published signed APK, run the four
# acceptance queries plus five more, dump the screen after each, push results.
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
timeout 180 $ADB wait-for-device
for i in $(seq 1 60); do [ "$($ADB shell getprop sys.boot_completed | tr -d '\r')" = "1" ] && break; sleep 4; done
sleep 5

APK=/tmp/melodia-v2.apk
WANT=5a971b394236249647a0c071de6995e99249454a7d32a676666c6c15bf70fc06
for try in 1 2 3 4 5; do
  curl -fsSL --retry 5 --retry-all-errors --retry-delay 5 --max-time 300 -o $APK \
    https://github.com/omegalampo7-ops/melodia-v2/releases/download/v2.4b-signed/melodia-2.4b.apk && break
  echo "download try $try failed"; rm -f $APK; sleep 10
done
GOT=$(sha256sum $APK | cut -d' ' -f1)
echo "APK sha256: $GOT"
if [ "$GOT" != "$WANT" ]; then
  echo "SHA256 MISMATCH: wanted $WANT got $GOT"
  echo "REFUSING to install: the downloaded APK is not the build under test." >&3
  exit 1
fi
$ADB install -r $APK
$ADB shell pm clear $PKG >/dev/null 2>&1
$ADB shell dumpsys package $PKG | grep -E 'versionCode|versionName' | head -3 >> $OUT/tour.log
$ADB shell pm grant $PKG android.permission.READ_MEDIA_AUDIO >/dev/null 2>&1
$ADB shell pm grant $PKG android.permission.RECORD_AUDIO >/dev/null 2>&1

: > $OUT/answers.txt
n=0
run_q() {
  n=$((n+1))
  $ADB shell am force-stop $PKG
  $ADB shell logcat -c >/dev/null 2>&1
  $ADB shell am start -n $PKG/com.melodia.MainActivity --es q "'$1'" >/dev/null 2>&1
  for w in $(seq 1 20); do
    $ADB logcat -d -s Melodia:I | grep -q "answer q=" && break
    sleep 2
  done
  sleep 2
  echo "### $1" >> $OUT/answers.txt
  $ADB logcat -d -s Melodia:I | grep -E "answer q=|row |no match|artist path|track path|settled" | tail -14 >> $OUT/answers.txt
  $ADB shell uiautomator dump /sdcard/q$n.xml >/dev/null 2>&1
  $ADB shell cat /sdcard/q$n.xml > $OUT/screen-q$n.xml 2>&1
  $ADB exec-out screencap -p > $OUT/screen-q$n.png
  echo "Q$n: $1" >> $OUT/tour.log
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
$ADB logcat -d > $OUT/logcat-full.txt 2>&1
$ADB logcat -d | grep -i "FATAL EXCEPTION" | tail -5 > $OUT/crash.txt
echo "=== TOUR LOG ===" >&3; cat $OUT/tour.log >&3
cd $GITHUB_WORKSPACE
git config user.name "ci"; git config user.email "ci@example.com"
git checkout --orphan shots-out; git rm -rf . >/dev/null 2>&1; git clean -fdx >/dev/null 2>&1
cp $OUT/* . ; git add -A; git commit -qm shots
git push -f origin shots-out > $OUT/push.log 2>&1
echo "PUSH EXIT $?" >&3; cat $OUT/push.log >&3
