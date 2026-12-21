#!/usr/bin/env bash
# One-time preparation of a fresh Ubuntu 22.04/24.04 server (for example a Hostinger KVM VPS) for InventryPro.
# Run as root:  bash server-setup.sh
# Installs Docker, a firewall (SSH, HTTP, HTTPS only), automatic security updates, fail2ban, swap, a deploy user,
# and a nightly backup. It does not turn off password sign-in for SSH: do that yourself once your SSH key works.
set -euo pipefail

if [ "$(id -u)" -ne 0 ]; then echo "Run as root." >&2; exit 1; fi
export DEBIAN_FRONTEND=noninteractive

echo "==> Updating the system"
apt-get update -y
apt-get upgrade -y
apt-get install -y ca-certificates curl gnupg ufw fail2ban unattended-upgrades rsync

echo "==> Installing Docker (official repository)"
if ! command -v docker >/dev/null; then
  install -m 0755 -d /etc/apt/keyrings
  curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
  chmod a+r /etc/apt/keyrings/docker.asc
  . /etc/os-release
  echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu ${VERSION_CODENAME} stable" \
    > /etc/apt/sources.list.d/docker.list
  apt-get update -y
  apt-get install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
fi
systemctl enable --now docker

echo "==> Firewall: SSH, HTTP and HTTPS only"
ufw default deny incoming
ufw default allow outgoing
ufw allow OpenSSH
ufw allow 80/tcp
ufw allow 443/tcp
ufw allow 443/udp
ufw --force enable

echo "==> Automatic security updates and SSH brute-force protection"
dpkg-reconfigure -f noninteractive unattended-upgrades
systemctl enable --now fail2ban

echo "==> Swap (helps a 4 GB server while images are built)"
if ! swapon --show | grep -q .; then
  fallocate -l 2G /swapfile
  chmod 600 /swapfile
  mkswap /swapfile
  swapon /swapfile
  echo '/swapfile none swap sw 0 0' >> /etc/fstab
  sysctl -w vm.swappiness=10
  echo 'vm.swappiness=10' > /etc/sysctl.d/99-inventrypro.conf
fi

echo "==> Deploy user and folders"
if ! id inventrypro >/dev/null 2>&1; then
  adduser --disabled-password --gecos "InventryPro" inventrypro
  usermod -aG docker inventrypro
  if [ -f /root/.ssh/authorized_keys ]; then
    install -d -m 700 -o inventrypro -g inventrypro /home/inventrypro/.ssh
    install -m 600 -o inventrypro -g inventrypro /root/.ssh/authorized_keys /home/inventrypro/.ssh/authorized_keys
  fi
fi
install -d -m 750 -o inventrypro -g inventrypro /opt/inventrypro /opt/inventrypro/app /opt/inventrypro/backups

echo "==> Nightly backup at 02:30 (database and uploaded files, 14 days kept)"
cat > /etc/cron.d/inventrypro-backup <<'CRON'
30 2 * * * inventrypro /opt/inventrypro/app/deploy/scripts/backup.sh >> /opt/inventrypro/backups/backup.log 2>&1
CRON

echo
echo "Done. Next:"
echo "  1. Put the settings in /opt/inventrypro/.env.production (see deploy/production/env.production.example), chmod 600."
echo "  2. From your computer: deploy/scripts/deploy.sh inventrypro@<server-ip>"
echo "  3. When your SSH key works for the inventrypro user, set 'PasswordAuthentication no' in /etc/ssh/sshd_config."
