#!/bin/sh
# Builds the webOS .ipk without ares-package.  Usage: build-ipk.sh <version> [outdir]
set -e
VER="${1:?usage: build-ipk.sh <version> [outdir]}"
OUT="${2:-dist}"
HERE="$(cd "$(dirname "$0")" && pwd)"
ID=com.serienstream.tv
TMP="$(mktemp -d)"
APP="$TMP/data/usr/palm/applications/$ID"
mkdir -p "$APP/server/ui" "$TMP/data/usr/palm/packages/$ID" "$TMP/control" "$OUT"
OUT="$(cd "$OUT" && pwd)"

cp "$HERE"/launcher/index.html "$HERE"/launcher/icon.png "$HERE"/launcher/largeIcon.png "$APP/"
sed "s/\"version\": \"[^\"]*\"/\"version\": \"$VER\"/" "$HERE/launcher/appinfo.json" > "$APP/appinfo.json"
cp "$HERE/server.js" "$HERE/autostart.sh" "$APP/server/"
cp "$HERE"/ui/* "$APP/server/ui/"
chmod +x "$APP/server/autostart.sh"
printf '{\n  "id": "%s",\n  "version": "%s",\n  "app": "%s"\n}\n' "$ID" "$VER" "$ID" > "$TMP/data/usr/palm/packages/$ID/packageinfo.json"

SIZE=$(du -sk "$TMP/data" | cut -f1)
cat > "$TMP/control/control" <<CTL
Package: $ID
Version: $VER
Section: misc
Priority: optional
Architecture: all
Installed-Size: $SIZE
Maintainer: N/A <nobody@example.com>
Description: SerienStream webOS app
webOS-Package-Format-Version: 2
webOS-Packager-Version: x.y.x
CTL
echo "2.0" > "$TMP/debian-binary"
tar --owner=0 --group=0 --numeric-owner -czf "$TMP/control.tar.gz" -C "$TMP/control" .
tar --owner=0 --group=0 --numeric-owner -czf "$TMP/data.tar.gz" -C "$TMP/data" .
FILE="$OUT/${ID}_${VER}_all.ipk"
rm -f "$FILE"
(cd "$TMP" && ar r "$FILE" debian-binary control.tar.gz data.tar.gz) 2>/dev/null
rm -rf "$TMP"
echo "$FILE"
