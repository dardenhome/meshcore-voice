#!/bin/bash
# Helpers for driving the debug build over adb.
#   scripts/dev-adb.sh start | stop | state | mode <real|fake_accept|fake_fail|fake_invalid_grant>
#                      | inject <from-address> <body> | sample | logs
set -euo pipefail
PKG=${PKG:-com.meshcore.voice}   # set PKG=com.meshcore.voice.demo to drive the demo app
bcast() { adb shell am broadcast -n "$PKG/com.meshcore.voice.debug.DebugReceiver" -a "com.meshcore.voice.debug.$1" "${@:2}" >/dev/null; }
# adb shell flattens its arguments into one string, so a value with spaces must be quoted for the phone's shell.
q() { printf "'%s'" "$(printf '%s' "$1" | sed "s/'/'\\\\''/g")"; }
bcast_q() { adb shell "am broadcast -n $PKG/com.meshcore.voice.debug.DebugReceiver -a com.meshcore.voice.debug.$1 --es from $(q "$2") --es body $(q "$3")" >/dev/null; }
case "${1:-}" in
  start)  adb shell am start -n "$PKG/com.meshcore.voice.ui.MainActivity" --ez autostart true >/dev/null ;;
  stop)   bcast BRIDGE --es state off ;;
  state)  bcast DUMP_STATE; sleep 1; adb logcat -d -s MCV:* | grep ' state ' | tail -1 | sed 's/^[0-9-]* //' ;;
  mode)   bcast GMAIL_MODE --es mode "$2" ;;
  inject) bcast_q INJECT_MAIL "$2" "$3" ;;
  sample) bcast DUMP_LAST_VOICE; sleep 6; adb logcat -d -s MCV:* | grep 'voice sample' | tail -1 | sed 's/^[0-9-]* //' ;;
  logs)   adb logcat -d -s MCV:* | sed 's/^[0-9-]* //' | cut -c1-170 ;;
  *) echo "usage: $0 start|stop|state|mode M|inject FROM BODY|sample|logs" >&2; exit 2 ;;
esac
