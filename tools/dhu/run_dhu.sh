#!/usr/bin/env bash
# Starts the Android Auto Desktop Head Unit against the phone connected over adb.
# Usage: tools/dhu/run_dhu.sh [800x480|1280x720|1920x1080|wide]   (default 1280x720)
#
# On the phone first: Android Auto settings -> tap "Version" 10 times -> developer menu:
# enable "Unknown sources", then "Start head unit server".
set -euo pipefail

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
DHU_DIR="$SDK/extras/google/auto"
CFG="$(cd "$(dirname "$0")" && pwd)/machi_${1:-1280x720}.ini"

[[ -x "$DHU_DIR/desktop-head-unit" ]] || {
  echo "DHU not found in $DHU_DIR. Install: sdkmanager \"extras;google;auto\"" >&2
  exit 1
}
[[ -f "$CFG" ]] || { echo "No config $CFG" >&2; exit 1; }

adb forward tcp:5277 tcp:5277
cd "$DHU_DIR"
exec ./desktop-head-unit -c "$CFG"
