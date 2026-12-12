#!/usr/bin/env bash
# Install a build on the frame with adb over the local relay (macOS). Starts the relay when it is not running, so it
# keeps working after a reboot. No controls link or key is needed; the frame must have adb over WiFi enabled
# (`adb tcpip 5555` once over USB, then authorize this Mac with the frame's mouse prompt).
#
#   ./tools/frame-adb.sh [app.apk]        install and verify (default: the debug build)
#   ./tools/frame-adb.sh --connect        only start the relay and connect adb
#
# The frame address (an IP, or its framerevive-xxxx.local name, which survives IP changes) comes from FRAME_IP or the
# one-line file local/frame-ip (not committed). If you use an IP, give the frame a
# reserved address on your router. See docs/wireless-updates.md, "Installing with adb".
set -u
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ADB="${ADB:-$(command -v adb || echo "$HOME/Library/Android/sdk/platform-tools/adb")}"
[ -x "$ADB" ] || { echo "adb not found. Install Android platform-tools or set ADB=/path/to/adb."; exit 1; }
FRAME_IP="${FRAME_IP:-$(cat "$ROOT/local/frame-ip" 2>/dev/null | tr -d '[:space:]')}"
[ -n "$FRAME_IP" ] || { echo "Set FRAME_IP, or put the frame address (IP or .local name) in local/frame-ip."; exit 1; }
PORT=5556
SERIAL="127.0.0.1:$PORT"

# A relay left running from an earlier session may point at an address that has since gone away (a .local name that
# stopped resolving, a frame that took a new DHCP lease). Check that the one on the port actually reaches the frame,
# and replace it when it does not, rather than trusting the port and failing at the adb step below.
relay_reaches_frame() {
  # A listening port proves nothing: a stale relay accepts connections and then forwards nowhere. Let adb itself
  # decide, since only it knows the handshake adbd expects: connect and ask for the state.
  "$ADB" disconnect "$SERIAL" >/dev/null 2>&1
  "$ADB" connect "$SERIAL" >/dev/null 2>&1
  [ "$("$ADB" -s "$SERIAL" get-state 2>/dev/null)" = "device" ]
}

start_relay() {
  mkdir -p "$ROOT/local"
  # Drop whatever holds the port first: a stale relay would otherwise keep answering and hide the problem.
  pkill -f "adb-relay.py.* $PORT\$" 2>/dev/null
  sleep 1
  echo "Starting the relay to $FRAME_IP."
  nohup python3 -I "$ROOT/tools/adb-relay.py" "$FRAME_IP" 5555 "$PORT" >"$ROOT/local/adb-relay.log" 2>&1 &
  for _ in 1 2 3 4 5 6 7 8 9 10; do nc -z 127.0.0.1 "$PORT" 2>/dev/null && break; sleep 0.5; done
  nc -z 127.0.0.1 "$PORT" 2>/dev/null || { echo "The relay did not start. See local/adb-relay.log."; exit 1; }
}

if ! nc -z 127.0.0.1 "$PORT" 2>/dev/null || ! relay_reaches_frame; then
  [ -n "$(nc -z 127.0.0.1 "$PORT" 2>/dev/null && echo yes)" ] && echo "The relay on port $PORT does not reach $FRAME_IP; replacing it."
  start_relay
fi

# A transport left over from an earlier relay is stale; drop it and connect afresh, retrying while the frame answers.
for attempt in 1 2 3 4 5; do
  [ "$("$ADB" -s "$SERIAL" get-state 2>/dev/null)" = "device" ] && break
  "$ADB" disconnect "$SERIAL" >/dev/null 2>&1
  "$ADB" connect "$SERIAL" >/dev/null 2>&1
  sleep 1
done
[ "$("$ADB" -s "$SERIAL" get-state 2>/dev/null)" = "device" ] || {
  echo "adb cannot reach the frame through the relay. Is the frame awake, is $FRAME_IP its address, and was it"
  echo "authorized? If the frame restarted, adb over WiFi needs 'adb tcpip 5555' over USB again."
  echo "The relay's own view is in local/adb-relay.log."; exit 1; }
[ "${1:-}" = "--connect" ] && { echo "Connected: $SERIAL"; exit 0; }

APK="${1:-$ROOT/app/build/outputs/apk/debug/app-debug.apk}"
[ -f "$APK" ] || { echo "No APK at $APK."; exit 1; }
"$ADB" -s "$SERIAL" install -r "$APK" || exit 1
# The version name does not change between builds, so compare the installed file with the one built.
PKG=com.framerevive.app
REMOTE=$("$ADB" -s "$SERIAL" shell pm path "$PKG" | head -1 | sed 's/^package://' | tr -d '\r')
INSTALLED=$("$ADB" -s "$SERIAL" shell sha256sum "$REMOTE" | awk '{print $1}' | tr -d '\r')
BUILT=$(shasum -a 256 "$APK" | awk '{print $1}')
if [ "$INSTALLED" = "$BUILT" ]; then echo "Installed and verified ($BUILT)."; else echo "The installed app differs from $APK ($INSTALLED)."; exit 1; fi
# The app can be killed by its own replacement (a start during the install fails inside Android), which leaves a chooser on screen;
# give it a few seconds, then start it if it is not running.
sleep 8
if [ -z "$("$ADB" -s "$SERIAL" shell pidof "$PKG" | tr -d '\r')" ]; then
  "$ADB" -s "$SERIAL" shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1
  sleep 5
fi
[ -n "$("$ADB" -s "$SERIAL" shell pidof "$PKG" | tr -d '\r')" ] && echo "The app is running." || { echo "The app is not running."; exit 1; }
