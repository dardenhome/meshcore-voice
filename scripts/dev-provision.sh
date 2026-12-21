#!/bin/bash
# Pushes a test configuration to the phone's debug build. Uses the throwaway test channel from
# harness/harness.local.properties. Never uses the real channel secret.
#
#   scripts/dev-provision.sh [contact-name]
#
# The contact gets a FAKE reply address, safe to use with the fake Gmail modes.
set -euo pipefail
cd "$(dirname "$0")/.."
PROPS=harness/harness.local.properties
NAME=$(grep '^test.channel.name=' "$PROPS" | cut -d= -f2)
SECRET=$(grep '^test.channel.secret=' "$PROPS" | cut -d= -f2)
CONTACT=${1:-mom}
TMP=$(mktemp)
trap 'rm -f "$TMP"' EXIT
cat > "$TMP" <<JSON
{"channelName":"$NAME","channelSecretHex":"$SECRET",
 "contacts":[{"name":"$CONTACT","phone":"15552223333","address":"15550001111.15552223333.FakeToken01@txt.voice.google.com"}],
 "heartbeatHours":6}
JSON
DIR=/sdcard/Android/data/com.meshcore.voice/files
adb shell mkdir -p "$DIR"
adb push "$TMP" "$DIR/provision.json" >/dev/null
adb shell am broadcast -n com.meshcore.voice/.debug.DebugReceiver -a com.meshcore.voice.debug.PROVISION >/dev/null
echo "provisioned (channel '$NAME', contact '$CONTACT')"
