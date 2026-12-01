#!/usr/bin/env bash
# Checks that a release APK is signed with the release key and nothing else:
#   tools/test/release-signature.sh <apk> <expected SHA-256 of the signing certificate>
#   tools/test/release-signature.sh --debug-key <apk>   (the one-off move build: the debug key only)
# The fingerprint may be written AA:BB:... (as keytool and apksigner show it) or as plain hex. Fails
# when the APK is unsigned, has another or a second signer, or carries the committed debug key; and,
# for a release, when it is not com.ielali.simpletv or is debuggable.
# Finds apksigner in $APKSIGNER and aapt2 in $AAPT2, else the newest build-tools under $ANDROID_HOME,
# $ANDROID_SDK_ROOT or local.properties' sdk.dir.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
# SHA-256 of the committed shared debug key (app/keystore/debug.keystore). A release must never carry it.
DEBUG_SHA=a2893095dc221db24615f7439892f364cae38be8dbfddd82f4b57556d003d6f8

WANT_DEBUG=0
if [[ "${1:-}" == "--debug-key" ]]; then
  WANT_DEBUG=1
  APK="${2:?usage: $0 --debug-key <apk>}"
  EXPECTED="$DEBUG_SHA"
else
  APK="${1:?usage: $0 <apk> <expected-sha256>}"
  EXPECTED="${2:?usage: $0 <apk> <expected-sha256>}"
fi

find_tool() { # <name> <override>
  if [[ -n "$2" ]]; then echo "$2"; return; fi
  local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  if [[ -z "$sdk" && -f "$ROOT/local.properties" ]]; then
    sdk="$(sed -n 's/^sdk\.dir=//p' "$ROOT/local.properties")"
  fi
  local found=""
  for tool in "$sdk"/build-tools/*/"$1"; do
    [[ -x "$tool" ]] && found="$tool"
  done
  [[ -n "$found" ]] || { echo "FAIL: $1 not found; set ANDROID_HOME" >&2; exit 1; }
  echo "$found"
}
find_apksigner() { find_tool apksigner "${APKSIGNER:-}"; }

normalise() { tr -d ':[:space:]' <<< "$1" | tr 'A-F' 'a-f'; }

[[ -f "$APK" ]] || { echo "FAIL: $APK not found"; exit 1; }
want="$(normalise "$EXPECTED")"
[[ "$want" =~ ^[0-9a-f]{64}$ ]] || { echo "FAIL: expected fingerprint is not a SHA-256"; exit 1; }

# Capture, then search (never pipe into grep -q under pipefail).
if ! out="$("$(find_apksigner)" verify --print-certs "$APK" 2>&1)"; then
  echo "FAIL: $APK is not validly signed"
  sed -n 's/^\(ERROR\|DOES NOT VERIFY\).*/  &/p' <<< "$out"
  exit 1
fi
# "Signer #1 certificate ..." from older apksigners, "V3.0 Signer: certificate ..." per signing scheme
# from newer ones; the same certificate appears once per scheme, so count distinct certificates.
signers=()
while IFS= read -r line; do
  signers+=("$(normalise "$line")")
done < <(sed -n 's/^.*Signer.* certificate SHA-256 digest: *//p' <<< "$out" | sort -u)

if (( ${#signers[@]} == 0 )); then
  echo "FAIL: $APK has no signer that apksigner names; it said:"
  grep -v '^WARNING' <<< "$out" | sed 's/^/  /'
  exit 1
fi
if (( WANT_DEBUG == 0 )); then
  for s in "${signers[@]}"; do
    if [[ "$s" == "$DEBUG_SHA" ]]; then echo "FAIL: $APK is signed with the committed debug key"; exit 1; fi
  done
fi
if (( ${#signers[@]} != 1 )); then echo "FAIL: $APK has ${#signers[@]} signers, expected one"; exit 1; fi
if [[ "${signers[0]}" != "$want" ]]; then
  echo "FAIL: $APK is signed with ${signers[0]}, expected $want"
  exit 1
fi
# A release is the release package, never debuggable (the move build, --debug-key, is checked by
# move-apk.sh, which wants it debuggable).
if (( WANT_DEBUG == 0 )); then
  badging="$("$(find_tool aapt2 "${AAPT2:-}")" dump badging "$APK")"
  pkg="$(sed -n "s/^package: name='\([^']*\)'.*/\1/p" <<< "$badging")"
  [[ "$pkg" == "com.ielali.simpletv" ]] || { echo "FAIL: $APK is $pkg, not com.ielali.simpletv"; exit 1; }
  if [[ $'\n'"$badging"$'\n' == *$'\n'"application-debuggable"$'\n'* ]]; then echo "FAIL: $APK is debuggable"; exit 1; fi
fi
if (( WANT_DEBUG == 1 )); then
  echo "OK: $APK is signed with the committed debug key"
else
  echo "OK: $APK is signed with the expected release key"
fi
