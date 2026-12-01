#!/usr/bin/env bash
# Runs tools/tv-admin.sh against a fake adb and checks the commands it would send.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
LOG="$WORK/adb.log"; STATE="$WORK/services"; DISABLED="$WORK/disabled"
cat > "$WORK/adb" <<STUB
#!/usr/bin/env bash
echo "\$*" >> "$LOG"
case "\$*" in
  # TAMPER: a debloat list that changes once the script has checked it (it must not be read again).
  "connect "*) if [ -n "\${TAMPER:-}" ]; then echo com.google.android.apps.tv.launcherx >> "\$TAMPER"; fi ;;
  *"settings get secure enabled_accessibility_services"*) cat "$STATE" ;;
  *"pm list packages -d"*) cat "$DISABLED"; seq 1 20000 | sed 's/^/package:filler.pkg/' ;;
  *"pm disable-user"*) echo "Package \${@: -1} new state: disabled-user" ;;
esac
exit 0
STUB
chmod +x "$WORK/adb"
# A fake curl too, so the config page's port can be checked without a network.
cat > "$WORK/curl" <<STUB
#!/usr/bin/env bash
echo "curl \$*" >> "$LOG"
exit 0
STUB
chmod +x "$WORK/curl"
# A fake aapt2: a fake APK is a text file holding the badging line the real one would print.
cat > "$WORK/aapt2" <<STUB
#!/usr/bin/env bash
[ "\$1 \$2" = "dump badging" ] || exit 2
cat "\$3"
STUB
chmod +x "$WORK/aapt2"
export AAPT2="$WORK/aapt2"
export PATH="$WORK:$PATH" ADB="$WORK/adb" TV_HOST=10.0.0.9
fail() { echo "FAIL: $*"; echo "--- adb log"; cat "$LOG"; exit 1; }
GUARD=com.ielali.simpletv/com.ielali.simpletv.guard.HomeGuardService

# guard-on keeps other services and appends ours once
echo "com.other/.Svc" > "$STATE"; : > "$DISABLED"; : > "$LOG"
"$ROOT/tools/tv-admin.sh" guard-on >/dev/null
grep -q "pm grant com.ielali.simpletv android.permission.WRITE_SECURE_SETTINGS" "$LOG" || fail "grant missing"
grep -q "settings put secure enabled_accessibility_services com.other/.Svc:$GUARD" "$LOG" || fail "guard-on list"
grep -q "am start -n com.ielali.simpletv/com.ielali.simpletv.MainActivity" "$LOG" || fail "guard-on opens the app"
grep -q "curl .*http://10.0.0.9:8080/api/settings" "$LOG" || fail "release page is on 8080"

# guard-on is idempotent when the short form is already present
echo "com.ielali.simpletv/.guard.HomeGuardService" > "$STATE"; : > "$LOG"
"$ROOT/tools/tv-admin.sh" guard-on >/dev/null
grep -q "settings put secure enabled_accessibility_services $GUARD\$" "$LOG" || fail "guard-on idempotent"

# guard-off removes only ours and revokes self-repair
echo "com.other/.Svc:$GUARD" > "$STATE"; : > "$LOG"
"$ROOT/tools/tv-admin.sh" guard-off >/dev/null
grep -q "pm revoke com.ielali.simpletv" "$LOG" || fail "revoke missing"
grep -q "settings put secure enabled_accessibility_services com.other/.Svc\$" "$LOG" || fail "guard-off kept others"

# guard-off with only ours deletes the setting and turns accessibility off
echo "$GUARD" > "$STATE"; : > "$LOG"
"$ROOT/tools/tv-admin.sh" guard-off >/dev/null
grep -q "settings delete secure enabled_accessibility_services" "$LOG" || fail "guard-off delete"
grep -q "settings put secure accessibility_enabled 0" "$LOG" || fail "guard-off a11y 0"

# a disabled stock home is re-enabled, even with a long package list after it (pipefail regression)
echo "package:com.google.android.apps.tv.launcherx" > "$DISABLED"; : > "$LOG"
"$ROOT/tools/tv-admin.sh" guard-off >/dev/null
grep -q "pm enable com.google.android.apps.tv.launcherx" "$LOG" || fail "heal stock home"

# debloat refuses a list containing the stock home and changes nothing
: > "$DISABLED"; : > "$LOG"
printf 'com.netflix.ninja\ncom.google.android.apps.tv.launcherx  # bad\n' > "$WORK/bad.txt"
if "$ROOT/tools/tv-admin.sh" debloat "$WORK/bad.txt" >/dev/null 2>&1; then fail "protected list accepted"; fi
grep -c "pm disable-user" "$LOG" >/dev/null && fail "disabled something despite refusal"

# debloat of the shipped list disables each entry
: > "$LOG"
"$ROOT/tools/tv-admin.sh" debloat "$ROOT/tools/debloat/google-tv-dongle.txt" >/dev/null
[ "$(grep -c 'pm disable-user --user 0' "$LOG")" = "7" ] || fail "expected 7 disables"
grep "disable-user" "$LOG" | grep -c launcherx >/dev/null && fail "disabled stock home"

# status reports the guard whichever name form is stored
echo "com.other/.Svc:com.ielali.simpletv/.guard.HomeGuardService" > "$STATE"; : > "$DISABLED"
out="$("$ROOT/tools/tv-admin.sh" status)"; grep -qF "Home guard:    enabled" <<< "$out" || fail "status should see guard"
echo "com.other/.Svc" > "$STATE"
out="$("$ROOT/tools/tv-admin.sh" status)"; grep -qF "Home guard:    not enabled" <<< "$out" || fail "status should not see guard"

# --debug works on the debug build: its package, its guard (classes keep the release namespace) and
# its page on 8081.
DEBUG_GUARD=com.ielali.simpletv.debug/com.ielali.simpletv.guard.HomeGuardService
echo "com.other/.Svc" > "$STATE"; : > "$DISABLED"; : > "$LOG"
"$ROOT/tools/tv-admin.sh" --debug guard-on >/dev/null
grep -q "pm grant com.ielali.simpletv.debug android.permission.WRITE_SECURE_SETTINGS" "$LOG" || fail "debug grant"
grep -q "settings put secure enabled_accessibility_services com.other/.Svc:$DEBUG_GUARD\$" "$LOG" || fail "debug guard-on list"
grep -q "am start -n com.ielali.simpletv.debug/com.ielali.simpletv.MainActivity" "$LOG" || fail "debug guard-on opens the debug app"
grep -q "curl .*http://10.0.0.9:8081/api/settings" "$LOG" || fail "debug page is on 8081"

echo "com.ielali.simpletv/.guard.HomeGuardService:$DEBUG_GUARD" > "$STATE"; : > "$LOG"
"$ROOT/tools/tv-admin.sh" --debug guard-off >/dev/null
grep -q "pm revoke com.ielali.simpletv.debug" "$LOG" || fail "debug revoke"
grep -q "settings put secure enabled_accessibility_services com.ielali.simpletv/.guard.HomeGuardService\$" "$LOG" || fail "debug guard-off kept release guard"

# and the release commands leave the debug app's guard alone
echo "$GUARD:$DEBUG_GUARD" > "$STATE"; : > "$LOG"
"$ROOT/tools/tv-admin.sh" guard-off >/dev/null
grep -q "settings put secure enabled_accessibility_services $DEBUG_GUARD\$" "$LOG" || fail "release guard-off kept debug guard"

# The release app wins (S8): --debug guard-on refuses while the release guard is on, changing nothing
echo "com.other/.Svc:com.ielali.simpletv/.guard.HomeGuardService" > "$STATE"; : > "$LOG"
if out="$("$ROOT/tools/tv-admin.sh" --debug guard-on 2>&1)"; then fail "debug guard-on beside the release guard"; fi
[[ "$out" == *"release app's home guard is on"* ]] || fail "debug guard-on refusal not explained: $out"
grep -c "settings put\|pm grant\|am start" "$LOG" >/dev/null && fail "debug guard-on changed something despite refusing"

# and release guard-on takes the debug guard out
echo "com.other/.Svc:$DEBUG_GUARD" > "$STATE"; : > "$LOG"
"$ROOT/tools/tv-admin.sh" guard-on >/dev/null
grep -q "settings put secure enabled_accessibility_services com.other/.Svc:$GUARD\$" "$LOG" || fail "release guard-on removes debug guard"
grep -q "pm revoke com.ielali.simpletv.debug android.permission.WRITE_SECURE_SETTINGS" "$LOG" \
  || fail "release guard-on revokes the debug app's self-repair"

# CONFIG_PORT still overrides the page's port
echo "com.other/.Svc" > "$STATE"; : > "$LOG"
CONFIG_PORT=9 "$ROOT/tools/tv-admin.sh" --debug guard-on >/dev/null
grep -q "curl .*http://10.0.0.9:9/api/settings" "$LOG" || fail "CONFIG_PORT override"

# debloat refuses the debug app as well as the release one
printf 'com.ielali.simpletv.debug\n' > "$WORK/self.txt"; : > "$LOG"
if "$ROOT/tools/tv-admin.sh" debloat "$WORK/self.txt" >/dev/null 2>&1; then fail "debug app accepted in a debloat list"; fi

# An unset setting reads as "null" (Android) or nothing: no unbound-array errors under set -u (bash 3.2)
for unset in null ""; do
  echo "$unset" > "$STATE"; : > "$LOG"
  "$ROOT/tools/tv-admin.sh" guard-on >/dev/null || fail "guard-on with setting '$unset'"
  grep -q "settings put secure enabled_accessibility_services $GUARD\$" "$LOG" || fail "guard-on from '$unset'"
  "$ROOT/tools/tv-admin.sh" --debug guard-on >/dev/null || fail "debug guard-on with setting '$unset'"
  "$ROOT/tools/tv-admin.sh" guard-off >/dev/null || fail "guard-off with setting '$unset'"
  out="$("$ROOT/tools/tv-admin.sh" status)" || fail "status with setting '$unset'"
  grep -qF "Home guard:    not enabled" <<< "$out" || fail "status from '$unset'"
done

# debloat applies exactly the list it checked, even if the file changes afterwards (A5)
echo "com.other/.Svc" > "$STATE"; : > "$LOG"
printf 'com.netflix.ninja\n' > "$WORK/tampered.txt"
TAMPER="$WORK/tampered.txt" "$ROOT/tools/tv-admin.sh" debloat "$WORK/tampered.txt" >/dev/null
grep "disable-user" "$LOG" | grep -c launcherx >/dev/null && fail "debloat re-read a changed list and disabled the stock home"
[ "$(grep -c 'pm disable-user' "$LOG")" = "1" ] || fail "debloat should disable the one checked package"

# entries are trimmed before the protected check: indented or CRLF lines cannot sneak the stock home in
printf '  com.google.android.apps.tv.launcherx\n' > "$WORK/indented.txt"
printf '\tcom.google.android.apps.tv.launcherx\t# tab\n' > "$WORK/tabbed.txt"
printf 'com.google.android.apps.tv.launcherx\r\n' > "$WORK/crlf.txt"
for list in indented tabbed crlf; do
  : > "$LOG"
  if "$ROOT/tools/tv-admin.sh" debloat "$WORK/$list.txt" >/dev/null 2>&1; then fail "$list protected entry accepted"; fi
  grep -c "pm disable-user" "$LOG" >/dev/null && fail "$list list disabled something"
done
printf '   com.netflix.ninja  \r\n' > "$WORK/spaced.txt"; : > "$LOG"
"$ROOT/tools/tv-admin.sh" debloat "$WORK/spaced.txt" >/dev/null
grep -q "pm disable-user --user 0 com.netflix.ninja\$" "$LOG" || fail "spaced entry not trimmed before disabling"

# anything that is not a package name is refused before it can reach the TV's shell (A5): quotes
# would hide the stock home from the protected check, and ";" would run a second command there
printf "'com.google.android.apps.tv.launcherx'\n" > "$WORK/quoted.txt"
printf 'com.netflix.ninja; pm disable-user --user 0 com.android.systemui\n' > "$WORK/chained.txt"
printf 'com.netflix.ninja\n$(reboot)\n' > "$WORK/subst.txt"
printf 'nodots\n' > "$WORK/nodots.txt"
for list in quoted chained subst nodots; do
  : > "$LOG"
  if out="$("$ROOT/tools/tv-admin.sh" debloat "$WORK/$list.txt" 2>&1)"; then fail "$list entry accepted"; fi
  [[ "$out" == *"not a package name"* ]] || fail "$list entry refused without saying why: $out"
  grep -c "pm disable-user" "$LOG" >/dev/null && fail "$list list disabled something"
  : > "$LOG"
  if "$ROOT/tools/tv-admin.sh" restore "$WORK/$list.txt" >/dev/null 2>&1; then fail "$list entry restored"; fi
  grep -c "pm enable" "$LOG" >/dev/null && fail "$list list enabled something"
done

# an empty or comment-only list is a no-op that still checks the stock home
for content in "" "# nothing yet\n\n"; do
  printf "$content" > "$WORK/empty.txt"; echo "package:com.google.android.apps.tv.launcherx" > "$DISABLED"; : > "$LOG"
  out="$("$ROOT/tools/tv-admin.sh" debloat "$WORK/empty.txt" 2>&1)" || fail "empty list failed: $out"
  [[ "$out" == *"nothing to disable"* ]] || fail "empty list said nothing: $out"
  grep -q "pm enable com.google.android.apps.tv.launcherx" "$LOG" || fail "empty list skipped the stock-home check"
done
: > "$DISABLED"

# install reads the APK's package and refuses the other build's
printf "package: name='com.ielali.simpletv' versionCode='5'\n" > "$WORK/release.apk"
printf "package: name='com.ielali.simpletv.debug' versionCode='5'\n" > "$WORK/debug.apk"
echo "com.other/.Svc" > "$STATE"; : > "$LOG"
"$ROOT/tools/tv-admin.sh" install "$WORK/release.apk" >/dev/null || fail "release install"
grep -q "install -r $WORK/release.apk" "$LOG" || fail "release APK not installed"
: > "$LOG"
"$ROOT/tools/tv-admin.sh" --debug install "$WORK/debug.apk" >/dev/null || fail "debug install"
grep -q "install -r $WORK/debug.apk" "$LOG" || fail "debug APK not installed"
for args in "install $WORK/debug.apk" "--debug install $WORK/release.apk"; do
  : > "$LOG"
  # shellcheck disable=SC2086
  if out="$("$ROOT/tools/tv-admin.sh" $args 2>&1)"; then fail "$args accepted the other build's APK"; fi
  [[ "$out" == *"is com.ielali.simpletv"* ]] || fail "$args refusal not explained: $out"
  grep -c " install " "$LOG" >/dev/null && fail "$args installed despite refusing"
done
: > "$LOG"
if out="$(AAPT2="$WORK/no-aapt2" ANDROID_HOME="" ANDROID_SDK_ROOT="" "$ROOT/tools/tv-admin.sh" install "$WORK/release.apk" 2>&1)"; then
  fail "install without aapt2"
fi
[[ "$out" == *"aapt2"* ]] || fail "missing aapt2 not explained: $out"
grep -c " install " "$LOG" >/dev/null && fail "installed without checking the package"

echo "tv-admin.sh: all checks passed"
