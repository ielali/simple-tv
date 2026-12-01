#!/usr/bin/env bash
# Tests tools/test/release-signature.sh and tools/test/move-apk.sh with throwaway keys: tiny APKs are
# linked with aapt2, then signed with a made-up "release" key, with the committed debug key, or not at all.
# Needs the SDK's build-tools (aapt2, apksigner), a platform's android.jar, and a JDK's keytool.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
CHECK="$ROOT/tools/test/release-signature.sh"
MOVE_CHECK="$ROOT/tools/test/move-apk.sh"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT

sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$sdk" && -f "$ROOT/local.properties" ]]; then sdk="$(sed -n 's/^sdk\.dir=//p' "$ROOT/local.properties")"; fi
newest() { local found=""; for f in "$@"; do [[ -e "$f" ]] && found="$f"; done; echo "$found"; }
AAPT2_BIN="$(newest "$sdk"/build-tools/*/aapt2)"
APKSIGNER_BIN="$(newest "$sdk"/build-tools/*/apksigner)"
ANDROID_JAR="$(newest "$sdk"/platforms/android-*/android.jar)"
KEYTOOL_BIN="${JAVA_HOME:+$JAVA_HOME/bin/}keytool"
[[ -n "$AAPT2_BIN" && -n "$APKSIGNER_BIN" && -n "$ANDROID_JAR" ]] || { echo "FAIL: SDK build-tools or platform not found"; exit 1; }
export APKSIGNER="$APKSIGNER_BIN" AAPT2="$AAPT2_BIN"

fail() { echo "FAIL: $*"; exit 1; }

# Prints a keystore entry's SHA-256 certificate fingerprint, AA:BB:... as keytool shows it.
sha256_of() {
  local out; out="$("$KEYTOOL_BIN" -list -v -keystore "$1" -storepass "$2" -alias "$3")"
  sed -n 's/^[[:space:]]*SHA256: *//p' <<< "$out"
}

cat > "$WORK/AndroidManifest.xml" <<'XML'
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.ielali.simpletv">
    <uses-sdk android:minSdkVersion="24" android:targetSdkVersion="35" />
    <application />
</manifest>
XML
"$AAPT2_BIN" link -o "$WORK/unsigned.apk" -I "$ANDROID_JAR" --manifest "$WORK/AndroidManifest.xml"

"$KEYTOOL_BIN" -genkeypair -keystore "$WORK/release.p12" -storetype PKCS12 -storepass throwaway -keypass throwaway \
  -alias release -keyalg RSA -keysize 2048 -validity 1 -dname "CN=Throwaway" >/dev/null 2>&1
RELEASE_SHA="$(sha256_of "$WORK/release.p12" throwaway release)"
DEBUG_SHA="$(sha256_of "$ROOT/app/keystore/debug.keystore" android androiddebugkey)"
[[ -n "$RELEASE_SHA" && -n "$DEBUG_SHA" ]] || fail "could not read the keys' fingerprints"

sign() { # <out> <keystore> <pass> <alias> [unsigned apk]
  cp "${5:-$WORK/unsigned.apk}" "$1"
  "$APKSIGNER" sign --ks "$2" --ks-pass "pass:$3" --ks-key-alias "$4" --key-pass "pass:$3" "$1" 2>"$WORK/sign.err" \
    || { cat "$WORK/sign.err"; fail "could not sign $1"; }
}
sign_debug() { sign "$1" "$ROOT/app/keystore/debug.keystore" android androiddebugkey "${2:-}"; }
sign "$WORK/release.apk" "$WORK/release.p12" throwaway release
sign_debug "$WORK/debug.apk"

# Signed with the expected key: passes, whether the fingerprint has colons and capitals or not.
out="$("$CHECK" "$WORK/release.apk" "$RELEASE_SHA" 2>&1)" || fail "release-signed APK rejected: $out"
lower="$(tr -d ':' <<< "$RELEASE_SHA" | tr 'A-F' 'a-f')"
out="$("$CHECK" "$WORK/release.apk" "$lower" 2>&1)" || fail "fingerprint without colons rejected: $out"

# Signed with another key than expected: fails.
if "$CHECK" "$WORK/release.apk" "$DEBUG_SHA" >/dev/null 2>&1; then fail "wrong fingerprint accepted"; fi

# Signed with the committed debug key: fails even when that is what the caller expects.
if out="$("$CHECK" "$WORK/debug.apk" "$DEBUG_SHA" 2>&1)"; then fail "debug-signed APK accepted"; fi
[[ "$out" == *"debug key"* ]] || fail "debug-signed APK not named as such: $out"

# Not signed at all, or missing: fails.
if "$CHECK" "$WORK/unsigned.apk" "$RELEASE_SHA" >/dev/null 2>&1; then fail "unsigned APK accepted"; fi
if "$CHECK" "$WORK/nothing.apk" "$RELEASE_SHA" >/dev/null 2>&1; then fail "missing APK accepted"; fi

# No expected fingerprint: usage error.
if "$CHECK" "$WORK/release.apk" >/dev/null 2>&1; then fail "missing argument accepted"; fi

# --debug-key: the one-off move build must carry the committed debug key and nothing else.
out="$("$CHECK" --debug-key "$WORK/debug.apk" 2>&1)" || fail "debug-signed APK rejected by --debug-key: $out"
if "$CHECK" --debug-key "$WORK/release.apk" >/dev/null 2>&1; then fail "--debug-key accepted another key"; fi
if "$CHECK" --debug-key "$WORK/unsigned.apk" >/dev/null 2>&1; then fail "--debug-key accepted an unsigned APK"; fi

# move-apk.sh: the move APK is the release package, labelled Telly, signed with the debug key.
app() { # <out> <package> <label> [debuggable]
  mkdir -p "$WORK/$1.d"
  cat > "$WORK/$1.d/AndroidManifest.xml" <<XML
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$2">
    <uses-sdk android:minSdkVersion="24" android:targetSdkVersion="35" />
    <application android:label="$3" android:debuggable="${4:-true}" />
</manifest>
XML
  "$AAPT2_BIN" link -o "$WORK/$1" -I "$ANDROID_JAR" --manifest "$WORK/$1.d/AndroidManifest.xml"
}
app move-unsigned.apk com.ielali.simpletv Telly
app debug-app-unsigned.apk com.ielali.simpletv.debug "Telly debug"
app labelled-unsigned.apk com.ielali.simpletv "Telly debug"
app undebuggable-unsigned.apk com.ielali.simpletv Telly false
sign_debug "$WORK/move.apk" "$WORK/move-unsigned.apk"
sign "$WORK/move-release-key.apk" "$WORK/release.p12" throwaway release "$WORK/move-unsigned.apk"
sign_debug "$WORK/debug-app.apk" "$WORK/debug-app-unsigned.apk"
sign_debug "$WORK/labelled.apk" "$WORK/labelled-unsigned.apk"
sign_debug "$WORK/undebuggable.apk" "$WORK/undebuggable-unsigned.apk"
out="$("$MOVE_CHECK" "$WORK/move.apk" 2>&1)" || fail "move APK rejected: $out"
for bad in move-release-key.apk debug-app.apk labelled.apk undebuggable.apk move-unsigned.apk; do
  if "$MOVE_CHECK" "$WORK/$bad" >/dev/null 2>&1; then fail "move check accepted $bad"; fi
done

# A release must also be the release package and not debuggable, whatever key it carries.
app release-debuggable-unsigned.apk com.ielali.simpletv Telly true
app release-other-unsigned.apk com.ielali.simpletv.debug Telly false
sign "$WORK/release-debuggable.apk" "$WORK/release.p12" throwaway release "$WORK/release-debuggable-unsigned.apk"
sign "$WORK/release-other.apk" "$WORK/release.p12" throwaway release "$WORK/release-other-unsigned.apk"
if out="$("$CHECK" "$WORK/release-debuggable.apk" "$RELEASE_SHA" 2>&1)"; then fail "debuggable release accepted"; fi
[[ "$out" == *"debuggable"* ]] || fail "debuggable release not named as such: $out"
if out="$("$CHECK" "$WORK/release-other.apk" "$RELEASE_SHA" 2>&1)"; then fail "release of another package accepted"; fi
[[ "$out" == *"com.ielali.simpletv.debug"* ]] || fail "wrong package not named: $out"

echo "release-signature.sh and move-apk.sh: all checks passed"
