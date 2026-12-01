#!/usr/bin/env bash
# Checks the one-off move APK (the `move` build type): it must install over a TV's existing
# debug-signed com.ielali.simpletv and keep its data, so it is that package, labelled "Telly", and
# signed with the committed debug key and nothing else. It is debuggable like the builds it replaces,
# so tools/tv-playback.py can still read it.
#   tools/test/move-apk.sh [apk]   (default: the sideload move APK under app/build)
# Finds aapt2 in $AAPT2, else the newest build-tools under $ANDROID_HOME, $ANDROID_SDK_ROOT or
# local.properties' sdk.dir.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
APK="${1:-$ROOT/app/build/outputs/apk/sideload/move/app-sideload-move.apk}"

find_aapt2() {
  if [[ -n "${AAPT2:-}" ]]; then echo "$AAPT2"; return; fi
  local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  if [[ -z "$sdk" && -f "$ROOT/local.properties" ]]; then
    sdk="$(sed -n 's/^sdk\.dir=//p' "$ROOT/local.properties")"
  fi
  local found=""
  for tool in "$sdk"/build-tools/*/aapt2; do
    [[ -x "$tool" ]] && found="$tool"
  done
  [[ -n "$found" ]] || { echo "FAIL: aapt2 not found; set AAPT2 or ANDROID_HOME" >&2; exit 1; }
  echo "$found"
}

[[ -f "$APK" ]] || { echo "FAIL: $APK not found (assemble it first)"; exit 1; }
badging="$("$(find_aapt2)" dump badging "$APK")"
pkg="$(sed -n "s/^package: name='\([^']*\)'.*/\1/p" <<< "$badging")"
label="$(sed -n "s/^application: label='\([^']*\)'.*/\1/p" <<< "$badging")"
[[ "$pkg" == "com.ielali.simpletv" ]] || { echo "FAIL: $APK is $pkg, not com.ielali.simpletv"; exit 1; }
[[ "$label" == "Telly" ]] || { echo "FAIL: $APK is labelled '$label', not 'Telly'"; exit 1; }
[[ $'\n'"$badging"$'\n' == *$'\n'"application-debuggable"$'\n'* ]] || { echo "FAIL: $APK is not debuggable"; exit 1; }
bash "$ROOT/tools/test/release-signature.sh" --debug-key "$APK"
echo "OK: $APK is the move build: com.ielali.simpletv, Telly, debuggable, the committed debug key"
