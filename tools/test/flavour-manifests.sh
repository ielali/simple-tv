#!/usr/bin/env bash
# Checks the built APKs for the home guard (ADR-033, S7): the sideload APKs must carry it, the play
# APKs must not, neither in their manifest and resources nor in their code (the guard's classes and
# routes). Debug and release builds are both checked. Also: only the debug APKs (.debug, beside the
# release app) declare the release package in <queries>, to stay down beside it (BootTakeover, S8).
# Run after assembling the debug and release APKs of both flavours, or pass the four APKs:
#   tools/test/flavour-manifests.sh [sideload-debug.apk play-debug.apk sideload-release.apk play-release.apk]
# Finds aapt2 in $AAPT2, else the newest build-tools under $ANDROID_HOME, $ANDROID_SDK_ROOT or
# local.properties' sdk.dir.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
# A release APK is app-<flavour>-release.apk when signed, app-<flavour>-release-unsigned.apk when not.
# The signed one wins: an unsigned one beside it is left over from an earlier build without the key.
release_apk() {
  local dir="$ROOT/app/build/outputs/apk/$1/release"
  if [[ -f "$dir/app-$1-release.apk" ]]; then echo "$dir/app-$1-release.apk"
  elif [[ -f "$dir/app-$1-release-unsigned.apk" ]]; then echo "$dir/app-$1-release-unsigned.apk"
  else echo "$dir/app-$1-release.apk"; fi
}
SIDELOAD="${1:-$ROOT/app/build/outputs/apk/sideload/debug/app-sideload-debug.apk}"
PLAY="${2:-$ROOT/app/build/outputs/apk/play/debug/app-play-debug.apk}"
SIDELOAD_RELEASE="${3:-$(release_apk sideload)}"
PLAY_RELEASE="${4:-$(release_apk play)}"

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

# The release package named in <queries> (android:name exactly the id, not a class under it).
QUERY_MARKER=':name(0x01010003)="com.ielali.simpletv"'
queries_release() { [[ "$1" == *"E: queries"* && "$1" == *"$QUERY_MARKER"* ]]; }

WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT

check_pair() { # <label> <sideload apk> <play apk>
  local label="$1" sideload_dump play_dump marker
  sideload_dump="$(dump "$2")"
  play_dump="$(dump "$3")"
  for marker in "${MARKERS[@]}"; do
    [[ "$sideload_dump" == *"$marker"* ]] || fail "sideload $label APK lacks $marker"
    [[ "$play_dump" != *"$marker"* ]] || fail "play $label APK contains $marker"
  done
  if [[ "$label" == debug ]]; then
    queries_release "$sideload_dump" || fail "sideload debug APK does not query com.ielali.simpletv"
    queries_release "$play_dump" || fail "play debug APK does not query com.ielali.simpletv"
  else
    queries_release "$sideload_dump" && fail "sideload $label APK queries com.ielali.simpletv"
    queries_release "$play_dump" && fail "play $label APK queries com.ielali.simpletv"
  fi
  rm -rf "$WORK/sideload" "$WORK/play"
  unzip -q -o "$2" 'classes*.dex' -d "$WORK/sideload"
  unzip -q -o "$3" 'classes*.dex' -d "$WORK/play"
  # grep reads the dex files itself (no pipe), so -q is safe here.
  for marker in "${CODE_MARKERS[@]}"; do
    grep -a -q -F -- "$marker" "$WORK"/sideload/*.dex || fail "sideload $label code lacks $marker"
    if grep -a -q -F -- "$marker" "$WORK"/play/*.dex; then fail "play $label code contains $marker"; fi
  done
  return 0
}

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
# Which app an APK is, and whether it is debuggable: releases are com.ielali.simpletv and never
# debuggable; debug builds are com.ielali.simpletv.debug.
check_identity() { # <label> <apk> <package> <debuggable: yes|no>
  local badging pkg
  badging="$("$AAPT2_BIN" dump badging "$2")"
  pkg="$(sed -n "s/^package: name='\([^']*\)'.*/\1/p" <<< "$badging")"
  [[ "$pkg" == "$3" ]] || fail "$1 APK is $pkg, not $3"
  if [[ $'\n'"$badging"$'\n' == *$'\n'"application-debuggable"$'\n'* ]]; then
    [[ "$4" == yes ]] || fail "$1 APK is debuggable"
  else
    [[ "$4" == no ]] || fail "$1 APK is not debuggable"
  fi
}

check_pair debug "$SIDELOAD" "$PLAY"
check_pair release "$SIDELOAD_RELEASE" "$PLAY_RELEASE"
check_identity "sideload debug" "$SIDELOAD" com.ielali.simpletv.debug yes
check_identity "play debug" "$PLAY" com.ielali.simpletv.debug yes
check_identity "sideload release" "$SIDELOAD_RELEASE" com.ielali.simpletv no
check_identity "play release" "$PLAY_RELEASE" com.ielali.simpletv no

if (( failures > 0 )); then exit 1; fi
echo "OK: the guard is in the sideload APKs and not in the play APKs; only debug APKs query the release app; releases are com.ielali.simpletv and not debuggable"
