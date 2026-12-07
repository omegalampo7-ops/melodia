#!/bin/bash
# Release proof, in the order a user would hit it.
#   A. A clean device, the release under test: does it install, does it run,
#      does the keyboard stay down on launch, what does the screen look like.
#   B. What happens if the old 0.8.1 is already there: does the release install
#      over it, and if not, exactly what does Android say.
#   C. The old 0.8.1 file on a clean device: proof it is a valid package, so
#      the user's "package appears to be invalid" is not the file.
# Every blocking command has a hard timeout and every stage is snapshotted to
# the shots-out branch, so a stall leaves evidence instead of an empty log.
set +e
PKG=com.melodia.app
OUT=/tmp/shots; mkdir -p $OUT
exec 3>&1
exec > $OUT/script.log 2>&1
st(){ echo "STAGE $(date -u +%H:%M:%S) $*" >> $OUT/tour.log; }
ORIGIN=$(git -C "$GITHUB_WORKSPACE" remote get-url origin)
snap(){
  rm -rf /tmp/pub; mkdir -p /tmp/pub; cd /tmp/pub || return
  git init -q .; git config user.name ci; git config user.email ci@example.com
  cp -f $OUT/* . 2>/dev/null
  git add -A >/dev/null 2>&1
  git commit -qm "shots $(date -u +%H%M%S)" >/dev/null 2>&1
  git push -f "$ORIGIN" HEAD:shots-out > $OUT/push.log 2>&1
  echo "SNAP $(date -u +%H:%M:%S) exit=$?" >> $OUT/tour.log
  cd "$GITHUB_WORKSPACE" || return
}
st START nproc=$(nproc) mem=$(free -g | awk '/Mem:/{print $2}')
timeout 300 sudo apt-get install -y libpulse0 libnss3 libxkbfile1 libgl1 >/dev/null 2>&1
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules >/dev/null
sudo udevadm control --reload-rules; sudo udevadm trigger --name-match=kvm
export ANDROID_SDK_ROOT=$ANDROID_HOME
export ANDROID_AVD_HOME=$HOME/.android/avd; mkdir -p $ANDROID_AVD_HOME
SDKM=$ANDROID_HOME/cmdline-tools/latest/bin
yes | timeout 120 $SDKM/sdkmanager --licenses >/dev/null 2>&1
st SDKMANAGER-BEGIN
timeout 900 $SDKM/sdkmanager "emulator" "platform-tools" "system-images;android-34;google_apis;x86_64" 2>&1 | tee $OUT/sdk.log | tail -3 >&3
st SDKMANAGER-END
echo no | timeout 120 $SDKM/avdmanager create avd -n t -k "system-images;android-34;google_apis;x86_64" -d pixel_6 --force
st AVD-CREATED
ls $ANDROID_HOME/emulator/emulator >> $OUT/tour.log 2>&1 || { echo "EMULATOR-MISSING $ANDROID_HOME/emulator/emulator" >> $OUT/tour.log; tail -20 $OUT/sdk.log >> $OUT/tour.log; snap; 
# D. The upgrade the user will actually do: 2.6 already installed, 2.7 over it.
curl -fsSL --max-time 240 -o /tmp/v26.apk https://github.com/omegalampo7-ops/melodia-v2/releases/download/v2.6/melodia-2.6.apk
echo "V26-APK bytes=$(stat -c%s /tmp/v26.apk) sha256=$(sha256sum /tmp/v26.apk | cut -d' ' -f1)" >> $OUT/tour.log
$BT/apksigner verify --print-certs /tmp/v26.apk 2>&1 | grep -E 'certificate SHA-256' >> $OUT/tour.log
st D-UNINSTALL
$ADB uninstall $PKG >> $OUT/tour.log 2>&1
st D-V26-INSTALL-BEGIN
$ADB install /tmp/v26.apk > $OUT/v26-install.txt 2>&1
echo "D-V26-INSTALL exit=$?" >> $OUT/tour.log
cat $OUT/v26-install.txt >> $OUT/tour.log
$ADB shell dumpsys package $PKG | grep -E 'versionCode=|versionName=' | head -2 >> $OUT/tour.log
st D-V26-INSTALL-END
st D-V27-OVER-V26-BEGIN
$ADB install /tmp/release.apk > $OUT/v27-over-v26.txt 2>&1
echo "D-V27-OVER-V26 exit=$?" >> $OUT/tour.log
cat $OUT/v27-over-v26.txt >> $OUT/tour.log
$ADB shell dumpsys package $PKG | grep -E 'versionCode=|versionName=' | head -2 >> $OUT/tour.log
st D-V27-OVER-V26-END
snap

echo "=== TOUR LOG ===" >&3; cat $OUT/tour.log >&3; exit 1; }
$ANDROID_HOME/emulator/emulator -accel-check >> $OUT/tour.log 2>&1
nohup $ANDROID_HOME/emulator/emulator -avd t -no-window -no-audio -gpu swiftshader_indirect -no-snapshot -no-boot-anim > $OUT/emu.log 2>&1 &
st EMULATOR-LAUNCHED
ADBP=$ANDROID_HOME/platform-tools/adb
timeout 60 $ADBP start-server >/dev/null 2>&1
timeout 240 $ADBP wait-for-device
st DEVICE-CONNECTED
BOOT=""
for i in $(seq 1 60); do
  B=$(timeout 15 $ADBP shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')
  [ "$B" = "1" ] && { BOOT=1; break; }
  sleep 4
done
if [ "$BOOT" != "1" ]; then
  st BOOT-FAILED
  echo "--- emu.log tail ---" >> $OUT/tour.log
  tail -40 $OUT/emu.log >> $OUT/tour.log
  snap
  
# D. The upgrade the user will actually do: 2.6 already installed, 2.7 over it.
curl -fsSL --max-time 240 -o /tmp/v26.apk https://github.com/omegalampo7-ops/melodia-v2/releases/download/v2.6/melodia-2.6.apk
echo "V26-APK bytes=$(stat -c%s /tmp/v26.apk) sha256=$(sha256sum /tmp/v26.apk | cut -d' ' -f1)" >> $OUT/tour.log
$BT/apksigner verify --print-certs /tmp/v26.apk 2>&1 | grep -E 'certificate SHA-256' >> $OUT/tour.log
st D-UNINSTALL
$ADB uninstall $PKG >> $OUT/tour.log 2>&1
st D-V26-INSTALL-BEGIN
$ADB install /tmp/v26.apk > $OUT/v26-install.txt 2>&1
echo "D-V26-INSTALL exit=$?" >> $OUT/tour.log
cat $OUT/v26-install.txt >> $OUT/tour.log
$ADB shell dumpsys package $PKG | grep -E 'versionCode=|versionName=' | head -2 >> $OUT/tour.log
st D-V26-INSTALL-END
st D-V27-OVER-V26-BEGIN
$ADB install /tmp/release.apk > $OUT/v27-over-v26.txt 2>&1
echo "D-V27-OVER-V26 exit=$?" >> $OUT/tour.log
cat $OUT/v27-over-v26.txt >> $OUT/tour.log
$ADB shell dumpsys package $PKG | grep -E 'versionCode=|versionName=' | head -2 >> $OUT/tour.log
st D-V27-OVER-V26-END
snap

echo "=== TOUR LOG ===" >&3; cat $OUT/tour.log >&3
  exit 1
fi
st BOOTED
sleep 5
ADB="timeout 150 $ADBP"
BT=$ANDROID_HOME/build-tools/$(ls $ANDROID_HOME/build-tools | sort -V | tail -1)
echo "EMU-ABI $($ADB shell getprop ro.product.cpu.abilist | tr -d '\r')" >> $OUT/tour.log
echo "EMU-SDK $($ADB shell getprop ro.build.version.sdk | tr -d '\r')" >> $OUT/tour.log
echo "PKG-PRESENT-BEFORE $($ADB shell pm list packages $PKG | tr -d '\r')" >> $OUT/tour.log

curl -fsSL --max-time 240 -o /tmp/release.apk https://github.com/omegalampo7-ops/melodia-v2/releases/download/v2.7/melodia-2.7.apk
echo "RELEASE-APK bytes=$(stat -c%s /tmp/release.apk) sha256=$(sha256sum /tmp/release.apk | cut -d' ' -f1)" >> $OUT/tour.log
$BT/apksigner verify --verbose --print-certs /tmp/release.apk > $OUT/release-cert.txt 2>&1
grep -E 'Verifies|certificate SHA-256|Number of signers' $OUT/release-cert.txt >> $OUT/tour.log
$BT/aapt2 dump badging /tmp/release.apk 2>/dev/null | head -1 >> $OUT/tour.log
unzip -l /tmp/release.apk | grep 'lib/' | awk '{print "NATIVE " $4}' >> $OUT/tour.log

# A. The release under test, on a clean device.
st A-RELEASE-INSTALL-BEGIN
$ADB install /tmp/release.apk > $OUT/release-install.txt 2>&1
echo "A-RELEASE-INSTALL exit=$?" >> $OUT/tour.log
cat $OUT/release-install.txt >> $OUT/tour.log
$ADB shell dumpsys package $PKG | grep -E 'versionCode=|versionName=|primaryCpuAbi=' | head -5 >> $OUT/tour.log
st A-RELEASE-INSTALL-END
snap
$ADB shell pm grant $PKG android.permission.READ_MEDIA_AUDIO >/dev/null 2>&1
$ADB shell pm grant $PKG android.permission.RECORD_AUDIO >/dev/null 2>&1
$ADB shell am force-stop $PKG
$ADB shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
sleep 20
echo "A-INSTALLED-VERSION $($ADB shell dumpsys package $PKG | grep -m1 versionName | tr -d '\r')" >> $OUT/tour.log
echo "A-KEYBOARD-ON-LAUNCH $($ADB shell dumpsys input_method 2>/dev/null | grep -o 'mInputShown=[a-z]*' | head -1)" >> $OUT/tour.log
echo "A-FOCUS $($ADB shell dumpsys window | grep -m1 mCurrentFocus)" >> $OUT/tour.log
$ADB exec-out screencap -p > $OUT/01-release-home.png
$ADB shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
$ADB pull /sdcard/ui.xml $OUT/ui-release-home.xml >/dev/null 2>&1
$ADB logcat -d | grep -i 'FATAL EXCEPTION' | tail -5 > $OUT/crash.txt
st A-HOME-CAPTURED
snap
$ADB shell input text "Daft"; $ADB shell input keyevent 62; $ADB shell input text "Punk"
sleep 2
$ADB shell input keyevent 66
sleep 18
$ADB exec-out screencap -p > $OUT/02-release-search.png
$ADB shell uiautomator dump /sdcard/ui2.xml >/dev/null 2>&1
$ADB pull /sdcard/ui2.xml $OUT/ui-release-search.xml >/dev/null 2>&1
echo "A-SEARCH-FOCUS $($ADB shell dumpsys window | grep -m1 mCurrentFocus)" >> $OUT/tour.log
timeout 180 $ADB logcat -d > $OUT/logcat-full.txt 2>&1
$ADB logcat -d | grep -i 'FATAL EXCEPTION' | tail -5 > $OUT/crash.txt
st A-SEARCH-CAPTURED
snap

# B. The old 0.8.1 arriving over the release, which is what the user has.
curl -fsSL --max-time 240 -o /tmp/old.apk https://github.com/omegalampo7-ops/melodia/releases/download/v0.8.1/melodia-0.8.1.apk
echo "OLD-APK bytes=$(stat -c%s /tmp/old.apk) sha256=$(sha256sum /tmp/old.apk | cut -d' ' -f1)" >> $OUT/tour.log
$BT/apksigner verify --print-certs /tmp/old.apk 2>&1 | grep -E 'certificate SHA-256|Number of signers' >> $OUT/tour.log
st B-OLD-OVER-RELEASE-BEGIN
$ADB install /tmp/old.apk > $OUT/old-over-release.txt 2>&1
echo "B-OLD-OVER-RELEASE exit=$?" >> $OUT/tour.log
cat $OUT/old-over-release.txt >> $OUT/tour.log
st B-OLD-OVER-RELEASE-END
snap

# C. The old file on a clean device: is the package itself valid?
st C-UNINSTALL
$ADB uninstall $PKG >> $OUT/tour.log 2>&1
$ADB shell pm list packages $PKG >> $OUT/tour.log 2>&1
st C-OLD-CLEAN-INSTALL-BEGIN
$ADB install /tmp/old.apk > $OUT/old-install.txt 2>&1
echo "C-OLD-CLEAN-INSTALL exit=$?" >> $OUT/tour.log
cat $OUT/old-install.txt >> $OUT/tour.log
$ADB shell dumpsys package $PKG | grep -E 'versionCode=|versionName=' | head -3 >> $OUT/tour.log
st C-OLD-CLEAN-INSTALL-END
snap


# D. The upgrade the user will actually do: 2.6 already installed, 2.7 over it.
curl -fsSL --max-time 240 -o /tmp/v26.apk https://github.com/omegalampo7-ops/melodia-v2/releases/download/v2.6/melodia-2.6.apk
echo "V26-APK bytes=$(stat -c%s /tmp/v26.apk) sha256=$(sha256sum /tmp/v26.apk | cut -d' ' -f1)" >> $OUT/tour.log
$BT/apksigner verify --print-certs /tmp/v26.apk 2>&1 | grep -E 'certificate SHA-256' >> $OUT/tour.log
st D-UNINSTALL
$ADB uninstall $PKG >> $OUT/tour.log 2>&1
st D-V26-INSTALL-BEGIN
$ADB install /tmp/v26.apk > $OUT/v26-install.txt 2>&1
echo "D-V26-INSTALL exit=$?" >> $OUT/tour.log
cat $OUT/v26-install.txt >> $OUT/tour.log
$ADB shell dumpsys package $PKG | grep -E 'versionCode=|versionName=' | head -2 >> $OUT/tour.log
st D-V26-INSTALL-END
st D-V27-OVER-V26-BEGIN
$ADB install /tmp/release.apk > $OUT/v27-over-v26.txt 2>&1
echo "D-V27-OVER-V26 exit=$?" >> $OUT/tour.log
cat $OUT/v27-over-v26.txt >> $OUT/tour.log
$ADB shell dumpsys package $PKG | grep -E 'versionCode=|versionName=' | head -2 >> $OUT/tour.log
st D-V27-OVER-V26-END
snap

echo "=== TOUR LOG ===" >&3; cat $OUT/tour.log >&3
cd $GITHUB_WORKSPACE
git config user.name "ci"; git config user.email "ci@example.com"
git checkout --orphan shots-out; git rm -rf . >/dev/null 2>&1; git clean -fdx >/dev/null 2>&1
cp $OUT/* . ; git add -A; git commit -qm shots
git push -f origin shots-out > $OUT/push.log 2>&1
echo "PUSH EXIT $?" >&3; cat $OUT/push.log >&3
