# Backlog

Ordered. Take items from the top. Each item should be one PR. Mark done with the PR/commit.

## Next

0. **Check the new caregiver page and film channels on the Kogan.** Install over adb, then from a
   phone: sign in with a PIN, refresh a subscription and check the counts, add channels from a
   category, make a film channel and a series channel, press Play on TV, and confirm a series resumes
   at the right episode after switching channel and after a TV restart. Note how long the first
   catalog download takes and how big `files/catalog/` gets; if a big provider makes it slow or
   large, page the catalog file or move it to SQLite. Play a film channel with Arabic subtitles
   and an .mkv that has them; check the size and that "No Arabic subtitles" shows when it lacks them.
   Add a TMDB key, make a PG film channel and check how long the first rating check takes, how
   many films the provider's details call covers, and that the banner shows the rating.
   On a series channel press Right, Left (early and late in an episode) and OK on the Kogan remote.
   TV guide: check the free guide presets download (their links were not reachable from the build
   sandbox), how long a guide takes to read on the Kogan, and which lineup channels match. YouTube:
   sign in with a household OAuth client and check that live subscriptions show as "Live now".
   Channel list: press Live TV (FEATURED_APP_1) from Telly and from YouTube; check the preview
   window plays the highlighted stream after a moment, OK keeps it without re-tuning, Back brings the
   old channel back, the list reads from the sofa, holding Down scrolls, and a lone 0 goes back.
   YouTube playlist channel: add a public playlist; check it plays in order, Right/Left/OK work,
   the banner names the video, it resumes after a channel change and a restart, and that
   embed-blocked videos are skipped. Check whether ads appear.
0a. **Finish checking the buffering change on the Kogan (ADR-028).** A morning run on build 0.1.89
   is in ADR-028: 15 channel changes, 17 minutes, no freeze while watching, against 14% frozen the
   evening before the change. Two things are left, both with the TV on and
   `adb logcat -s SimpleTvPlayback` running (the TV's log keeps only a few minutes, so start it
   before watching):
   - Standby. On a build with `PlaybackEngine.onScreenGone`, watch a live channel, switch the TV
     off for a minute and on again. The log should say `left` when it goes off and `first picture`
     about 3 s after it comes on, the tuning card should show in between, and nothing should freeze
     half a minute later. Do the same on a film channel: it should carry on where it was.
   - An evening, when the provider is busiest: stay ten minutes on three channels and change channel
     twenty times. Record the freezes and the frozen share in ADR-028 beside the morning's.
     `tools/tv-playback.py freezes --since "MM-DD HH:MM"` reads them from the TV's audio log for
     that evening alone; keep `--min-seconds` at 20 as for the other runs. If channels freeze right
     after they start, raise `START_AFTER_MS` in `PlaybackEngine` from 1 s towards 2.5 s and measure
     again (`tools/tv-playback.py model --settings now,start2.5` gives a first idea).
0b. **Check the page's preview player on the TV (ADR-029).** Tried once on the Kogan (build
   0.1.93): it played, and 3 minutes were not enough with the time a channel took to load; how long
   that was is not recorded. From a phone and from a laptop, with `adb logcat -s SimpleTvPlayback`
   running:
   - TV in standby or on a YouTube channel: press the eye on a live channel in the lineup. Note the
     seconds the window counts while loading and whether it has sound, and copy the log's
     `preview:` lines into ADR-029: they give the provider's time to first byte and the rate the TV
     passed each segment on at. A rate near the stream's own (about 5 Mbit/s for 1080p) means the
     TV's Wi-Fi is the limit. Try an iPhone (Safari uses its own player there) and a laptop browser.
   - The same from Add channel, From my TV subscription: the eye on a channel that is not in the
     lineup, on each subscription.
   - With No limit chosen in TV settings: leave one playing for half an hour, then close the laptop's
     lid without closing the window. The log should show nothing more from it, and the TV should
     tune a channel of that subscription as fast as ever.
   - Full screen: the button on the picture's corner, on a laptop (the bar should fade when the
     pointer rests, Esc should leave) and on a phone (an iPhone opens its own player).
   - Marks: preview a channel that plays and one known to be dead; each should say so under its
     name, still be there after Telly restarts, and show on the lineup's copy of a channel that
     was tried in a subscription's list and then added.
   - While it plays, switch the TV on to a live channel of the same subscription. The window should
     say the TV is using the subscription. Note in ADR-029 whether the TV shows the tuning card
     longer than its usual 3 s or logs `ERROR_CODE_IO_BAD_HTTP_STATUS`: that is the provider still
     counting the preview.
   - TV on a live channel of the one-stream subscription: the eye should refuse, in words, and the
     TV's log should show no error.
   - TV on a live channel, preview a YouTube channel and a channel of another subscription: watch
     the TV's log for freezes while the preview plays (the stream crosses the TV's Wi-Fi twice).
0c. **Kogan checks left over from M1 (#20, closed 2026-12-02).** The move to the release key passed
   on 2026-12-02, along with start-up, number keys (sent over adb, since neither remote has digits),
   CH±, the list, MENU, HOME, a reboot, PIN sign-in, the subscription Test button, catalog download
   (all three subscriptions, 22 MB, about 1.5 min) and search (0.5 s over 71,215 films). Still to
   check on the Kogan:
   - The saved list and previous-channel buttons. Volume and mute are fine on the TV's remote; the
     dongle's own remote sends no volume or mute keys to the dongle at all, which is that remote's
     setup, not Telly.
   - The page: editing the lineup, refreshing the guide, and logos showing.
   - Film channels: Right, Left and OK. A series resumes at the right episode.
   - Item 0's Arabic subtitles, TMDB ratings and YouTube playlist channels.
   - The YouTube suggestions sign-in. Since the move the page offers Connect again, and the device
     code fails at Google. Get the exact message; likely the consent screen still in Testing (its
     sign-ins expire after 7 days) or a client of the wrong type, not the backup.
   - CH+/CH− and digits over YouTube while the guard is paused (#30).

1. **First device run.** Build `assembleDebug`, sideload on an Android TV box, confirm: app opens
   fullscreen, empty state shows the config URL, config page loads from a phone, adding an HLS
   channel plays. Record device, Android version and remote model in DEPLOYMENT.md.
2. **Key mapping audit on real remotes.** Use the config page's **Remote buttons** card on the Kogan:
   press every button, block anything that still opens an app, record codes in DEPLOYMENT.md.
   Confirm volume/mute/power pass through and that HOME returns to Telly after a reboot.
3. **YouTube app channel switching on the Kogan (ADR-010).** Confirm: digits and CH+/- over YouTube
   change channel with the banner drawn over YouTube; YouTube-to-YouTube replaces the video without
   Telly's screen; YouTube-to-IPTV and back works; BACK does nothing over YouTube; OK pauses.
   If a new video does not replace the playing one, add FLAG_ACTIVITY_CLEAR_TASK in ExternalPlayer.
3b. **YouTube embed spike.** Add three real live channels (news, music, nature cams). Note which
   embed, which refuse, whether autoplay works without a gesture on the box's WebView version.
   Decide on the intent fallback and record it in DECISIONS.md.
4. **YouTube app handoff on device.** With `youtubePlayback = YOUTUBE_APP`, confirm the TV build
   of YouTube opens watch URLs and `channel/UC…/live` URLs, that BACK returns to Telly, and that
   Premium removes ads. If channel-live URLs are not handled, resolve the live video id first
   (Data API, item below) and hand over the watch URL instead.
5. **Browse subscriptions in the config page (YouTube Data API).** Needs a Google Cloud project with
   the YouTube Data API enabled and an Android OAuth client (package `com.ielali.simpletv` + signing
   SHA-1), supplied by the operator. Sign in with the device account through Credential Manager,
   request `youtube.readonly`, then let the caregiver pick channels from "My subscriptions" and
   "Live now" instead of pasting links. Quota: search costs 100 units of the 10,000/day default.
7. **Channel logos in the banner.** Coil is in (the list's preview window uses it); add the logo to the banner.
9. **Stream health check in the web UI.** "Test" button per channel that has the TV try the URL for
   5 s and report OK / failed with the ExoPlayer error code.
10. **Hard kiosk (optional).** Device-owner receiver + lock task for fresh installs without a Google
   account. Never hide or suspend the stock Google TV home (ADR-009).
11. **A channel change while the TV is in standby.** Seen on the Kogan: a channel change in standby
   (Play on TV from the page, for one) starts the stream and plays it with the screen off, because
   every tune tells the player to play, and it plays on unseen until the channel changes or the TV
   has been on and off again. Decide what a tune in standby should do: wake the TV, or remember the
   channel and tune when the screen is on (`PlaybackEngine.onScreenBack` is where that would start).
12. **Audio-only fallback.** If the box cannot decode video for a stream, keep audio and show the
    logo/name large (radio behaviour) instead of "No signal".
13. **Tune at once when the number is complete.** After a digit the tuner waits 1.5 s for another
    one, even when no longer number exists: with channels 1 to 31, "5" and "12" cannot be the start
    of anything else. Let `ChannelTuner` commit immediately when no channel number starts with the
    typed digits plus one more. Saves 1.5 s on most typed channel changes; record the rule in an ADR.
14. **Guide download while a channel plays.** The provider's whole XMLTV guide is read every 12 hours
    and after lineup changes, on the same line as the stream. On the Kogan, check with
    `adb logcat -s SimpleTvPlayback` whether a freeze lines up with it; if it does, do it while the
    TV is in standby or after a channel has played steadily for a few minutes.
15. **Faster first picture (measure first).** On the Kogan's provider a channel needs about 3.5 s
    before the first picture whatever the player does: a redirect (0.9 s), the playlist (0.8 s) and
    the start of one 10-second segment over a line with 0.3 s round trips (about 2 s). Options, each
    to be measured with the playback log before adopting: OkHttp as the HTTP stack (already in the
    APK through Coil) for firmer connection reuse, which in ADR-028's model is the difference
    between 14 s and 23 s of buffer (it is not known whether the platform stack reuses connections
    on the Kogan; compare first-frame times and freezes with each); opening the connection to the
    provider while digits are being typed; a per-subscription "MPEG-TS instead of HLS" switch, which
    starts faster but has no buffer at all behind it.
16. **A live MPEG-TS stream that ends is not retried.** When the server closes a plain `.ts` stream
    the player reports "ended", not an error, so `PlaybackEngine` does not retry and the last frame
    stays on screen until the viewer changes channel (found by reading the code; the Kogan's channels
    are HLS, which does not end). Retry a live channel that ends, like any other failure.
17. **A real-player test for live start position and buffering.** ADR-028's table came from running
    Media3 itself on the JVM: Robolectric, two renderers that discard their samples, a local
    `ServerSocket` serving a five-segment live playlist. As a unit test it would pin "starts three
    segments behind, keeps loading" against the next change to `PlaybackEngine` or a Media3 bump.
    Needs Robolectric as a test dependency (its own commit) and a small synthetic MPEG-TS segment in
    test resources (not a recording of a real channel); adds about half a minute to the unit tests.

18. **The logo index is read on the main thread.** Seen on the Kogan on 2026-12-05 with a debug
    build: Android's "isn't responding" a few seconds after a start, the main thread in
    `LogoService.assignAll` decoding `logos/index.json` (iptv-org's index) after the lineup or the
    guide changed. A release build decodes faster but on the same thread, and in Simple mode that
    dialog is a menu the viewer must never meet (S1). Read the index and run `assignAll` off the main
    thread. Simple-mode code: the fix goes to `main`.

- **Check the page by name (ADR-032).** Open `http://telly.local:8080` from an iPhone, an Android phone
  and a Windows laptop; with the TV in standby for an hour; after the router restarts; and watch one
  refused trailer there.

### Full mode (ADR-033)

Telly becomes a household IPTV player with Simple mode per TV. These come after the Kogan checks
and playback fixes above, in this order; each milestone may be several PRs and is checked on the
Kogan before the next starts.

Work happens on the `full-mode` integration branch: branch from it and open PRs against it, not
`main`. `main` keeps publishing the Simple-mode APK the Kogan installs, untouched by half-built
Full mode. Merge `main` into `full-mode` after every fix that lands on `main`, and `full-mode` into
`main` when a milestone is finished, checked on the Kogan and leaves Simple mode unchanged (S8).
Each milestone has a GitHub issue in the "Full mode" milestone; a PR that finishes one says
"Closes #n" and still moves the item to Done here.

Screens follow the design handover in `docs/design/full-mode-handover` (ADR-036): `HANDOVER.md`
lists each screen's board, landing focus and component. The milestone that builds a screen settles
the handover's open questions for it (section 8) and records them in ADR-036.

25. **M8 Ready for Google Play (#11).** Trademark check on the name, store listing and screenshots, privacy
    policy (nothing leaves the house), content rating, the banner bitmap, target SDK as Play requires,
    a review of the `play` build for anything Play's policies reject, and a check on a second device
    (Chromecast with Google TV or Google TV Streamer) and the Android TV emulator. The design
    review's checks that no milestone owns (HANDOVER.md §5a): every Full mode screen at font scale
    1.3 (secondary text may truncate, primary text may not), and TalkBack: a description on every
    icon-only control, and a sensible reading order with row and column semantics for the Guide
    grid and the key grids.

## Later

- **The debug app's page in the background** (found in M7c's Kogan check): beside the release
  app, Android freezes Telly debug as soon as another app is in front, and its page on 8081 stops
  answering until Telly debug is brought forward. Checking a build on the household's TV then
  takes over its screen. A foreground service while the page is in use, or a note in #20's install
  steps, would do.
- **A test harness for the setup page** (M7c plan Q2): `config/index.html` now has routes, a
  resize repaint and a late second paint; M7c checked them with a scripted browser pass on the
  emulator. A headless run of the page against a fake API in CI would keep them checked.
- **"What is playing" on the page** (M7 Q9, ADR-036): the page shows what the TV plays now, in
  either mode, without a stream address.
- **The TV's PIN checks under the PIN lock** (found in M7 slice 4's review): showing hidden
  categories (F4) and leaving Simple mode (S6) check the PIN outside `authLock`, so a check that
  read the old PIN just before the page changed it can still pass once. The PIN change on the TV
  already checks again under the lock; take the same lock for the other two.
- **Settings → Subscriptions after a failed refresh** (found in M7b slice 2): the row says "updated
  now" for a subscription that is offline or has ended, because it reads the last refresh, not the
  last good one. Show the last good update and the problem, as Sources does.
- **M7 polish, found on the emulator** (#20, 8 Dec 2026):
  - First run's language: choosing the TV's own language saves nothing
    (`FirstRunController.chooseLanguage`), so Settings shows "Same as the TV" and Telly follows a
    later system change. Save the choice even when it matches.
  - The PIN pad puts focus back on 5 at each step, so after typing with the number keys the remote's
    OK adds a 5 instead of confirming. Move focus to OK once 4 digits are in.
  - "Who is this TV for?": the two cards have different heights; make them match.
  - Setup page copy puts "Forgot PIN?" mid-sentence ("…use Forgot PIN? until it is on again",
    "…Forgot PIN? need it on"). Reword in English and Arabic.
  - Settings → Subscriptions: beside the QR, a subscription's subtitle is cut off ("updated 1 minute
    …"). Let it wrap to two lines.
  - Simple mode's empty screen in Arabic wraps the page address after the colon; keep it on one line.
- **Logo lookup matches generic names**: "Coast Channel 3" got a real station's "3" logo by name
  (`LogoService`, ADR-027). Skip name lookups for names that are only a word and a number.

- "Open in guide" from Search: Search's live results have no Channel options, so the Guide opens only
  from Live TV's (M6 Q7). Give live results the same options (Watch, Add, Open in guide) with MENU
  or a long OK.
- The Guide on the Kogan: its speed with a full provider guide, and the short-guide requests for
  subscription rows on a real panel (M6 slice 5; checked on the emulator only).
- Series in Continue watching: a series stays in the row while the episode it is on stopped part
  way, and leaves it when that episode is watched to its end, though the next one waits ("Play S2
  E4" on its screen). Keep it in the row with its next episode, which needs its episode list read
  for every series in the row (found while building M5 slice 4).
- The Series screen draws every season chip in one row, and episodes without the provider's plot
  or picture: a still and a line of plot per episode come with the provider's `get_series_info`,
  which the episode fetch already reads (M5 slice 4 left them out).
- Films and Series: once, on the emulator, BACK from a series opened from Continue watching put
  focus on the same title in the row below (Drama), not on the Continue watching poster. It was the
  first open after a restart (the series' episodes and details were fetched); a second try came
  back right. Find what reads the rows again meanwhile (M5 slice 4 device check, 5 Dec 2026).
- Categories in the provider's own order: Live TV, Films and Series list categories by where each
  one's first title sits in the catalog, not by the panel's category list. Keeping the panel's order
  means storing it with the catalog (a table and a schema version) for all three kinds (found in the
  M5 slice 1 review).
- A subscription whose film or series list could not be downloaded is saved with none, and looks
  the same as one that has none: the films the TV had are gone until the next good refresh, and
  Films and Series say there is nothing to show. Keep the last good list of a kind that fails, record
  which kinds failed in the catalog's status and say so on the TV and the page (found in the M5
  slice 1 review; "films or series failing never fails the refresh" is older than M5).
- Films and Series: when another subscription's catalog lands, the posters on screen turn into
  empty places for about a second while their pages are read again (seen on the Kogan with a
  70,000-film subscription). Nothing about the subscription on screen has changed, so its loaded
  pages could be kept.
- A title's details that could not be fetched are remembered as "none" for 30 days
  (`MetadataService.details` keeps a bare entry when the provider's call fails), so a film opened
  once while the provider was slow shows no plot for a month, and a film channel's rating rules see
  it as unrated for as long. Keep a failed call for minutes, not days, without asking the provider
  again on every look (ADR-018). Older than M5; Full mode's details screen makes it visible (found
  while building M5 slice 2).
- The provider's details call goes out under the name the provider accepted (its User-Agent), which
  the cache database keeps beside each title's address (`item_source`). Full mode's details screen
  reads that name alone (`CatalogStore.headers`). The page's details and film channels' rating
  checks still read the title with its address to ask, though ADR-038 keeps that table for playback
  and adding channels; nothing of the address leaves that call. Read the headers alone there too,
  or keep the accepted name with the subscription (M5 slice 2's review).
- What the TV keeps about a title is filed under its subscription and the provider's own id for it:
  details and TMDB's adult mark (`MetadataService`), film channels' places, and from M5 slice 3 the
  place a film was left at. A subscription edited to point at another server keeps its id, and the
  new server's ids name other titles: an old plot, rating or adult mark can show on a film it was
  never about until its 30 days are up. Forget what is kept by title when a subscription's address
  changes (as `forget` does when it is deleted). Older than M5 (found in M5 slice 2's review).
- Names Telly makes up when a provider gives none ("Film 42", "Category 9") are stored in English,
  so an Arabic TV shows them in English: in film channels, on the page and in Full mode alike. Keep
  the name empty and say it where it is drawn (found in the M5 slice 1 review).
- Live TV's category screen keeps what it shows until the new list is read when hidden categories
  hide again (the PIN's session ends, the page hides one), so a hidden category's channels can stay
  on screen for a moment. Films, Series and Search clear at once; Live TV should too (found in the
  M5 slice 1 review).
- A channel the page takes out of My channels while it plays full screen stays up, with its name on
  the banner, until BACK: only the window is told (`LiveController.refreshMine`). It should leave
  full screen as it leaves the window, and at once when its category is a hidden one (F4). With the
  PIN showing hidden categories it does close when they hide again (found in the M5 slice 2
  review; older than M5).
- Search at the TV's largest text size (1.3): with five-digit counts the last filter ("Series")
  runs off the row, and in Arabic a result's second line ("Film · 1974") is cut off at the bottom.
  Let the filters shrink their counts or scroll, and give the rows room for the taller Arabic line
  (seen on the Kogan with a 75,000-film search in the M5 slice 2 check; older than M5).
- A title's kept details are read from one file per subscription that the TV holds whole in memory
  (MetadataService, used by the page's lists, film channels and now Films and Series). Move them
  into the cache database so a large subscription's details are read a title at a time (found in the
  M5 slice 1 review).
- Waking straight into YouTube in the play build: without the guard's service Android may hold
  back Telly's screen-on broadcast and block its start of YouTube from the background, so the
  sideload fix (#52) is not wired there. Try it once a play build is on a TV as the home app.
- A sign-in code asked for while the TV sleeps on a YouTube channel: the code keeps the wake retune
  from running, and when it runs out Telly does not reopen YouTube because its screen never showed.
- Play build: switching to Full from the page while a channel plays in the YouTube app may leave
  YouTube in front, since without the guard Android can refuse to bring a background app forward
  (found in ADR-039's review). The sideload build's guard asks first, before it goes off.
- MENU (or a Menu button) with the channel list open on a channel that lives in the YouTube app:
  closing the list sends that channel back to YouTube while the settings card opens behind it, so
  the card is not seen. Older than ADR-039 for MENU itself (found in its review).
- The page's address on the TV shows the placeholder `<tv-ip-address>` untranslated when the TV has
  no network (Simple mode's screens and Full mode's PIN panels share the helper). Say "No network"
  in the TV's language instead (found in the M4 slice 3 review).
- Xtream entries with no name or an unknown category get English stand-ins (`Channel 42`,
  `Category 7`) from `XtreamApi`; show them in the TV's language instead (A3).

- Film details (TMDB year, score, rating; `MetadataService`, kept as JSON per subscription) in the
  cache database, so the page's year, score and rating sorts and its year range page in SQL as the
  name and date-added sorts do since M2. Today they read the matching rows of one request into
  memory (#5, slice 2).

- TV guide: a fuller "what's on later" list per channel on the page, and the YouTube live video's
  title as the "now" line for YouTube channels.

- Arabic descriptions from TMDB (`language=ar`) when the TV language is Arabic.
- Show the poster and rating in the TV banner, not just the rating text.

- Separate subtitle files: some providers list .srt/.vtt files for a film (Xtream `get_vod_info`).
  Attach them with `MediaItem.SubtitleConfiguration` when the file itself has none.
- Closed captions on live channels (CEA-608/708 in HLS), using the same setting per channel.

- HTTPS for the config page with a trusted certificate (parked; goal: provider passwords and the
  future PIN never cross the LAN in plain text). Plan: a subdomain the household owns, e.g.
  `tv.<domain>`, pointing to the TV's LAN address; the TV obtains a Let's Encrypt certificate itself
  via the DNS-01 challenge through the DNS provider's API (Cloudflare token scoped to one zone),
  renews it, and updates the record when the LAN address changes. Serve on :8443, redirect :8080.
  Caveats: router DNS-rebinding protection may need an exception for the name; the API token's
  first entry crosses the LAN once before HTTPS exists; check whether the Ktor CIO server engine
  supports TLS or the server must move to Netty. Alternatives considered: self-signed certificate
  (browser warnings), Tailscale (also gives remote access, no domain needed).

- Native-speaker review of `values-ar/strings.xml`; check right-to-left layouts on the device.
- Config page in Arabic (follow the TV language setting or the phone's browser language).

- Local videos channel type ("media vault", idea from tv-vibehack): family videos pushed to the device
  and played full screen with the remote; ExoPlayer already plays files.
- App allow-list on the config page, for households that do use Netflix or Prime through the guard.

- Apple TV spike (ADR-035): a SwiftUI shell over `:shared` that tunes My channels on a real Apple
  TV. Settle the open questions first: the player for MPEG-TS and MKV (AVPlayer cannot; VLCKit's
  LGPL terms on the App Store, or mpv), whether the setup page's server runs on tvOS (and only
  while Telly is open), YouTube by hand-off to the YouTube app (no WebView on tvOS), Simple mode
  through Single App Mode on a supervised Apple TV, and the App Store's stance on IPTV players.
- iPhone/iPad app (ADR-035): Full mode in SwiftUI over `:shared` with touch, plus "TVs at home"
  (find Telly TVs by Bonjour, open each one's setup page in the app, Play on TV). No Simple mode.
- Shared core on Apple: audit the regexes in `:shared` for `\s`, `\w` and `\d`, which match
  Unicode on the TV (ICU) but only ASCII on Apple (M1b moved them unchanged; `TextClean` already
  spells its classes out). Before the Apple TV spike shows provider names.
- Shared core on Apple, HTTP (`KtorTransport`, M1b slice 3): run its wire behaviour on the Darwin
  engine in CI's simulator job (today `HttpFetcherParityTest` runs it on Android's engine only),
  and handle a redirect it will not follow whose body stalls: Darwin hands over the response only
  with the first body bytes, so the call waits for the read timeout instead of returning the 3xx.
- Apple backup crypto: AES-GCM via CryptoKit from Swift when the Apple app exists (ADR-037).
  Until then `BackupCrypto` on Apple throws for sealing and opening; PBKDF2 and the header checks
  already run there.
- Shared core on Apple, guide (`XmlPull`, M1b slice 4): an Apple implementation of `XmlPull`
  (xmlutil's streaming reader or `NSXMLParser`) when an Apple app first reads guides. It must
  stream a large XMLTV file (tens of MB, gzipped) without loading it whole, and pass the same
  tests `XmltvReaderTest` runs on Android's parser today (moved to common, with the adapter as
  the only platform part).
- `java.time` below Android 8: `minSdk` is 24, but `java.time` needs API 26 or core library
  desugaring, which is off. The guide's times used it directly (lint's six `NewApi` errors);
  since M1b they go through `kotlinx-datetime`, which on Android is `java.time` underneath, as
  `RefreshSchedule` and `CatalogService` already were, so lint no longer sees it. Turn on
  desugaring or raise `minSdk` to 26 before an Android 7 box is supported.
  Until then, shared code must not call kotlinx-datetime's `Clock.System` on a path the TV runs (it
  is `java.time` underneath): use `Portable.nowMillis()` (`System.currentTimeMillis()` on
  Android), or let Android pass `System::currentTimeMillis`, as it does for `TvController`.
- Shared core on Apple, remote keys (M1b slice 5): map the Siri Remote's presses to `RemoteKey`
  in the tvOS app, and decide what the caregiver's list and previous-channel buttons mean there
  (settings.json holds Android key codes; `ButtonRoles` and `SavedKeyCodes` assume them).
- Android phones and tablets: the iPhone app's screens in Compose over the same `:shared` core.
- Shared translations: move on-screen strings out of Android `strings.xml` into a format both
  Android and Apple apps read, when the first Apple screen needs them.

- Tizen (Samsung) / webOS (LG) web-app port sharing the channel model and config page; needs the
  hosted-config item below first. See DEPLOYMENT.md.

- Provider re-sync that also removes channels the provider dropped and refreshes names/logos
  (today import only adds new ones).
- EPG from the Xtream API (`get_short_epg`): "now playing" title in the banner.
- Encrypt providers.json with Android Keystore (today it is plaintext in app-private storage).

- XMLTV EPG: show "now playing" title in the banner.
- Multiple profiles (two viewers, two channel maps) selected by a coloured remote button. Full mode
  only: Simple mode never shows a picker (ADR-033).
- Catch-up in Full mode: Xtream `tv_archive` replays, first from the guide grid, then pausing live TV.
- Fire TV: the same APK; check the home guard and the remote's keys there before saying it works.
- Remote config sync from a hosted JSON URL for caregivers in another city.
- Accessibility: optional spoken channel name on tune (TextToSpeech).

## Done

- Switching between TV settings sections on the page: each switch rebuilt the whole page and left
  the section blank until the TV answered, so it flickered. From one section to another the frame
  now stays and the section paints from memory at once, then again with the TV's answer. Found on
  the Kogan in M7c's check.
- Typing the PIN on the page's sign-in and Set a PIN forms: each digit repaints the form, which
  put the caret before the digits (1234 arrived as 4321) and, on a phone, dropped the keyboard
  after the first digit, so Unlock stayed greyed. The form now keeps the keyboard and the caret
  after the last digit. The on-screen keypad was not affected. Found on the Kogan in M7c's check.
- M7c The setup page's TV settings in sections (#82, ADR-036): On the TV, Locks and remote,
  Updates and backup, This page and Advanced, each at its own route with a one-line status from
  the TV; a list beside the section on a laptop, tabs on a tablet, a list then one page per section
  on a phone, laid out again from memory when the window crosses 820 or 1100 px. Mode, Categories,
  Backup and the setup switch (now `#/settings/setup`) go back to their section. Page only, no API
  change. Checked on the emulator; Safari, Firefox and the Kogan's page wait in #20.
- M7b Handover boards left unbuilt (#61, ADR-036, ADR-038): provider numbers (F3) and empty
  categories in the catalog's schema 4, with the cache refilled after the rebuild (#78); Live TV,
  Films and Series say when a subscription is offline, has ended or has an empty category, with
  Try again (#79); the channel list and Channel options over full screen from Live TV, the Guide
  and Search (#80); YouTube channels in Full mode with their own player session (#81); the Trailer
  on a film's details (#83).

- M7 First run, typing on the TV, Settings (#10, ADR-033, ADR-036, ADR-037): the PIN is required,
  set at first run or on the page's Set a PIN, changed but never removed (#71); the setup page's
  off switch and the page's November update: Settings as a hub, Mode, Back up and restore and This
  setup page on their own screens, My channels everywhere (#72); typing on the TV with a QR code
  per form and a single-use token (#73); Full mode's Settings screen with the PIN changed on the TV
  (#74); first run on a new TV, ending in Simple or Full mode with a PIN set (#75).
- M6 Guide grid (#9, ADR-020, ADR-036, ADR-038): the grid's model and programme reads per screen,
  with a provider-scoped matching rule (#64); the Guide's controller, its keys and playback from it
  (#65); the Guide tab on My channels: 2.5 hours across, five rows down, the gold now line, the
  detail panel, OK to watch and a long OK for Channel options (#66); a category pill and list over
  each subscription's live categories, "Open in guide" from Live TV's options, and nothing hidden
  ever coming back when the page or the PIN hides it (#67); the provider's short guide for a
  subscription's rows the XMLTV guides leave empty, shared with the lineup's sweep (#68). Checked
  on a Google TV emulator (Android 14) in English and Arabic.
- Switching TV inputs in Simple mode (Kogan, ADR-040): holding Settings or the remote's gear for 4 s
  opens Google TV's quick-settings panel, which the guard then leaves up for 2 minutes; a short press
  does nothing. Before, the guard covered the panel at once, and the Kogan has no Input button.
- A TV woken over HDMI straight back into the YouTube app (Kogan): its live video stalled where it
  was paused, and the guard never stepped in because the stock home never showed. Three seconds
  after the screen turns on, if YouTube is still in front and nothing has reopened the channel
  since the screen went off, Telly tunes it again (Simple mode, sideload build; not while the guard
  is paused).
- Remotes without MENU, found on the Kogan (ADR-039): holding OK for 4 s opens the leave-PIN band
  (MENU too, now 4 s); in Full mode a long OK press opens a channel's options; the page's Remote
  buttons card can make a spare button Menu, in both modes.
- M5 Films and Series (#8, ADR-036, ADR-037, ADR-038): Films and Series tabs with a hero and poster
  rows by category, one subscription at a time, hidden categories left out (#54); a film's details
  (the catalog's facts at once, the provider's and TMDB's as they come) and a full-screen film player
  with skips that grow while held (#55); resume and Continue watching, kept in `watch_progress.json`
  and in the backup (#56); series by season with each episode's mark and the next one after a
  countdown (#57); My channels' film and series channels full screen in Full mode, sharing Simple
  mode's place (#58); a household subtitles and soundtrack choice from the film player's panel and
  the page (#59); a category list the provider fails to send no longer brings titles back under
  made-up names (slice 6). Checked on a Google TV emulator (Android 14) in English and Arabic; the
  Kogan check is in #20.
- M4 My channels on the TV, Search, parental hiding (#7, ADR-036, ADR-038): MENU on a channel to
  add, move or remove it in My channels, the hero's Watch and Add, YouTube links added as YouTube
  (#46); adult categories hidden by one name rule for the TV and the page, which can show or hide
  any category (#47); the PIN pad on the TV that shows them until Telly closes or the TV sleeps,
  sharing the page's tries and lock (#48); Search across every subscription's names with English,
  Arabic and digit grids, hidden categories left out, live results playing full screen (#49).
  Checked on a Google TV emulator (Android 14) in English and Arabic; the Kogan check is in #20.
- M3 The two modes and Full mode's shell (#6, ADR-033, ADR-034, ADR-036): a mode setting, existing
  installs in Simple, switched from the page or the TV, the guard and home offer moving with it
  (#39); the TV never shows the PIN, holding MENU for 5 s with the PIN leaves Simple mode, and
  "Forgot PIN?" shows a one-time code on the TV (#40); `tv-material`, the design's theme and the tab
  row with BACK at the top level (#41); Live TV's Home with My channels and the video window,
  Sources and Categories with paging and a filter (#42); full-screen playback with up/down, numbers
  from every screen, the now-playing banner and No signal (#43). Checked on a Google TV emulator
  (Android 14) in English and Arabic; the Kogan check is in #20.
- M2 Catalog and guide in SQLite (#5, ADR-038): the cache database in the shared core, Room 2.8
  with the bundled SQLite for Android, iOS and tvOS, on Kotlin 2.2.21 and AGP 8.11.1 (#33); the
  catalogs read from it with the page's answers unchanged, the pre-M2 JSON catalogs moved in once
  (#34); the guide for every channel a day ahead, staged and swapped in, kept for My channels only
  when too big (#35). Kogan checks: #20.
- M1 Release key, build flavours, export and import (#4, ADR-033, ADR-037): `sideload` and `play`
  flavours, the home guard in `sideload` only (#21); release builds signed in CI with a key held in
  Actions secrets, debug builds as `com.ielali.simpletv.debug` on port 8081 that never take over a TV
  with the release app, and a one-off `move` build for TVs installed before M1 (#22); the encrypted
  backup format in the shared core (#23); export and import on the page, applied by a crash-safe
  journal at Telly's next start, and a fix for a PIN-gate bypass that predates M1 (#24). Checked on a
  Google TV emulator (Android 14); moving the Kogan to the release key is in #20.

- M1b Shared core (#13, ADR-035): the pure logic is in a Kotlin Multiplatform `:shared` module that
  builds for Android, iOS and tvOS, with Simple mode unchanged on the TV (#14, #15, #16, #17, #18
  and the remote-keys PR). Where Android's own classes decide an answer (`java.net.URI`,
  `HttpURLConnection`, `XmlPullParser`, two ICU regexes) Android keeps them behind an `expect`;
  Apple has its own versions, tested against Android's answers, with the Apple-only gaps in Later.
  Remote keys reach shared code as `RemoteKey` names. CI's macOS job runs the shared tests on the
  iOS and tvOS simulators. Checked on a Google TV emulator (Android 14); the Kogan check follows
  before `full-mode` reaches `main`.

- The page's PIN can no longer be passed by spelling an API path differently: with a PIN set,
  `//api/...` or `/%61pi/...` reached their routes without a session (the PIN could be removed, or
  Telly erased) and were cached. The gate now judges the route Ktor matched (ADR-015).

- The config page also opens as `http://telly.local:8080`, answered by the TV over mDNS (ADR-032).

- A trailer YouTube refuses to play on the page offers Watch on YouTube and Trailer on the TV instead
  of YouTube's "This video is unavailable" (ADR-031).

- Film and series names sit below their posters, and details open in an animated panel under the
  poster's row instead of a dialog (ADR-030). Checked in headless Chrome against a stand-in for the
  TV's API, at desktop, tablet and phone sizes; not tried on a real phone.

- The page's preview goes full screen from a button on the picture, and each channel previewed
  keeps a mark under its name in the lineup and in the subscription's list: stream worked, stream
  failed, or not a kind a browser can preview (ADR-029, second update). The TV keeps the marks.
  Full screen itself is checked with a stand-in only; device check: item 0b.

- The page's preview plays for a time chosen in TV settings (5 minutes, 15 minutes, 1 hour or no
  limit), counted from the first picture instead of the ask, and the eye is also on every live
  channel in a subscription's own list, to try a channel before adding it (ADR-029, update). A
  channel that is not HLS says so at once. The TV now lets go of a preview whose browser has
  vanished without being asked. Checked in a desktop browser against a fake provider; device
  check: item 0b.

- A preview player in the page's channel list (ADR-029): the eye on a live or YouTube channel plays
  it in a window on the page. Live channels come through the TV under a random token, so the page
  never sees an address; the TV always wins when it needs the subscription; the player is set as the
  TV's own (ADR-028). Checked in a desktop browser against a fake provider. Device check: item 0b.

- The corner clock has no box behind it and is smaller; the page chooses Off, Small or Large
  (ADR-024). It was too large on the Kogan and covered part of the picture. Not yet seen on a TV.

- A live channel lets go of its stream when the TV goes to standby or another app is in front, and
  tunes again from live when Telly is back; films keep their place (ADR-028). It came back from
  standby playing half a minute of hours-old video and then froze. Device check: item 0a.

- Live channels keep a buffer (ADR-028): no live offset of our own (the stream's hold-back, or three
  segments), loading never pauses below the maximum, and a playback log
  (`adb logcat -s SimpleTvPlayback`) with first-picture times and freezes. Device check: item 0a.

- Channel list on the Live TV button with a preview window and now and next for each channel, a lone 0 for the previous
  channel, a clock beside the banner, and remote buttons that can be given these jobs (ADR-022).

- TV guide: now and next in the banner and on the page, from the provider's guide with free XMLTV
  guides as a fallback, channel matching with manual fixes (ADR-020).
- YouTube suggestions from the household's subscriptions, live ones first, signed in on the TV with
  the device flow (ADR-021).

- Long lists grow as you scroll (catalog items and categories, lineup, film and series search,
  "What will play"); "Find a category" lookup in Add channel, the film editor and first run; IMDb
  links in the details sheet (from TMDB).

- Right, Left and OK move within film and series channels (next, start or previous, pause), with the
  same controls and "Play this now" on the config page (ADR-019).

- Film and series details (posters, trailers, plot, cast, score) and official ratings by country
  from the provider and an optional TMDB key; per-channel highest rating, lowest score and unrated
  rule; rating in the TV banner; never play adult titles (ADR-018).

- Subtitles and soundtrack language per film or series channel, large subtitles on the TV (ADR-017).

- Caregiver web app rebuilt from the Claude Design handoff (docs/design/handoff, ADR-015, ADR-016):
  five-section page with first run and PIN sign-in, cached catalogs with a daily refresh at 9 pm by
  default, one Add channel flow (subscription catalog, YouTube, link), film and series channels with
  resume, Play on TV now and now playing, lineup flags, refresh history, light and dark.

- Config page PIN: 4 to 6 digits, 5 tries then a 5-minute lock, shown on the TV settings screen.

- YouTube "Who's watching?" handled automatically after a hand-off (ADR-013 and addendum): teach the
  screen once on the config page; check `/api/debug/youtube-screen` (lastMatch) if it does not fire.

- TV screen in English and Arabic with right-to-left layout, chosen on the config page (ADR-012).

- Tuning card: channel number, name and spinner while an IPTV stream loads; small spinner on stalls;
  "No signal. Trying again…" with endless backoff retries; YouTube-app opening uses the same card.

- Provider import rebuilt (ADR-011): Xtream API first with account checks, playlist fallback,
  User-Agent retry, plain-language errors without credentials, pick categories before adding.

- Remote keeps working inside the YouTube app (ADR-010): app-scoped TvController, guard routing of
  channel keys over YouTube, channel banner overlay, direct YouTube-to-YouTube hand-over, getting
  started card and IPTV providers first on the config page.

- Soft kiosk home guard (ADR-009): accessibility service for HOME/TV and shortcut keys, stock home
  and sponsored-app covering with a YouTube hand-off exemption, pause/on/off and a remote key log with
  per-key blocking on the config page, boot self-repair, `tools/tv-admin.sh` with protected packages,
  starter debloat list, fake-adb script test in CI. Partial settings updates fixed.

- IPTV providers: name, icon, Xtream Codes server + username + password (or M3U link with Basic
  auth), one-click channel import, per-provider removal. Passwords never leave the TV.

- YouTube playback mode setting (embedded player or hand-off to the signed-in YouTube app), with
  `/api/settings` and a radio choice in the config page. See ADR-007.

- QR code beside the config URL on the empty-state screen and the settings overlay (ZXing core,
  drawn on a Compose canvas).

- Project scaffold: Gradle, Compose, Media3, Ktor, tuner + navigator + parser + YouTube parsing with
  unit tests, config web UI, CI workflow, docs.
