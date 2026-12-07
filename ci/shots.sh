#!/bin/bash
# Release proof. Installs the signed release APK that will actually be handed
# out, on a clean emulator, launches it, and photographs it running. Also
# records what the installer says about the 0.8.1 file that would not install,
# so the reason is a message from Android rather than a guess.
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
yes | $SDKM sdkmanager --licenses >/dev/null 2>&1
timeout 600 $SDKM sdkmanager "emulator" "platform-tools" "system-images;android-34;google_apis;x86_64" 2>&1 | tail -2
echo no | $SDKM avdmanager create avd -n t -k "system-images;android-34;google_apis;x86_64" -d pixel_6 --force
nohup $ANDROID_HOME/emulator/emulator -avd t -no-window -no-audio -gpu swiftshader_indirect -no-snapshot -no-boot-anim > $OUT/emu.log 2>&1 &
ADB=$ANDROID_HOME/platform-tools/adb
timeout 180 $ADB wait-for-device
for i in $(seq 1 60); do [ "$($ADB shell getprop sys.boot_completed | tr -d '\r')" = "1" ] && break; sleep 4; done
sleep 5
BT=$ANDROID_HOME/build-tools/$(ls $ANDROID_HOME/build-tools | sort -V | tail -1)
echo "EMU-ABI $($ADB shell getprop ro.product.cpu.abilist | tr -d '\r')" >> $OUT/tour.log
echo "EMU-SDK $($ADB shell getprop ro.build.version.sdk | tr -d '\r')" >> $OUT/tour.log

# 1. The file that would not install, on a machine that can parse it.
curl -fsSL -o /tmp/old.apk https://github.com/omegalampo7-ops/melodia/releases/download/v0.8.1/melodia-0.8.1.apk
echo "OLD-APK bytes=$(stat -c%s /tmp/old.apk) sha256=$(sha256sum /tmp/old.apk | cut -d' ' -f1)" >> $OUT/tour.log
$ADB install /tmp/old.apk > $OUT/old-install.txt 2>&1
echo "OLD-INSTALL exit=$?" >> $OUT/tour.log
cat $OUT/old-install.txt >> $OUT/tour.log
$ADB shell pm list packages | grep melodia >> $OUT/tour.log

# 2. The release under test.
curl -fsSL -o /tmp/release.apk https://github.com/omegalampo7-ops/melodia/releases/download/store-apk/melodia-release.apk
echo "RELEASE-APK bytes=$(stat -c%s /tmp/release.apk) sha256=$(sha256sum /tmp/release.apk | cut -d' ' -f1)" >> $OUT/tour.log
$BT/apksigner verify --verbose --print-certs /tmp/release.apk > $OUT/release-cert.txt 2>&1
cat $OUT/release-cert.txt >> $OUT/tour.log
$BT/aapt2 dump badging /tmp/release.apk 2>/dev/null | head -1 >> $OUT/tour.log
unzip -l /tmp/release.apk | grep 'lib/' | awk '{print "NATIVE " $4}' >> $OUT/tour.log
$ADB install /tmp/release.apk > $OUT/release-install.txt 2>&1
echo "RELEASE-INSTALL exit=$?" >> $OUT/tour.log
cat $OUT/release-install.txt >> $OUT/tour.log
$ADB shell dumpsys package $PKG | grep -E 'versionCode=|versionName=|primaryCpuAbi=' | head -5 >> $OUT/tour.log

# 3. It runs, and it does not open the keyboard by itself.
$ADB shell pm grant $PKG android.permission.READ_MEDIA_AUDIO >/dev/null 2>&1
$ADB shell pm grant $PKG android.permission.RECORD_AUDIO >/dev/null 2>&1
$ADB shell am force-stop $PKG
$ADB shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
sleep 20
echo "KEYBOARD-ON-LAUNCH $($ADB shell dumpsys input_method 2>/dev/null | grep -o 'mInputShown=[a-z]*' | head -1)" >> $OUT/tour.log
echo "FOCUS $($ADB shell dumpsys window | grep -m1 mCurrentFocus)" >> $OUT/tour.log
$ADB exec-out screencap -p > $OUT/01-release-home.png
$ADB shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
$ADB pull /sdcard/ui.xml $OUT/ui-release-home.xml >/dev/null 2>&1
$ADB logcat -d | grep -i 'FATAL EXCEPTION' | tail -5 > $OUT/crash.txt

# 4. A real search, so the screenshot is the app working and not a splash.
$ADB shell input text "Daft"; $ADB shell input keyevent 62; $ADB shell input text "Punk"
sleep 2
$ADB shell input keyevent 66
sleep 18
$ADB exec-out screencap -p > $OUT/02-release-search.png
$ADB shell uiautomator dump /sdcard/ui2.xml >/dev/null 2>&1
$ADB pull /sdcard/ui2.xml $OUT/ui-release-search.xml >/dev/null 2>&1
echo "SEARCH-FOCUS $($ADB shell dumpsys window | grep -m1 mCurrentFocus)" >> $OUT/tour.log
$ADB logcat -d > $OUT/logcat-full.txt 2>&1
$ADB logcat -d | grep -i 'FATAL EXCEPTION' | tail -5 > $OUT/crash.txt

echo "=== TOUR LOG ===" >&3; cat $OUT/tour.log >&3
cd $GITHUB_WORKSPACE
git config user.name "ci"; git config user.email "ci@example.com"
git checkout --orphan shots-out; git rm -rf . >/dev/null 2>&1; git clean -fdx >/dev/null 2>&1
cp $OUT/* . ; git add -A; git commit -qm shots
git push -f origin shots-out > $OUT/push.log 2>&1
echo "PUSH EXIT $?" >&3; cat $OUT/push.log >&3
