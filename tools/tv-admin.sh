#!/usr/bin/env bash
# Simple TV admin over adb. Safe by design: packages are disabled, never uninstalled, and the stock
# Google TV home is never touched (disabling it can loop Android 14 Google TV into recovery).
#
#   TV_HOST=192.168.1.50 tools/tv-admin.sh [--debug] <command>
#
# --debug works on the debug build (com.ielali.simpletv.debug, page on port 8081) instead of the
# release app (com.ielali.simpletv, port 8080). CONFIG_PORT overrides the port either way. The release
# app wins: --debug guard-on refuses while its guard is on, and release guard-on removes the debug one.
# install checks the APK's package with aapt2 ($AAPT2, else the newest build-tools under $ANDROID_HOME).
#
# Commands
#   status              model, Simple TV build, guard state, stock home health
#   install <apk>       install/upgrade Simple TV, then guard-on
#   guard-on            grant self-repair permission, enable the home guard, open Simple TV
#   guard-off           disable the home guard and stop it re-enabling itself
#   stock               guard-off, then show the normal Google TV home
#   debloat <list>      disable every package in a list file (see tools/debloat/)
#   restore <list>      re-enable every package in a list file
#   packages            list installed packages (system and user) to build a debloat list
#
# Idea credit: tv-vibehack (MIT), github.com/toomramcharan/tv-vibehack.
set -euo pipefail

RELEASE_APP=com.ielali.simpletv
DEBUG_APP=com.ielali.simpletv.debug
APP="$RELEASE_APP" DEFAULT_PORT=8080
if [ "${1:-}" = "--debug" ]; then
  APP="$DEBUG_APP" DEFAULT_PORT=8081
  shift
fi
# The debug app keeps the release app's class names (its namespace); only the package differs.
CLASSES=com.ielali.simpletv
GUARD="$APP/$CLASSES.guard.HomeGuardService"
RELEASE_GUARD="$RELEASE_APP/$CLASSES.guard.HomeGuardService"
DEBUG_GUARD="$DEBUG_APP/$CLASSES.guard.HomeGuardService"
MAIN_ACTIVITY="$APP/$CLASSES.MainActivity"
STOCK_HOME=com.google.android.apps.tv.launcherx
CONFIG_PORT="${CONFIG_PORT:-$DEFAULT_PORT}"
ADB="${ADB:-adb}"

# Never disabled by this script, whatever a list says.
PROTECTED_PACKAGES=(
  "$STOCK_HOME"
  com.google.android.tvlauncher
  com.google.android.tungsten.setupwraith
  com.android.tv.settings
  com.android.systemui
  com.android.providers.settings
  com.google.android.gms
  com.google.android.gsf
  com.android.vending
  com.google.android.youtube.tv
  android
  "$RELEASE_APP"
  "$DEBUG_APP"
)

die() { echo "error: $*" >&2; exit 1; }

serial() {
  [ -n "${TV_HOST:-}" ] || die "set TV_HOST to the TV's IP address, e.g. TV_HOST=192.168.1.50 $0 status"
  echo "${TV_HOST}:${TV_PORT:-5555}"
}

tv() { "$ADB" -s "$(serial)" shell "$@" | tr -d '\r'; }

connect() { "$ADB" connect "$(serial)" >/dev/null 2>&1 || true; }

# pkg/.Cls and pkg/pkg.Cls name the same component (mirrors AccessibilityServiceList.kt).
normalise() {
  local e="$1"
  [[ "$e" == */* ]] || { echo "$e"; return; }
  local pkg="${e%%/*}" cls="${e#*/}"
  [[ "$cls" == .* ]] && cls="$pkg$cls"
  echo "$pkg/$cls"
}

# The setting's entries, one per line; an unset setting reads as "null" or nothing. Lines, not
# arrays: bash 3.2 (macOS) treats "${empty[@]}" as unbound under set -u.
service_entries() {
  local value="$1"
  [ "$value" = "null" ] && value=""
  tr ':' '\n' <<< "$value" | sed '/^$/d'
}

# The setting without the given guards' entries, colon-separated.
services_without() {
  local value="$1" entry drop keep out=""; shift
  while IFS= read -r entry; do
    keep=1
    for drop in "$@"; do
      [ "$(normalise "$entry")" = "$(normalise "$drop")" ] && keep=0
    done
    [ "$keep" = 1 ] && out="${out:+$out:}$entry"
  done < <(service_entries "$value")
  echo "$out"
}

services_without_guard() { services_without "$1" "$GUARD"; }

# has_guard <setting> [component]: is that guard (default: this build's) enabled?
has_guard() {
  local entry value="$1" component="${2:-$GUARD}"
  while IFS= read -r entry; do
    [ "$(normalise "$entry")" = "$(normalise "$component")" ] && return 0
  done < <(service_entries "$value")
  return 1
}

# A package name and nothing else: letters, digits and underscores in two or more dotted parts. The
# list's entries end up in `adb shell`, which a remote sh runs, so quotes, spaces or ";" must never
# get there (A5): they could hide the stock home from the protected check or run another command.
is_package_name() { [[ "$1" =~ ^[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)+$ ]]; }

is_protected() {
  local p
  for p in "${PROTECTED_PACKAGES[@]}"; do [ "$1" = "$p" ] && return 0; done
  return 1
}

# One package per line: CRs, comments and surrounding spaces or tabs removed, blank lines dropped.
# Never fails on an empty list (grep would, and set -e would then exit without a word).
read_list() {
  [ -f "$1" ] || die "list not found: $1"
  tr -d '\r' < "$1" | sed -E 's/#.*$//; s/^[[:space:]]+//; s/[[:space:]]+$//; /^$/d'
}

# Reads a list once into LIST_PACKAGES and refuses it if it names a protected package (A5). Callers
# apply exactly what was checked, never the file again.
LIST_PACKAGES=()
load_list() {
  local pkg bad=0 content
  content="$(read_list "$1")"
  LIST_PACKAGES=()
  while IFS= read -r pkg; do
    [ -n "$pkg" ] || continue
    LIST_PACKAGES+=("$pkg")
    if ! is_package_name "$pkg"; then echo "refusing: '$pkg' is not a package name" >&2; bad=1; continue; fi
    if is_protected "$pkg"; then echo "refusing: $pkg is protected and must stay enabled" >&2; bad=1; fi
  done <<< "$content"
  [ "$bad" = 0 ] || die "fix the entries above in $1; nothing was changed"
}

# Search captured output, never `cmd | grep -q`: with pipefail an early grep exit makes the pipe fail.
contains_line() { grep -qxF -- "$2" <<< "$1"; }
contains_text() { grep -qF -- "$2" <<< "$1"; }

heal_stock_home() {
  local disabled; disabled="$(tv pm list packages -d)"
  if contains_line "$disabled" "package:$STOCK_HOME"; then
    echo "WARNING: stock Google TV home was disabled. Re-enabling it to prevent a boot loop."
    tv pm enable "$STOCK_HOME" >/dev/null
  fi
}

cmd_status() {
  connect
  echo "Device:        $(tv getprop ro.product.manufacturer) $(tv getprop ro.product.model), Android $(tv getprop ro.build.version.release)"
  local pkginfo; pkginfo="$(tv dumpsys package "$APP")"
  echo "Simple TV:     $(sed -n 's/^ *versionName=//p' <<< "$pkginfo" | sed -n 1p)"
  if has_guard "$(tv settings get secure enabled_accessibility_services)"; then
    echo "Home guard:    enabled"
  else
    echo "Home guard:    not enabled (run: $0 guard-on)"
  fi
  if contains_text "$pkginfo" "android.permission.WRITE_SECURE_SETTINGS: granted=true"; then
    echo "Self-repair:   allowed"
  else
    echo "Self-repair:   not granted"
  fi
  heal_stock_home
  echo "Stock home:    enabled"
  local windows; windows="$(tv dumpsys window)"
  echo "Focused:       $(grep -E 'mCurrentFocus' <<< "$windows" | sed -n '1s/^ *//p')"
}

cmd_guard_on() {
  connect
  local current rest
  current="$(tv settings get secure enabled_accessibility_services)"
  # Two guards would fight over HOME. The release app wins (S8): the debug guard never joins it, and
  # the release guard takes the debug one out.
  if [ "$APP" = "$DEBUG_APP" ] && has_guard "$current" "$RELEASE_GUARD"; then
    die "the release app's home guard is on; the debug app's guard would fight it. Run '$0 guard-off' first."
  fi
  heal_stock_home
  tv pm grant "$APP" android.permission.WRITE_SECURE_SETTINGS
  if [ "$APP" = "$RELEASE_APP" ]; then
    # The debug app must not put its guard back by itself either (fails harmlessly if not installed).
    tv pm revoke "$DEBUG_APP" android.permission.WRITE_SECURE_SETTINGS >/dev/null 2>&1 || true
    rest="$(services_without "$current" "$GUARD" "$DEBUG_GUARD")"
  else
    rest="$(services_without_guard "$current")"
  fi
  tv settings put secure enabled_accessibility_services "${rest:+$rest:}$GUARD"
  tv settings put secure accessibility_enabled 1
  curl -fsS -m 5 -X PUT -H 'Content-Type: application/json' \
    --data '{"guardEnabled":true}' "http://${TV_HOST}:${CONFIG_PORT}/api/settings" >/dev/null 2>&1 || true
  tv am start -n "$MAIN_ACTIVITY" >/dev/null
  echo "Home guard enabled. Simple TV is in front."
}

cmd_guard_off() {
  connect
  # Tell the app first so it does not re-enable the guard at the next boot; revoking the permission
  # makes sure even if the config server is unreachable.
  curl -fsS -m 5 -X PUT -H 'Content-Type: application/json' \
    --data '{"guardEnabled":false}' "http://${TV_HOST}:${CONFIG_PORT}/api/settings" >/dev/null 2>&1 || true
  tv pm revoke "$APP" android.permission.WRITE_SECURE_SETTINGS >/dev/null 2>&1 || true
  local current rest
  current="$(tv settings get secure enabled_accessibility_services)"
  rest="$(services_without_guard "$current")"
  if [ -n "$rest" ]; then
    tv settings put secure enabled_accessibility_services "$rest"
  else
    tv settings delete secure enabled_accessibility_services >/dev/null
    tv settings put secure accessibility_enabled 0
  fi
  heal_stock_home
  echo "Home guard disabled."
}

cmd_stock() {
  cmd_guard_off
  tv input keyevent KEYCODE_HOME
  echo "Normal Google TV home is showing."
}

find_aapt2() {
  if [ -n "${AAPT2:-}" ]; then
    [ -x "$AAPT2" ] || die "AAPT2=$AAPT2 is not an executable aapt2"
    echo "$AAPT2"; return
  fi
  local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}" tool found=""
  if [ -n "$sdk" ]; then
    for tool in "$sdk"/build-tools/*/aapt2; do [ -x "$tool" ] && found="$tool"; done
  fi
  [ -n "$found" ] || die "aapt2 not found, so the APK's package cannot be checked; set AAPT2 or ANDROID_HOME"
  echo "$found"
}

# The application id inside an APK.
apk_package() {
  local badging aapt2
  aapt2="$(find_aapt2)"
  badging="$("$aapt2" dump badging "$1")" || die "cannot read $1 with aapt2"
  sed -n "s/^package: name='\([^']*\)'.*/\1/p" <<< "$badging" | sed -n 1p
}

cmd_install() {
  local apk="${1:?usage: $0 install <simple-tv.apk>}" pkg
  [ -f "$apk" ] || die "APK not found: $apk"
  pkg="$(apk_package "$apk")"
  if [ "$pkg" != "$APP" ]; then
    if [ "$APP" = "$DEBUG_APP" ]; then
      die "$apk is ${pkg:-not an app}, not $APP; drop --debug to install the release app"
    fi
    die "$apk is ${pkg:-not an app}, not $APP; use --debug for the debug app"
  fi
  connect
  "$ADB" -s "$(serial)" install -r "$apk"
  cmd_guard_on
}

cmd_debloat() {
  local list="${1:?usage: $0 debloat <list>}" pkg
  load_list "$list"
  connect
  [ "${#LIST_PACKAGES[@]}" -gt 0 ] || echo "nothing to disable in $list"
  for pkg in ${LIST_PACKAGES[@]+"${LIST_PACKAGES[@]}"}; do
    local result; result="$(tv pm disable-user --user 0 "$pkg" 2>&1 || true)"
    if contains_text "$result" "new state: disabled"; then
      echo "disabled  $pkg"
    else
      echo "skipped   $pkg (not installed or not allowed)"
    fi
  done
  heal_stock_home
}

cmd_restore() {
  local list="${1:?usage: $0 restore <list>}" pkg content packages=() bad=0
  content="$(read_list "$list")"
  while IFS= read -r pkg; do
    [ -n "$pkg" ] || continue
    if ! is_package_name "$pkg"; then echo "refusing: '$pkg' is not a package name" >&2; bad=1; continue; fi
    packages+=("$pkg")
  done <<< "$content"
  [ "$bad" = 0 ] || die "fix the entries above in $list; nothing was changed"
  connect
  for pkg in ${packages[@]+"${packages[@]}"}; do
    tv pm enable "$pkg" >/dev/null 2>&1 && echo "enabled   $pkg" || echo "skipped   $pkg"
  done
  heal_stock_home
}

cmd_packages() {
  connect
  echo "# System packages"; tv pm list packages -s | sed 's/^package://' | sort
  echo; echo "# User-installed packages"; tv pm list packages -3 | sed 's/^package://' | sort
}

case "${1:-}" in
  status) cmd_status ;;
  install) shift; cmd_install "$@" ;;
  guard-on) cmd_guard_on ;;
  guard-off) cmd_guard_off ;;
  stock) cmd_stock ;;
  debloat) shift; cmd_debloat "$@" ;;
  restore) shift; cmd_restore "$@" ;;
  packages) cmd_packages ;;
  *) sed -n '2,22p' "$0" | sed 's/^# \{0,1\}//'; exit 1 ;;
esac
