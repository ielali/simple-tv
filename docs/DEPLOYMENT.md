# Deployment

## Choosing hardware

The remote matters more than the box. Requirements:

- Number keys 0–9 that send `KEYCODE_0`…`KEYCODE_9` (or the NUMPAD variants).
- Channel +/– keys (`KEYCODE_CHANNEL_UP/DOWN`). The D-pad up/down also works.
- Big buttons, few buttons. Tape over or remove the rest.

Known-good combinations to verify (update after testing):

| Box | Remote | Notes |
|---|---|---|
| Android TV set (Sony/TCL/Philips/Hisense) | Bundled IR remote | Has digits; app runs on the TV itself |
| Any Android TV box | Bluetooth "senior" remote with keypad | Pairs as a HID keyboard |
| Chromecast with Google TV / Shield | Bundled remote | No digits; needs a keypad remote |

## TVs that are not Android TV (Samsung Tizen, LG webOS)

The APK only runs on Android TV / Google TV / Fire TV. Samsung sets such as the BU8000 run Tizen and
LG sets run webOS. Two routes:

1. **Android TV box on HDMI.** Any box above works. The Samsung Solar Cell remote has no number keys
   (its "123" button opens a Tizen-only on-screen keypad that never reaches the box), so pair a
   Bluetooth remote with a real number pad directly to the box and drive TV power through HDMI-CEC.
2. **Tizen / webOS web app port.** Both platforms run HTML/JS apps: AVPlay (Tizen) or the HTML5
   video element with HLS.js (webOS) for playback, and the TV input-device API for number keys.
   Constraints to plan for: no local HTTP server (the config page would move to a hosted page that
   writes a JSON file the TV polls), no launcher replacement (only "autorun last app"), sideloading
   through Tizen Studio / webOS CLI in developer mode. The channel model, tuner rules, provider
   import and the config page are reusable as-is in JavaScript.

## Getting the APK

Every push to `main` publishes the newest release build as the GitHub pre-release named **latest**,
with two files: `simple-tv.apk`, the `sideload` build with the home guard (the file keeps Telly's
former name, Simple TV), and `telly-play.apk`, the `play` build without it (ADR-033). Releases do not
expire, and anyone can download them from the repository's Releases page. To rebuild without a
code change: Actions tab, Android CI, Run workflow. Every CI run also keeps its APKs as artifacts for
14 days (downloading an artifact needs a GitHub sign-in): `simple-tv-debug-apk`,
`telly-play-debug-apk` and the one-off `simple-tv-move-apk`, and, when it signed and checked them,
`simple-tv-release-apk` and `telly-play-release-apk`.

### Two packages, two keys

| Build | Package | Signed with | Page |
|---|---|---|---|
| Release (`assembleSideloadRelease`, `assemblePlayRelease`) | `com.ielali.simpletv` | the release key, in CI only | `http://telly.local:8080` |
| Debug (`assembleSideloadDebug`, `assemblePlayDebug`) | `com.ielali.simpletv.debug`, labelled "Telly debug" | the shared debug key, committed in `app/keystore` | `http://telly-debug.local:8081` |

The two are separate apps, so a debug build installs beside the release one on the same TV, with its
own channels and settings, and its page on another port and name so the two never clash. If another
device already answers to the name, the TV takes `telly-2.local` (or `telly-debug-2.local`) instead.
Each release APK installs over the previous release and keeps everything; each debug APK over the
previous debug one.

**The release app wins.** With both on one TV, only the release app comes up after a boot or an
update; the debug app stays down until opened by hand. `tools/tv-admin.sh --debug guard-on` refuses
while the release app's guard is on (run `tools/tv-admin.sh guard-off` first), and the release
`guard-on` turns the debug guard off. `tools/tv-admin.sh install` reads the APK's package and refuses
one that does not match `--debug` (or its absence).

**Where the release key lives.** The keystore (PKCS12) and its passwords are GitHub Actions secrets
of this repository: `RELEASE_KEYSTORE_B64` (the keystore in base64), `RELEASE_STORE_PASSWORD`,
`RELEASE_KEY_ALIAS` and `RELEASE_KEY_PASSWORD`. CI decodes the keystore on the runner, signs both
release APKs, and checks each carries the release certificate and not the debug one
(`tools/test/release-signature.sh`). The certificate's SHA-256 is
`E4:10:46:09:B6:0A:38:DB:5A:C4:4D:93:8F:52:35:40:12:26:5D:13:86:CC:7D:C1:9B:46:6E:05:DF:C2:59:68`.
The owner keeps an offline copy of the keystore and passwords in a password manager; nothing else
holds them, and they are never committed. Losing the key means no more updates over existing
installs: every TV would have to move as below. Without the secrets (a laptop, a fork's pull
request), release builds are simply unsigned. To sign one locally, set the same four variables, with
`RELEASE_KEYSTORE_FILE` the keystore's path instead of `RELEASE_KEYSTORE_B64`, and turn the
configuration cache off for that build, or Gradle keeps the passwords it read in its cache on disk:

```bash
RELEASE_KEYSTORE_FILE=/path/to/release.p12 RELEASE_STORE_PASSWORD=... RELEASE_KEY_ALIAS=... \
  RELEASE_KEY_PASSWORD=... ./gradlew --no-configuration-cache assembleSideloadRelease assemblePlayRelease
```

### Moving a TV from a debug-signed install

Builds before M1 were all debug builds signed with the shared debug key, but installed as
`com.ielali.simpletv`. A release APK cannot install over such an install: Android refuses with a
signature mismatch (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`), and uninstalling deletes the channels,
subscriptions and PIN. Neither can a new debug build, which is now `com.ielali.simpletv.debug`.

The one-off **move** build is that old package, signed with the shared debug key, labelled Telly and
on port 8080, so it updates such a TV in place and keeps its data. It exists only to export.

Use the CI artifact `simple-tv-move-apk` (any recent run): its version code is the run number, so it
is newer than what the TV has. A local `./gradlew assembleSideloadMove` gets version code 1, and
`adb install -r` refuses it over a CI build as a downgrade. To build one locally, read the TV's
version code and build above it:

```bash
adb shell dumpsys package com.ielali.simpletv | grep versionCode   # e.g. versionCode=212
GITHUB_RUN_NUMBER=213 ./gradlew assembleSideloadMove   # app/build/outputs/apk/sideload/move/
```

Move such a TV once:

1. `adb install -r app-sideload-move.apk` over the current app (keeps everything).
2. **Export** a backup from the config page: Settings, Backup, "Download backup". Export needs a
   PIN on the page; set one first if the TV has none. Type the passphrase (at least 10 characters)
   twice and keep it: without it the file cannot be opened.
3. `adb uninstall com.ielali.simpletv`
4. Install the release `simple-tv.apk` (`adb install simple-tv.apk`).
5. **Import** the backup on the new install's config page: Settings, Backup, "Choose the backup
   file", its passphrase, "Check file", then "Replace everything on this TV". The page then asks for
   the backup's PIN. With Telly on the TV's screen it restarts to put the backup in place (a few
   seconds) and the page comes back by itself; otherwise the backup takes effect the next time Telly
   is opened.
6. `TV_HOST=<tv-ip> tools/tv-admin.sh guard-on`
7. **Remember YouTube's account screen again** if the TV has YouTube channels. The guard's picture of
   "Who's watching?" is not in the backup, so until then a YouTube channel can stop on that screen.
   Tune to a YouTube channel, leave the screen up, then on the page: Home guard, YouTube account
   screen, "Remember this screen".

Not in the backup either, and back on their own: the catalogs and guide (downloaded again within
minutes; about 1.5 min for 22 MB of catalogs on the Kogan) and the last channel watched (the TV
starts on the first one).

The config page header shows the installed build number.

## Installing on a Google TV dongle (Kogan KAGDSX5MA, Blaupunkt BPTV30, Chromecast)

1. On the dongle: Settings, System, About, press **Android TV OS build** seven times.
2. Settings, System, Developer options: turn on **USB debugging**. Note the IP address under
   Settings, Network and Internet.
3. From a laptop on the same Wi-Fi, with Android platform-tools installed:

   ```bash
   adb connect <dongle-ip>:5555      # accept "Allow USB debugging" on the TV, tick Always allow
   adb install -r simple-tv.apk
   adb shell am start -n com.ielali.simpletv/com.ielali.simpletv.MainActivity
   ```

   Without a laptop: install **Send Files to TV** on the dongle and a phone, download the APK on the
   phone, send it, then open it on the TV with the dongle's file manager after allowing
   Settings, Apps, Security and restrictions, Unknown sources for that app.

4. The TV shows "No channels yet" with an address and a QR code. Scan it with a phone on the same
   Wi-Fi, add one channel, press Save to TV.

5. Turn on the home guard (one time, from the laptop):

   ```bash
   TV_HOST=<dongle-ip> tools/tv-admin.sh guard-on
   ```

   From then on HOME and the TV button return to Telly, the assistant and app shortcut buttons do
   nothing, and Telly opens by itself after a reboot. `tools/tv-admin.sh install simple-tv.apk`
   does the install and this step together.

6. Audit the remote: open the config page, press every button on the remote, press **Refresh** in
   **Remote buttons**. Block any button that still opens something. Note the remote model and the codes
   in the hardware table above.

7. Optional debloat. List what is installed, trim `tools/debloat/google-tv-dongle.txt` to match, then:

   ```bash
   TV_HOST=<dongle-ip> tools/tv-admin.sh packages
   TV_HOST=<dongle-ip> tools/tv-admin.sh debloat tools/debloat/google-tv-dongle.txt
   ```

   `restore` with the same file undoes it.

### Getting into Google TV settings later

- From a phone: config page, **Home guard**, **Pause 15 minutes**. Use the remote normally, then
  **Resume now** or wait.
- From a laptop: `tools/tv-admin.sh stock` hands the TV back to the normal Google TV home;
  `guard-on` restores Telly.
- `tools/tv-admin.sh status` checks everything, and re-enables the stock home if anything disabled it.

**Never disable the stock Google TV home** (`com.google.android.apps.tv.launcherx`) by any means.
On Android 14 Google TV this can loop the device into black-screen recovery. The guard covers the
home screen instead, and `tv-admin.sh` refuses to disable it.

## Installing

```bash
# On the TV: Settings > Device Preferences > About > tap "Build" 7x, then enable USB/Network debugging
adb connect <tv-ip>:5555
./gradlew assembleSideloadDebug   # the sideload build carries the home guard
adb install -r app/build/outputs/apk/sideload/debug/app-sideload-debug.apk
adb shell am start -n com.ielali.simpletv.debug/com.ielali.simpletv.MainActivity
TV_HOST=<tv-ip> tools/tv-admin.sh --debug guard-on   # the debug app's guard; --debug on every command
```

The debug app keeps the release app's class names, so name its activity in full: `.MainActivity`
would look for it under `com.ielali.simpletv.debug`. Its page is at port 8081.

Simulate the remote while developing:

```bash
adb shell input keyevent KEYCODE_1
adb shell input keyevent KEYCODE_2
adb shell input keyevent KEYCODE_DPAD_CENTER
adb shell input keyevent KEYCODE_CHANNEL_UP
adb shell input keyevent KEYCODE_MENU
```

## Testing on a Chromecast with Google TV

The cheapest real test rig. (The older cast-only Chromecast cannot run apps.)

1. Settings > System > About > press "Android TV OS build" 7x to unlock Developer options.
2. Settings > System > Developer options > USB debugging on (this also enables network ADB).
3. Settings > Network shows the IP. Then `adb connect <ip>:5555`, accept the prompt on the TV, and
   install as above. Alternative without ADB: the "Downloader" app opening a direct APK link.
4. The bundled remote has no digits. Pair any Bluetooth keyboard: number keys, Enter, Page Up/Down
   map to digits, OK, channel up/down. Or drive it from the laptop with `adb shell input keyevent`.

Proves: tuning, banner, config page, QR, IPTV playback, YouTube embed in Google's WebView, hand-off to
the pre-installed YouTube app. Does not prove: the final remote's key mapping, boot-to-app (Chromecast
resists custom launchers).

Without hardware, the Android TV emulator in Android Studio runs the APK with keyboard digits; use it
for UI and config flow, not for judging video playback.

## Configuring channels

Open the address shown on the TV (for example `http://192.168.1.50:8080`, or port 8081 on a debug
build) from any browser on the same network. Save writes `channels.json` on the TV and the running app updates immediately.

## Making it the only thing the viewer sees

1. **Launcher**: in Simple mode the app offers itself as a home screen (the `HomeEntry` alias; Full
   mode turns it off). On boxes that allow a custom launcher, press HOME and choose Telly "Always".
   Google TV devices may not offer this.
2. **Boot**: `BootReceiver` starts the app after boot. Android 10+ may block background activity
   starts; being the HOME app avoids that.
3. **Soft kiosk (default)**: the home guard above. No reset, keeps the Google account.
4. **Hard kiosk (optional, fresh device only)**: factory-reset the box, skip adding a Google
   account, then:

   ```bash
   adb shell dpm set-device-owner com.ielali.simpletv/.admin.DeviceAdminReceiver
   ```

   This needs a `DeviceAdminReceiver` and lock-task setup (see the backlog). With lock task enabled,
   HOME and BACK cannot leave the app and the system UI stays hidden. Even here, never hide or
   suspend the stock Google TV home.

## Updating

Sideload a new APK over ADB, or (later) host the APK and add a self-update check to the settings overlay.
