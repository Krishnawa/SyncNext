#!/usr/bin/env bash
# SyncNest Web Desktop: a full graphical desktop of your server, in a browser.
#
#   sudo bash syncnest-desktop.sh install [options]   install and start, print the address and password
#   sudo syncnest-desktop password                    make a new password (the old one stops working)
#   sudo syncnest-desktop status                      is it running, and where to open it
#   sudo syncnest-desktop restart | stop | start
#   sudo syncnest-desktop uninstall                   remove the services and settings (packages stay)
#
# Install options:
#   --user NAME        account the desktop runs as (default: the account that ran sudo)
#   --port N           HTTPS port (default 6080)
#   --listen ADDR      address to listen on (default 0.0.0.0, all addresses)
#   --size WxH         starting screen size (default 1920x1080; the browser window resizes it)
#   --with-firefox     also install Firefox (on Ubuntu this installs the Firefox snap)
#
# What it is: an XFCE desktop running on a virtual screen (TigerVNC's Xvnc) as your own account, shown
# in the browser by noVNC over HTTPS. Everything comes from your distribution's packages. The screen is
# only reachable through a private socket; the only open port is the HTTPS one, which asks for the
# generated password before it serves anything. Nothing secret is written to this file or to the repo.
set -euo pipefail

APP=syncnest-desktop
OPT=/opt/$APP
ETC=/etc/$APP
CONF=$ETC/desktop.conf
HASH=$ETC/password.hash
TLS=$ETC/tls
RUN=/run/$APP
SOCK=$RUN/vnc.sock
CLI=/usr/local/sbin/$APP
UNIT_DESKTOP=/etc/systemd/system/$APP.service
UNIT_WEB=/etc/systemd/system/$APP-web.service
RAW_URL=https://raw.githubusercontent.com/Krishnawa/SyncNext/main/server/web-desktop/syncnest-desktop.sh

PACKAGES=(
  tigervnc-standalone-server novnc python3-websockify openssl
  xfce4 xfce4-terminal xfce4-taskmanager xfce4-screenshooter mousepad ristretto
  thunar-archive-plugin xarchiver dbus-x11 at-spi2-core xfonts-base fonts-dejavu
  adwaita-icon-theme-full elementary-xfce-icon-theme
)

say()  { printf '%s\n' "$*"; }
die()  { printf 'Error: %s\n' "$*" >&2; exit 1; }
need_root() { [ "$(id -u)" -eq 0 ] || die "run this with sudo."; }

conf_get() { # key -> value from desktop.conf
  [ -f "$CONF" ] || return 0
  sed -n "s/^$1=//p" "$CONF" | tail -n1
}

# ---------------------------------------------------------------------------------------------------
# Password

new_password() { # 20 random characters in groups of 4, no look-alike characters (about 100 bits)
  python3 -I -c '
import secrets
a = "abcdefghjkmnpqrstuvwxyz23456789"
print("-".join("".join(secrets.choice(a) for _ in range(4)) for _ in range(5)))'
}

write_hash() { # user password -> password.hash (salted PBKDF2, the password itself is not stored)
  local user=$1 pw=$2
  umask 077
  PW="$pw" python3 -I -c '
import hashlib, os, sys
pw = os.environ["PW"].encode()
salt = os.urandom(16)
n = 300000
h = hashlib.pbkdf2_hmac("sha256", pw, salt, n)
sys.stdout.write("%s:pbkdf2_sha256$%d$%s$%s\n" % (sys.argv[1], n, salt.hex(), h.hex()))' "$user" >"$HASH.new"
  chown "$user": "$HASH.new"
  chmod 600 "$HASH.new"
  mv "$HASH.new" "$HASH"
}

# ---------------------------------------------------------------------------------------------------
# Addresses

lan_ips() {
  ip -4 -o addr show scope global 2>/dev/null |
    awk '$2 !~ /^(docker|br-|veth|virbr|tailscale|lxc|cni|flannel)/ {split($4,a,"/"); print a[1]}'
}

tailscale_ip() { command -v tailscale >/dev/null 2>&1 && tailscale ip -4 2>/dev/null | head -n1 || true; }

print_addresses() {
  local port listen ip ts
  port=$(conf_get PORT); listen=$(conf_get LISTEN)
  if [ "$listen" != "0.0.0.0" ]; then
    say "    https://$listen:$port"
    return
  fi
  for ip in $(lan_ips); do say "    https://$ip:$port        (home network)"; done
  ts=$(tailscale_ip)
  [ -n "$ts" ] && say "    https://$ts:$port        (Tailscale)"
  say "    https://$(hostname).local:$port   (if your network resolves .local names)"
}

# ---------------------------------------------------------------------------------------------------
# Files written by install

write_session_script() {
  install -d -m 755 "$OPT" "$OPT/lib" "$OPT/web"
  cat >"$OPT/session.sh" <<'EOF'
#!/usr/bin/env bash
# Started by syncnest-desktop.service as the desktop's account: a virtual screen and an XFCE session.
set -uo pipefail
. /etc/syncnest-desktop/desktop.conf
SOCK=/run/syncnest-desktop/vnc.sock
rm -f "$SOCK"
# The screen listens only on a socket that only this account can open: no TCP port.
/usr/bin/Xvnc ":$DISPLAY_NUM" -geometry "$SIZE" -depth 24 \
  -rfbunixpath "$SOCK" -rfbunixmode 0600 -rfbport -1 -SecurityTypes None -localhost \
  -AlwaysShared -AcceptSetDesktopSize -desktop "SyncNest - $(hostname)" &
XPID=$!
for _ in $(seq 1 50); do [ -S "$SOCK" ] && break; sleep 0.2; done
[ -S "$SOCK" ] || { echo "Xvnc did not start"; kill "$XPID" 2>/dev/null; exit 1; }
export DISPLAY=":$DISPLAY_NUM" XDG_SESSION_TYPE=x11 XDG_CURRENT_DESKTOP=XFCE DESKTOP_SESSION=xfce
cd "$HOME"
# No screen blanking or locking inside the virtual screen: the browser login protects it.
(sleep 3; xset s off -dpms 2>/dev/null) &
/usr/bin/dbus-launch --exit-with-session /usr/bin/startxfce4 &
SPID=$!
# If either half ends (for example "Log Out" in the menu), stop both; systemd starts a fresh desktop.
wait -n "$XPID" "$SPID"
kill "$SPID" "$XPID" 2>/dev/null
wait
exit 0
EOF
  chmod 755 "$OPT/session.sh"

  cat >"$OPT/lib/syncnest_auth.py" <<'EOF'
"""websockify auth plugin: HTTP Basic login checked against a salted PBKDF2 hash in a file.

The file is read on every login, so a new password works at once and the old one stops working.
"""
import base64
import hashlib
import hmac
import time

from websockify.auth_plugins import AuthenticationError


class PasswordFile:
    def __init__(self, src=None):
        self.path = src

    def _demand(self):
        raise AuthenticationError(
            response_code=401,
            response_headers={"WWW-Authenticate": 'Basic realm="SyncNest Web Desktop", charset="UTF-8"'},
        )

    def _check(self, user, password):
        try:
            with open(self.path, encoding="utf-8") as f:
                line = f.readline().strip()
            name, record = line.split(":", 1)
            scheme, n, salt, digest = record.split("$")
            if scheme != "pbkdf2_sha256":
                return False
            got = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"), bytes.fromhex(salt), int(n))
            ok_user = hmac.compare_digest(name.encode("utf-8"), user.encode("utf-8"))
            return hmac.compare_digest(got.hex(), digest) and ok_user
        except Exception:
            return False

    def authenticate(self, headers, target_host, target_port):
        header = headers.get("Authorization") or ""
        if not header.startswith("Basic "):
            self._demand()
        try:
            user, password = base64.b64decode(header[6:]).decode("utf-8").split(":", 1)
        except Exception:
            self._demand()
        if not self._check(user, password):
            time.sleep(2)  # slows down guessing; each connection is its own process
            self._demand()
EOF

  # Web root: noVNC's files plus a start page that opens the desktop at the browser's size.
  find "$OPT/web" -mindepth 1 -maxdepth 1 -exec rm -rf {} +
  local f
  for f in /usr/share/novnc/*; do ln -s "$f" "$OPT/web/$(basename "$f")"; done
  [ -e "$OPT/web/package.json" ] || printf '{"version": "%s"}\n' \
    "$(dpkg-query -W -f='${Version}' novnc 2>/dev/null | sed 's/^[0-9]*://; s/-.*//')" >"$OPT/web/package.json"
  cat >"$OPT/web/index.html" <<'EOF'
<!DOCTYPE html>
<html><head><meta charset="utf-8"><title>SyncNest Web Desktop</title>
<meta http-equiv="refresh" content="0; url=vnc.html?autoconnect=1&amp;resize=remote&amp;reconnect=1&amp;reconnect_delay=2000&amp;path=websockify&amp;show_dot=1">
</head><body><a href="vnc.html?autoconnect=1&amp;resize=remote&amp;reconnect=1&amp;path=websockify">Open the desktop</a></body></html>
EOF
}

write_units() {
  local user=$1 port=$2 listen=$3 uid
  uid=$(id -u "$user")
  # Lingering gives the account its runtime folder (/run/user/UID) and user services at boot, which
  # desktop apps, sound and snaps expect. The session itself stays in this unit so that stop, restart
  # and Log Out end every process of the desktop.
  loginctl enable-linger "$user" 2>/dev/null || true
  cat >"$UNIT_DESKTOP" <<EOF
[Unit]
Description=SyncNest Web Desktop: XFCE session on a virtual screen
After=network.target systemd-user-sessions.service user@$uid.service
Wants=user@$uid.service

[Service]
User=$user
Environment=XDG_RUNTIME_DIR=/run/user/$uid
WorkingDirectory=~
RuntimeDirectory=$APP
RuntimeDirectoryMode=0700
ExecStart=$OPT/session.sh
Restart=always
RestartSec=3

[Install]
WantedBy=multi-user.target
EOF

  cat >"$UNIT_WEB" <<EOF
[Unit]
Description=SyncNest Web Desktop: HTTPS page with password login
After=network-online.target $APP.service
Wants=network-online.target $APP.service

[Service]
User=$user
Environment=PYTHONPATH=$OPT/lib
ExecStart=/usr/bin/websockify --web $OPT/web --web-auth \\
  --auth-plugin syncnest_auth.PasswordFile --auth-source $HASH \\
  --cert $TLS/cert.pem --key $TLS/key.pem --ssl-only \\
  --unix-target $SOCK $listen:$port
Restart=always
RestartSec=3
NoNewPrivileges=yes
ProtectSystem=strict
ProtectHome=read-only
PrivateTmp=yes

[Install]
WantedBy=multi-user.target
EOF
}

make_cert() {
  local user=$1 sans="DNS:$(hostname),DNS:$(hostname).local,DNS:localhost,IP:127.0.0.1" ip ts
  for ip in $(lan_ips); do sans="$sans,IP:$ip"; done
  ts=$(tailscale_ip); [ -n "$ts" ] && sans="$sans,IP:$ts"
  install -d -m 700 -o "$user" "$TLS"
  openssl req -x509 -newkey rsa:3072 -sha256 -days 3650 -nodes \
    -keyout "$TLS/key.pem" -out "$TLS/cert.pem" \
    -subj "/CN=SyncNest Web Desktop $(hostname)" -addext "subjectAltName=$sans" >/dev/null 2>&1
  chown "$user": "$TLS/key.pem" "$TLS/cert.pem"
  chmod 600 "$TLS/key.pem"; chmod 644 "$TLS/cert.pem"
}

free_display() {
  local n
  for n in $(seq 7 40); do
    [ -e "/tmp/.X11-unix/X$n" ] || [ -e "/tmp/.X$n-lock" ] || { echo "$n"; return; }
  done
  die "no free X display number between :7 and :40"
}

open_firewall() { # only when ufw is on, and only for private networks and Tailscale
  local port=$1 net
  command -v ufw >/dev/null 2>&1 || return 0
  ufw status 2>/dev/null | grep -q '^Status: active' || return 0
  for net in 10.0.0.0/8 172.16.0.0/12 192.168.0.0/16 100.64.0.0/10; do
    ufw allow from "$net" to any port "$port" proto tcp comment "$APP" >/dev/null
  done
  say "Firewall (ufw): port $port opened for home networks and Tailscale only."
}

# ---------------------------------------------------------------------------------------------------
# Commands

cmd_install() {
  need_root
  local user=${SUDO_USER:-} port=6080 listen=0.0.0.0 size=1920x1080 firefox=0
  while [ $# -gt 0 ]; do
    case $1 in
      --user) user=$2; shift 2 ;;
      --port) port=$2; shift 2 ;;
      --listen) listen=$2; shift 2 ;;
      --size) size=$2; shift 2 ;;
      --with-firefox) firefox=1; shift ;;
      *) die "unknown option $1 (see the top of this script)" ;;
    esac
  done
  [ -n "$user" ] && [ "$user" != root ] || die "choose the account for the desktop with --user NAME (not root)."
  id "$user" >/dev/null 2>&1 || die "there is no account named $user."
  [[ $port =~ ^[0-9]+$ ]] && [ "$port" -ge 1024 ] && [ "$port" -le 65535 ] || die "port must be 1024-65535."
  [[ $size =~ ^[0-9]{3,4}x[0-9]{3,4}$ ]] || die "size must look like 1920x1080."
  command -v apt-get >/dev/null && command -v systemctl >/dev/null || die "needs Ubuntu or Debian with systemd."

  say "Installing the desktop packages (this can take a few minutes)..."
  export DEBIAN_FRONTEND=noninteractive
  apt-get update -qq
  local pkgs=() p
  for p in "${PACKAGES[@]}"; do
    apt-cache show "$p" >/dev/null 2>&1 && pkgs+=("$p") || say "  (skipping $p: not in this release)"
  done
  apt-get install -y -qq --no-install-recommends "${pkgs[@]}" >/dev/null
  [ "$firefox" = 1 ] && apt-get install -y -qq firefox >/dev/null

  systemctl stop "$APP-web.service" "$APP.service" 2>/dev/null || true
  install -d -m 755 "$ETC"
  local display
  display=$(conf_get DISPLAY_NUM); [ -n "$display" ] || display=$(free_display)
  cat >"$CONF" <<EOF
# SyncNest Web Desktop settings. After a change: sudo $APP restart
DESKTOP_USER=$user
DISPLAY_NUM=$display
SIZE=$size
PORT=$port
LISTEN=$listen
EOF
  write_session_script
  write_units "$user" "$port" "$listen"
  make_cert "$user"
  local pw; pw=$(new_password)
  write_hash "$user" "$pw"

  # Keep this script as the management command.
  local self; self=$(readlink -f "${BASH_SOURCE[0]}" 2>/dev/null || true)
  if [ -f "$self" ] && [ "$self" != "$CLI" ]; then install -m 755 "$self" "$CLI"
  elif [ ! -f "$CLI" ]; then curl -fsSL "$RAW_URL" -o "$CLI" && chmod 755 "$CLI" || true
  fi

  open_firewall "$port"
  systemctl daemon-reload
  systemctl enable --now "$APP.service" "$APP-web.service" >/dev/null 2>&1
  sleep 3
  say ""
  say "SyncNest Web Desktop is running. Open one of these in a browser on your network:"
  print_addresses
  say ""
  say "    User name: $user"
  say "    Password:  $pw"
  say ""
  say "Write the password down now: it is not stored and is not shown again."
  say "A new one: sudo $APP password. The browser warns about the certificate the first time,"
  say "because it was made by this server; check it is your server, then choose to continue."
}

cmd_password() {
  need_root
  local user; user=$(conf_get DESKTOP_USER); [ -n "$user" ] || die "not installed."
  local pw; pw=$(new_password)
  write_hash "$user" "$pw"
  say "New password for the web desktop (user $user): $pw"
  say "The old password no longer works. Write this one down: it is not shown again."
}

cmd_status() {
  [ -f "$CONF" ] || die "not installed. Run: sudo bash syncnest-desktop.sh install"
  local s w
  s=$(systemctl is-active "$APP.service" 2>/dev/null || true)
  w=$(systemctl is-active "$APP-web.service" 2>/dev/null || true)
  say "Desktop session: $s"
  say "Web page:        $w"
  say "User name:       $(conf_get DESKTOP_USER)"
  say "Addresses:"
  print_addresses
}

cmd_uninstall() {
  need_root
  local port; port=$(conf_get PORT)
  systemctl disable --now "$APP-web.service" "$APP.service" >/dev/null 2>&1 || true
  rm -f "$UNIT_DESKTOP" "$UNIT_WEB"
  systemctl daemon-reload
  if [ -n "$port" ] && command -v ufw >/dev/null 2>&1; then
    local net
    for net in 10.0.0.0/8 172.16.0.0/12 192.168.0.0/16 100.64.0.0/10; do
      ufw delete allow from "$net" to any port "$port" proto tcp >/dev/null 2>&1 || true
    done
  fi
  rm -rf "$OPT" "$ETC" "$CLI"
  say "Removed. The desktop packages (XFCE, TigerVNC, noVNC) are still installed; remove them with apt"
  say "if you no longer want them. Files in your home folder were not touched."
}

case ${1:-help} in
  install) shift; cmd_install "$@" ;;
  password) cmd_password ;;
  status) cmd_status ;;
  start|stop|restart) need_root; systemctl "$1" "$APP.service" "$APP-web.service"; [ "$1" = stop ] || cmd_status ;;
  uninstall) cmd_uninstall ;;
  *) sed -n '2,16p' "${BASH_SOURCE[0]}" 2>/dev/null | sed 's/^# \{0,1\}//' || say "usage: $APP install|password|status|restart|uninstall" ;;
esac
