#!/bin/bash
# Runs inside the booted emulator step: upgrade over version 1, then the instrumented tests.
set -euo pipefail
T=$RUNNER_TEMP/sshtest
source "$T/env"
APP=com.homelab.tgsync
DATA=/data/data/$APP

echo "=== Upgrade: install version 1 and give it settings and history"
adb install "$RUNNER_TEMP/v1.apk"
adb root; adb wait-for-device
adb shell monkey -p $APP -c android.intent.category.LAUNCHER 1 >/dev/null
sleep 8
adb shell am force-stop $APP
cat > "$T/settings.xml" <<XML
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="host">192.168.7.7</string>
    <string name="username">olduser</string>
    <string name="remoteDir">/srv/media/OldMovies/</string>
    <string name="folderUri">content://com.android.externalstorage.documents/tree/primary%3ADownload%2FTelegram</string>
    <int name="intervalMinutes" value="720" />
    <boolean name="allowMobile" value="true" />
    <string name="fingerprint_192.168.7.7:22">SHA256:oldtrustedkey</string>
</map>
XML
rm -f "$T/history.db"
sqlite3 "$T/history.db" "CREATE TABLE history (destination TEXT NOT NULL, name TEXT NOT NULL, size INTEGER NOT NULL, status TEXT NOT NULL, message TEXT NOT NULL, time INTEGER NOT NULL, PRIMARY KEY (destination, name, size));
INSERT INTO history VALUES ('olduser@192.168.7.7:22:/srv/media/OldMovies','Old Film.mkv',123,'UPLOADED','Uploaded',1700000000000);
PRAGMA user_version=1;"
OWNER=$(adb shell stat -c %u:%g $DATA | tr -d '\r')
adb shell mkdir -p $DATA/shared_prefs $DATA/databases
adb push "$T/settings.xml" $DATA/shared_prefs/settings.xml
adb push "$T/history.db" $DATA/databases/history.db
adb shell "rm -f $DATA/databases/history.db-*; chown -R $OWNER $DATA/shared_prefs $DATA/databases; restorecon -R $DATA"

echo "=== Upgrade: install SyncNest over it"
adb install -r app/build/outputs/apk/release/app-release.apk
adb logcat -c
adb shell pm grant $APP android.permission.POST_NOTIFICATIONS
adb shell monkey -p $APP -c android.intent.category.LAUNCHER 1 >/dev/null
sleep 15
adb shell pidof $APP || { adb logcat -d | grep -E -A40 'FATAL EXCEPTION' ; echo "App is not running after upgrade"; exit 1; }
if adb logcat -d | grep -A30 'FATAL EXCEPTION' | grep -q $APP; then adb logcat -d | grep -A40 'FATAL EXCEPTION'; exit 1; fi
adb shell am force-stop $APP
PROFILES=$(adb shell cat $DATA/shared_prefs/profiles.xml)
echo "$PROFILES"
for expected in 'tree\\?/primary%3ADownload%2FTelegram' 'OldMovies' '720' 'allowMobile&quot;:true'; do
  echo "$PROFILES" | grep -q -E "$expected" || { echo "Upgrade lost: $expected"; exit 1; }
done
adb shell cat $DATA/shared_prefs/settings.xml | grep -q 'SHA256:oldtrustedkey' || { echo "Trust lost"; exit 1; }
rm -f "$T/after.db"*
adb pull $DATA/databases/history.db "$T/after.db" >/dev/null
adb pull $DATA/databases/history.db-wal "$T/after.db-wal" >/dev/null 2>&1 || true
ROW=$(sqlite3 "$T/after.db" "SELECT name || '|' || moduleId FROM history")
[ "$ROW" = "Old Film.mkv|movies" ] || { echo "History not preserved: $ROW"; exit 1; }
[ "$(sqlite3 "$T/after.db" 'PRAGMA user_version')" = "2" ] || { echo "Database not migrated"; exit 1; }
echo "=== Upgrade OK"

echo "=== Instrumented tests"
adb uninstall $APP
adb shell mkdir -p /sdcard/Download/Telegram
head -c 3000000 /dev/urandom > "$T/clip.mkv"
adb push "$T/clip.mkv" "/sdcard/Download/Telegram/Clip (2024).mkv"
adb push "$T/clip.mkv" "/sdcard/Download/Telegram/notes.pdf"
adb shell "touch -d '2024-01-01T10:00:00' '/sdcard/Download/Telegram/Clip (2024).mkv'"
ARG=-Pandroid.testInstrumentationRunnerArguments
if ! bash gradlew :app:connectedDebugAndroidTest --no-daemon \
    $ARG.sftpUser=my $ARG.sftpPassword="$SFTP_PASSWORD" \
    $ARG.sftpFingerprint="$SFTP_FINGERPRINT" $ARG.sftpKey="$SFTP_KEY_BASE64"; then
  cat app/build/outputs/androidTest-results/connected/debug/*.xml | grep -A25 '<failure' | head -150
  adb logcat -d | grep -E -A30 'FATAL EXCEPTION|TestRunner: failed' | head -150
  exit 1
fi
