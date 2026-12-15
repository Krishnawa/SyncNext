#!/bin/bash
# Runs inside the booted emulator step: the instrumented tests, then prints screenshots.
set -euo pipefail
T=$RUNNER_TEMP/sshtest
source "$T/env"
APP=com.homelab.tgsync

# Version 2.2.0 is signed with a new key, so there is no in-place upgrade test from older builds
# (they used the old, now retired key). Settings migrations are covered by DataTest.
echo "=== Instrumented tests"
# The CI emulator is slow; a "Pixel Launcher isn't responding" dialog must not cover the app under test.
adb shell settings put global hide_error_dialogs 1
adb uninstall $APP >/dev/null 2>&1 || true
# Shared storage is mounted a little after boot; wait until it accepts files.
for i in $(seq 1 60); do
  adb shell 'mkdir -p /sdcard/Download/Telegram && touch /sdcard/Download/Telegram/.probe && rm /sdcard/Download/Telegram/.probe' \
    >/dev/null 2>&1 && break
  sleep 3
done
head -c 3000000 /dev/urandom > "$T/clip.mkv"
adb push "$T/clip.mkv" "/sdcard/Download/Telegram/Clip (2024).mkv"
adb push "$T/clip.mkv" "/sdcard/Download/Telegram/notes.pdf"
adb shell "touch -d '2024-01-01T10:00:00' '/sdcard/Download/Telegram/Clip (2024).mkv'"
ARG=-Pandroid.testInstrumentationRunnerArguments
RESULT=0
bash gradlew :app:connectedDebugAndroidTest --no-daemon \
    $ARG.sftpUser=my $ARG.sftpPassword="$SFTP_PASSWORD" \
    $ARG.sftpFingerprint="$SFTP_FINGERPRINT" $ARG.sftpKey="$SFTP_KEY_BASE64" \
    $ARG.webDesktopPassword="${WD_PASSWORD:-}" || RESULT=1

# Screenshots from the health test (test server data only), printed so they can be inspected.
pip install -q --break-system-packages pillow >/dev/null 2>&1 || true
for shot in 1-overview 2-graphs 3-graphs 4-details 5-system 6-offline 7-files 8-selected 9-pasted 10a-picker 10-dracula 11-latte 12-webdesktop-card 13-webdesktop; do
  adb pull /data/local/tmp/shot-$shot.png "$T/shot.png" >/dev/null 2>&1 || continue
  python3 -c "from PIL import Image; im=Image.open('$T/shot.png').convert('RGB'); im.thumbnail((540,1200)); im.save('$T/shot.jpg', quality=65)"
  echo "SHOT:$shot:$(base64 -w0 "$T/shot.jpg")"
  rm "$T/shot.png" "$T/shot.jpg"
done

if [ "$RESULT" != 0 ]; then
  cat app/build/outputs/androidTest-results/connected/debug/*.xml | grep -A25 '<failure' | head -150
  adb logcat -d | grep -E -A30 'FATAL EXCEPTION|TestRunner: failed' | head -150
  echo "=== Web Desktop log"; adb logcat -d -s SyncNestWeb:D | tail -80
  exit 1
fi
