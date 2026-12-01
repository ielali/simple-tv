#!/usr/bin/env bash
# Checks the built APKs for the home guard (ADR-033, S7): the sideload APK must carry it, the play APK
# must not, neither in its manifest and resources nor in its code (the guard's classes and routes). Run after assembleSideloadDebug and assemblePlayDebug, or pass the two APKs:
#   tools/test/flavour-manifests.sh [sideload.apk play.apk]
# Finds aapt2 in $AAPT2, else the newest build-tools under $ANDROID_HOME, $ANDROID_SDK_ROOT or
# local.properties' sdk.dir.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
SIDELOAD="${1:-$ROOT/app/build/outputs/apk/sideload/debug/app-sideload-debug.apk}"
PLAY="${2:-$ROOT/app/build/outputs/apk/play/debug/app-play-debug.apk}"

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
AAPT2_BIN="$(find_aapt2)"

failures=0
fail() { echo "FAIL: $*"; failures=$((failures + 1)); }

# What a guard leaves in an APK: the service and its accessibility binding in the manifest, the
# adb-granted permission, and the accessibility XML resource.
MARKERS=(
  "com.ielali.simpletv.guard.HomeGuardService"
  "android.permission.WRITE_SECURE_SETTINGS"
  "android.accessibilityservice.AccessibilityService"
  "xml/home_guard_service"
)

# Manifest tree plus resource table, captured once and searched (never piped into grep -q).
dump() {
  local apk="$1"
  [[ -f "$apk" ]] || { echo "FAIL: missing $apk (assemble it first)" >&2; exit 1; }
  "$AAPT2_BIN" dump xmltree --file AndroidManifest.xml "$apk"
  "$AAPT2_BIN" dump resources "$apk"
}

SIDELOAD_DUMP="$(dump "$SIDELOAD")"
PLAY_DUMP="$(dump "$PLAY")"

for marker in "${MARKERS[@]}"; do
  [[ "$SIDELOAD_DUMP" == *"$marker"* ]] || fail "sideload APK lacks $marker"
  [[ "$PLAY_DUMP" != *"$marker"* ]] || fail "play APK contains $marker"
done

# The guard's code: its service and its routes. Only GET /api/guard ("not available") stays in play.
CODE_MARKERS=(
  "Lcom/ielali/simpletv/guard/HomeGuardService;"
  "Lcom/ielali/simpletv/guard/GuardSetup;"
  "Lcom/ielali/simpletv/guard/BannerOverlay;"
  "/api/guard/pause"
  "/api/guard/resume"
  "/api/guard/youtube-picker"
  "/api/debug/youtube-screen"
)
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
unzip -q -o "$SIDELOAD" 'classes*.dex' -d "$WORK/sideload"
unzip -q -o "$PLAY" 'classes*.dex' -d "$WORK/play"
# grep reads the dex files itself (no pipe), so -q is safe here.
for marker in "${CODE_MARKERS[@]}"; do
  grep -a -q -F -- "$marker" "$WORK"/sideload/*.dex || fail "sideload code lacks $marker"
  if grep -a -q -F -- "$marker" "$WORK"/play/*.dex; then fail "play code contains $marker"; fi
done

if (( failures > 0 )); then exit 1; fi
echo "OK: the guard is in the sideload APK and not in the play APK"
