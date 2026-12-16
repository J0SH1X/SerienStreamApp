#!/bin/sh
# Starts the SerienStream server (idempotent: a second instance exits immediately).
DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$DIR" || exit 1
# low priority: scraping must never take CPU time away from video/audio playback
NICE=""
command -v nice >/dev/null 2>&1 && NICE="nice -n 10"
( $NICE /usr/bin/node server.js > /tmp/serienstream.log 2>&1 & )
