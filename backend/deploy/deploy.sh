#!/bin/sh
# Build the backend and install it into the Alpine container on Proxmox.
#   PVE=root@10.0.0.29 CTID=113 backend/deploy/deploy.sh
# Uses your SSH setup (or: SSHPASS=... SSH="sshpass -e ssh" SCP="sshpass -e scp").
set -eu
PVE=${PVE:-root@10.0.0.29}
CTID=${CTID:-113}
SSH=${SSH:-ssh}
SCP=${SCP:-scp}
cd "$(dirname "$0")/.."

go test ./...
CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build -trimpath -ldflags="-s -w" -o dist/serienstream-sync .

tmp=$($SSH "$PVE" mktemp -d)
$SCP -q dist/serienstream-sync deploy/serienstream-sync.openrc "$PVE:$tmp/"
$SSH "$PVE" "set -e
  pct exec $CTID -- sh -c 'id sssync >/dev/null 2>&1 || { addgroup -S sssync && adduser -S -D -H -G sssync sssync; }'
  pct exec $CTID -- sh -c 'rc-service serienstream-sync stop >/dev/null 2>&1 || true'
  pct push $CTID $tmp/serienstream-sync /usr/local/bin/serienstream-sync --perms 0755
  pct push $CTID $tmp/serienstream-sync.openrc /etc/init.d/serienstream-sync --perms 0755
  pct exec $CTID -- rc-update add serienstream-sync default
  pct exec $CTID -- rc-service serienstream-sync start
  rm -rf $tmp"
