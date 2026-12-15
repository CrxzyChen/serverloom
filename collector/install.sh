#!/bin/sh
# Invoked by the desktop over an already verified SSH connection.
set -eu
stage=$1
reader=$2
case "$stage" in /tmp/serverloom-deploy-*) ;; *) echo 'Invalid staging path' >&2; exit 1;; esac
case "$reader" in ''|*[!a-zA-Z0-9_.-]*) echo 'Unsupported login account name' >&2; exit 1;; esac
[ "$(id -u)" = 0 ] || { echo 'Administrator authorization required' >&2; exit 1; }
[ "$(uname -s)" = Linux ] && [ -d /run/systemd/system ] || { echo 'Linux with running systemd required' >&2; exit 1; }
systemd_version=$(systemctl --version | awk 'NR==1 {print $2}')
case "$systemd_version" in ''|*[!0-9]*) echo 'Cannot determine systemd version' >&2; exit 1;; esac
[ "$systemd_version" -ge 219 ] || { echo 'systemd 219 or newer required' >&2; exit 1; }
[ -f "$stage/collector" ] && [ ! -L "$stage/collector" ] || exit 1
getent passwd "$reader" >/dev/null
chmod 755 "$stage/collector"
"$stage/collector" version
"$stage/collector" validate --config "$stage/config.json"
base=/usr/local/lib/serverloom-collector
config=/etc/serverloom-collector
unit=/etc/systemd/system/serverloom-collector.service
if [ -e "$base/collector" ] && [ ! -f "$config/managed" ]; then echo 'Existing installation lacks ServerLoom ownership marker; manual review required' >&2; exit 1; fi
getent group serverloom-monitor >/dev/null || groupadd --system serverloom-monitor
getent passwd serverloom-collector >/dev/null || useradd --system --gid serverloom-monitor --home-dir /var/lib/serverloom-collector --shell /usr/sbin/nologin serverloom-collector
usermod -a -G serverloom-monitor "$reader"
install -d -m 755 "$base" "$config"
[ "$(readlink -f "$base")" = "$base" ] && [ "$(readlink -f "$config")" = "$config" ] || { echo 'Noncanonical installation directory' >&2; exit 1; }
printf '%s\n' 'serverloom-collector-v1' > "$config/managed"
if [ -L "$base/collector" ] || [ -L "$config/config.json" ]; then echo 'Refusing symbolic link installation target' >&2; exit 1; fi
had_previous=0
if [ -f "$base/collector" ]; then
  install -m 755 "$base/collector" "$base/previous"
  had_previous=1
fi
if [ -f "$config/config.json" ]; then
  install -m 640 "$config/config.json" "$config/previous.json"
fi
was_active=0
systemctl is-active --quiet serverloom-collector && was_active=1
was_enabled=0
systemctl is-enabled --quiet serverloom-collector && was_enabled=1
if [ -f "$unit" ]; then install -m 640 "$unit" "$config/previous.service"; fi
systemctl stop serverloom-collector 2>/dev/null || true
rollback() {
  systemctl stop serverloom-collector 2>/dev/null || true
  if [ "$had_previous" = 1 ]; then
    install -m 755 "$base/previous" "$base/collector"
    if [ -f "$config/previous.json" ]; then install -m 640 -g serverloom-monitor "$config/previous.json" "$config/config.json"; fi
    if [ -f "$config/previous.service" ]; then install -m 644 "$config/previous.service" "$unit"; systemctl daemon-reload; fi
    if [ "$was_enabled" = 0 ]; then systemctl disable serverloom-collector 2>/dev/null || true; fi
    if [ "$was_active" = 1 ]; then systemctl start serverloom-collector || true; fi
  else systemctl disable serverloom-collector 2>/dev/null || true
  fi
  echo 'Deployment failed; previous binary/config restored when available; retained data and logs' >&2
}
trap rollback EXIT
install -m 755 "$stage/collector" "$base/collector.next"
mv -f "$base/collector.next" "$base/collector"
install -m 640 -g serverloom-monitor "$stage/config.json" "$config/config.json"
# Older systemd has no StateDirectory=. Provision persistent storage explicitly;
# RuntimeDirectory= (supported since 211) recreates /run after every reboot.
data=/var/lib/serverloom-collector
if [ -L "$data" ]; then echo 'Refusing linked data directory' >&2; exit 1; fi
install -d -m 700 -o serverloom-collector -g serverloom-monitor "$data"
[ "$(readlink -f "$data")" = "$data" ] || exit 1
for name in metrics.sqlite metrics.sqlite-wal metrics.sqlite-shm; do
  if [ -L "$data/$name" ]; then echo 'Refusing linked database file' >&2; exit 1; fi
  if [ -f "$data/$name" ]; then chown serverloom-collector:serverloom-monitor "$data/$name"; chmod 600 "$data/$name"; fi
done
cat > "$unit" <<'UNIT'
[Unit]
Description=ServerLoom modular monitoring collector
After=network.target

[Service]
Type=simple
User=serverloom-collector
Group=serverloom-monitor
ExecStart=/usr/local/lib/serverloom-collector/collector daemon
Restart=on-failure
RestartSec=5
RuntimeDirectory=serverloom-collector
RuntimeDirectoryMode=0750
UMask=0007
NoNewPrivileges=yes
ProtectHome=yes
PrivateTmp=yes
RestrictAddressFamilies=AF_UNIX AF_NETLINK
CapabilityBoundingSet=
CPUQuota=10%
UNIT
if [ "$systemd_version" -ge 235 ]; then
  cat >> "$unit" <<'UNIT'
StateDirectory=serverloom-collector
StateDirectoryMode=0700
ProtectSystem=strict
ProtectKernelTunables=yes
ProtectControlGroups=yes
MemoryMax=128M
TasksMax=32
UNIT
else
  cat >> "$unit" <<'UNIT'
ProtectSystem=full
MemoryLimit=128M
UNIT
fi
printf '\n[Install]\nWantedBy=multi-user.target\n' >> "$unit"
printf 'Service compatibility profile: systemd %s\n' "$systemd_version"
systemctl daemon-reload
systemctl reset-failed serverloom-collector 2>/dev/null || true
# systemd 219 requires separate enable and start operations.
systemctl enable serverloom-collector
systemctl start serverloom-collector
attempt=0
until "$base/collector" health > "$stage/status.json" 2> "$stage/health-error"; do
  attempt=$((attempt+1))
  if [ "$attempt" -ge 10 ]; then cat "$stage/health-error" >&2; journalctl -u serverloom-collector -n 40 --no-pager -o cat >&2; exit 1; fi
  sleep 1
done
trap - EXIT
cat "$stage/status.json"
