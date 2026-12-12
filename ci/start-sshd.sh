#!/bin/bash
# Throwaway SSH server for tests on the CI machine only. Writes connection details to $T/env.
set -euo pipefail
T=${1:?directory for keys}
mkdir -p "$T"
sudo apt-get update -q
sudo apt-get install -y -q openssh-server sqlite3
sudo mkdir -p /run/sshd /srv/synctest
id my >/dev/null 2>&1 || sudo useradd -m -s /bin/bash my
PASS="ci-$(openssl rand -hex 8)"
echo "my:$PASS" | sudo chpasswd
sudo chown -R my:my /srv/synctest
ssh-keygen -q -t ed25519 -N '' -f "$T/hostkey"
ssh-keygen -q -t ed25519 -N '' -f "$T/client"
sudo install -d -o my -g my -m 700 /home/my/.ssh
sudo install -o my -g my -m 600 "$T/client.pub" /home/my/.ssh/authorized_keys
printf '%s\n' "Port 2222" "ListenAddress 127.0.0.1" "HostKey $T/hostkey" "PidFile $T/pid" \
  "PasswordAuthentication yes" "UsePAM yes" "PerSourcePenalties no" "Subsystem sftp internal-sftp" > "$T/sshd_config"
sudo /usr/sbin/sshd -f "$T/sshd_config" -E "$T/sshd.log"
{
  echo "SFTP_PASSWORD=$PASS"
  echo "SFTP_FINGERPRINT=$(ssh-keygen -lf "$T/hostkey.pub" | awk '{print $2}')"
  echo "SFTP_KEY_BASE64=$(base64 -w0 "$T/client")"
} > "$T/env"
