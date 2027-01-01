#!/usr/bin/env bash
# Drives the app on the car's screen of the simulator, and keeps a picture of each step.
# Usage: car_screens.sh SIMULATOR APP FOLDER
#   SIMULATOR: its id. iOS 26.4 and 26.5 close the car's screen by a fault of their own.
#   APP: Drawnway.app built for the simulator. FOLDER: where the pictures go.
# Xcode 27 has no car's screen. The Mac must let osascript control other apps.
# Ends with 75 when the simulator itself stood still, which says nothing about the app.
set -euo pipefail

if [[ $# -ne 3 ]]; then
  echo "Usage: car_screens.sh SIMULATOR APP FOLDER" >&2
  exit 2
fi
phone=$1 app=$2 pictures=$3
here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
work=$(mktemp -d)
mkdir -p "$pictures"
xcrun swiftc -O "$here/car_look.swift" -o "$work/look"

picture() { xcrun simctl io "$phone" screenshot --display=external "$pictures/$1.png" 2>/dev/null; }

# The car's own clock is on every picture, so after more than a minute two of them are never the same.
stood_still() {
  picture still-1 || return 1
  sleep 65
  picture still-2 || return 1
  cmp -s "$pictures/still-1.png" "$pictures/still-2.png"
}

finish() {
  local status=$?
  if [[ $status -ne 0 ]] && stood_still; then
    echo "The simulator stood still" >&2
    status=75
  fi
  rm -rf "${work:?}"
  exit "$status"
}
trap finish EXIT

# The window that shows the car, then everything in it: "x y width height" a line.
read_window() {
  osascript <<'SCRIPT'
tell application "System Events" to tell process "Simulator"
  set car to first window whose name contains "CarPlay"
  perform action "AXRaise" of car
  set found to ""
  repeat with part in {car} & (entire contents of car)
    try
      set {x, y} to position of part
      set {w, h} to size of part
      set found to found & x & " " & y & " " & w & " " & h & linefeed
    end try
  end repeat
  return found
end tell
SCRIPT
}

# It is not there at once, and not always when something else just changed.
window() {
  for _ in $(seq 1 20); do
    if read_window 2>"$work/why" | grep . >"$work/window"; then return; fi
    sleep 2
  done
  echo "The car's window is not there: $(cat "$work/why")" >&2
  return 1
}

# Waits until the car shows a text. The last picture stays under the name of the step.
sees() {
  local found=""
  for _ in $(seq 1 "${3:-15}"); do
    if picture "$1" && found=$("$work/look" "$pictures/$1.png" "$2"); then
      echo "$1: sees $2"
      return
    fi
    sleep 2
  done
  echo "$1: does not see $2, $found" >&2
  return 1
}

# Taps a text of the last picture, or so many points above it.
tap() {
  local at
  window
  at=$("$work/look" "$pictures/$1.png" "$2" "$work/window")
  at="${at% *} $((${at#* } - ${3:-0}))"
  echo "$1: taps $2 at $at"
  osascript -e 'tell application "Simulator" to activate'
  osascript -l JavaScript - "$at" <<'SCRIPT'
ObjC.import("CoreGraphics");
function run([at]) {
  const [x, y] = at.split(" ").map(Number);
  // Moved there, pressed, let go.
  for (const kind of [5, 1, 2]) {
    $.CGEventPost(0, $.CGEventCreateMouseEvent($(), kind, $.CGPointMake(x, y), 0));
    delay(0.25);
  }
  const now = $.CGEventGetLocation($.CGEventCreate($()));
  return `the pointer is at ${now.x} ${now.y}`;
}
SCRIPT
  sleep 2
  screencapture -x "$pictures/$1-mac.png" || true
}

# Taps a text, and again when the next screen does not come: goes STEP TEXT NEXT TEXT [ABOVE]
goes() {
  local from=$1
  for _ in 1 2 3; do
    tap "$from" "$2" "${5:-0}" || return 1
    if sees "$3" "$4" 8; then return; fi
    # Where things are now, and not where they were.
    from="$1-again"
    picture "$from"
  done
  return 1
}

xcrun simctl boot "$phone" 2>/dev/null || true
xcrun simctl bootstatus "$phone" -b >/dev/null
open -a "$(xcode-select -p)/Applications/Simulator.app" --args -CurrentDeviceUDID "$phone"
xcrun simctl install "$phone" "$app"
xcrun simctl privacy "$phone" grant location-always app.drawnway

# A kept route, as if it had been opened on the phone: along the Seine, in Paris.
id=5D3C6C1E-52B5-4C0B-9C50-6C5C7D2E1F10
kept="$(xcrun simctl get_app_container "$phone" app.drawnway data)/Library/Application Support/Drawnway"
mkdir -p "$kept"
cat >"$kept/$id.route" <<'GPX'
<gpx version="1.1"><trk><name>Along the river</name><trkseg>
<trkpt lat="48.8590" lon="2.3400"/><trkpt lat="48.8580" lon="2.3440"/><trkpt lat="48.8570" lon="2.3480"/>
<trkpt lat="48.8600" lon="2.3495"/><trkpt lat="48.8630" lon="2.3510"/>
</trkseg></trk></gpx>
GPX
# And so many others that the car has to show them in parts.
{
  printf '[{"id":"%s","name":"Along the river","keptAt":0,"lengthM":1300,"turns":1}' "$id"
  for n in $(seq 2 600); do
    printf ',{"id":"5D3C6C1E-52B5-4C0B-9C50-%012d","name":"Route %s","keptAt":0,"lengthM":900,"turns":0}' "$n" "$n"
  done
  printf ']'
} >"$kept/routes.json"
# A value given here covers the kept one. The car opens the app that already runs.
xcrun simctl launch "$phone" app.drawnway -AppleLanguages "(en-US)" -AppleLocale en-US -agreed 0 >/dev/null
sleep 8

osascript <<'SCRIPT'
tell application "Simulator" to activate
delay 2
tell application "System Events" to tell process "Simulator"
  click menu item "CarPlay" of menu 1 of menu item "External Displays" of menu 1 of menu bar item "I/O" of menu bar 1
end tell
SCRIPT
sleep 15

# Before the yes to the Terms.
sees 0-car Drawnway
sleep 10
goes 0-car Drawnway 0-setup "not finished" 44
xcrun simctl terminate "$phone" app.drawnway
sleep 3
xcrun simctl launch "$phone" app.drawnway -AppleLanguages "(en-US)" -AppleLocale en-US -agreed 4 -toured 1 >/dev/null
sleep 8
screencapture -x "$pictures/mac.png" || true
window
sort -u "$work/window" | head -20

sees 1-car Drawnway
sleep 10
# The icon, over its name.
goes 1-car Drawnway 2-home Routes 44
goes 2-home Routes 3-routes "Along the river"
goes 3-routes "Along the river" 4-offer Start
goes 4-offer Start 5-waiting Stop
xcrun simctl location "$phone" start --speed=14 --interval=1 \
  48.8590,2.3400 48.8580,2.3440 48.8570,2.3480 48.8600,2.3495 48.8630,2.3510
sleep 15
sees 6-driving "Turn left"
xcrun simctl io "$phone" screenshot "$pictures/6-phone.png" 2>/dev/null
sees 7-arrived "You have arrived" || sees 7-arrived "You have arrived" || sees 7-arrived "You have arrived"
goes 7-arrived Close 8-stopped Start
