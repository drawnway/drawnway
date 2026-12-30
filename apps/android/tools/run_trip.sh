#!/usr/bin/env bash
# Drives one simulated trip on the running emulator or phone, with Maestro.
# Usage: run_trip.sh [application id]. Nothing the app keeps is erased.
set -euo pipefail

app="${1:-app.drawnway}"
here="$(cd "$(dirname "$0")/.." && pwd)"
out="$here/app/build/maestro"
adb="${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb"

command -v maestro >/dev/null || { echo "Maestro is not installed: https://docs.maestro.dev" >&2; exit 1; }
mkdir -p "$out"

before="$("$adb" shell cmd locale get-app-locales "$app" | sed -n 's/.*\[\(.*\)\].*/\1/p')"
restore() { "$adb" shell cmd locale set-app-locales "$app" --locales "$before"; }
trap restore EXIT
"$adb" shell cmd locale set-app-locales "$app" --locales en-US

# No usage data leaves for the makers of the tool.
export MAESTRO_CLI_NO_ANALYTICS=1 MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED=true
"$adb" logcat -c
maestro test --test-output-dir "$out" -e APP_ID="$app" "$here/maestro/trip.yaml"
if "$adb" logcat -d | grep -F -e "Process: $app," -e "ANR in $app"; then
  echo "The app fell or stopped answering" >&2
  exit 1
fi
echo "The trip went from start to stop"
