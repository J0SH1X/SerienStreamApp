#!/bin/sh
# Starts the SerienStream server (idempotent: a second instance exits immediately).
DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$DIR" || exit 1
( /usr/bin/node server.js > /tmp/serienstream.log 2>&1 & )
