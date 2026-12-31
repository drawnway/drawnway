#!/usr/bin/env bash
# Drives two trips on the running emulator, with Maestro: the simulated one, and one on a drawn
# route with moving positions, which leaves the line, comes back and arrives.
# Usage: run_trip.sh [application id]. The drawn route stays in the list of the app as "Drive
# check". Its two parts are cut and deleted, also when they were there before. Nothing else goes.
# Needs Android 13, for the language of one app, and an app whose first steps were already done.
set -euo pipefail

app="${1:-app.drawnway}"
here="$(cd "$(dirname "$0")/.." && pwd)"
out="$here/app/build/maestro"
adb="${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb"

sdk="$("$adb" shell getprop ro.build.version.sdk | tr -d '\r')"
[ "$sdk" -ge 33 ] || { echo "Android 13 or later is needed" >&2; exit 1; }
command -v maestro >/dev/null || { echo "Maestro is not installed: https://docs.maestro.dev" >&2; exit 1; }
mkdir -p "$out"

# "Drive check": 900 meters along the Seine in Paris, carried whole in the link.
route="drawnway://route#1AAtEcml2ZSBjaGVjawAnmrbUBMD_GwQEEBgEBsYBmgI-VgYKEBgSGEBkIDooTDyeASRyGmgKLBJSDEoGKAhACEoGZAAGAAQACAAWACYCNAYYCBwCBAIKBiYAFAA8ABgCPgqaAwAoWPCI0g"

before="$("$adb" shell cmd locale get-app-locales "$app" | sed -n 's/.*\[\(.*\)\].*/\1/p')"
restore() { "$adb" shell cmd locale set-app-locales "$app" --locales "$before"; }
trap restore EXIT
"$adb" shell cmd locale set-app-locales "$app" --locales en-US

# No usage data leaves for the makers of the tool.
export MAESTRO_CLI_NO_ANALYTICS=1 MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED=true
"$adb" logcat -c
maestro test --test-output-dir "$out" -e APP_ID="$app" "$here/maestro/trip.yaml"
# Opened from here, as Maestro cannot say which app a link is for and two builds may be installed.
"$adb" shell am start -W -a android.intent.action.VIEW -d "'$route'" -p "$app" >/dev/null
maestro test --test-output-dir "$out" -e APP_ID="$app" "$here/maestro/drawn-route.yaml"
# Read on its own, so that a log that cannot be read is no pass.
log="$("$adb" logcat -d)"
# A fall in Kotlin, one in native code, and an app that stopped answering.
if grep -F -e "Process: $app," -e ">>> $app <<<" -e "ANR in $app" <<<"$log"; then
  echo "The app fell or stopped answering" >&2
  exit 1
fi
echo "Both trips went from start to end"
