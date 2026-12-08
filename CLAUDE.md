# Telly (formerly Simple TV) — guide for AI developers

Telly (code name Simple TV, package `com.ielali.simpletv`) is an IPTV player for Android TV and
Google TV, with Apple TV and iPhone/iPad apps planned on a shared Kotlin core (ADR-035). Each TV
runs in one of two modes (ADR-033); phones and tablets get Full mode only:

- **Simple mode**, the original product: a modern set-top box behaves like a 1990s television for
  elderly viewers with no digital background. One remote, numbered channels, nothing else on screen.
- **Full mode** (being built, backlog M1–M8): a household IPTV player with Live TV, a guide, films,
  series and search, driven by the remote.

Sources are IPTV subscriptions (Xtream Codes or M3U) and YouTube channels. The TV also serves a web
page on the home network where a caregiver or householder can set it up from a phone or laptop.
The page is optional in Full mode and the main way to configure Simple mode.

**"My channels"** is the numbered, hand-picked list the code calls the lineup (`ChannelList`). It is
what Simple mode plays, the first category of Full mode's Live TV, and what the number keys tune in
both modes.

This file is the contract for any AI agent working in this repository. Read it fully before changing code.

## Product rules (non-negotiable)

### All modes

A1. **On a TV, the remote is the input.** No touch, no cursor. Volume, mute and power keys pass through
    to the system untouched (`TvViewModel.handles`).
A2. **Never blank on a stream error.** Stream errors show "No signal" and keep retrying.
A3. **Every word on the TV screen is translated.** Put on-screen text in `values/strings.xml` and the
    same key in every `values-<lang>/strings.xml` (Arabic today). `TranslationsTest` fails the build
    when one is missing. Layouts must work right to left: use start/end, never left/right, except
    where the TV language must override the system direction (see `BannerOverlay`).
A4. **YouTube goes through the official embedded player or the YouTube app only.** Never add
    stream-URL extraction (yt-dlp, NewPipe, Invidious) or user-agent spoofing to get past Google's
    WebView sign-in block. Both violate the terms and break constantly. See ADR-007.
A5. **Never disable, hide or suspend the stock Google TV home** (`com.google.android.apps.tv.launcherx`),
    by `pm`, device-owner policy or debloat list. On Android 14 Google TV it can loop the device into
    black-screen recovery (RescueParty). In Simple mode's `sideload` build the home guard covers it
    (S7); elsewhere it is simply left alone. Its quick-settings panel (Inputs) gets through the guard
    after a 4 s hold of Settings or the remote's gear (ADR-040). `tools/tv-admin.sh` enforces this; keep its protected
    list in step with any new tooling.
A6. **Configuration is possible off the TV.** Every setting can be changed from the web UI at
    `app/src/main/assets/config/index.html` through the JSON API in `ConfigServer`. In Full mode
    what a household needs day to day (add a subscription, browse, edit My channels, PIN, mode) can
    also be done with the remote; bulk editing and expert settings may stay web-only.
A7. **No content.** Telly ships with no channels and never suggests or links to a provider. Public
    guide listings are fine. This is what Google Play allows of an IPTV player.
A8. **The web page signs in with the PIN** (`PinAuth`). From M7 the PIN is required in both modes:
    it is set at first run, can be changed but not removed, and a TV updated without one keeps
    working while the page asks for one on its next visit. From M3 the TV never shows the PIN; the
    page's "Forgot PIN?" makes the TV show a one-time code for 2 minutes instead (ADR-033).

### Simple mode

S1. **The viewer never sees a menu.** Every screen the viewer can reach with digits, channel up/down,
    OK, BACK or INFO must be the video or a big banner over it. The one exception is the channel list
    on the Live TV button (ADR-022): channels by number with a preview window, big text, no settings.
    Settings live behind MENU and are a single read-only overlay showing the config URL.
S2. **No on-screen keyboard for the viewer.**
S3. **BACK never exits.** It cancels pending digits, nothing more. HOME is handled by making the app
    the home screen (see docs/DEPLOYMENT.md).
S4. **Never blank.** A missing number lands on the nearest real channel. An empty channel list shows
    the config URL in large text.
S5. **Text on the TV is huge.** Banner number 96sp, names 48sp, hints 32sp minimum. Light text on
    dark, no thin weights.
S6. **Leaving Simple mode needs the household** (from M3). Only from the web page, or by holding OK
    (or MENU, or a button the page made Menu) for 4 s and typing the PIN with the number keys, also
    over YouTube (ADR-039). With no PIN set, the hold route is off. Nothing a viewer can stumble into leaves Simple mode; entering Simple mode needs no
    PIN, and turns the web server back on.
S7. **The home guard runs only in Simple mode and only in the `sideload` build** (from M1). The `play`
    build has no accessibility service; there Simple mode relies on Telly being the home app (ADR-033).
S8. **An update never changes a viewer's TV.** Existing installs open in Simple mode with their
    lineup, PIN and guard as they were.

### Full mode

F1. **Remote first, typing allowed.** The system keyboard may appear. Every field the system keyboard
    types into also shows a QR code that opens the web page at that form (`tv/TvForm`, a single-use
    token), and the TV fills in when the phone sends it. Search's own key grid has none (M7 Q5).
F2. **Normal TV text sizes**: about 18–24sp for body text, 28–32sp for titles. Light text on dark,
    no thin weights.
F3. **Number keys tune My channels**, with the same tuner and banner as Simple mode. Other categories
    show the provider's numbering and cannot be tuned by number.
F4. **Adult categories are hidden by default** (recognised by name, or marked on the web page) and
    shown for the session after the PIN (which the TV never displays, A8).
F5. **Telly is an ordinary app in Full mode**: no home guard, not the home screen.

ADRs before ADR-033 cite the old single list of rules: 1 is S1, 2 is A1 and S2, 3 is S3, 4 is A2 and
S4, 5 is A3, 5b is S5, 6 is A4, 7 is A5, 8 is A6.
## Layout

```
shared/                   Kotlin Multiplatform core for Android, iOS and tvOS (ADR-035, M1b). Same
                          packages as the app: a file listed below lives here, under
                          src/commonMain/kotlin/com/ielali/simpletv/, once it has moved; its tests
                          are in src/commonTest/ (kotlin.test; JVM-only checks in
                          src/androidUnitTest/). Moved so far: data/Channel, TextClean,
                          TvLanguage, Catalog, CatalogQuery, CatalogSort, PlaylistQueue, Years,
                          FilmMeta, M3uParser, Provider, ProviderImport, XtreamApi, TmdbApi,
                          RefreshSchedule; player/TrackPicker, TuneTracker, PlaybackStats;
                          tv/ChannelNavigator, ChannelTuner, ChannelListNav, TvController;
                          player/QueueKeys; data/AppSettings, SettingsMerge; guard/ButtonRoles;
                          youtube/YouTubeEmbed, YouTubeAccount, YouTubeLookup;
                          data/HttpFetcher (HttpURLConnection on Android, KtorTransport on Apple),
                          FetchErrors, ProviderLoader, TmdbClient, Guide, ChannelLogos,
                          WikiLogos, Backup (the encrypted backup file, ADR-037; its AES-GCM
                          is BackupCrypto, javax.crypto on Android, not yet on Apple). Shared-only:
                          tv/RemoteKey (Telly's key names), tv/ScreenKeys (which keys the TV
                          screen keeps), data/Portable (stand-ins for JVM calls), data/UriParts (java.net.URI
                          on Android, PortableUriParser on Apple) and data/XmlPull (the guide's
                          pull parser: AndroidXmlPull wraps Android's; none on Apple yet),
                          data/GuidePlan (the guide's window, limited-guide rule, now/next choice),
                          data/TvMode (Simple or Full, ModeSwitcher: what a switch moves, ADR-033),
                          tv/LeaveSimple (hold OK or MENU and the PIN to leave Simple mode, S6),
                          tv/ShellController (Full mode's tab row, Settings, TV mode dialog, BACK),
                          tv/LiveController (Live TV: Home, Sources, Categories, paging, focus),
                          tv/PlaybackController (Full mode's full screen: up/down, numbers,
                          banner, Loading and No signal),
                          tv/SearchController and SearchKeys (Full mode's Search: the key grids,
                          filters, results across subscriptions),
                          tv/LibraryController (Films and Series: rows of posters, one
                          subscription at a time, paging, focus) and LibraryReader (their rows
                          from the cache database, hidden categories left out),
                          tv/FilmDetailsController (a film's details: nothing until the TV has
                          checked it may show the film, then the catalog's facts, the rest as it
                          comes, Play; details opened while the PIN showed hidden categories close
                          the moment they hide again), tv/FilmPlayerController (the film player: Loading, Paused,
                          No signal, skips) and FilmReader (a film's details and, at Play only, its
                          address; hidden and adult titles left out),
                          data/ChannelName (provider tags and quality out of names, as chips),
                          tv/TvForm (typing on the TV, M7: the open form, its keys, the phone's
                          single-use token) and data/SubscriptionForm (Add subscription's checks),
                          tv/SettingsController (Full mode's Settings beyond its sections: the
                          lists, the setup page's switch; M7) and PinPad's change mode (Q7),
                          tv/FirstRunController (first run on a new TV, M7: language, subscription,
                          download, picking My channels, who the TV is for, the PIN; FirstRunHost
                          is the app's half, in ShellViewModel; full/FirstRunView draws it),
                          data/WatchProgress (Full mode's resume rules: where films stopped,
                          Continue watching, the watched mark; watch_progress.json's model),
                          tv/LibraryController, LibraryReader (Films' and Series' rows),
                          tv/FilmDetailsController, FilmPlayerController, FilmReader (a film's
                          details and the film player, M5).
                          M7b: tv/LiveViews (how a channel is labelled: provider number, playlist
                          and YouTube flags), tv/StatusWatch (refresh results to the open screens:
                          offline, ended, empty), data/StartupRefill and RefreshJoin (refilling the
                          cache after a rebuild; Try again joining a running refresh),
                          tv/MiniListController (the channel list over full screen), tv/FullPlayKey,
                          tv/YouTubeWatch and youtube/YouTubeReports (Full mode's YouTube session:
                          page reports, deadlines, the official-app hand-off) and
                          tv/TrailerController (a film's trailer).
                          data/db/ is the cache database (ADR-038, Room with the bundled SQLite):
                          TellyDatabase and its tables (schema in shared/schemas/, rebuilt not
                          migrated), CatalogDao, CatalogStore (the page's and film channels' catalog
                          questions, same answers as CatalogQuery), CatalogFilter, SearchFilter (Search's
                          names-only query across subscriptions), GuideDao and
                          GuideImport (a guide streamed in, staged, swapped in whole)
app/src/main/kotlin/com/ielali/simpletv/
  SimpleTvApp.kt          Application: owns ChannelRepository and starts ConfigServer
  MainActivity.kt         Fullscreen activity; dispatchKeyEvent names each remote key (RemoteKeys)
                          and routes it to TvViewModel
  tv/RemoteKeys.kt        The one map from Android key codes to RemoteKey (ADR-035); the guard uses it too
  tv/ChannelTuner.kt      Pure Kotlin digit-entry state machine (timeout / max digits / OK)
  tv/ChannelNavigator.kt  Pure functions: resolve number, next, previous
  tv/ChannelListNav.kt    Pure: the channel list's keys, wrap and paging, visible window (ADR-022)
  guard/ButtonRoles.kt    Pure: which remote buttons open the list or go to the previous channel
  data/TextClean.kt       Pure: decodes HTML entities in provider names, drops junk guide titles
  data/Years.kt           Pure: a title's production year and film channels' year range
  data/CatalogSort.kt     Pure: sort orders for film/series lists and film channels (ADR-025)
  data/ChannelLogos.kt    Pure: iptv-org logo index and lookup by guide id or name (ADR-027)
  data/LogoService.kt     Finds logos for channels without one: guide, iptv-org, Wikidata, YouTube (ADR-027)
  data/WikiLogos.kt       Pure: Wikidata look-ups by name or brand and Commons picture addresses (ADR-027)
  tv/TvController.kt      App-scoped TV state: current channel, digits, banner, YouTube-app hand-off.
                          Takes RemoteKey; driven by the screen and, over YouTube, by the guard
  tv/ExternalPlayer.kt    Opens the YouTube app / brings Telly forward from app context
  tv/TvViewModel.kt       Screen adapter: video surface + settings overlay, exposes TvUiState
  tv/LocaleSupport.kt     Applies the config page's TV language to Telly's screen only
  data/TvLanguage.kt      Supported TV languages (English, Arabic) and RTL detection
  tv/PlayerScreen.kt      Compose UI: video surface, YouTube WebView, banner, overlays
  player/PlaybackEngine.kt Media3 ExoPlayer wrapper tuned for live TV; never stops retrying
  player/QueueKeys.kt     Pure: Right/Left/OK on film and series channels (next, start or previous, pause)
  player/TrackPicker.kt   Pure: which subtitle and soundtrack to show for a film channel's wishes
  player/TuneTracker.kt   Pure: tuning / rebuffering / no-signal state and retry backoff
  player/PlaybackStats.kt Pure: first-picture time and freezes per channel, for the playback log (ADR-028)
  youtube/YouTubeEmbed.kt Parses YouTube links/ids (videos, live, playlists) and builds the player pages
  data/YouTubeProgress.kt Where each YouTube playlist channel stopped (ADR-023)
  data/WatchStore.kt      watch_progress.json: where films stopped in Full mode (WatchProgress's rules),
                          changed in memory at once and written after, in order; known subscriptions only
  data/Channel.kt         Channel model + ChannelList (JSON, kotlinx.serialization)
  data/ChannelRepository.kt JSON-file persistence, StateFlow of the list
  data/AppSettings.kt     App-wide settings (YouTube playback mode)
  data/Provider.kt        IPTV subscription (Xtream Codes or M3U link), URL building, Basic auth
  data/ProviderRepository.kt providers.json; blank password on write keeps the stored one
  data/ProviderImport.kt  Pure merge of a fetched playlist into the channel list
  data/ProviderLoader.kt  Downloads a provider: Xtream API first, then M3U; User-Agent retry
  data/XtreamApi.kt       player_api.php URLs and lenient JSON parsing (account, categories, streams)
  data/FetchErrors.kt     Caregiver-readable failure messages; redact() strips credentials
  data/HttpFetcher.kt     HTTP GET that returns status codes instead of throwing
  data/JsonStore.kt       Generic one-file JSON persistence with a StateFlow, written atomically, changes
                          under one lock; BackedUpFile (a household file read for an export), AtomicWrite
  data/RestoreJournal.kt  An imported backup staged with the files it replaces and a phased marker, put in
                          place (or rolled back) at the next start before any store opens its file;
                          crash-safe at every step, directories synced (DirSync); cancel while staged;
                          the outcome in restore-result.json (ADR-037)
  boot/RestoreRestarter.kt Pure: restarts Telly's task for a staged restore only while its screen is in front
  boot/AndroidDirSync.kt  DirSync on Android: Os.fsync on the directory
  data/SettingsRepository.kt settings.json persistence
  data/M3uParser.kt       IPTV playlist import
  config/ConfigServer.kt  Ktor CIO server on :8080 (:8081 debug): web UI, PIN sign-in, status, settings, guard
  config/PageAddress.kt   The build's page port and .local name, from BuildConfig (debug: 8081, telly-debug)
  config/ContentRoutes.kt Lineup, subscriptions, catalog, film channels, YouTube, Play on TV routes
  config/ApiViews.kt      What the page may see: no stream addresses, no passwords (pure, tested)
  config/PreviewRoutes.kt The page's preview player (ADR-029): token, relay route, the bundled hls.js
  config/PreviewRelay.kt  Fetches a previewed stream on the TV and passes it on (Android-free, tested)
  data/HlsRewrite.kt      Pure: swaps every address in an HLS playlist for a made-up name
  data/PreviewSessions.kt Pure: the one running preview, its token, names and time limits
  data/PreviewRules.kt    Pure: the TV always wins; when a preview would compete with its stream
  data/PreviewChecks.kt   What each preview showed about its channel (worked, failed, not for
                          browsers), kept in preview_checks.json for the lists' marks
  config/PinAuth.kt       PIN rules: 4-6 digits, 5 tries then 5-minute lock, in-memory sessions; the
                          TV's own check and the one-time "Forgot PIN?" code (app-scoped, one for both)
  tv/PinBands.kt          Simple mode's leave-PIN band and the sign-in code band; Full mode's code dialog
  full/                   Full mode's screens (tv-material, ADR-034/036): theme/Tokens.kt, FullShell (tab row,
                          Settings, TV mode dialog), ShellViewModel, LiveTv (Home, Sources, Categories),
                          LiveCatalog (Live TV's data from My channels and the database), WindowVideo,
                          FullPlayer (full screen: Loading, Playing and No-signal banners),
                          SearchView (Search: field, key grid, filters, results),
                          Library (Films and Series: hero, rows of posters), LibraryCatalog (their
                          data, read off the main thread), FilmDetailsView and FilmPlayerView (a
                          film's details and its full-screen player), FilmCatalog (their data),
                          FullYouTube (YouTube's player in full screen, its own WebView), PlayerCover
                          (anything over full screen removes that player), MiniListView, StateViews
                          (Sources-offline, State-expired, State-empty), TrailerView
  config/TvFormRoutes.kt  The phone's half of typing on the TV: read and fill the open form with its token
  config/PageRoutes.kt    This setup page on or off (Full mode only, M7)
  full/TypingForm.kt      A form typed on the TV (Add subscription) and the phone's QR panel
  full/SettingsView.kt    Full mode's Settings (board Settings): sections, subscriptions, language, PIN, setup page
  config/PinGate.kt       The sign-in gate on the routing tree: judges the matched route, so encoded or
                          doubled-slash spellings of /api routes meet it too (no-store, session once a PIN is set);
                          restoreGate: 409 on every /api write while a restore waits
  config/PinRoutes.kt     Signing in, and setting, changing or removing the PIN, under the lock export and
                          import share
  config/BackupRoutes.kt  Export, inspect and apply of the backup file (ADR-037): PIN-only export,
                          capped upload, one check at a time, counts-only summary, staged restore, result
                          by id, cancel
  config/BackupContents.kt Pure: a backup's files read and cleaned with each store's rules; summary counts
  data/Catalog*.kt        Catalogs in the cache database (CatalogRepository), refresh service and schedule;
                          CatalogMove reads the pre-M2 JSON catalogs in once at the first start
  data/PlaylistQueue.kt   Film/series queue rules (pure); data/QueuePlayback.kt plays and resumes
  data/SecretsStore.kt    Page PIN, YouTube key and TMDB key, never returned by the API
  data/FilmMeta.kt        Film details model and RatingRules (pure); TmdbApi/TmdbClient parse TMDB
  data/Guide.kt           TV guide (pure): XMLTV reader and times, Xtream short guide, matching, now/next
  data/GuideService.kt    Streams guides into the cache database for every channel (a day ahead), My
                          channels' now/next, provider short guides, manual matches (ADR-020, ADR-038)
  data/YouTubeSuggestions.kt Device-flow sign-in state, subscriptions and live-now cache (ADR-021)
  youtube/YouTubeAccount.kt Pure client for Google's device flow and the YouTube calls suggestions use
  data/MetadataService.kt Caches details per subscription, checks film channels' ratings in the background
  youtube/YouTubeLookup.kt YouTube link preview (oEmbed, optional Data API key)
  config/NetworkAddress.kt LAN IP discovery
  config/MdnsMessage.kt   Pure: reads and writes the mDNS packets for telly.local, picks the name (ADR-032)
  config/MdnsResponder.kt Answers for telly.local on the home network (Android-free)
  config/QrCode.kt        ZXing wrapper: URL -> module matrix (pure JVM)
  tv/QrCodeView.kt        Compose canvas renderer for the QR matrix
  boot/BootReceiver.kt    Start on boot (re-enables the guard first; its exemption allows the start)
  boot/BootTakeover.kt    Pure: the debug app stays down at boot while the release app is installed
  guard/Guard.kt          What main code needs from the home guard; each flavour's GuardFactory
                          builds one (sideload: the guard below; play: NoGuard). GuardPause: the
                          TV says "paused" only where a guard exists
  guard/HomeGuardPolicy.kt  Pure decisions for keys and windows; GuardKeys.kt mirrors KeyEvent codes
  guard/KeyLog.kt         Recent key presses for the config page's "Remote buttons" card
  config/GuardViews.kt    Pure: /api/keys answers; without a guard no button is blocked
  config/GuardRouteContext.kt What each flavour's config/GuardRoutes may use
  data/SettingsMerge.kt   Partial PUT /api/settings; also sanitizes blocked keys
app/src/sideload/         The home guard, sideload build only (S7, ADR-033): its AndroidManifest.xml
                          adds the service and WRITE_SECURE_SETTINGS, res/xml its accessibility XML
  kotlin/.../guard/GuardFactory.kt  HomeGuard: the Guard over the service, GuardSetup and the picker
  config/GuardRoutes.kt   /api/guard, pause, resume, YouTube account screen (as before)
  guard/HomeGuardService.kt Accessibility service: HOME/TV keys -> Telly, swallows shortcut keys,
                          covers the stock home and sponsored apps (soft kiosk, no factory reset)
  guard/GuardSetup.kt     Enables/disables the service via WRITE_SECURE_SETTINGS (granted over adb)
  guard/BannerOverlay.kt  Channel banner drawn over the YouTube app (accessibility overlay window)
  guard/AccountPicker.kt  Pure detector for YouTube's "Who's watching?" + throttle + screen log
  guard/ScreenFingerprint.kt, PickerReferenceStore.kt  The account screen's look, and where it is kept
app/src/play/kotlin/.../guard/GuardFactory.kt  NoGuard: no service, no banner over YouTube
app/src/play/kotlin/.../config/GuardRoutes.kt  Only GET /api/guard, answering {"available":false}
app/src/main/assets/config/index.html   Caregiver web UI (vanilla JS, one file, no build step);
                                        built from docs/design/handoff/Main.dc.html
docs/design/full-mode-handover/          Full mode's TV design, Simple-mode changes and the page's update
                                        (ADR-036); port the boards, do not run them
app/src/main/assets/config/hls.min.js   hls.js 1.7.4 for the page's preview player (ADR-029), as
                                        published; its licence is beside it
tools/tv-admin.sh                       adb admin: status, install, guard-on/off, stock, debloat, restore
tools/tv-playback.py                    adb measurements: past freezes on the TV, stream shapes,
                                        provider timings, a model of the player's buffering (ADR-028);
                                        prints no stream address, host or credential
tools/debloat/*.txt                     Reversible debloat lists (disable, never uninstall)
tools/test/tv-admin.test.sh             Runs tv-admin.sh against a fake adb (CI runs it)
tools/test/release-signature.sh         Checks a release APK carries the release certificate, not the
                                        debug one (CI runs it and its test)
tools/test/move-apk.sh                  Checks the move APK: com.ielali.simpletv, "Telly", debug key only
tools/test/flavour-manifests.sh         Checks the built APKs' manifests and code: guard in sideload, none
                                        in play (CI runs it)
app/src/test/kotlin/...                 JVM unit tests for everything without Android deps;
                                        src/testSideload and src/testPlay for one flavour's code
docs/                                   Feasibility, architecture, decisions, backlog, deployment
```

## Working agreements

- **Pick work from `docs/BACKLOG.md`**, top to bottom unless told otherwise. Move an item to "Done"
  in the same commit that finishes it. Add new items you discover rather than fixing them silently.
- **Full mode (M1–M8) is built on the `full-mode` branch.** Branch from it and target PRs at it; fixes
  for Simple mode and items 0–17 go to `main` as before. See the Full mode section of the backlog.
- **Record decisions in `docs/DECISIONS.md`** when you choose between approaches (library, protocol,
  UX behaviour). One short entry: context, decision, consequences.
- **Pure logic stays Android-free.** Anything in `tv/ChannelTuner`, `tv/ChannelNavigator`, `tv/TvController`, `data/`,
  `youtube/`, `guard/HomeGuardPolicy`, `guard/GuardKeys`, `guard/AccessibilityServiceList`, `guard/KeyLog`
  must compile without Android so it is unit-testable on the JVM. Put Android calls in the
  ViewModel, Activity, Compose or engine classes.
- **From M1b, pure logic lives in `:shared`'s common code** (ADR-035) and must also build for iOS
  and tvOS: no `java.*`, no Android imports. Use the Ktor client, `kotlinx-datetime`, `okio` and
  `kotlinx.serialization`. Each screen's state and input handling is a plain controller in
  `:shared` with two entry points, remote keys (Telly's own key names, `RemoteKey`, which the app
  maps from Android key codes in `tv/RemoteKeys` only) and touch actions; Compose and SwiftUI screens only draw its state. A macOS CI job keeps the Apple
  targets compiling.
  Regex `\s`, `\w` and `\d` mean Unicode classes on the TV (Android's ICU) but ASCII on the JVM and
  on Apple: where non-ASCII text matters (names, Arabic), spell the class out, as `TextClean` does.
  A JVM call gets a stand-in in `Portable` with a parity test against the JVM in `androidUnitTest`.
- **Unit tests compile against android.jar, not the full JDK.** JDK-only APIs such as
  `com.sun.net.httpserver` fail in CI even when a plain JVM run passes. Fake `TextFetcher` for HTTP
  logic; use `java.net.ServerSocket` when real sockets are needed (see `HttpFetcherTest`).
- **Every behaviour change to pure logic ships with a unit test.** Tests use JUnit 4 and
  `kotlinx-coroutines-test` with virtual time; see `ChannelTunerTest` for the pattern
  (launch collector, `runCurrent()`, act, `advanceTimeBy`, assert).
- **Compose only**, no XML layouts or Leanback fragments. Simple mode's screens use plain Compose and
  Material3. Full mode's screens may use `androidx.tv:tv-material` for focus, rails and cards
  (ADR-034); keep it out of Simple mode's screens.
- **Two build flavours from M1** (ADR-033): `sideload` carries the home guard, `play` leaves out the
  accessibility service and anything that needs adb-granted permissions. Everything else is shared.
  Guard code that touches Android lives in `app/src/sideload/`; main code reaches it only through
  `guard/Guard`, `GuardFactory` and `config/GuardRoutes`, which `src/play/` answers with `NoGuard`
  and a lone `GET /api/guard`. Run every Gradle
  check for both flavours (`testSideloadDebugUnitTest testPlayDebugUnitTest`, and so on; `:shared:testDebugUnitTest` for the shared core).
  From M1 release builds are signed with a key held only in CI; debug builds keep the committed
  shared key and install as a separate app (`.debug` package suffix), so a laptop build never has
  to replace the TV's release install. Beside the release app the debug one never takes over (no
  start at boot, BootTakeover; tv-admin.sh refuses its guard). A third build type, `move`
  (sideload only), is the old `com.ielali.simpletv` with the shared key: a one-off to export from
  TVs installed before M1 (docs/DEPLOYMENT.md).
- **Keep dependencies in `gradle/libs.versions.toml`.** Bump versions in one commit on their own.
- **No secrets, no analytics, no network calls except stream playback, YouTube embeds and the LAN
  config server.**
- **Shell scripts:** `set -euo pipefail`, and never pipe into `grep -q` (an early exit fails the pipe
  under pipefail). Capture output, then search it, as `tv-admin.sh` does.
- Commit messages: imperative summary line under 72 chars, blank line, why-not-what body when
  the diff does not explain itself.

## Build and verify

```bash
./gradlew :shared:testDebugUnitTest testSideloadDebugUnitTest testPlayDebugUnitTest # JVM unit tests: shared core, both flavours (run before every commit)
./gradlew :shared:iosSimulatorArm64Test # the shared core's tests on the iOS simulator (macOS)
./gradlew assembleSideloadDebug assemblePlayDebug # debug APKs (com.ielali.simpletv.debug) -> app/build/outputs/apk/<flavour>/debug/
./gradlew assembleSideloadRelease assemblePlayRelease # release APKs, unsigned unless RELEASE_* are set (CI);
                                                      # signing locally needs --no-configuration-cache
./gradlew lintSideloadDebug lintPlayDebug         # Android lint
bash tools/test/tv-admin.test.sh # admin script against a fake adb
bash tools/test/flavour-manifests.sh # after assembling debug and release: guard in sideload only
bash tools/test/release-signature.test.sh # the release signature and move APK checks, with throwaway keys
adb connect <tv-ip>:5555 && adb install -r app/build/outputs/apk/sideload/debug/app-sideload-debug.apk
adb shell am start -n com.ielali.simpletv.debug/com.ielali.simpletv.MainActivity # page on :8081
adb shell input keyevent KEYCODE_1   # simulate remote keys; see docs/DEPLOYMENT.md
```

CI (`.github/workflows/android.yml`) runs tests, assembles the debug and release APKs, signs the
release ones with the key in its secrets and checks their certificate, runs lint and uploads the APKs
as artifacts; `main` publishes the signed release APKs. The debug build is
`com.ielali.simpletv.debug` ("Telly debug", page on 8081 and `telly-debug.local`) and installs beside
the release `com.ielali.simpletv` (8080, `telly.local`); `tools/tv-admin.sh --debug` targets it.
A push that turns CI red is a bug to fix immediately.

Sandbox note: some AI sandboxes block `dl.google.com` / `maven.google.com`. If the Android Gradle
Plugin cannot be resolved, verify the pure-logic packages with a throwaway Kotlin/JVM Gradle project
(copy `data/`, `tv/ChannelTuner.kt`, `tv/ChannelNavigator.kt`, `youtube/` and their tests) and rely
on CI for the Android build. Say so in the commit or PR description.

## Definition of done for a backlog item

- Behaviour matches the product rules above.
- Unit tests for pure logic pass; CI green.
- Tested on a real Android TV device or emulator when the change touches playback, key handling or
  the WebView. Note the device in the PR.
- `docs/BACKLOG.md` updated; `docs/DECISIONS.md` updated if a choice was made.
