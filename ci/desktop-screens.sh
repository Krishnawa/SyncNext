#!/bin/bash
# Runs the packaged Linux desktop app on a virtual screen against the throwaway SSH server,
# checks that a sync really uploads, and prints screenshots (test data only) into the log.
set -euo pipefail
T=$RUNNER_TEMP/sshtest
source "$T/env"
APP=desktop/build/compose/binaries/main/app/SyncNest/bin/SyncNest
SHOTS=$RUNNER_TEMP/desktop-shots
mkdir -p "$SHOTS"

# Server side: some folders and files to browse.
sudo -u my mkdir -p /srv/synctest/Movies /srv/synctest/Music/Album /srv/synctest/Photos/2024 /srv/synctest/Downloads
sudo -u my bash -c 'head -c 2000000 /dev/urandom > "/srv/synctest/Downloads/Trailer (2024).mp4";
  head -c 300000 /dev/urandom > /srv/synctest/Music/Album/01.flac; head -c 90000 /dev/urandom > /srv/synctest/Photos/2024/beach.jpg;
  echo hello > /srv/synctest/readme.txt'

# This computer: a folder of films to sync (old enough to count as finished downloads).
LOCAL=$HOME/Videos/SyncTest
mkdir -p "$LOCAL"
head -c 3000000 /dev/urandom > "$LOCAL/Desktop Film (2025).mkv"
head -c 1000000 /dev/urandom > "$LOCAL/Short.mp4"
echo "not a video" > "$LOCAL/notes.txt"
touch -d '2024-05-01' "$LOCAL"/*

CONF=$HOME/.config/syncnest
mkdir -p "$CONF"
printf 'password=%s\n' "$SFTP_PASSWORD" > "$CONF/secrets.properties"
chmod 600 "$CONF/secrets.properties"

write_config() { # theme, syncOnStart
  cat > "$CONF/config.json" <<JSON
{"serverName":"CI server","host":"127.0.0.1","tailscaleHost":"","port":2222,"username":"my","useKey":false,
 "keyPath":"","trusted":["$SFTP_FINGERPRINT"],"theme":"$1","autoSyncMinutes":0,"syncOnStart":$2,"healthSeconds":2,
 "filesStart":"/srv/synctest",
 "folders":[{"id":"films","name":"Films","type":"MOVIES","localPath":"$LOCAL","remoteDir":"/srv/synctest/Movies/",
   "extensions":"mkv, mp4","recursive":false,"enabled":true,"verifyChecksum":true}]}
JSON
}

Xvfb :99 -screen 0 1400x900x24 >/dev/null 2>&1 &
XVFB=$!
export DISPLAY=:99 SKIKO_RENDER_API=SOFTWARE
sleep 2

shot() { # name, screen, theme, syncOnStart, wait
  write_config "$3" "$4"
  SYNCNEST_START_SCREEN=$2 "$APP" > "$SHOTS/$1.log" 2>&1 &
  local pid=$!
  sleep "$5"
  local win
  win=$(xdotool search --onlyvisible --name '^SyncNest$' | head -1 || true)
  import -window "${win:-root}" "$SHOTS/$1.png"
  kill $pid 2>/dev/null || true
  wait $pid 2>/dev/null || true
  if grep -E "Exception|Error" "$SHOTS/$1.log" | grep -v -i "keyring\|dbus\|secret" | head -5 | grep -q .; then
    echo "=== $1 log:"; head -60 "$SHOTS/$1.log"
  fi
}

shot home-sync HOME midnight true 25
# The sync on start must have uploaded both films and nothing else.
ls -la /srv/synctest/Movies
[ "$(stat -c %s "/srv/synctest/Movies/Desktop Film (2025).mkv")" = 3000000 ] || { echo "Desktop sync did not upload the film"; exit 1; }
[ -f /srv/synctest/Movies/Short.mp4 ] || { echo "Desktop sync missed Short.mp4"; exit 1; }
[ ! -e /srv/synctest/Movies/notes.txt ] || { echo "Desktop sync uploaded a non-video"; exit 1; }
grep -q "UPLOADED" "$CONF/history.jsonl" || { echo "No history recorded"; exit 1; }

shot health HEALTH midnight false 16
shot files FILES tokyo false 12
shot settings SETTINGS latte false 8
shot health-light HEALTH github false 14
shot sync SYNC nord false 8

# The Web Desktop, when the job installed one on this machine: its screen, then the real thing
# opened from the app in a browser app window through the app's local signed-in relay.
if [ -n "${WD_PASSWORD:-}" ]; then
  printf 'webDesktopPassword=%s\n' "$WD_PASSWORD" >> "$CONF/secrets.properties"
  shot webdesktop DESKTOP mocha false 12
  write_config mocha false
  SYNCNEST_START_SCREEN=DESKTOP SYNCNEST_OPEN_WEB_DESKTOP=1 "$APP" > "$SHOTS/wd-open.log" 2>&1 &
  pid=$!
  connected=""
  for i in $(seq 1 45); do
    # noVNC titles the page "<desktop name> - noVNC" once the desktop is connected.
    connected=$(xdotool search --onlyvisible --name ' - noVNC' 2>/dev/null | head -1 || true)
    [ -n "$connected" ] && break
    sleep 2
  done
  sleep 6
  import -window root "$SHOTS/webdesktop-window.png"
  kill $pid 2>/dev/null || true
  pkill -f web-desktop-browser 2>/dev/null || true
  if [ -z "$connected" ]; then
    echo "=== The Web Desktop did not connect. App log:"; head -60 "$SHOTS/wd-open.log"
    ls /usr/bin | grep -E 'chrom|edge|brave' || echo "(no Chromium-based browser on this runner)"
    command -v google-chrome chromium chromium-browser microsoft-edge >/dev/null && exit 1
  else
    echo "Web Desktop opened and connected from the desktop app."
  fi
fi

kill $XVFB || true
for f in "$SHOTS"/*.png; do
  n=$(basename "$f" .png)
  convert "$f" -resize 1000x -quality 70 "$SHOTS/$n.jpg"
  echo "DSHOT:$n:$(base64 -w0 "$SHOTS/$n.jpg")"
done
