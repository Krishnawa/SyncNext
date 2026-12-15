#!/bin/bash
# Installs the real Web Desktop (server/web-desktop) on this throwaway CI machine for the account the
# test SSH server uses, and adds its generated password to the test environment file.
set -euo pipefail
T=$1
sudo bash server/web-desktop/syncnest-desktop.sh install --user my > "$T/wd-install.log" 2>&1 || {
  tail -40 "$T/wd-install.log"; sudo journalctl -u syncnest-desktop -u syncnest-desktop-web --no-pager | tail -40; exit 1
}
PW=$(sed -n 's/^ *Password: *//p' "$T/wd-install.log" | head -1)
[ -n "$PW" ] || { echo "No password in the install output"; tail -20 "$T/wd-install.log"; exit 1; }
echo "::add-mask::$PW"
echo "WD_PASSWORD=$PW" >> "$T/env"
for i in $(seq 1 30); do
  [ "$(curl -sk -o /dev/null -w '%{http_code}' https://127.0.0.1:6080/)" = 401 ] && { echo "Web Desktop is up."; exit 0; }
  sleep 2
done
echo "Web Desktop did not answer"; sudo journalctl -u syncnest-desktop-web --no-pager | tail -40; exit 1
