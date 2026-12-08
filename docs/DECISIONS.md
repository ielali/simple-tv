# Decisions

Short architecture decision records. Newest at the bottom.

The app was called Simple TV until ADR-026 renamed it Telly. Earlier records keep the old name as
written at the time; the package, code names and release file still use it.

## ADR-001 Android TV, native Kotlin + Compose

Context: Target is a set-top box driven by an IR/Bluetooth remote; playback must be hardware-decoded
and start fast. Decision: native Android TV app in Kotlin with Jetpack Compose (no Leanback
fragments, no web wrapper). Consequences: full control of key handling and ExoPlayer; Kotlin rather
than Java is the cost for a Java-first team, offset by Compose and coroutine ergonomics.

## ADR-002 Media3 ExoPlayer for IPTV streams

Context: HLS, DASH and MPEG-TS from IPTV providers, some needing custom headers. Decision: Media3
ExoPlayer with `DefaultMediaSourceFactory` and a `DefaultHttpDataSource` whose headers are set per
channel. Consequences: no VLC dependency; codec coverage depends on the box's hardware decoders.

## ADR-003 YouTube via the official embedded player only

Context: The YouTube Android Player API is discontinued; stream extraction violates the terms.
Decision: play YouTube channels in a WebView using the IFrame player with `autoplay=1&controls=0`.
Fallback to evaluate: launching the YouTube TV app by intent. Consequences: some channels refuse
embedding; playback is heavier than native; app remains publishable.

## ADR-004 Configuration through a LAN web page served by the app

Context: Elderly viewers cannot configure anything; caregivers should not type on a D-pad.
Decision: embedded Ktor (CIO) server on port 8080 serving a single vanilla-JS page and a JSON API.
Consequences: zero hosting, works offline on the home network, needs a PIN before wider distribution.

## ADR-005 Missing channel numbers land on the nearest real channel

Context: Old TVs showed static on unused numbers, which confuses and frightens. Decision:
`ChannelNavigator.resolve` picks the exact match, else the next higher number, else wraps to the
lowest. Consequences: the viewer always ends up watching something; the banner shows what was chosen.

## ADR-006 Whole-list JSON file instead of a database

Context: Tens of channels, edited by one caregiver, replaced wholesale from the web UI.
Decision: one JSON file rewritten on each change, exposed as a StateFlow. Consequences: trivial
import/export and API contract; revisit only if per-channel history or EPG storage is added.

## ADR-007 Google account access for YouTube

Context: Viewers may hold YouTube Premium (no ads) or follow channels that block anonymous or
embedded playback, and caregivers asked whether the TV's signed-in Google account can be used.

Facts that constrain the options:
- The embedded IFrame player runs in the app's own WebView with its own cookie jar. It cannot see
  the Android account on the box, and an OAuth token cannot be handed to it.
- Google refuses sign-in pages inside Android WebViews ("this browser or app may not be secure").
  Working around that means spoofing the user agent, which breaks Google's policies; not an option.
- The YouTube app on the box IS signed in with the device account, and it accepts `ACTION_VIEW`
  intents for watch and channel-live URLs.
- The device account can grant an OAuth token for the **YouTube Data API** (subscriptions, live
  broadcasts of a channel). That helps the caregiver pick channels; it does not change playback.

Decision: add a per-install setting `youtubePlayback` with two modes. `EMBEDDED` (default) keeps the
TV illusion and plays anonymously. `YOUTUBE_APP` hands the channel to the YouTube app, which uses the
signed-in account. The Data API integration is a separate backlog item because it needs a Google
Cloud project and OAuth client owned by the operator.

Consequences: with `YOUTUBE_APP` the remote drives YouTube while it is in front and the viewer must
press BACK to return; that trade-off is stated in the config UI. No credentials are stored by the
app in either mode.

## ADR-008 IPTV providers as first-class records

Context: Subscriptions are almost always Xtream Codes accounts (server, username, password). Asking
a caregiver to assemble a `get.php` URL by hand is error-prone, and channel lists need re-importing
when the provider changes them.

Decision: store providers separately from channels (`providers.json`) with name, icon, kind
(XTREAM or M3U), URL, username and password. Import fetches the playlist server-side on the TV and
merges new channels, tagging each with `providerId`. The config API never returns passwords; a blank
password on write keeps the stored one. M3U providers with credentials use HTTP Basic auth for the
playlist and the streams; Xtream credentials travel in the URL as the protocol requires.

Consequences: removing a provider removes its channels in one step; re-import is additive only
(full sync is a backlog item); the LAN config page still needs a PIN before the password-holding
endpoints are safe on shared networks.

## ADR-009 Soft kiosk through an accessibility service; never disable the stock home

Context: The Kogan dongle is already set up with a Google account, which the YouTube hand-off needs.
Device-owner kiosk mode requires removing every account or a factory reset. The open-source project
tv-vibehack (MIT, github.com/toomramcharan/tv-vibehack), built for the same audience, documents that
disabling the stock Google TV home on Android 14 can trap the device in RescueParty recovery, and uses
an accessibility service to cover the home screen instead.

Decision: adopt that approach, rewritten in Kotlin with these changes:
- Key decisions live in a pure `HomeGuardPolicy` with JVM tests; key codes are mirrored in `GuardKeys`
  and checked against the SDK in CI.
- HOME is consumed on DOWN, repeat and UP (the system acts on UP).
- Sponsored apps are bounced back only when Simple TV did not open them, so the YouTube hand-off works.
- The service list is edited, not overwritten, so other accessibility services survive.
- The guard can be paused (15 min) or switched off from the config page, so a caregiver can always
  reach Google TV settings, for example to fix Wi-Fi, without a computer.
- A key log and per-key block list on the config page replace adb logcat for the remote audit.
- `tools/tv-admin.sh` refuses to disable protected packages and re-enables the stock home if it finds
  it disabled. It also refuses any list entry that is not a plain package name (dotted letters,
  digits, underscores): entries reach `adb shell`, whose remote sh would read quotes or `;`.
Not adopted: their launcher UI, HDMI input switching (Realtek TV sets only), targetSdk 29, and
direct-boot awareness (it would start Simple TV before credential storage unlocks).

Consequences: works on a signed-in device and is fully reversible (`tv-admin.sh stock`). It is a
soft lock: a determined user can still reach Settings through the guard's pause. Device-owner mode
remains the option for a hard lock on a fresh device, under the same never-disable rule.

## ADR-010 Remote control continues inside the YouTube app

Context: First device test on the Kogan. YouTube-app mode avoids ads with the signed-in Premium
account, but once YouTube was in front the remote drove YouTube, so changing channel meant BACK to
Simple TV's holding screen and then a number. IPTV channels were not reachable from YouTube at all.

Decision: move channel state out of the activity into an app-scoped, Android-free `TvController`. The
home guard, which already sees every key, routes channel keys to it while YouTube is in front, and
draws the channel banner over YouTube with an accessibility overlay window (no extra permission).
YouTube-to-YouTube changes open the next video in the YouTube app directly; YouTube-to-stream brings
Simple TV forward. BACK and MENU are swallowed over YouTube so the viewer stays in the video. The
YouTube app stays allowed by the guard for as long as the current channel is a YouTube-app channel.

Consequences: YouTube-app mode now depends on the home guard; with the guard off or paused the remote
drives YouTube as before. Whether the YouTube TV app replaces the playing video on a new VIEW intent
must be confirmed on the device; if it does not, ExternalPlayer can add FLAG_ACTIVITY_CLEAR_TASK.

## ADR-011 Provider import: Xtream API first, plain-language errors, pick categories

Context: First real subscription on the Kogan. Import failed with an error that printed the playlist
URL, password included, on the config page. The same account works in IPTVX. Many providers disable
the `get.php` playlist download or refuse unknown app names, while IPTV apps use the Xtream
`player_api.php`. Real subscriptions also carry thousands of channels, unusable with up/down only.

Decision:
- `ProviderLoader` tries `player_api.php` first (it also reports wrong logins, expiry and bans), then
  the M3U playlist. Each step is tried with Simple TV's User-Agent, then with a widely recognised
  player one (VLC); the accepted one is stored on the imported channels and used for playback.
- Failures become caregiver-readable messages from `FetchErrors` and never contain a URL.
- Import is two steps: preview (download once, show categories with counts and the account expiry),
  then add only the ticked categories. The download is cached for ten minutes between the two.
- Xtream streams use HLS (.m3u8) when the account allows it, else MPEG-TS.

Consequences: works with providers that block playlist downloads or unknown apps. The VLC
User-Agent is a compatibility fallback, used only after a refusal. EPG from the API is still to do.

## ADR-012 TV screen in English and Arabic, chosen on the config page

Context: The household needs Arabic as well as English. The Kogan's system language may be set for
whoever else uses the TV, so Simple TV's language should be chosen independently.

Decision: Android string resources with a `values-ar` translation, and an app setting
(`AppSettings.language`: device language, English or Arabic) chosen on the config page.
`MainActivity.attachBaseContext` wraps its context in that locale, which also turns on right-to-left
layout, and the activity recreates when the setting changes (the playing channel survives). The
banner drawn over YouTube follows the same setting. Channel names are shown as the provider sends
them. Remote digits and channel numbers stay Western (0-9), matching the remote's keys.

Consequences: works on every Android version without the per-app-language API. The config page
itself is still English; translating it is on the backlog. The Arabic strings should be reviewed by
a native speaker.

## ADR-013 Choose the first account on YouTube's "Who's watching?" screen

Context: On the Kogan, YouTube channels sometimes stopped on YouTube's account picker. Likely
cause: on a 2 GB device Android closes the YouTube app while IPTV plays, and a cold start asks
"Who's watching?". The household's main account is the first entry.

Decision: the home guard reads YouTube's screen (canRetrieveWindowContent) only within 30 s after
Simple TV opened YouTube for a channel, and only while that hand-off is active. A pure
`AccountPickerDetector` recognises the picker by its own words (English and Arabic titles, or
"Add account" plus "Guest") and picks the first pressable entry that is not an action such as Add
account, Guest, Back or Search. If no entry can be pressed it sends OK (Android 13+), which chooses
the focused first account. `PickerThrottle` allows at most three tries a minute. What the guard saw
and did is served at `/api/debug/youtube-screen`, and the config page shows the last choice.

Consequences: depends on YouTube exposing its screen to accessibility services and on its wording.
If YouTube changes either, the guard does nothing rather than press the wrong thing. The debug
endpoint shows what it saw so the detector can be tuned. Reading window content is a broader
accessibility capability; it is used only for this, inside the 30-second window.

### ADR-013 addendum: recognise the account screen by its look

Device result: YouTube on TV (its own rendering engine) exposes 14 empty placeholder nodes and no
text, so the word-based detector can never fire there. A forced cold start also did not show the
picker; YouTube most likely asks after a period of inactivity, so it cannot be summoned on demand.

Decision: the caregiver teaches the screen once from the config page while it is showing. The guard
stores only a 48x27 greyscale thumbnail (`ScreenFingerprint`; too small to read names). For 30 s after
each hand-off it takes a screenshot every 1.5 s (`canTakeScreenshot`, Android 11+), compares it
(mean difference <= 12 and correlation >= 0.85, blank frames never match) and presses OK (Android 13+)
on a match, which chooses the highlighted first account. The word-based detector stays for other
YouTube builds. Screenshots are never stored or sent; only the taught thumbnail is kept on the TV.

## ADR-014 Optional YouTube Data API key, stored on the TV

Context: The redesigned "Add channel" flow (docs/design/claude-design-prompt.md) should accept YouTube
`@handle` links. Resolving a handle to a channel ID needs the YouTube Data API; scraping the handle
page would break YouTube's terms. Claude Design asked whether a key is acceptable and where it lives.

Decision:
- The key is optional. Without it, video and live links still get a preview from YouTube's public
  oEmbed endpoint (title, thumbnail, channel name), and channel IDs / `/channel/UC...` links work.
  With it, `@handle` links resolve (`channels.list?forHandle=`, 1 quota unit) with name and avatar,
  and a "Live now" badge is checked once when adding (`search.list eventType=live`, 100 units).
- Each household supplies its own key from a free Google Cloud project, restricted to the YouTube
  Data API v3. No key is built into the APK, where it could be extracted and its quota shared.
- The key is stored only on the TV in app-private storage, like provider passwords. The config API
  never returns it (`hasYoutubeKey` instead), it is never logged or put in error messages, and all
  YouTube API calls are made by the TV, so the key never reaches the phone.
- UI: Settings > YouTube > Advanced, "YouTube API key (optional)"; after saving, "Key saved" with
  Replace and Remove. Without a key, pasting an @handle shows how to add one or to paste the
  channel link instead. Errors in plain words: key not accepted, daily limit reached, handle not found.

Consequences: @handle support costs the caregiver a one-time Google Cloud setup; everything else in
the YouTube path works with no key. Until HTTPS exists (backlog), entering the key crosses the LAN
once in plain text, the same as provider passwords.

## ADR-015 Caregiver API that never returns secrets, with an optional PIN

Updated by ADR-033: from M3 the TV no longer shows the PIN (a one-time code replaces it), and from
M7 the PIN is required and cannot be removed.

Context: The redesigned caregiver page (docs/design/handoff) is served over plain HTTP on the home
network. IPTV stream addresses and M3U links embed the account password, and the old API returned
whole channel lists, so any device on the Wi-Fi could read them.

Decision:
- The page only ever sees views built in `config/ApiViews.kt`: lineup rows without stream addresses
  or headers (YouTube sources stay, they are not secret), subscriptions with `hasUrl`/`hasPassword`
  instead of the address or password, catalog items without addresses. New channels arrive only
  through add endpoints; `PUT /api/channels` takes ids, numbers and names, so the page cannot inject
  or read an address. A blank address or password on save keeps the stored one.
- Optional PIN (`config/PinAuth.kt`): 4 to 6 digits, 5 wrong tries lock sign-in for 5 minutes, random
  session tokens kept in memory (signed out when the TV restarts) and sent as `Authorization: Bearer`.
  With a PIN set every `/api/*` route except `GET /api/auth` and `POST /api/auth/login` needs a token.
  The gate (`config/PinGate.kt`) sits on the routing tree and judges the route Ktor matched, not the
  raw path: Ktor decodes each segment and skips empty ones before matching, so `/%61pi/erase` and
  `//api/erase` reach `/api/erase` and must meet the gate too (found in M1's review).
  The PIN shows on the TV's own settings overlay (MENU), so whoever is in the room can sign in.
- Error messages are plain words and never contain an address.

Consequences: The PIN guards against casual access only; without HTTPS (backlog) it crosses the LAN
in plain text, as do passwords entered once. The page stores the token in session storage and the
appearance choice in local storage; nothing else is kept in the browser.

## ADR-016 Cached catalogs and film or series channels

Context: Caregivers want to pick channels from categories without waiting for a 10,000-channel
download each time, and to offer films and series as numbered channels without a library to browse.

Decision:
- Each subscription's catalog (live, films, series) is cached on the TV (`data/CatalogRepository`,
  one JSON file per provider, written atomically) and refreshed by `CatalogService` once a day at
  `catalogRefreshTime` (default 21:00, catching up after the TV was off) and on demand. A failed
  refresh keeps the last good copy and is recorded in a 10-entry history. A good refresh gives lineup
  channels fresh addresses by the provider's stream id and flags channels the provider dropped
  ("missing"); channels that fail to play for 20 s are flagged "failed" until they play.
- Film and series channels (`SourceType.FILMS`/`SERIES`) store a `PlaylistSpec`, not addresses. The
  queue is rebuilt from the cached catalog (`PlaylistQueue`), shuffled with a stored seed, with
  caregiver-pinned first items and left-out items. `QueuePlayback` builds the film or episode
  address from the provider's credentials at play time, moves on when an item ends and saves the
  position every 15 s and on channel change, so a series resumes at the right episode.
- "Play on TV now" plays a lineup channel, or a preview that is not in the lineup (number 0, never
  stored as the last channel).

Consequences: Very large providers mean a large catalog file and a slow first download (watch this
on the Kogan, backlog item 0). Film and series channels need the Xtream API; plain M3U providers
offer live channels only.

## ADR-017 Subtitles and soundtrack per film or series channel

Context: Films and episodes from Xtream providers often carry several subtitle and audio tracks
(mostly in .mkv files). Caregivers want subtitles on without the viewer touching a menu.

Decision:
- Each film or series channel stores `PlaylistSpec.subtitles` (off, "any", or a language) and
  `PlaylistSpec.audio` (as it comes, or a language), set on the config page.
- When the file's tracks are known, `PlaybackEngine` applies the choice made by the pure
  `player/TrackPicker`: full subtitles beat forced ones, the file's default breaks ties, and language
  tags are normalised ("ara", "ar-SA" -> "ar"). A missing language means no subtitles, or the
  soundtrack the file comes with (caregiver's choice); the TV never guesses another language.
- Subtitles are drawn large (about 1.6 times the usual size, bold white on a dark box) unless the
  TV's own caption settings are on; the file's own fonts and colours are ignored.
- The page's "On the TV now" card says when the item on screen lacks the chosen language and which
  languages it has.

Consequences: Subtitles only appear when the file carries them; separate subtitle files offered by
some providers are not used yet (backlog). Live channels are unchanged.

## ADR-018 Film details and official ratings from the provider and TMDB

Context: Caregivers want posters, trailers, descriptions and family ratings for films and series,
and film channels that only play what suits the household (grandchildren visiting, for example).

Decision:
- Details come first from the provider's own Xtream details call (`get_vod_info`,
  `get_series_info`: poster, plot, cast, genre, year, score, YouTube trailer, often a TMDB id), which
  needs no key. With the household's optional free TMDB key, TMDB adds official ratings for every
  country, better posters, trailers and cast. The provider's TMDB id is used when present; otherwise
  the film is matched by its cleaned title and year (shown as "matched by title").
- The key is stored only on the TV (SecretsStore), never returned (`hasTmdbKey`). A read access
  token travels in the Authorization header; an older v3 key has to be a query parameter, which only
  goes from the TV to TMDB over HTTPS and is redacted from logs. The page shows TMDB's required credit.
- Rating country: chosen on the page (`ratingCountry`), defaulting to the TV's own region. Each
  country's rating scale comes from TMDB's certification lists, ordered mildest to strongest.
- Options for the whole TV: show the rating in the banner (`ratingOnBanner`), never play adult titles
  (`hideAdult`, on by default). Per film channel: highest rating (`maxRating`), lowest score
  (`minScore`), and whether films without a rating or score play (`skipUnrated`).
- `MetadataService` caches details per subscription for 30 days and checks every film of a
  rule-based film channel in the background, about two titles a second, so the provider is never
  flooded. Unchecked films never play on a channel with rules, so a family channel only shows what it
  has checked; the editor shows "Checking ratings: 340 of 1,172".

Consequences: Rating rules need a TMDB key. Older and foreign films often lack a rating in a given
country, hence the per-channel choice for them. Big film channels take minutes to check the first
time. TMDB is free for non-commercial use with attribution.

Update: Film channels can also keep to production years ("From" and "To", either open, with quick
choices such as "Before 2000"). A film's year comes from the catalog, then its details, then its
name ("Heat (1995)"); films of unknown year play unless the channel leaves them out, and then their
details are looked up for a year. Hand-picked films always play. The page's film and series search
takes the same years (`Years`).

## ADR-019 Moving within film and series channels with the remote

Context: Film and series channels played their queue with no way to skip, go back or pause. The
household's remote (Kogan, Google TV style) has a D-pad with OK, Back, Home, Live TV, a channel
rocker beside the volume buttons, and app buttons; no number or media keys. Left and Right were free.

Decision:
- On a film or series channel playing on Simple TV's screen: Right plays the next film or episode,
  Left goes back to the start of this one (or to the previous one within its first 10 seconds), and
  OK pauses with a large "Paused" card and carries on. Media keys do the same where a remote has them
  (`player/QueueKeys`, pure). Up/down and the channel rocker still change channel; live and YouTube
  channels are unchanged, and pending digits still take OK first.
- The banner shows the new title after a skip. A pause saves the position and survives the screen
  going to standby; changing channel ends it.
- The config page can do the same: Start of this one, Pause / Carry on and Next on the "On the TV
  now" card (`POST /api/nowplaying/control`), and "Play this now" on any film or episode in the
  editor's queue (`POST /api/channels/{id}/play-item`); the channel then carries on from there.

Consequences: A viewer can no longer wander through the D-pad's Left and Right on these channels,
which did nothing before. Nothing is shown that needs a cursor.

## ADR-020 TV guide: the provider's guide first, free XMLTV guides as a fallback

Context: Viewers and caregivers want to know what is on now and next on live channels. Research
(Nov 2026): Xtream panels offer a per-channel guide (`get_short_epg`, titles base64-encoded) and a
full `xmltv.php` that can list tens of thousands of channels; M3U playlists may name an XMLTV guide in
their header; free XMLTV guides exist for Australia (epgshare01, epg.pw, xmltv.net) and some Arabic
channels (epgshare01), all volunteer-run with no explicit permission for apps to fetch them.

Decision:
- Xtream channels: `get_short_epg` per lineup channel when tuned and in a gentle sweep every 10
  minutes (cached until the current programme ends or 30 minutes). Epoch timestamps only; base64
  decoded defensively. The huge `xmltv.php` is not used.
- XMLTV (a playlist's own guide link, the free guides chosen in TV settings, or a link the caregiver
  adds): downloaded at most twice a day, streamed through XmlPullParser (gzip detected by its magic
  bytes) and trimmed to the lineup's channels for the next 36 hours. Default free guide follows the
  TV's region (epgshare01 Australia for AU); the caregiver can change it.
- Matching: a manual choice first, then the provider's guide id (`epg_channel_id` / `tvg-id`), then
  tidied names (case, HD/4K, country prefixes, brackets, city names, aliases like Seven/7).
  The lineup's edit panel shows the match and lets the caregiver search the guide or turn it off.
- The TV banner shows Now (time span, title, progress bar) and Next; the page shows the same on the
  "On the TV now" card and a "Now:" line on each live channel.

Consequences: Guides have gaps and wrong ids; free guides can disappear or block, and none grants
redistribution rights, so they are a household-level fallback fetched sparingly. The preset guide
links could not be checked from the build sandbox and need confirming on the TV (backlog item 0).

Update (ADR-022 release): Xtream providers' whole guide (`xmltv.php`) is now a guide source of its
own, read like the other XMLTV guides and matched by the streams' `epg_channel_id`, for channels
whose short guide is empty. Channels loaded through the provider's playlist get their stream id
from the end of their address for the short guide.

Update (M6, Guide grid): My channels' entries keep this order in the Guide, as on their banner, and
read the XMLTV guide channel they match while the short guide has not come. A subscription's channel
outside My channels goes the other way: the XMLTV guides first (its provider's own guide, then the
free guides, the first with programmes), then `get_short_epg`. The short guide is asked only for rows
on the Guide's screen that the XMLTV guides leave empty, once focus has rested on the grid for 0.7 s,
one request at a time. Any move drops the wait and whatever answers after it. These answers are
kept in memory only.

One gate serves the lineup's sweep, tuning and the Guide:
- It makes one request per stream at a time.
- It keeps the last answer per stream while fresh, so a channel the Guide read is not asked again
  when tuned.
- After a failure, a stream waits before the Guide asks it again: 5 minutes, doubling up to an hour.
  Tuning and the sweep ask as before.

Answers are named by the server, account and stream (a 64-bit hash), and one that arrives after the
account changed is dropped. Why this order: browsing a category must not turn into a request per
channel, and the whole guide answers most rows in one read.

Update (M2, ADR-038): guides are kept in the cache database for every channel, from an hour ago to
24 hours ahead; a guide too big for the TV keeps only My channels' programmes.

## ADR-021 YouTube suggestions from subscriptions only

Context: The caregiver asked for YouTube suggestions based on watch history and the home page.
Google returns empty watch-history and watch-later lists to apps since 2016, offers no API for home
recommendations, retired "related videos" search in 2023, and scraping would break YouTube's terms
and this project's rule 6.

Decision:
- Suggestions come from the household's subscriptions, live ones first. The TV signs in with
  Google's device flow ("go to google.com/device and enter the code") using the household's own
  OAuth client of the type "TVs and Limited Input devices", scope `youtube.readonly`. The consent
  screen is set to "In production" so the sign-in does not expire weekly; Google shows an
  "unverified app" warning once.
- The refresh token, client secret and client id stay in SecretsStore; only the client id (shown
  on Google's own sign-in page) is returned. Credentials travel in POST bodies, never addresses.
- Subscriptions are refreshed daily; "live now" at most every 30 minutes for up to 100 channels,
  via each channel's uploads playlist and a batched `videos.list` (1 quota unit each), never
  `search.list`. Cached YouTube data is dropped after 30 days and on disconnect (token revoked).
- No watch-history import (declined by the caregiver).

Update: Home shows "Live now on YouTube": up to four subscriptions that are live, with Play on TV
(the lineup channel when it is in the lineup) and Add. Hidden when the TV isn't signed in or nothing
is live; the page asks at most once a minute, and the TV checks live state at most every 30 minutes.

Consequences: Suggestions only cover channels the household already follows. Whether every live
stream shows in its channel's uploads playlist is unconfirmed; check on real channels.

## ADR-022 A channel list on the TV, opened by the Live TV button

Context: The caregiver asked for a way to browse the channels on the TV for quick access. Rule 1
kept the viewer away from menus; typing numbers and channel up/down were the only ways to find a
channel, which is hard once a lineup has dozens of channels.

Decision:
- One channel list, the kind old TVs had: every lineup channel by number and name, in large text
  (48sp rows, 96sp number for the highlighted channel), with what is on it now and next from the
  TV guide. Up and Down move one channel and wrap; channel up/down and Left/Right move a page; OK
  watches; BACK closes; a digit closes it and starts typing a number. It closes by itself after
  30 seconds untouched. It is the only list the viewer can reach, and it has no settings in it.
- The blue "Live TV" button opens and closes it. Remotes send that button as KEYCODE_TV (170) or
  KEYCODE_GUIDE (172), so both do it by default. The home guard handles these buttons before HOME,
  so the list opens from YouTube or any other screen and brings Simple TV forward. HOME keeps its
  job and can never be given another.
- A lone 0 goes back to the previous channel (there is no channel 0); with no previous channel it
  lands on the first channel as before.
- On the config page's Remote buttons card the caregiver can give any spare button one job: open
  the channel list, previous channel, or nothing (blocked). Buttons with a fixed job (digits,
  arrows, OK, BACK, volume, power, Home, Menu, media keys) cannot take one (`ButtonRoles`).
- A clock shows beside the banner and in the list header, in the TV's 12- or 24-hour style.

Update: The Kogan remote's Live TV button sends KEYCODE_FEATURED_APP_1 (297), so that code opens
the list by default too. OK shows the banner again (opening the list with OK paused YouTube-app
channels, because OK reaches YouTube there).

Update: The list is laid out like a satellite receiver's. Channels on one side; on the other a
preview window, 16:9, with the highlighted channel's now and next under it. Resting on a live
channel for 0.8 s plays it in the window, using the one player: most IPTV accounts allow a single
stream, so a second player would cut the main picture off. The video view moves into the window
rather than being rebuilt. OK on a previewed channel carries on without tuning again; BACK puts the
channel that was on back (a film resumes where it stopped). YouTube, film and series channels show
their logo (Coil) and kind instead of a picture; the embedded YouTube player stops while the list
is open. Left untouched for a minute, the list closes, and when it rests on another live channel
that channel stays on, since the viewer has been watching it.
The video view is placed at the window's absolute screen position (left/top), never a start/end
offset: in Arabic the screen runs right to left and a mirrored offset put the picture over the list.

Update: At the caregiver's request, after seeing it on the TV, the list uses smaller type than rule
5b so that useful text fits: rows 40sp (about six channels), the highlighted channel's full name
scrolls; the window's guide shows the times at 24sp, the programme's name at 30sp on up to two lines,
next at 24sp and the description at 22sp in the room left. The banner keeps rule 5b's sizes.
Provider text is tidied (`TextClean`): HTML entities in names and guide titles are decoded, and guide
titles that are only a path or link ("home/1/1...") are dropped. The tuning screen shows the
channel's logo.

Consequences: Rule 1 now allows this one list besides the video and the banner. Which code the
Kogan remote's Live TV button sends is unconfirmed; the key log shows it. While a YouTube-app
channel is on, the list shows over Simple TV and YouTube reopens when it closes.

## ADR-023 YouTube playlist channels play in the embedded player

Context: The caregiver wants channels that play a public YouTube playlist. A playlist link used to
play only the video in it.

Decision:
- A playlist link (`watch?v=…&list=…`, `playlist?list=…`, or a playlist id) makes a YouTube channel
  that plays the list in order, then round again. The caregiver chooses to start at the linked
  video or the beginning, and in order or shuffled; the choices live in the stored link
  (`&shuffle=1`). Only real playlists (PL, UU, FL, albums); YouTube Mixes (`RD…`) stay single videos.
- Playlist channels always use YouTube's official IFrame Player API inside Simple TV, even when
  other YouTube channels open in the YouTube app. Only there can the TV move through the list and
  know what plays: Right/Left next or previous video (Left restarts in the first 10 s, as on series
  channels), OK pauses, and the video's title shows in the banner and the channel list.
- The page reports the playing video through a `SimpleTv` JavaScript bridge that only receives
  (index, video id, title, seconds, state). Where the channel stopped is kept per channel
  (`YouTubeProgress`) and the page resumes there, finding the video again if the list has changed.
- Videos whose owner blocks embedding are skipped. Playback is signed out: public playlists only,
  and YouTube may show ads. Rule 6 holds: no stream extraction, nothing but the official player.

Consequences: The household's YouTube account and Premium don't apply to playlist channels. The
WebView is now destroyed when the channel or the list replaces it, which also stops stray sound.

## ADR-024 Changes after two outside reviews

Context: Two independent reviews of the TV and the config page (November 2026) agreed on most
points. The household's remote has no number keys, no ★ and no media keys: channel up/down, the
arrows, OK, Back and the blue Live TV button are the viewer's whole remote.

Decision (TV):
- The channel list never changes channel by itself: left alone for a minute, or closed with Back,
  the channel that was on comes back; only OK keeps another. The preview starts after the
  highlight has rested 1.5 s. The list's guide is at 32sp (times, the programme on up to two lines,
  next); the description is gone; channel names stay at 40sp.
- "No signal" adds "Press channel up for another channel." Channel up/down steps over a channel
  that failed in the last 10 minutes (never when every other channel would be skipped); after 10
  minutes it gets another try.
- The banner stays 6 s. Film, series and playlist channels say once a day "Right: next · OK:
  pause"; after Right, "Skipped · Left goes back", and Left within 5 s brings back what was skipped,
  where it was. A film channel with nothing to play says "Checking the films…" (or that there is
  nothing yet) and looks again every minute.
- A clock in the top corner while watching, switchable on the page.
- YouTube's embedded-player rules forbid drawing over the player: on embedded YouTube channels the
  banner and the paused line get room beside the player instead (the player shrinks while they
  show), the settings card and the channel list stop the player, and the corner clock shows only
  with the banner. Playlist videos are skipped only for "can't play here" errors (removed,
  private, embedding off), never for ads; after five in a row, or any other error, the TV says
  "YouTube isn't playing. Press channel up for another channel."
- Holding Back for 5 seconds pauses the home guard for 15 minutes and opens Android's Wi-Fi
  settings, so the caregiver can fix the network without the page; the settings card says so.
  While the guard is paused the TV says "Simple TV is paused"; when the pause ends, or is resumed
  early, Simple TV comes back. The PIN on the settings card is 48sp.
- The daily catalog update defaults to 04:00, when nobody watches (existing choices are kept).

Decision (page):
- Words for a remote without number keys: the lineup is "what channel up and down move through";
  Remote buttons explains channel up/down, Live TV, holding Back, and giving a spare button
  "previous channel".
- "Play on TV" says what it replaces on the TV and asks first.
- Adding more than 10 channels at once asks first; categories whose names look adult get their own
  warning, since the adult filter only covers film channels.
- TV settings are grouped: Viewing (language, the clock switch and whether adult films are left
  out, how YouTube plays, home guard), This TV (address, PIN, remote buttons, page appearance) and a
  closed Advanced section (daily update, TV guide, YouTube key and account, film details and
  ratings, erase). The film editor's years, rating and score sit behind "Limit what plays".
- "Erase Simple TV" (Advanced, asked twice, behind the PIN) signs out of YouTube, deletes all of
  Simple TV's data on the box and restarts it as new.

Update: Moving channels on the Lineup page uses pointer events instead of the browser's
drag-and-drop, so it works with a finger as well as a mouse; near the window's top or bottom the
page scrolls (faster closer to the edge) and more channels are shown as it reaches the end. The
Lineup also has a card view (List / Cards, remembered per device): each channel's logo large, or
its initials, with number, name, type and what's on; cards can be dragged and edited too.

Update (25 November 2026): The corner clock has no box behind it. It stays over the picture all the
time, and at 48sp in a dark box it was too large on the Kogan and covered part of the picture. The
time is now drawn straight on the picture, with a dark edge around each digit and a soft shadow so
it reads over a bright scene; it hides only what its digits cover. The page chooses Off, Small
(32sp, the default) or Large (48sp) (`AppSettings.clockSize`). The clock keeps the corner opposite
the banner: top left when the TV language is Arabic, top right in English, so the two never
overlap. The clock in the channel list's header is unchanged (48sp, on the list's own background).

Not adopted: Back as "previous channel" (it stays close/cancel; previous channel goes on a spare
button the caregiver chooses), keeping channel up/down to live channels only (film channels stay
in the order, like film channels on a real TV), spoken channel names (later).

## ADR-025 Sorting films and series

Context: The caregiver wants film and series lists sortable by year, rating, name and other useful
measures.

Decision:
- The TV sorts (`CatalogSort`), so long lists sort as a whole before they are paged: name A to Z,
  newest or oldest year, highest score, official age rating (youngest audience first, on the
  household country's scale) and recently added. Titles without the value go last; ties go by name.
- The provider's own score ("rating", or "rating_5based" doubled) and the date it added each film
  ("added") or series ("last_modified") are now kept from the catalog. A score from TMDB, once a
  title is checked, wins over the provider's; so do a checked title's year and rating.
- The page's film and series lists (Add, and the film editor's search) have a Sort menu, remembered
  per kind on that device. A film channel's Order is A to Z, Newest first, Oldest first, Best score
  first, Recently added or Shuffled (`PlaylistSpec.sort`). Shuffled ignores the sort; hand-picked
  films keep the order they were picked in.

Consequences: Sorting by score or rating changes as the TV checks more films' details. Scores and
dates appear after the next catalog refresh.

## ADR-026 The product is called Telly

Context: The Telly design hand-off (docs/design/telly-handover) renames the product and gives it a
logo mark (a smiling TV with antennae), a favicon and an Android TV banner. Screens and behaviour are
unchanged from the first hand-off.

Decision:
- Everything a person reads says Telly: the TV app's name, its home-guard entry in Android's
  accessibility settings, the TV's own messages (English and Arabic, where the brand stays in Latin
  letters), and the config page (title, sidebar, first run, settings). The page's logo tile is the
  mark itself and its favicon is the gold tile mark. (Update: no letter icons anywhere. Channels without a logo show
  an icon for their kind, live, YouTube, films or series, instead of their initials.)
- The launcher icon is the mark as a vector drawable on gold, kept inside the adaptive icon's safe
  zone; the TV banner is the hand-off's 320x180 banner rendered to PNG (xhdpi and xxxhdpi) with the
  wordmark in Inter, until a final wordmark font is outlined.
- The package and code names stay `com.ielali.simpletv` (and the build's `simple-tv.apk`): a new
  package id would install a second app and lose the lineup and settings on the TV.
- The daily catalog update keeps its 04:00 default (ADR-024), not the hand-off's 21:00.

## ADR-027 Logos found for channels without one

Context: Many IPTV channels come without a logo, so the lineup, Home and the TV's channel card show
only a kind icon. A general web image search would be unreliable (wrong pictures, no licence, a
search API key, and scraping is ruled out), but two good sources already exist.

Decision:
- For a live channel without its own logo the TV looks, in order, at: the `<icon src>` the XMLTV
  guide gives the guide channel it is matched to (ADR-020); then iptv-org's public-domain channel
  database (https://github.com/iptv-org/api, `logos.json` and `channels.json`, CC0), by the
  channel's guide id and then by its tidied name. A name shared by several channels is settled by the
  TV's country (GB is UK there); if that doesn't settle it, nothing is chosen: no logo beats a wrong
  one. Adult and closed channels are left out, and PNG/JPEG logos are preferred because the TV
  can't draw SVG.
- The two iptv-org files are downloaded at most weekly, read as a stream, and kept as a small index
  (only channels that have a logo). Lineup and guide changes trigger a new look after 5 seconds.
- Found logos are kept apart from the channels (`files/logos/found.json`): the API returns them as
  `foundLogo`, never inside `logoUrl`, so saving the lineup never writes them in, and a logo the
  provider later sends wins. A found logo is kept while the sources can't be reached.
- The edit panel says when a logo was found automatically, with "Remove it"; a removed one stays
  off for that channel until "Find a logo again" (`PUT /api/channels/{id}/found-logo {off}`).

Consequences: Logos show up some minutes after the TV starts or the lineup changes, not at once.
Channels with uncommon or provider-specific names may stay without one. The pictures are loaded
from the guide's or iptv-org's hosts, as provider logos already are.

Update (more sources and a picker):
- Live channels nothing else knows are looked up on Wikidata: the whole name, then its brand (the
  name with words dropped from the end, never a generic word such as "Movies" alone), so "Netflix
  Documentary" gets Netflix's logo. Only an exact name whose description says TV channel, network,
  broadcaster, streaming or news counts; the logo is the item's P154 file on Wikimedia Commons
  (drawings as a 330 px PNG). At most 25 names per run; a miss is asked again after a week.
- YouTube channels get the channel's picture: from the household's subscriptions (no quota), else
  the YouTube Data API (`channels.list`, 50 per call; videos and playlists by their owner) with the
  API key or the signed-in account. Pictures are refreshed within 30 days (API policy).
- The edit panel says where a logo came from and has "Choose a logo": a search of iptv-org and
  Wikidata (and the channel's YouTube picture), or a pasted picture address. A chosen logo stays
  until changed. "Find one automatically" is offered whenever a channel has no automatic logo: it
  asks every source again for that channel at once (ignoring the week's wait for misses) and says
  whether one was found.
  (`GET /api/channels/{id}/logo-choices?q=`, `PUT /api/channels/{id}/found-logo {url}`.)

## ADR-028 Live channels keep a buffer: no live offset of our own, loading never pauses

Context: IPTV channels on the Kogan froze while playing. The dongle's own audio log
(`tools/tv-playback.py freezes`) for one evening on build 0.1.67 shows it. Of the four stays of 20 s
or more, two froze: four freezes of 3.6, 11, 12.8 and 17.1 s, 44.5 s frozen against 267 s played,
14% of the time. (Counting the sixteen shorter stays too, which are zapping, it is 11%; compare
builds with the same cut-off.) One channel played 25 s, froze 3.6 s, played 8 s, froze 11 s, played
9 s, froze 17 s.

What the streams look like (`tools/tv-playback.py probe`; 27 of that lineup's 30 channels, one
Xtream subscription): HLS, one quality, 10-second segments with one keyframe each, five segments in
the playlist (50 s), no hold-back or date tags, 1.7 to 2.9 Mbit/s. Every request goes through a
redirect and the servers are about 0.3 s away per round trip: the playlist takes 1.5 s, and a
segment usually 3 to 5 s but sometimes 12 s, slower than it plays. Wi-Fi was ruled out (0% loss,
8 ms to the router), and so was the guide call made on each channel change (it does not delay the
stream; `tools/tv-playback.py guide-call`).

Two settings of ours turned that line into freezes:
- `PlaybackEngine` asked to play 6 s behind live. ExoPlayer starts at the segment that contains that
  point, which is the newest one, so the player never held more than one segment. Whenever the next
  segment was published late, found late (the playlist is reread every 10 s) or downloaded slowly,
  the picture froze until it arrived. The 6 s is only a starting point: these playlists carry no
  hold-back and the engine set no speed range, so Media3 plays at exactly 1.0 and never moves towards
  or away from live by itself.
- The load control had a 3 s minimum and a 30 s maximum. ExoPlayer stops loading at the maximum and
  starts again only below the minimum, so with a full buffer it would wait until 3 s were left before
  fetching a segment that needs 3 to 12 s. On a live channel the buffer could only get that full
  after freezes had pushed playback some 30 s back; for films, and for live channels as soon as the
  first setting is put right, it would bite every time the buffer filled.

A second review read the first point differently: the engine also passed an explicit start position
of 0, an explicit position is used as written, so build 0.1.67 would have started 50 s back at the
oldest segment and the 6 s would never have applied. That holds for every explicit position except
0. Media3 creates the first period before it knows the stream, and when the stream arrives a
position of 0 is taken to mean "the default position" (`MaskingMediaSource`). To settle it the real
Media3 1.5.1 player was run on the JVM (Robolectric, renderers that discard their samples) against
a local playlist shaped like the provider's, five 10-second segments:

| Settings | Segments asked for first | Starts | Buffered after 6 s |
|---|---|---|---|
| 0.1.67: offset 6 s, start position 0, buffer 3 to 30 s | the newest only | 10 s behind the end | 5 s |
| This change: no offset, default position, buffer 30 s | third newest, then the two after | 30 s behind | 25 s |
| Offset 6 s kept, default position | the newest only | 10 s behind | 5 s |
| No offset, start position 0 | third newest, then the two after | 30 s behind | 25 s |
| Offset 6 s, start position 5 s | the oldest, then the three after | 45 s behind | 30 s, loading stopped |

So the offset was in effect, removing it is what gives the buffer, and the last row shows the load
control stopping at its maximum.

Decision:
- No live offset of our own. A live stream plays as far behind as it asks for (HLS hold-back, DASH
  presentation delay), or three segments behind when it does not say: HLS's rule (RFC 8216) and
  ExoPlayer's default. On this provider that is 30 s behind, with 20 to 30 s buffered.
- A live channel is started with `C.TIME_UNSET`, the stream's default position, instead of an
  explicit 0. Media3 already treated that 0 as the default (see the table), so this changes nothing
  on screen; it says what is meant and does not lean on a special case.
- Load control minimum equals maximum (30 s): loading carries on whenever there is room. The maximum
  stays at 30 s, so films use no more memory than before (the Kogan's heap limit is 256 MB).
- The picture still starts with 1 s buffered and resumes after a stall with 2 s.
- Off the screen, a live channel lets go of its stream. When the TV goes to standby or another app
  comes in front (`MainActivity.onStop`), `PlaybackEngine.onScreenGone` stops the player; back on
  screen, `onScreenBack` tunes the channel again from live, with the tuning card. A film or episode
  is paused and resumed as before and keeps its place. See the 0.1.89 run below for why.
- `PlaybackStats` (pure) times each channel's first picture and every freeze; the engine logs them
  under `SimpleTvPlayback` with the channel number and no address, so the next change to these
  numbers can be measured on the TV instead of guessed. "First picture" needs both the player ready
  (the tuning card, which covers the video, goes away) and a video frame drawn. With the screen on
  Media3 draws the frame first ("first frame" in the log) and is ready once the start buffer has
  filled. With the screen off, the app behind another one, or a channel with sound only, it gets
  ready without drawing anything; the log then says "ready, no frame drawn" and the stay's summary
  "no picture". Paused time does not count (a film paused by the viewer, or the moment between the
  screen going off and the channel letting go), a stay ends when the screen goes off, and a freeze
  shorter than a quarter of a second is ignored, as in the audio log's figures.

Consequences: Live channels run about 30 s behind the broadcast instead of about 10. The first
picture comes no later: either way it needs the redirect, the playlist and the start of one segment,
about 3.5 s on this provider. The player cannot hide a line that stays slower than the stream for
longer than its buffer; it then freezes once and carries on further behind, because playback speed
stays at 1.0 and nothing catches up. From 30 s behind in a 50 s playlist there are about 20 s of such
slack; past that the position falls out of the playlist and the engine's behind-live-window retry
puts it back at the default position.

Checked so far with a real-time model of ExoPlayer's rules (`tools/tv-playback.py model`: start
position, playlist rereads, one segment at a time, the load control), run from a laptop on the same
network, one minute per channel and setting. Its old settings start where the real player does (the
table above).

| Model run | Settings | Runs that froze | Freezes | Time frozen | Average buffer |
|---|---|---|---|---|---|
| Connections reused, six channels | old | 6 of 6 | 10 | 16% | 8 s |
| | new | 1 of 6 | 1 (2 s, right after the start) | 0.6% | 23 s |
| New connection per request, four channels | old | 4 of 4 | 6 | 12% | 8 s |
| | new | 1 of 4 | 2 (about 2 s each) | 2% | 14 s |

Whether the TV's HTTP stack reuses connections has not been measured, so the second run is the
cautious figure: the change still removes most freezes, with a thinner buffer. The first picture took
3.6 to 8.8 s under every setting. It is a model, not the player; the runs on the Kogan follow.

First run on the Kogan (build 0.1.88, 25 November, TV in standby, channels changed from a laptop):
four channels were ready after 7.5, 4.0, 3.3 and 3.0 s, and the one left on played 35 s without a
stall. No frame was drawn, as the decoder's own records confirm, because the screen was off. It
shows the streams load on the TV with the new settings; it is not yet the viewing check of item 0a.

Second run on the Kogan (build 0.1.89, 25 November, TV on from 08:46 to 09:05), from the playback
log: 15 channel changes over ten channels and 17 minutes of playing, one stay of 11 minutes.

| | Evening before, 0.1.67 | This run, 0.1.89 |
|---|---|---|
| Stays of 20 s or more in the TV's audio log | 4 | 5 |
| Played in them | 267 s | 900 s |
| Freezes | 4, of 3.6 to 17 s | 0 |
| Frozen share of the time | 14% | 0% |

The first frame was drawn after 2.0 to 3.3 s (middle value 2.8 s) and the picture was there after
2.5 to 3.9 s (middle value 3.0 s), over the 13 changes that gave a picture. The other two were the
same channel, which the provider refused both times (`ERROR_CODE_IO_BAD_HTTP_STATUS`, "No signal").
No channel froze right after it started. It is one morning and one long stay against one evening,
so the evening check of item 0a still stands.

The playback log shows one freeze that the audio log does not count, because a failure and its retry
are two stays there: 7.6 s on the channel that had been on through standby, 33 s after the screen
came on. That channel was tuned at 02:56 with the screen off and then only paused. The audio log
has its sound track living 5 h 50 min and playing 30 s: at 08:46 the player went on with the video
it had held since 02:56, drew its first frame 3.5 s later, ran out, failed with
`ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT` and froze until the retry put it back on live. The
real-player rig used for the table above shows the mechanism. Paused, the player rereads the
playlist all the while (twice in 12 s), and resumed after the stream has moved on it plays on from
its old position. Stopped, it asks for nothing, and tuned again it asks for the third newest
segment of the new playlist. Hence the last decision above. It costs a live channel about 3 s of
tuning card whenever Telly comes back to the screen, also after a short trip to another app, and
the TV no longer holds the provider's stream while nobody watches. Pausing through standby is older
than this branch; what the branch added is the size of the buffer that is replayed, 30 s where there
were 10 at most. The new behaviour has not yet run on the Kogan (item 0a).

Still open: when the first segment arrives slowly, the picture starts with its 1 s and can freeze
for a couple of seconds straight after (twice in seven model runs, never in the 13 starts on the
TV). A larger start threshold would trade that for a longer wait on every channel change; the 1 s
stays unless the evening check shows such freezes.

Not adopted: OkHttp or Cronet instead of the platform HTTP stack (no measured gain yet), MPEG-TS
instead of HLS (faster first picture, but a stream with nothing behind it). See backlog item 15.

## ADR-029 A preview player in the page's channel list: the TV relays, and the TV always wins

Context: The caregiver wants to see a channel from the page, without walking to the TV or taking it
over with Play on TV. Three things stand in the way. A stream's address holds the subscription's
username and password, and the page must never see one (ADR-015). Only Safari plays HLS by itself;
other browsers need a player library. And the household's main subscription reports one stream at a
time (`max_connections = 1`; the two M3U ones report nothing), so a second stream while the TV is
watching may stop the TV's picture.

Decision:
- The TV relays. `POST /api/preview` gives the page a random 128-bit token, never an address.
  `/preview/<token>/<name>` asks the TV for what is behind a made-up name: a playlist comes back
  with every address in it swapped for more made-up names (`HlsRewrite`; a tag that still holds an
  address is dropped), anything else is passed on byte for byte as it arrives. Redirects are
  followed on the TV, the channel's own User-Agent is used, and a failure never carries the
  provider's answer. The token is in the path because a video element cannot send the page's
  sign-in; only a signed-in page gets one, and it dies with the preview.
- One preview at a time (`PreviewSessions`). It ends when the page closes it, when its time is up
  (3 minutes at first; a setting since the update below), when the browser has asked for nothing
  for 30 s, when another preview starts, or when the TV needs it.
- The TV always wins (`PreviewRules`). No preview of the channel the TV's own player holds, nor of
  another channel of the same subscription when that allows fewer than two streams. With no limit
  known, the same server is taken as the same account; two subscriptions are two accounts; a channel
  added by its link goes by its server. What the TV "holds" is the channel on screen and the one in
  its channel list's preview window, while Telly is on the screen: in standby a live channel has let
  go (ADR-028). A running preview ends the moment the TV tunes into such a conflict
  (`ConfigServer` watches `TvController`), and the window says why.
- The player is hls.js 1.7.4 (Apache-2.0, licence beside it in the assets), bundled and served by
  the TV, loaded on the first preview. The full build: the light one leaves out HEVC and AC-3 in
  MPEG-TS, which providers use. A browser without Media Source Extensions (older iPhones) uses its
  own player. Its settings are the ones the TV's player ended up with (ADR-028): three segments
  behind live and no offset of our own, half a minute loaded and no more, 10 s kept behind. The
  relay uses the same 8 s timeouts. Sound plays when the browser allows it, else the preview is
  silent and a sound button says so.
- Nobody watching means no stream: closing the window, leaving the screen it was started on, hiding
  the page and the time limit all let go of it.
- YouTube channels use YouTube's own embedded player in the caregiver's browser (rule 6), with no
  relay. Film and series channels are not previewed: their files are often MKV, which browsers do not
  play, and Play on TV is there.
- On the page: an eye button on each live and YouTube channel in the lineup, list and cards. The
  window sits beside the list on a wide screen, like the TV's own channel list, in the bottom corner
  on a narrower one and above the tab bar on a phone; the list keeps room so no channel stays behind
  it.

Checked on 25 November 2026, on the development Mac, not on the TV:
- 33 new unit tests, among them the routes end to end on a real server engine with a provider on a
  local socket: the redirect, the rewritten playlist, a segment byte for byte, the refusals, the
  end reasons, and that nothing the page receives holds the address.
- The page's own preview code in headless Chrome 158, against the relay and a fake live provider
  rolling a real segment of the provider's (H.264 High 1080p25, AAC). It asked for seg2202, seg2203
  and seg2204 of a playlist 2200 to 2204, the same three the TV's player asks for (ADR-028). The
  picture was there within a second of asking. It held 20 to 30 s loaded, reread the playlist
  every 10 s and fetched one new segment each time. When the TV "tuned", the window said so
  within a second (the page asks every 5 s) and the provider was asked for nothing more. A preview
  was refused while the TV was on, and played again after. With sound on autoplay refused, it
  played silently.
- Screenshots of the real page at 1440, 1280, 1180, 900 and 390 px wide.

Consequences and what is not known:
- Not run on the TV yet (backlog 0b): the relay on Android with the real provider, an iPhone, and
  Safari's own player.
- How the provider counts streams is unknown. A preview that ended a moment before the TV tunes may
  still count for a few seconds; the TV's player would show the tuning card and try again.
- A previewed stream crosses the TV's Wi-Fi twice, in from the provider and out to the phone. On a
  weak network that could disturb what the TV is playing from another subscription.
- The app grows by about 0.6 MB (the library, before compression).

Not adopted: the browser fetching from the provider itself (it would need the address, and most
providers send no CORS headers), the light build of the library, and letting the caregiver override
the TV. A preview with no time limit was on this list at first; see the update.

Update (25 November 2026, after the first try on the Kogan, build 0.1.93): three changes the
caregiver asked for.
- **The time is a setting, and it counts from the first picture.** The 3 minutes started at the
  ask, so a channel that was slow to start had used part of them before it showed anything. Now
  `previewMinutes` in `AppSettings`, chosen under TV settings ("Preview on this page"): 5 minutes,
  15 minutes (the default), 1 hour, or no limit (0). The TV starts the clock when the first video
  has been passed to the browser (`PreviewSessions.pictureStarted`); until then the window counts
  the seconds of loading. The page takes the time left from the TV every 5 s, so the two agree.
- **No limit plays until the window is closed.** Everything else that ends a preview still does:
  the TV needing the subscription, the page out of sight, and a browser that has asked for nothing
  for 30 s. Two things had only been safe because every preview was short, and are fixed:
  - Made-up names: at most 600 are kept, and the oldest used to go first. After about 100 minutes
    of 10 s segments that would have been the playlist the player keeps reloading. Now the least
    recently used goes first, so a name still in use stays.
  - A browser that stops reading (a frozen tab, a dropped network) left the relay waiting on it
    with the provider's connection still open, and nothing looked at the time or at the 30 s
    unless a request came in. `ConfigServer` now sweeps every 5 s and after every change on the
    TV (`PreviewRoutes.sweep`, off the main thread): it ends a preview whose time or browser has
    gone and cuts the provider's connection of every ended preview, read or not.
- **A subscription's own list can be previewed before a channel is added.** The eye is on every
  live channel under Add channel, From my TV subscription. `POST /api/preview` takes
  `{providerId, itemId}`; the channel is built as adding it would build it
  (`ProviderImport.tryOut`: the same address and headers). The same rules apply, and a list entry
  that is the stream the TV is showing (the same address, or the same subscription and source id)
  counts as the TV's channel.
- A channel that is not HLS cannot play in a browser player. The relay now sees that on the first
  answer (video where a playlist should be), lets go at once and the window says so and points to
  Play on TV, instead of loading without end. On the Kogan's three subscriptions on that day,
  24,302 of 25,055 live entries (97%) have an address ending in `.m3u8`; the rest are DASH, RTMP
  and plain files.
- The playback log (`adb logcat -s SimpleTvPlayback`, ADR-028) gets `preview:` lines: the start
  with its limit, the first twelve timings of each preview (a playlist's time; a segment's size,
  time to first byte, time to pass on and rate) and an end forced by the TV. No address, host or
  name. They are there to find out how long a real channel takes through the relay, which is not
  measured yet.
- On a wide screen the window sits under the categories in a subscription's list, so the channels
  keep their width and every eye button stays in reach; while searching, and on narrower screens,
  it is where the lineup has it.

Checked for the update, on the development Mac, not on the TV: 15 more unit tests (the clock from
the first video, no limit, a name in use for 5,000 segments, a list entry, the TV's own channel in
a list, a channel that is not HLS, and a browser that reads nothing while the provider is cut off
by the sweep). The page's own code in headless Chrome 158 against the relay: a channel whose
segments each took 6 s to start showed "Loading" for 6 s and then counted its minute from 1:00
(the TV ended it 60 s after the first video, and the window said so 2 s later); with no limit it
played until the TV "tuned" and then said so; a
plain MPEG-TS channel was refused in words within a second and its connection was closed; leaving
the screen closed the window. Screenshots of the subscription's list at 1440, 1180, 900 and 390 px
and of the setting.

Still not known: how long the household's channels take to show a picture through the relay on
the Kogan, and everything else under backlog 0b.

Second update (25 November 2026): full screen, and marks on the channels that were previewed.
- **Full screen.** A button on the corner of the picture (and a double click on it) puts the whole
  preview window full screen: the picture fills the screen and the bar with the name, the time
  left, sound and close lies over its foot, fading after 3 s without the pointer moving. The whole
  window rather than the video alone, so the reasons a preview ends and Play again show there too.
  An iPhone lets only a video go full screen, so there the video opens in the phone's own player.
  YouTube's player keeps its own button.
- **Marks.** The caregiver goes down a subscription's list to see which channels are worth
  adding, and needs each one tried to say how it went. The TV judges, not the page, because only
  the TV sees the provider: `PreviewChecks` notes **worked** when the first video has been passed
  to the browser, **failed** when the provider refused or did not answer before any video came (a
  web page where the stream should be counts as that), and **unplayable** when the address is not
  http or what it gives is not HLS, which says nothing about whether the TV can play it. A later
  preview replaces the mark; a failure after a picture does not take "worked" back; a preview
  closed early or refused for the TV leaves none.
- Marks are kept by subscription and source id where a channel has them, so a channel tried in a
  subscription's list shows its mark in the lineup once added, and by channel id otherwise. They
  are in `files/preview_checks.json` (results and times only, no address or name; at most 2,000,
  the oldest going first) and survive a restart; Erase Telly deletes the file with the others.
  `GET /api/preview/checks` gives them to the page: by channel id for the lineup, by
  "subscription/item" for the lists. Each list shows the mark under the channel's name.
- One case the mark cannot tell: the stream arrives but the browser has no decoder for it (HEVC or
  MPEG-2 in most browsers). The TV notes "worked", which is true of the stream, and the window
  says the browser cannot show the picture and points to Play on TV.
- Not adopted: marks in the browser's own storage (they would not follow the caregiver from the
  laptop to the phone), and the page reporting the result (the TV already knows, and a page
  cannot tell a dead channel from a browser that cannot decode it).

Checked for the second update, on the development Mac: 10 more unit tests (the marks' store, and
through the routes: worked, failed then worked, a web page as failure, the two unplayable cases,
no mark for an early close, the lineup copy of a list entry). In headless Chrome the marks
appeared under the right channel in both lists within a second of each outcome. Headless Chrome
refuses the Fullscreen API, so the full-screen layout and the button were checked with a stand-in
that does what the browser does (sizes the element to the screen and names it as the full-screen
element): the picture filled 1440 by 900, the bar faded after 3 s and came back when the pointer
moved, and the button led in and out. Real full screen in a browser, and on a phone, is not
checked.

## ADR-030 Posters stand alone, and film details open in the page instead of over it

Context: The page wrote each title over its poster. Posters carry their own lettering, usually at the
foot, so the two fought and neither could be read. Details opened in a dialog that hid the list.

Decision:
- Nothing is written on a poster: name (two lines at most), rating badge, year, length and score sit
  below it. A year at the end of the provider's name is moved to that line, so it is said once. A poster that is missing or fails
  to load leaves a plain tile with the film icon. Posters load as they come near the screen.
- Details open in a panel across the grid, under the row of the chosen poster. The poster travels
  from the grid into the panel, the row opens, and the text follows over the backdrop. Another poster
  moves the same panel. Previous/Next buttons and the arrow keys go through the list; Esc closes
  (from the trailer, it goes back to the details). Keys typed in a search box or a field are left to it. "About this
  series" uses the same panel at the top of the series channel's screen, outside the form, which is
  drawn again on every change: a trailer keeps playing.
- The grid uses dense packing, so the panel follows its poster in the page (reading and tab order)
  and the browser finds the row, also after a resize. More posters are added after the ones shown
  instead of drawing the list again, so a trailer keeps playing.
- There is only ever one panel: a title chosen while it closes takes over the closing one.
- All of it is CSS and the Web Animations API, with no library. Reduced motion gets no movement.

Not adopted: a gradient behind the title (it hides the poster's own name and says it twice), a side
drawer (half the width on a tablet, a dialog again on a phone) and a page of its own (the
caregiver loses their place in the list).

## ADR-031 A trailer YouTube refuses on the page is offered on YouTube or on the TV

Context: "Watch the trailer here" sometimes showed YouTube's "This video is unavailable". Of 13 cached
trailers, 4 were refused in a page opened by an IP address, and all 13 played in the same page opened
as localhost. The refused ones also played from a page named `telly.local` (name mapped in the browser
for the test). Their owners do not allow embedding on a bare address, which is how caregivers open
the config page.
The player host (youtube.com or youtube-nocookie.com) and the `origin` parameter made no difference.

Decision: the page listens to the embedded player's messages (`enablejsapi=1`, no script from Google)
and on an error replaces the player with a sentence and two buttons, Watch on YouTube and Trailer on
the TV. The referrer policy is written on the frame, since the player gives error 153 without one.
Safari will not start a player inside another page with sound, whatever was pressed in the page. When
the player is still idle 2 s after it is ready, it is started without sound and the page shows Turn the sound on.

Not adopted: claiming another site as the page's origin, and a page on a public site that embeds the
trailer (the household's choices would leave the house). Opening the page by a name is ADR-032.

## ADR-032 The TV answers to telly.local

Context: YouTube refuses some trailers on a page opened by a bare IP address, and plays them on one
opened by a name (ADR-031). The address also changes when the router hands out a new one.

Decision: a small mDNS responder (`MdnsMessage`, `MdnsResponder`) answers questions about one name,
`telly.local`, with the TV's IPv4 address. It asks first and takes `telly-2.local` and so on when
another device has the name, up to `telly-5.local`; then it does without for ten minutes. Two TVs that
took one at the same moment settle it by address, and a device that keeps claiming it (more than five
times in a minute) gets it. When the address changes or the name is given up, a goodbye makes devices
drop the old one. A change is noticed within about 2 s and announced after 1.5 s of asking. The TV screen and QR code
keep the IP address, since not every device finds such names. The page mentions the name where it
helps, when a trailer is refused, and asks the TV for it then.

Consequences: the app holds a Wi-Fi multicast lock (the box is on mains power). It shares port 5353
with Android's own mDNS. A browser treats the name as another site, so the PIN is entered once there.

Not adopted: Android's `NsdManager` (it advertises services, under a host name it makes up) and JmDNS
(a library of service discovery for one address record).

Port 80, to drop `:8080` from the address, is not possible: Android refuses ports below 1024 to an
app without root (on the Kogan `ip_unprivileged_port_start` is 1024 and a bind as Telly's user got
"Permission denied"), and browsers do not look up a port from a name for http.

## ADR-033 Telly becomes a household IPTV player, with Simple mode per TV

Context: the engine behind the elderly viewer's TV already covers most of an IPTV player:
Xtream and M3U subscriptions, cached catalogs, the TV guide, films and series with resume, logos,
ratings and previews. Only the TV-side interface is missing. General IPTV players (TiviMate,
IPTV Smarters) are feature-rich and hard for a household to set up; none has a mode for someone who
needs a plain television. The question was whether to grow Telly into a full player without losing
what the current viewer relies on.

Decision:
- One app, two modes, chosen per TV. **Simple mode** is today's product and keeps its rules unchanged
  (CLAUDE.md, S1–S8). **Full mode** is a household player: a side rail (a tab row since ADR-036)
  with Live TV (start screen), Guide, Films, Series, Search and Settings, and full-screen playback
  with channel up/down, digits and an info banner. No per-person profiles at start; a profile picker would put a menu in front of the
  Simple-mode viewer.
- **My channels** is the lineup under a new name: the numbered list Simple mode plays, Full mode's
  first Live TV category, and what number keys tune in both modes. One list, edited from the TV or
  the web page.
- **Switching**: Simple to Full from the web page, or by holding MENU for 5 s (OK or MENU, 4 s, since ADR-039) and typing the PIN with
  the number keys (off when no PIN is set). Over a YouTube channel the guard swallows MENU today; it
  will notice a 5 s hold and pass it to Telly, while a short press there still does nothing. Full to
  Simple from Settings or the page, without the PIN: Simple mode only takes things away. Entering
  Simple mode turns the web server back on, since the page is how Simple mode is set up.
- **The TV stops showing the PIN.** ADR-015 printed it in the MENU overlay so whoever is in the room
  could sign in; a PIN anyone can read cannot guard leaving Simple mode or adult categories. Instead
  the page's "Forgot PIN?" makes the TV show a one-time sign-in code for 2 minutes. One secret,
  and the person in the room can still get in. Not adopted: a second, never-shown household code
  beside the page PIN (two secrets to explain and forget).
- **First run** on a new install: language, a subscription (typed on the TV or sent from a phone by
  QR code), My channels (can be skipped), "Who is this TV for?" which sets the mode, then a PIN in
  either mode. Existing installs skip it and open in Simple mode.
- **The web page stays on the home network and becomes optional.** Day-to-day setup works with the
  remote in Full mode; the page remains the tool for bulk editing, film-channel rules, guide matching,
  keys, export/import and the mode switch. From M7 the PIN is required in both modes, because the
  page holds provider passwords in either: it is set at first run, "Remove the PIN" (ADR-015)
  becomes "Change the PIN", and a TV updated without one keeps working while the page asks for one
  on its next visit (the viewer's screen does not change, S8). Full mode can turn the server off.
- **Audience**: sideloaded first, Google Play later, free and open source, with no content and no
  provider suggestions. The name Telly stays, pending a trademark check before Play.
- **Two build flavours**: `sideload` with the home guard, `play` without it. Google Play's
  accessibility policy is very unlikely to accept an accessibility service used as a kiosk, and the
  guard also needs a permission granted over adb. In the `play` build Simple mode relies on Telly
  being the home app, which is weaker; the household that needs the guard sideloads.
- **Release key**: a real keystore outside the repo, held in CI secrets, signing release builds. The
  committed debug key is public, so anyone could sign an "update" with it. Debug builds keep the
  shared debug key but take a `.debug` package suffix, so a laptop or CI debug build installs beside
  the TV's release app instead of over it, and no copy of the release key is needed on a laptop.
  `docs/DEPLOYMENT.md` changes with it.
- **Export and import.** Because the signature changes, the installed Kogan cannot update in place.
  An export file moves it once and serves as a backup. It holds everything that is not rebuilt
  from a provider: the lineup, subscriptions with their passwords, film channels, settings,
  playback progress (films, series, YouTube playlists), `secrets.json` (PIN, TMDB key, YouTube API
  key, YouTube OAuth client and refresh token) and `guide/overrides.json` (manual guide matches).
  Catalogs, guide listings and the logo index are caches and stay out. The file is encrypted with a
  passphrase typed at export, not the PIN: 4 to 6 digits is too weak for a file that can be copied.
  M1 records the file format in its own ADR.
- **Storage**: the plan is to move the catalog and the TV guide to SQLite (Room), since Full mode
  searches and pages 10,000+ channels. Whether reading the JSON catalog whole is too slow is not
  measured yet; backlog item 0 measures it on the Kogan and M2 waits for that number. The guide
  keeps every channel for the next 24 hours, replacing ADR-020's window of the lineup's channels
  for 36 hours; if a large guide is too much for the Kogan, it falls back to My channels plus the
  category being browsed. Small files (lineup, subscriptions, settings) stay JSON. Done in M2 (ADR-038), whose fallback is My channels only.
- **Parental**: adult categories are recognised by name and hidden by default in Full mode; the PIN
  shows them for the session, and the web page can hide or show any category. Film rating rules stay
  as they are. Simple mode plays only My channels, so it needs nothing new.
- **Scope**: Android TV and Google TV (widened to Apple TV and iPhone/iPad by ADR-035). Fire TV is a likely follow-up (same APK, guard unchecked
  there). YouTube stays a channel source through the official player in both modes; no YouTube
  browsing or search in Full mode. Catch-up is left out of the first release.
- **Order**: the open Kogan checks and playback fixes first (both modes share the engine), then
  M1–M8 in `docs/BACKLOG.md`. Every milestone is checked on the Kogan; a second device (a Chromecast
  with Google TV or a Google TV Streamer) and the Android TV emulator join before Play.

M1 (#4) settled the open points, approved with the plan:
- The release key was generated for the project (RSA 4096, 30 years) and lives only in the
  repository's Actions secrets; the owner keeps an offline copy. Losing it means every TV moves
  again by export and import.
- A debug build beside the release one serves its page on port 8081 as `telly-debug.local`, never
  starts at boot and never turns its guard on while the release app is installed.
- TVs installed before M1 run `com.ielali.simpletv` signed with the public debug key; a one-off
  `move` build of that package carries export, so they can move (docs/DEPLOYMENT.md).
- The export passphrase is 10 to 256 characters, typed twice, never stored; export needs a PIN.
- Import replaces every file the backup holds, after a summary and a confirmation; it does not
  merge. It is applied at Telly's next start, not in place (ADR-037).
- The `play` build's Simple mode gets nothing extra in M1: it relies on Telly being the home app.

M3 (#6) settled how the TV switches, approved with the plan:
- The mode is `mode` in settings.json, `SIMPLE` when absent, so every earlier install stays Simple
  (S8). A value Telly does not know reads as Simple rather than failing the file, which would reset
  every setting. New installs also open in Simple until M7's first run asks.
- The mode changes only through `PUT /api/mode` (and, from slice 2, the TV), never through the
  settings route, so the guard and the home screen always move with it (`ModeSwitcher`). The mode is
  saved first; a step that fails leaves the TV in the new mode and the next start puts it right
  (`reconcile`). To Full: the guard goes off, then Telly stops offering itself as a home screen. To
  Simple: the page's server comes on, the home offer returns, the guard goes back to the household's
  choice (kept while in Full), and Telly asks to come to the front.
- The home screen offer moved from `MainActivity` to the `HomeEntry` activity alias, which the switch
  turns off in Full mode. Only Telly's own component changes; the stock home is never touched (A5).
  On a box where someone had chosen Telly as the home app "Always", that choice pointed at
  `MainActivity` and Android asks once more after this update; Google TV devices, the Kogan included,
  never offered the choice, and their home stays Google's.
- Coming to the front from the background needs an exemption: the guard gives one in the sideload
  build. Without it (the play build, or the guard turned off) Android refuses, so the page says to
  press Home, which Simple mode then answers.
- In Full mode Telly does not start at boot (F5), and the channel does not play behind Full mode's
  screen.
- The TV never shows the PIN (A8). Holding MENU for 5 s (OK or MENU, 4 s, since ADR-039) opens the leave-PIN band (`LeaveSimple`),
  timed from the first key-down until key-up, so remotes that send repeats and remotes that do not
  both work; a remote whose long MENU press goes to the system cannot use it (checked on the
  Kogan). Tries on the TV count against the page's lock (`PinAuth.check`, one `PinAuth` for both).
  Over the YouTube app the guard watches the same hold and Telly comes forward with the band; while
  the band or a code is up, a YouTube-app channel waits, and goes back to the YouTube app after.
- "Forgot PIN?": `POST /api/auth/forgot`, open without a session, shows a 6-digit code on the TV for
  2 minutes; a second request while one shows keeps it, so the page cannot keep changing the TV's
  screen. The page signs in with it once (`{"code"}` on the login route), and wrong codes count as
  wrong PINs. BACK on the TV closes it early and it then stops working; a lock or a PIN change clears
  it. Signing in with it takes the page straight to choosing a new PIN.
- Simple mode's bands are 95% near-black rather than the board's 80%: over Telly's own channel
  cards (tuning, No signal) the card's text showed through. Full mode's code is the board's Forgot-PIN dialog: solid, Full mode's sizes, Done (OK or BACK).

Consequences: CLAUDE.md's product rules are split into All modes, Simple mode and Full mode. Old
rule 8 ("configuration happens off the TV") becomes A6, "configuration is possible off the TV".
On-screen keyboards are allowed in Full mode only, always with a QR code to type on a phone
instead. Every word stays translated and right-to-left in both modes; the huge text sizes are
Simple mode's only.

**The page's switch (M7, #10 Q6).** `AppSettings.pageServer`, on by default, is the household's
choice in Full mode, from the page (`PUT /api/page`, "Turn this page off?") or Settings on the TV. It
needs no PIN on the TV. Off stops the server and takes the `.local` name back with an mDNS goodbye
(`MdnsResponder.paused`); a start in Full mode with it off starts neither. Switching to Simple saves
the mode and `pageServer = true` in one write (`ModeRules.withMode`), and Simple mode refuses to turn
it off (`ModeRules.pageSwitch`, 409). While a restore waits the switch is refused either way: the
restore is followed and cancelled from the page, and puts the page back on itself. Starting and
stopping take one lock and stopping checks the settings again inside it, so a switch to Simple during
a stop always ends with the page running.

Not adopted:
- Two separate apps: two installs, two copies of the subscriptions, two update paths.
- A hosted configuration site with accounts: running costs, the household's IPTV passwords on a
  server, and network calls the project rules forbid. A caregiver in another city stays on the
  "Later" list (a hosted JSON config or Tailscale).
- Competing feature for feature with the established players.

## ADR-034 Full mode's screens use androidx.tv Material

Context: Simple mode's screens are video, a banner and one list, built with plain Compose. Full
mode has rails, rows of posters, a guide grid and settings, all driven by D-pad focus, which plain
Compose handles poorly on TV (focus restoration, scrolling to the focused item, focus indication).

Decision: Full mode's screens use `androidx.tv:tv-material` (cards, navigation drawer, immersive
list, focus indication). Simple mode's screens stay on plain Compose and Material3 so a library
change cannot touch them. The dependency is added in its own commit with M3.

Consequences: one more library to keep current. Leanback fragments and XML layouts stay out.

M3 added `tv-material` 1.0.1, not 1.1.0: 1.1.0 needs Compose 1.10, which would move every Compose
module, Simple mode's included, off the BOM's 1.7.6. Full mode's screens use its theme, `Text` and
`Icon`; focus is drawn from each screen's controller in `:shared` (ADR-035), not tv-material's focus
system, so the TV, tvOS and touch screens share one model of where focus is.

## ADR-035 Ready for Apple platforms: a shared Kotlin core

Context: Apple TV and iPhone/iPad apps will follow the Android TV app. About 5,300 lines of the
pure logic (`data/`, `youtube/`, the tuner, navigator and `TvController`) are already Android-free
and unit tested, but they lean on the JVM: `java.io.File` in 13 files, `HttpURLConnection`,
`java.time` in the guide, and `XmlPullParser` in `Guide.kt`. M2 is about to add a database and M3–M7
a lot of screen logic; building that straight into shared code costs less than moving it later.

Decision:
- **Platforms**: Apple TV first, iPhone and iPad second. Simple mode is for TVs only (Android TV and
  Apple TV); phones and tablets get Full mode. A1 now reads "On a TV, the remote is the input".
- **A Kotlin Multiplatform `:shared` module** holds the pure logic, built for Android, iOS and tvOS.
  It uses multiplatform libraries: the Ktor client (behind `TextFetcher`), `kotlinx-datetime`,
  `okio`, `kotlinx.serialization`, coroutines, and a multiplatform XML reader for the guide. M1b
  moves today's pure code there with no change in behaviour, before M2.
- **M2 uses Room's multiplatform version** with the bundled SQLite driver, in `:shared`. Room and
  `androidx.sqlite` publish tvOS and iOS builds (checked on Google's Maven, November 2026).
- **Screens only draw.** Each screen's state and input handling is a controller in `:shared` with
  two entry points: remote keys, as Telly's own key names (Android TV, Apple TV), and touch actions
  (iPhone, iPad). Compose on Android, SwiftUI on Apple.
- **SwiftUI for both Apple platforms.** Compose Multiplatform does not run on tvOS, and there is no
  Android phone app whose screens it would let us share. Swift reaches the shared core through SKIE
  (coroutines and flows as Swift async), added with the first Apple app.
- **The iPhone/iPad app** is a Full-mode player and a companion: "TVs at home" finds Telly TVs by
  Bonjour (as `telly.local` already answers mDNS), opens each one's existing setup page in the app,
  and sends Play on TV. No second setup interface.
- **CI**: a macOS job compiles `:shared` for the Apple targets and runs the common tests, so the
  core cannot drift back to JVM-only code.

Open questions, for the Apple TV spike (backlog "Later") and not blocking Android work:
- The player: AVPlayer plays HLS well but not raw MPEG-TS or MKV, which many providers and films
  use. VLCKit (LGPL, check the App Store terms) or mpv.
- Whether the setup page's server (Ktor) runs on tvOS, and the fact that it would only run while
  Telly is open.
- YouTube: tvOS has no WebView, so YouTube channels hand off to the YouTube app; iPhone can embed.
- Simple mode on Apple TV: Single App Mode on a supervised device in place of the home guard.
- Translations: a format Android and Apple both read, when the first Apple screen needs it.
- The App Store's stance on IPTV players.

Consequences: ADR-033's scope ("Android TV and Google TV") widens to these platforms; Android stays
first and nothing on it waits for Apple. New pure logic goes in `:shared` with no `java.*` or Android
imports (CLAUDE.md). Android phones and tablets become cheap later (the iPhone screens in Compose).

Not adopted: Compose Multiplatform for the iPhone (two Apple UI toolkits, since tvOS needs
SwiftUI); writing the Apple apps natively in Swift from scratch (the catalog, guide, subscription
and queue logic would be written and tested twice); a Simple mode for touch screens (a different
product, kept for later if ever).

Moving the code (M1b) settled how a JVM call is replaced without changing the TV:
- Where Android's own implementation decides the answer and a copy could drift, the shared code
  declares an `expect` and Android's `actual` keeps the old call (`java.net.URI` in `UriParts`, the
  `\p{L}\p{N}` regex in `lettersAndNumbers`). Apple gets a hand-written version tested against
  Android's answers. Android's own classes are the reference, not the desktop JDK's: Android's
  `URI` accepts host names the JDK's refuses.
- Where the answer is plain arithmetic or a standard encoding, one common stand-in in `Portable`
  replaces the call, with a parity test against the JVM.
- HTTP: on the TV, `HttpFetcher` is `HttpURLConnection` as before (`UrlConnectionTransport`), so
  its requests cannot change; Ktor on Android's engine re-implements that stack and differed in
  ways that mattered (credentials kept across a redirect to another server, repeated query keys
  regrouped, POST redirects, retries). Apple uses `KtorTransport` on the Darwin engine, which
  follows Android's rules: the caller's headers only, the query as written, same-protocol
  redirects up to 20 with Authorization dropped on leaving the server, POST 300 to 303 as a GET,
  bodies as UTF-8, every failure an IOException. `HttpFetcherParityTest` runs KtorTransport on
  Android's engine against the TV's fetcher on every build. Switching the TV to Ktor later is
  possible, behind a setting tried on the Kogan first. `TextFetcher` and `FormPoster` suspend:
  KtorTransport wrapped in `runBlocking` starved Ktor's Android engine at 64 callers on
  `Dispatchers.IO`, as it reads bodies on that pool too. On the TV, `UrlConnectionTransport` still
  runs its blocking calls on the caller's thread, which is an IO thread at every call site.
- XML: the guide reader takes `XmlPull`, an interface of exactly the six calls it makes on a pull
  parser. On the TV, `AndroidXmlPull` forwards them to Android's own `XmlPullParser`, so a guide
  is read with the same calls in the same order (`XmltvReaderTest` records both). A
  multiplatform XML library would have replaced Android's parser on the TV; Apple gets its own
  implementation when an Apple app reads guides. XMLTV times keep java.time's smart resolving
  (a day past the month's end moves back to the last day, 24:00 is the next midnight), checked
  against the old code.
- Numbers the code writes for itself (times, ids, log lines) use ASCII digits whatever the system
  locale. The refresh time used `"%02d"`, which wrote Arabic-Indic digits under an Arabic system
  locale and then failed to parse; it no longer does.
- Remote keys: shared code takes `RemoteKey`, Telly's name for a button (digits, arrows, OK, BACK,
  MENU, channel and page keys, media keys...). The app turns Android key codes into names in one
  place, `RemoteKeys`, called by `MainActivity` and the home guard; codes that act alike everywhere
  share a name (numpad digits are digits, ENTER is OK), and codes no shared logic reacts to have no
  name, so volume, mute and power still reach the system (A1). `RemoteKeysEquivalenceTest` runs every
  code from 0 to 320 through the old code-based logic, kept in the test, and the new path.
- Buttons with a job (the channel list, previous channel) stay Android key codes in settings.json,
  as the page chose them from keys pressed on the TV, so saved settings load unchanged (S8). The role
  check therefore takes the raw code beside the `RemoteKey` (`TvController.roleOf(code)`), rather
  than `RemoteKey` carrying its code: only the role check and the settings sanitiser read codes, and a
  key the caregiver picked that has no name (FEATURED_APP_1, BOOKMARK) still works. The sanitiser's
  table of protected codes moved to the shared core as `SavedKeyCodes`, a copy of the guard's
  `GuardKeys` that a test keeps equal; the guard keeps its own. An Apple TV will store its own codes
  the same way when it gets configurable buttons.
- The YouTube hand-off: `TvController` reports the apps it opened through `HandOffState`, which the
  app's `GuardState` implements, instead of writing the guard's object itself. Its `@Volatile`
  fields use `kotlin.concurrent.Volatile`. Its clock is a required parameter, and Android passes
  `System::currentTimeMillis` as before: kotlinx-datetime's `Clock.System` is `java.time` on Android,
  which API 24 and 25 lack while desugaring is off.
- The screen's order of decisions for a key (caregiver button, list, settings card, film or playlist
  keys, channel control) is `ScreenKeys.onKeyDown`, pure; `TvViewModel` performs its answer. A key
  with no name reaches `onRemoteKey`/`onListKey` as null and is treated as the old "any other code"
  was: an empty, open list closes on it.

## ADR-036 Full mode's design: a tab row, one focus look, video in its own window

Context: Claude Design answered the Full mode brief with three directions (a drawer with rails, pill
tabs with a hero, a numbered list with a preview) and then the full set of TV screens, the four
Simple-mode screens that change and the setup page's update. The handover is in
`docs/design/full-mode-handover`; it was reviewed against Apple's accessibility, colour, focus and
right-to-left guidance before it came in.

Decision:
- **Direction B, pill tabs and a hero.** Full mode's sections are a tab row along the top (Live TV,
  Guide, Films, Series, Search, then Settings as the last item), not ADR-033's side rail. It maps to
  a tvOS tab bar and an iPhone bottom tab bar (ADR-035).
- **Video plays in its own window** (384×216 dp on Home). No text, gradient or scrim over video
  anywhere; dialogs and the now-playing banner are solid. This also suits the slow dongle.
- **One focus look**: the focused item turns white with dark text and lifts 6%, blue buttons
  included; no rings. On tvOS the system focus effect replaces it.
- **Colour roles**: gold is "your place" (channel numbers, Resume, the next free number, the
  Guide's now line); blue is the main action only; slate (`#3C557A`) is "selected"; sky a live
  source, violet YouTube, mint "on now", red a wrong PIN or an offline source. Cards `#1F2C4A` on
  `#0B1220`. Tokens in `kotlin/theme/Tokens.kt`.
- **Text**: nothing under 16 sp, 18 sp in Arabic. Rows have minimum heights so font scale 1.3 works.
- **Long lists** page by 50; holding the D-pad accelerates, channel up/down pages, a Filter button
  narrows the open category by name. Provider prefixes ("AR |", "FHD") become chips.
- **A failing channel** shows the "No signal" banner and keeps retrying, never a dialog (A2);
  loading turns into it after 15 s.
- **PIN**: the pad shows six slots whatever the length, so the length is not given away. First run
  asks for it twice, with no skip. Hidden categories stay shown until Telly closes or the TV sleeps.
- **Simple mode** (M3): the MENU overlay keeps only the address and QR code; the leave-PIN band takes
  number keys only, does not say what it unlocks, and returns to the channel after 20 s without a
  key; the one-time code drains for 2 minutes; the first play after switching shows only the
  ordinary channel banner, held 8 s.
- Not adopted: direction A (drawer and rails: heavier on the dongle, a drawer is foreign to tvOS) and
  C (numbered list: fine for My channels, weak for films and series).

Consequences: the handover's open questions (its section 8: what BACK does on Home, whether number
keys tune from every screen, the one-time code and now-playing API, the guide's paging) are decided
in the milestone that builds each screen and recorded here.

Decided in M3 (#6):
- **BACK at the top level**: from a tab's content, BACK goes to the tab row; on any other tab it goes
  to Live TV; on Live TV's tab it leaves Telly for the TV's home, as an ordinary app does (F5).
  `ShellController` holds it.
- **Number keys** tune My channels from every Full mode screen except where typing happens (Search,
  the PIN pad, typing fields); the channel then plays full screen with the banner.
- **The one-time code and its API**: see ADR-033's M3 notes. "What is playing" reporting waits for M7.
- **TV mode on the TV**: Settings' TV mode opens the board's dialog on the current mode; Simple
  needs a second OK, and no PIN, since Simple mode only takes away (S6).
- **Live TV's screens** (slice 4, `LiveController`): Home's My channels row ends with a **Browse
  categories** card, the way to Sources and Categories (the boards draw no other). It opens Sources
  when there are two or more sources besides My channels (subscriptions, and YouTube when My
  channels holds YouTube channels), else the one source's categories directly. Sources lists My
  channels first, with its gold outline.
- **The video window** plays the channel Simple mode was on when Full mode opens, then the card the
  viewer rests on for 0.7 s, or OK at once. It plays only while Home is on screen: nothing plays
  unseen behind Sources, Categories or another tab. YouTube channels show their tile, not a preview.
  OK on a channel plays it full screen (slice 5).
- **Categories** keep the provider's order (the page sorts by size). Each subscription's list starts
  with My channels. Lists draw only the rows on screen (6 channels, 7 categories) and read the
  database 50 at a time, keeping four pages. A held arrow moves 1 row, then 3 after 8 repeats, then
  10 after 24; channel and page up/down move a screenful. Focus and the open category are kept per
  source for the session.
- **Filter** opens a field for the system keyboard (F1; its QR code comes with M7's typing screens)
  and applies when the keyboard's Done (or BACK, keeping what was typed) is pressed, not on every
  letter, to spare the dongle. It narrows the open category; BACK clears it before leaving. In a
  subscription's categories it matches the category's name too, as the page's search does, so
  typing the category's own name keeps every channel; My channels and YouTube match names only.
- **Names** lose their tags for display: a short capitalised tag before `|`, `:` or `-` (or in
  bars or brackets) and quality words anywhere (`ChannelName`) become chips, at most three.
- **Full screen** (slice 5, `PlaybackController`, `FullPlayer`): OK on a channel plays it edge to
  edge with Simple mode's engine. Up and down (and channel up/down) move through the list it was
  opened from, wrapping: the category with its filter, or My channels for Home's cards and numbers.
  BACK cancels typed numbers first, then returns to the channel's row (the list scrolled to the
  channel now playing), or to its card on Home. The now-playing banner (board Playing) shows for
  5 s on each new picture and again on OK or INFO; it is a solid panel, as ADR-036 asks over video.
  Until the picture comes a Loading card says the channel's name; after 15 s without one, or at
  once on an error (also once the picture has played), the No-signal banner shows while the engine
  keeps retrying (A2), and the picture coming back clears it. Number keys use Simple mode's tuner and
  rule (the number, else the next one up, else the first) and, from any tab or the TV mode dialog,
  switch to Live TV and play full screen; only the filter's typing keeps them. Full screen takes
  every key wherever focus was when it opened, so BACK always closes it rather than leaving Telly.
  The place BACK returns to moves only when the next channel has been read and shown.
- **Film, series and YouTube channels** do not play in Full mode yet: full screen shows their tile
  and says they play in Simple mode for now, and up/down still move on. Their players come with M5
  (films and series) and later (YouTube).
- **Left, right and MENU** do nothing in full screen for now; they are kept for the boards'
  Mini-list (the channel list over the video) and Options.
- **Hidden categories** (F4) are M4: until then Live TV hides nothing and does not show "Some
  categories are hidden". The hero's Watch and Add buttons come with M4.

Decided in M4 (#7):
- **My channels on the TV** (`MineEditor`): MENU on a channel opens the board's options. A
  subscription's channel offers Watch and Add ("Becomes channel N", focus on Add); one in My channels
  offers Watch, Move ("Now channel N", focus on Move) and Remove; a subscription's channel already
  in My channels offers Watch and Remove with no number, focus on Watch. The next free number is the
  highest plus one, as on the page; gaps are not refilled (plan Q1), and Add is left out past 9999.
  Move lifts the row: numbers stay in their slots and the rows passed shift (Q2), and only that one
  move is saved, so a page edit made meanwhile survives. Number keys close the options or the move
  (dropping it) and tune; a number typed just before MENU is dropped. Not built yet (Q3): "Open in
  guide" (M6), "Hide from this category" for one channel (Later), MENU over full screen (Later).
- **Home's hero** gets the Watch button, and Add while a subscription's channel plays from Browse;
  UP from My channels reaches these buttons, then the tab row.
- **A YouTube link in a playlist** is added as a YouTube channel (A4), from the TV and the page.
- **Adult names** (Q4, `AdultNames`, one rule for the TV and the page): adult(s), xxx, porn,
  erotic, for adults, 18+ and +18, Arabic للكبار, كبار فقط and ١٨+. Letters or digits against a
  word or an age do not count ("Sussex", "News 118+", "Movies 2018+" stay shown; "18+HD" hides).
- **The page's choices** override the rule both ways, per subscription, type and category, in
  `settings.json` as `categoryChoices` (so the backup carries them), written only by
  `PUT /api/catalog/{pid}/visibility`. Live TV says "Some categories are hidden" in Sources' and
  Categories' footer, never naming them. A subscription's channel from a category just hidden stops
  and cannot be played or added; My channels' entries carry on (Q6).
- **The PIN on the TV** (`PinPad`, Settings' Hidden categories row): six slots; focus on 5, back on
  5 after a wrong PIN, on Forgot PIN? while locked. Tries go through the page's `PinAuth`, so the
  5 tries and the 5-minute lock are shared. While the pad is open number keys type and tune nothing,
  keys Telly has no name for (volume, mute, power) still reach the TV (A1), and typing waits while a
  try is checked. The reveal ends when Telly closes, the screen turns off, Simple mode starts, or the
  PIN is changed or removed on the page; OK on the row hides them again without the PIN. With no PIN
  set (Q5) hidden stays hidden and the TV says to set one on the page. Forgot PIN? (Q7) shows the
  page's address and QR code with "Choose Forgot PIN on the web page".
- **Search** (`SearchController`, `SearchFilter`): names of live channels, films and series in every
  subscription, never category names (Q8). Names that start with the first word come first, then by
  name. Matching is folded (ADR-038, version 3), so a name can be found with the grid's letters.
  It searches 400 ms after the last key, from two letters, 50 rows a page, and reads no page while
  new words wait. Five rows show at once. The grids: English, Arabic (first when the TV is in
  Arabic) and digits, which read left to right in Arabic too. A row stops at its ends rather than
  wrapping: RIGHT past a row's end (LEFT past the digits' start in Arabic) goes to the results, so
  wrapping would give that key two jobs. Every filter shows its count once a search is done. Hidden
  categories are left out of results and counts; a show or hide takes the rows off at once, and
  each search reads the hidden categories again after its query and retries if a refresh changed
  them. OK on a live result plays it full screen; up and down move through the live results, and
  BACK returns to Search on the channel watched. Films and series say they open in a later update
  (until M5). Number keys type in Search, also with focus on its tab. Grid keys, filters and
  results take touch and TalkBack's activate.

Decided in M5 (#8):
- **Several subscriptions with films** (Q1): one at a time. With two or more, a row of chips above
  the rows picks one, starting on the one used last; Continue watching covers all of them.
- **The hero** (Q2): title, year, length and, when stopped, the Resume pill. Genre and a picture only
  when the film's details are already on the TV: resting on a poster asks the provider for nothing.
- **The film player's keys** (Q3, no board): OK pauses and carries on, as do the remote's play,
  pause and play/pause keys; fast-forward and rewind skip like RIGHT and LEFT. RIGHT skips 10 s forward and
  LEFT 10 s back, in Arabic too (a playback bar is not mirrored); held, the skip grows to 30 s, then
  2 minutes, and the picture jumps once, half a second after the last press. UP, DOWN and INFO show
  the solid banner; BACK returns to the details. Number keys tune My channels (F3).
- **Resume** (Q4): a place is kept from 30 s in. At 95% a film counts as watched and leaves Continue
  watching. The row shows the 20 most recent the TV may show: one now in a hidden category, gone
  from its catalog or locked as adult gives its seat to an older one. `watch_progress.json` keeps 500, travels in the backup
  (ADR-037) and forgets a removed subscription's entries.
- **After an episode** (Q5): a solid "Next: S2 E4" banner for 10 s, then it plays; OK plays it at
  once, BACK returns to the series. Off the screen it waits for OK. After the last episode the
  player returns to the series.
- **Subtitles and soundtrack** (Q6): one household choice for Full mode's films and series,
  `filmSubtitles` and `filmAudio` in `settings.json`, set on the page or with MENU (or a long OK)
  while one plays. The panel is solid, on the end side of the playing picture, and lists only what
  the file carries; OK chooses and it stays open for the other choice. A film without that language
  shows none, or plays its own sound. Film channels keep their own choice. Full screen shows
  subtitles at ADR-017's size for films, episodes and film channels; live channels and Live TV's
  window do not.
- **Trailer** (Q7): left out until YouTube plays in Full mode; a Later item holds it.
- **Titles TMDB marks adult** (Q8): with "Never play adult titles" on, such a title is treated as
  hidden: no Play until the PIN shows hidden categories, and one open locks when the mark arrives.
- **Film and series channels** (Q9): full screen plays their queue with ADR-019's keys and the same
  place as Simple mode; Home's window shows their tile, so resting on a card never moves the place.
- **A category list the provider fails to send** (slice 6, F4): titles saved under made-up names
  ("Category 9") would show a category the TV hides by its name. With a catalog saved, a failed live
  category list fails the refresh, so the saved catalog stays; a failed film or series list keeps
  that kind as saved, under its last good names. With nothing saved the made-up names stay. An
  error answer, a timeout or a body that is not a list fails; an empty list is an answer, and an empty
  title list with a failed category list keeps that kind too. A refresh that fails on the live list still
  repairs My channels' addresses from the channels that loaded (S8).

Decided in M6 (#9):
- **Window and paging** (Q1, §8): 2.5 hours drawn in 30-minute columns, from the half hour before the
  one now falls in (20:41 shows 20:00 to 22:30). RIGHT past the last cell moves the window an hour
  later, as far as the guide reaches (a day after its last good read); LEFT never goes before that
  start. Unpaged, the window moves on by itself on the half hour. UP and DOWN keep the focused time,
  not the cell's index; held arrows speed up as in Categories; channel up and down move five rows.
- **Category switcher** (Q2, not drawn): a pill at the start of the time row names the list shown.
  UP from the top row reaches it, OK opens a solid "Show in the guide" list: My channels, then each
  subscription's live categories in the provider's order with the subscription's name beside them.
  Six rows show; hidden categories and YouTube are left out. The choice lasts the session.
- **OK on a later programme** (Q3): plays the channel, so OK is never dead; the hint then reads
  "Watch channel".
- **Rows with no guide** (Q4): one "No guide data" cell across the window, which OK still plays.
- **Sources** (Q5, ADR-020): My channels' entries read what their banner reads. A subscription's own
  channel reads its provider's XMLTV guide, then the free guides, then, for rows on screen that
  those leave empty, the provider's short guide once focus rests 0.7 s. Over a guide kept for My
  channels only, a subscription's category notes that its rows may be empty.
- **BACK** (Q6): closes the category list, or cancels typed digits, first; then ADR-036's rule
  (content to the tab row, then Live TV). The hint names what BACK does.
- **Open in guide** (Q7): in Channel options from Live TV only. It opens the Guide on the list the
  channel came from, on that channel's programme now; a filtered list opens the whole category, and
  YouTube opens My channels. A category hidden meanwhile opens My channels and is never named.
- **Playing from the Guide** (Q8): full screen with the banner; up and down move through the Guide's
  list; BACK returns to the Guide on the channel then playing. A number typed in the Guide, or in its
  playback, goes to Live TV as from any tab.
- **Hiding** (F4): the page hiding a category, the PIN's reveal ending, or a catalog refresh blanks a
  subscription's category at once. Its name stays off the pill until the TV has checked that the
  category is still shown, then the Guide reads it again or goes back to My channels. Options or
  full screen on a channel now hidden close; Watch checks the channel first. My channels carry on.

Decided in M7 (#10):
- **First run** (boards Run-language to Run-pin2, `FirstRunController`): language, the subscription,
  its download, Run-pick, "Who is this TV for?", then the PIN twice with no skip. Steps the phone
  does are skipped, on the way in and while the TV waits on them (a subscription, its channels,
  channels picked, YouTube channels only, the PIN). Each step is saved (`firstRunStep`,
  `firstRunMode`, which the page cannot write and a restore clears), so a restart resumes where
  the viewer was; BACK from the PIN forgets the mode chosen. The mode switches only once the PIN is
  saved (Q8); a final save that fails says so on Who and OK tries again. Nothing plays behind
  first run, and nothing typed there reaches the key log, the guard's included.
- **Run-pick** (Q4): **a change from the board**, which draws one list. Two columns, the first
  subscription's groups with categories and their channels, paged by 50; OK picks and numbers in
  pick order, OK again takes one out (found by what it is, never by number). Done and Skip for now
  sit on the end side, one arrow from any channel, so a remote without channel keys reaches them.
- **Download** (Q10): the subscription's name and a spinner; no count, since the loader reports none.
- **Typing on the TV** (F1, Q5): **changes F1.** Fields the system keyboard types into (Live TV's
  Filter, Add subscription) show a QR code with a single-use token that opens the page at that
  form; Search keeps its key grid without one. Passwords and credentialed addresses are never
  sent back to the phone. Without a network address, or with the page off, the QR gives way to a
  note saying why.
- **Settings** (board Settings, `SettingsController`): Subscriptions, Language, TV mode, PIN, Setup
  page, Hidden categories, About. OK or the arrow toward the end side goes into a section's list;
  it opens again on its first section. Subscriptions shows three, counts the rest, and keeps its
  QR code beside them. Relative times are in the TV's language.
- **The setup page off** (Q6): on the TV, off after the board's confirm (Keep on focused) or on at
  once, no PIN; refused while a restore waits, and kept on in Simple mode. While it is off, QR codes
  and Forgot PIN's address give way to "The setup page is off".
- **PIN on the TV** (Q7): the current PIN, then the new one twice, on the six-slot pad, under the
  lock the page's PIN changes take; tries count against the page's lock.
- **"What is playing" on the page** (Q9): not in M7; a backlog item.

Decided in M7b (#61):
- **Provider numbers** (F3): Xtream's `num` and an M3U file's `tvg-chno` (whole numbers only) are
  kept in the catalog (schema 4) and shown in muted text on Categories rows, Search's live results,
  Guide rows, Home's hero and the full-screen banner; gold stays for My channels. A channel in My
  channels shows its own number there. Number keys tune My channels only.
- **Schema 4** also keeps a category the provider lists with no channels, in the provider's order.
  No extra refresh: the start-up refill (90 s after start) brings the catalogs back, then reads the
  guide; a film or series list that fails then with none saved is tried again every 10 minutes,
  3 times, so a Simple-mode film channel does not wait for the daily refresh (S8).
- **Why a refresh failed** (Q3): *ended* only on the provider's word (Expired, Banned, Disabled)
  or a past expiry date, which wins over `auth: 0`; it holds through outages until a refresh shows
  the account in use. *Refused* (wrong password) and *unreachable* both show the Sources-offline
  bar with their own sentence and Try again; refused points to the setup page, since the TV cannot
  edit a subscription. A lone subscription shows the bar on its Categories screen.
- **State-expired** sits behind Browse categories (Home and My channels still play) and on the
  subscription's chip in Films and Series; films and episodes of an ended subscription do not play,
  from Search either. **State-empty** (Q4) is drawn in the channels column, only for a category with
  no channels, and names the next scheduled update (default 04:00); there is no "off" setting.
- **Over full screen** (Q1, Q2): the arrow toward the start side (LEFT in English, RIGHT in Arabic)
  opens the channel list on live and single-video YouTube channels; film, series and YouTube
  playlist channels keep their arrows and OK (ADR-019, ADR-023) and reach it through Options →
  Channel list. OK keeps the banner. MENU or a long OK opens Channel options without Watch: Add or
  Move, Open in guide (from Live TV only), Channel list, Remove. The same route serves full screen
  opened from Live TV, the Guide and Search. A hidden or emptied category closes the list unnamed.
- **YouTube in Full mode** (Q7): its own player session (the official IFrame player), not Simple
  mode's, so Simple mode is untouched. Every page has a deadline, then No signal and retries (A2).
  Anything over full screen (Options, Move, PIN pad, sign-in code, TV mode, a typed form) removes
  the player rather than covering it; the banner and digits get their own rows. With the YouTube
  app setting, each tune hands off once to one of the two official apps, never a browser; OK opens
  it again, BACK does not; with no app installed, OK plays it in Telly. Home's window keeps the tile.
  Playlist arrows are not mirrored in Arabic (RIGHT is next), as on the film player.
- **Trailer** (M5 Q7): from TMDB or the provider's `youtube_trailer`, after Resume or Play. It plays
  full screen in the same kind of session and writes no progress; refused or not ready within 20 s
  shows Watch on YouTube (the official app only). While adult titles are not played, Trailer waits
  for TMDB's answer, and a title that locks closes the trailer before any hand-off.

M7c (#82) split the setup page's TV settings into sections, after the December 2026 `Settings-*`
boards. The page only; no API change.
- **Five sections, not four**: On the TV, Locks and remote, Updates and backup, This page, and
  **Advanced** (the TV guide, YouTube connections, film details and ratings, erase), which the
  boards leave out. "More for this TV" is gone: Mode, Categories, Back up and restore and This
  setup page are summary cards with a button inside their sections.
- **Routes**: `#/settings/{tv,locks,updates,page,advanced}`. `#/settings/page` is now the This page
  section, so the on/off switch moved to `#/settings/setup`; an old bookmark lands on the section,
  whose Manage this page opens the switch. Bare `#/settings` is the section list on a phone and On
  the TV wider, and the address is never rewritten when the window grows.
- **Back links go to the parent section** in a crumb above the title: Mode and Categories to On the
  TV, Backup to Updates and backup, the switch to This page. Only a phone section's "TV settings"
  goes to bare `#/settings`. Other screens have no crumb.
- **Statuses come from the TV**, not the boards' samples: Locks names the guard only after a
  successful guard answer on a build that has one, in the pill's words; Updates shows the saved
  update time and the last backup (short month only in the laptop list), or the restore's state.
- **Crossing 820 or 1100 px** lays the section out again from what the page already holds: no
  fetch, no new address, nothing on Mode, Backup or the switch (a passphrase may be mid-typing).
  This repaint, the late one after the guard and the guide's and YouTube's late answers keep the
  focused control, its caret, sections opened or closed by hand and anything typed but not saved;
  a save repaints only if the household is still on the screen where it was made.
- **An unknown guard is neither drawn nor described**: a failed guard request keeps what the TV said
  before, and with no answer at all there is no Home guard card and no "hold Back" line, so the
  play build never advertises a guard (S7). The guide and YouTube cards are fetched, and YouTube's
  sign-in polled, only while Advanced is open.
- The tablet tabs scroll sideways if the five labels do not fit; at 820 px they fit.

Sizes are drawn, not yet seen on a TV:
each screen is checked at 1080p on the Kogan. The Arabic strings are a draft.

## ADR-037 Backup file format

Context: M1 changes Telly's signing key, so the Kogan cannot update in place; ADR-033's export file
moves it once and then serves as a backup. The file holds provider passwords and `secrets.json`, so
it must be encrypted (A8: secrets only leave the TV sealed), and it must stay readable by later
versions of Telly. The page's PIN (4 to 6 digits) is far too weak to protect a file that can be
copied and attacked offline, so the file is sealed with a passphrase typed at export.

Decision:
- **Contents**, by name relative to the app's files directory (`Backup.FILES`): `channels.json`,
  `providers.json`, `settings.json`, `queue_progress.json`, `watch_progress.json` (from M5: where
  films stopped in Full mode; cleaned by `WatchProgress.clean` on import, counted in the page's
  summary), `youtube_playlists.json`, `secrets.json`, `guide/overrides.json`. Caches stay out: catalogs, guide listings, logos,
  `youtube_account.json`, `preview_checks.json`, the guard's screen reference
  (`youtube_picker.json`, re-learned on the TV). A file the TV does not have is left out of the manifest; on import it
  is absent, not emptied. Names a reader does not know (from a newer Telly) are ignored, and only
  names in its own list are ever returned, so a manifest cannot name a path outside them.
- **Layout**, byte for byte:

  | Offset | Bytes | Value |
  |---|---|---|
  | 0 | 8 | `TELLYBAK` (ASCII) |
  | 8 | 1 | format version, 1 |
  | 9 | 1 | key derivation, 1 = PBKDF2-HMAC-SHA256 |
  | 10 | 4 | iteration count, big-endian, 600,000 |
  | 14 | 1 | salt length: exactly 16 in format 1 |
  | 15 | 16 | salt, random |
  | 31 | 12 | AES-GCM nonce, random |
  | 43 | rest | AES-256-GCM ciphertext with the 16-byte tag appended |

  Format 1's header is always 43 bytes. Bytes 0 to 42 are GCM's additional authenticated data, so a changed version or
  iteration count fails like any other changed byte. The key is 32 bytes of PBKDF2 over the
  passphrase's UTF-8 bytes (no trimming, no Unicode normalisation) and the salt; a passphrase
  over 64 UTF-8 bytes is first replaced by its SHA-256, exactly as HMAC itself would (RFC 2104), so
  the result is standard PBKDF2 but Android 7's `Mac` does not rehash the key every round. The plaintext is a
  UTF-8 JSON manifest: `{"format":1,"appVersion":"…","createdAt":<epoch millis>,"files":{"channels.json":"<base64>",…}}`,
  standard Base64 with padding, files in `Backup.FILES` order.
- **Size**: a backup is at most 16 MiB (`Backup.MAX_FILE_BYTES`). Real ones are far smaller: a
  lineup entry is a few hundred bytes of JSON, so even 5,000 channels and every other file come to
  a few MB after Base64's third. `open` refuses a larger input before reading anything else, and
  `seal` refuses to write one; slice 4 caps the upload with the same constant before buffering it,
  so the 1 GB dongle never holds a huge body.
- **Reading**: no `TELLYBAK` is "not a Telly backup"; a version above the reader's is "made by a
  newer Telly"; an iteration count outside 100,000 to 2,000,000 (a little over three times today's
  600,000), an unknown key derivation, a salt that is not 16 bytes, a cut header, or a passphrase
  that seal would have refused (too long, or malformed) are refused before any key is derived (a
  doctored count cannot stall the TV); a failed tag is "wrong passphrase, or the file is damaged",
  since GCM cannot tell the two apart. The manifest's `format` must equal the header's version;
  anything else, missing included, is damage.
- **Passphrase**: 10 to 1,024 characters, counted in Unicode code points (an emoji or an Arabic
  letter is one) without trimming, not only whitespace, and well-formed (an unpaired UTF-16
  surrogate has no UTF-8 form and would silently become `?`); typed twice at export and never stored
  (#4, Q3). Losing it loses the file. It is not Unicode-normalised (there is no normaliser in
  common Kotlin), so the same words typed on another keyboard could give different bytes: the
  page warns to type the passphrase the same way, on the same kind of device, at import.
- **PBKDF2-HMAC-SHA256 with 600,000 rounds** (OWASP's 2023 figure), written once in `:shared` on
  top of a platform HMAC: `PBKDF2WithHmacSHA256` only exists from Android API 26 and minSdk is 24,
  while `javax.crypto.Mac` HmacSHA256 and `Cipher` AES/GCM exist on every supported Android. It
  takes about 80 ms on a laptop JVM; the Kogan will be slower, and #20's device check times an
  export.
- **Crypto behind `expect`** (`BackupCrypto`, `hmacSha256`): `javax.crypto` and `SecureRandom` on
  Android. On Apple, HMAC (okio) and `SecRandomCopyBytes` work, so the header checks and PBKDF2
  run in the common tests there; AES-GCM is not in Apple's public C crypto, so sealing and opening
  throw until the Apple app passes CryptoKit in from Swift (backlog).

Not adopted: Argon2 or scrypt (stronger against GPUs, but neither is in Android's or Apple's
platform crypto, so either would mean a native library or a hand-written memory-hard function on
the 1 GB dongle); the PIN as the key (see Context); a zip inside the encryption (the files are
small JSON; Base64 in a JSON manifest needs no new library and reads the same on every platform).

Consequences: the format is versioned and every later Telly keeps reading format 1. A change to the
layout, the key derivation or the manifest takes a new format number, an entry here and a reader
that keeps the old one; `BackupTest` holds a known file as hex so the format cannot drift silently.
Applying an import (replace everything, after a summary, #4 Q4) is slice 4's job, not the format's.

**Export and import on the page** (slice 4, `config/BackupRoutes.kt`):
- **Routes.** `POST /api/backup/export` takes `{"passphrase","confirm"}` and answers the file as
  `telly-YYYY-MM-DD.tellybackup` (the TV's date). `POST /api/backup/inspect` takes the file as the raw
  body and the passphrase percent-encoded in `X-Telly-Passphrase` (a header carries only ASCII; the
  page uses `encodeURIComponent`), reads at most `Backup.MAX_FILE_BYTES` (413 from a larger
  `Content-Length` before reading, or as soon as the body passes the cap), opens it and answers
  counts only: lineup and film channels, subscriptions, resume points, guide matches, whether it
  has a PIN. The cleaned files wait in memory for 5 minutes under a random one-time token, one
  import at a time, and are dropped when the time is up, when another check replaces them, or once
  applied. `POST /api/backup/apply {"token"}` replaces every file the backup has and leaves the
  others. Not adopted: multipart (Ktor's reader buffers parts before a cap can apply).
- **One at a time.** One export and one check run at once (409 otherwise): each holds up to a whole
  backup in memory and runs PBKDF2 on a 1 GB dongle.
- **One lock for the PIN** (`authLock`): signing in (the PIN read and the session issued), saving,
  changing or removing the PIN, export (from its sign-in check through reading the files), an
  import's commit and cancelling a restore all take it, and each checks the sign-in again inside it.
  A first PIN saved while an unsigned export or import waits therefore keeps it out, a PIN saved by
  one phone cannot be overwritten unsigned by another, and a sign-in with a PIN being changed is
  judged against the new one. Inside the lock, a PIN change or an export also refuses (409) if a
  restore was staged since the gate let it in.
- **Passphrase at export: at most 256 characters**, below the format's 1,024. At import the
  passphrase travels percent-encoded in a header, 12 bytes for a 4-byte character, and CIO refuses
  header lines over 8 KiB; 256 such characters (3 KB) fit with room to spare. Import still takes
  anything the format allows that fits.
- **Export needs a PIN**, even though the page is otherwise open without one (403 "Set a PIN first"):
  the file carries every subscription's password and key, and with no PIN anyone on the Wi-Fi could
  take them away sealed with a passphrase of their choosing. **Import does not**, while no PIN is
  set: a fresh install (the move to the release key) has none, and the rest of the page is open
  then too. With a PIN set both need the session, as every route does, and apply checks again as it
  commits, under the commit's lock, in case a PIN was set after the gate let the request in.
- **Contents are checked and cleaned** (`BackupContents`). A store falls back to empty on a file it
  cannot read, so a damaged file would silently wipe that part of the TV: inspect refuses a backup
  with any file its store's serializer cannot read ("This backup contains a damaged channel list"),
  and export refuses to copy a file the TV itself cannot read. Each file then goes through the rules
  of a normal save (the lineup's numbering, `SettingsMerge.sanitize`, a PIN of 4 to 6 digits or none,
  a subscription's trimmed name and address) and is staged as Telly writes it, not as it came. A
  guard pause is not restored. Keys a newer Telly added to a file are dropped (same format only).
- **Applied at the next start** (`RestoreJournal`). Apply writes the cleaned files into
  `restore-pending/` and a copy of every file they replace into `restore-previous/` (each synced,
  then each directory), then renames into place a marker with a random restore id, the files, which
  existed before and the sizes of both, and a phase. `SimpleTvApp.onCreate` completes it before any
  store is created:
  1. `staged`: every staged file and every copy must be there at its recorded size; if one is not,
     nothing has changed, and the failure is recorded.
  2. `forward`: each staged file is renamed over its target; a file no longer staged was moved before
     an interruption. A failed rename turns the phase to `rollback`.
  3. `rollback`: each target gets its previous copy back, or is deleted if it did not exist.
  The phase is written before each step's work, so a crash anywhere resumes and ends with all of the
  backup or all of the old files. A staged restore is never replaced by another. No running code can
  write old state back over it (the player's resume points, a queued guard pause, a catalog or
  YouTube token refresh were all able to with the in-place reload first tried here), and caches stay
  as they are and refresh as usual.
  - **Durability.** A rename or delete survives a power cut only once its directory is synced, so the
    journal syncs (`DirSync`; `Os.fsync` on the directory on Android, `boot/AndroidDirSync`) the
    staging and the copies before the marker, the files directory after each marker change and each
    file put in place or back, and the marker's removal before the copies are deleted. A file system
    that refuses a directory sync is left to the kernel's writeback.
  - **The outcome** goes to `restore-result.json` (id, ok, reason, time), and only then does the
    marker go. That file is advisory: if it cannot be written, the restore still finishes and this
    process reports the outcome from memory.
  - **A restore that cannot finish** (a full disk during a rollback) keeps its marker and is tried
    again at every start. Meanwhile Telly still starts (the TV is never blank), does not restart
    itself into a loop, keeps refusing changes, and the page shows "The TV could not finish
    restoring: free up space or restart the TV" (`/api/backup/result` says `stuck`, `/api/status`
    `restoreStuck`).
  - **When it takes effect.** Only while Telly's screen is in front (`RestoreRestarter`): "Replace"
    then restarts its task (`Intent.makeRestartActivityTask` from the activity, a foreground start
    allowed in both flavours) 800 ms after the answer, checking right before the restart and right
    before ending the process that the restore is still staged and the screen still resumed; if not,
    nothing more happens and the restore waits. The page polls the open
    `GET /api/backup/result?id=` until it says `ok`, `failed` ("The restore failed; the TV kept its
    previous settings") or `stuck`, then reloads. Otherwise (the YouTube app in front, the TV asleep)
    nothing is restarted: the page stays up, the Backup card says the restore takes effect when Telly
    is next opened and keeps polling for that restore's id, and the restart happens the moment
    Telly's screen resumes (its own button; in sideload the guard or the home button; a reboot
    completes it at start too). Restarting in the background was tried and dropped: it took the page
    offline, and a restarted TvController would reselect a channel while YouTube played the old one.
  - **Cancel.** While the restore is still in phase `staged` (nothing touched), "Cancel the restore"
    (`POST /api/backup/cancel`, session or no PIN, under the lock) throws it away and lifts the 409;
    once completion has started it is refused (409) and finishes at the next start.
  - **Nothing is written meanwhile.** While a restore is staged every `/api` write route, export,
    inspect and apply answer 409 "A restore is waiting for Telly to restart on the TV"
    (`restoreGate`); reads, signing in and out and cancelling still work, and `/api/status` says it
    waits. What a page wrote then would be overwritten by the restore, silently.
  - Not adopted: reloading each store in place (first tried in this slice): anything running could
    write old state back after the import, and a failure between files left half a restore.
- **Declined:** encrypting the page's traffic for the upload. Plain HTTP on the home network is the
  page's trust model (ADR-015): the PIN and the subscription forms already travel the same way, and
  the backup itself is sealed.
- **Amended in M7 (#10, Q3 and Q6).** The PIN is required from M7 and can be changed but not removed
  (A8), so a restore no longer replaces `secrets.json` wholesale: the TV keeps its own PIN when it
  has one, and takes the backup's only when it has none (a restore onto a fresh TV still brings a
  PIN). The backup's other keys (TMDB, YouTube) are restored as before (`BackupContents.keepPin`).
  Settings always come back with first run finished and the setup page on, whether or not the
  backup has `settings.json`: without one, the TV's own settings are staged with those two changed
  (`BackupContents.withSettings`). A restore is finished from the page, so the page cannot be turned
  off while one waits (`ModeRules.pageSwitch`). When a backup was last downloaded is kept in
  `backup_info.json`, which is not part of a backup. The page's Now / Backup comparison takes the
  TV's own counts from inspect (`Summary.now`), counted as the backup's are.

## ADR-038 Catalogs and the guide in SQLite

Context: M2 (#5). Full mode searches and pages subscriptions of 10,000+ live channels and 70,000+
films, and its guide needs every channel, not just My channels. The Kogan measured the JSON catalog
in #20: 22 MB for three subscriptions, downloaded in about 1.5 minutes, and a page search over 71,215
films in 0.5 s, because each catalog was held whole in memory. That memory, and a guide of about half
a million programmes, do not fit a 256 MB app. The database has to work on iOS and tvOS too (ADR-035).

Decision:
- **Engine:** Room 2.8 with its bundled SQLite (`androidx.sqlite:sqlite-bundled`), in `:shared`, so
  Android, iOS and tvOS run the same SQLite. Room 2.8.5 is the first with tvOS builds; it needs
  Kotlin 2.2, so Kotlin moved to 2.2.21 and the Android Gradle Plugin to 8.11.1 (whose lint reads
  Kotlin 2.2). The release APK grew from 13.4 to 18.7 MB, about 1.3 MB of SQLite per ABI.
- **Only caches** live in the database (`TellyDatabase`, file `telly.db` in Android's no-backup
  directory or Apple's caches directory): catalogs, episodes, guide channels and programmes. Lineup,
  subscriptions, settings, secrets, resume points, refresh history (`catalog/status.json`), guide
  source status (`guide/sources.json`) and manual guide matches (`guide/overrides.json`, in the
  backup) stay JSON. The database is never in the backup (ADR-037).
- **Schema policy:** the schema is exported to `shared/schemas/` and reviewed with each change. A new
  version drops the database and starts again (`fallbackToDestructiveMigration`); nothing is
  migrated, since everything in it can be downloaded again.
- **Catalogs:** each refresh replaces a subscription's rows in one transaction. Items are keyed by
  their position in the provider's list (one id can be listed twice), and a lookup by id takes the
  first, as before. Stream addresses and headers are in their own table (`item_source`), which only
  playback and adding channels read; the page's views never do.
- **Search** keeps the page's matching (every word, anywhere in the name or category, any case,
  Arabic included). A search key is lower-cased in Kotlin and stored, and SQL compares it with
  `instr`: SQLite's own case rules are ASCII-only. No index serves "anywhere"; plan Q4 keeps it until
  the Kogan shows it is slow, then FTS4 (which matches word starts only).
- **Answers stay the same:** `CatalogStore` picks rows in SQL and runs `CatalogQuery`'s and
  `PlaylistQueue`'s Kotlin rules on them. Unsorted lists and the name and date-added sorts count,
  sort and page in SQL in one read transaction. Sorts that use fetched film details (year, score,
  rating) and year ranges still read the matching rows of that request, until the details move into
  the database (backlog, Later). Parity tests compare every category, search, sort, page and year
  range with the in-memory code.
- **Moving over (plan Q1):** at the first start after the update, each `catalog_*.json` and episode
  file is read in once and deleted, so film and series channels play at once (S8). Episode files are
  matched to the series ids the TV knows. Every start drops what is cached for subscriptions that are
  gone, unless a restore is unfinished.
- **The guide:** XMLTV guides are streamed into the database for every channel from an hour ago to 24
  hours ahead (`GuidePlan.window`), replacing ADR-020's lineup channels for 36 hours. A guide is
  written under a staging key in short batches and swapped in by one short transaction, so the TV
  shows the previous guide until the new one is whole and the database's writer is never held for a
  download. Sources and their order are ADR-020's.
- **Too big (plan Q2):** a guide over 1.5 million programmes, or 3 minutes of reading, is read again
  keeping only My channels' programmes (by guide id, name, or a manual match), and the page's guide
  card says so. There is no setting; the Kogan's numbers tune the limits. This replaces ADR-033's
  "My channels plus the category being browsed", which needs the guide screen (M6).
- **Now and next for My channels** (banner, channel list, page) read programme lists held in memory,
  loaded from the database for My channels' matched guide channels: the TV screen's state is built
  without suspending, so it cannot query per call. `GuidePlan.nowNext` holds which list is used, as
  before M2. SQL now/next (`GuideDao.now/next`, tested against `NowNext.of`) is for M6's guide.
- **Provider short guides** (Xtream `get_short_epg`) are stored too, keyed by lineup channel and by
  the server, account and stream they came from, so they show at once after a restart but never
  after a subscription moves.
- **After the update (plan Q3):** the old guide files are deleted and the database fills at the next
  refresh (within 12 hours, or "Update the guide now"). Meanwhile Xtream channels, and channels
  matched by hand, show the provider's short guide.
- **Guide screen window (plan Q5):** the handover's "2.5 hours, paging" is M6's; M2 stores enough for
  any window it picks.

Consequences: no catalog is held in memory; a cold page or TV screen reads only what it shows. A
guide refresh writes for as long as it downloads, in short batches. On the emulator, 5,050 films
moved from JSON in 0.6 s and 131,300 programmes filled in 13.6 s (31 MB); the Kogan's numbers come
from its device check.

Version 3 (M4, #7): Full mode's Search matches a `match_name` column, the name folded in Kotlin
(`SearchText`: lower case, alef forms to ا, ة to ه, ى to ي, no harakat or tatweel, no Latin
accents) so that every name can be typed on the TV's key grid. The rebuild drops the cached catalogs,
so the catalog scheduler now loads, at start, any subscription's catalog that is missing, rather than
leaving Live TV and Search empty until the daily refresh. The page's search keeps its own key.

## ADR-039 Remotes without MENU: hold OK, and a Menu button on the page

**Context.** The Kogan's remote (RemoteG11, Google TV) has no MENU or Settings button (its gear sends
NOTIFICATION, Google TV's Dashboard key; see ADR-040): its key map
sends power, voice, the arrows, OK, BACK, HOME, volume and a few app buttons. Leaving Simple mode
(hold MENU 5 s, S6), the settings card and Full mode's channel options (MENU, ADR-036) were out of
reach from it. Its OK held for a count of ten reached Telly as 5.02 s, so the remote may let go of a
held button at about 5 s.

**Decision.**
- **Hold OK for 4 s** opens the leave-PIN band, on Telly's screen and over YouTube (where OK still
  reaches YouTube). MENU's hold stays and is 4 s too. Every remote has OK; 4 s ends well inside
  what the remote sends. The press still does what OK does first (watches the list's channel, pauses
  a film channel); only a hold also opens the band, which needs the PIN and closes on BACK or after
  20 s. Making Simple mode's OK act on release instead would change every viewer's OK (S8).
- **The band has a number pad**: the Kogan remote has no number keys either. The same 3×4 grid as
  Full mode's PIN pad (1–9, Delete, 0, OK), moved with the arrows, never mirrored; number keys still
  type and move focus to the pad's OK, so "number keys, then OK" works as before. It shows only after
  the hold, for the household; the viewer's screens stay without a keyboard (S2).
- **A hold belongs to the button that started it**: only its first press starts one and only its
  release ends it, so a press that began in Full mode, or a job changed on the page mid-press, cannot
  leave a hold running.
- **Full mode: a long OK press** (Android's long-press time) opens a focused channel's options where
  MENU would; elsewhere it is plain OK, once. Full mode's OK therefore acts on release, the usual
  Google TV way; the hint reads "HOLD OK". Another key during the press, or a cancelled press,
  drops it; while the category filter is typed in, OK stays the field's.
- **A Menu job on the page's Remote buttons card**, beside channel list and previous channel: a
  spare button acts as MENU in both modes (settings card, its hold, channel options). One job per
  button, list first, then previous, then Menu; up to 4 buttons per job, and the page says so. The
  key log records Full mode's presses too (never while the PIN pad is open), so the card finds them. With the guard, a Menu button is never blocked and
  is MENU over YouTube (a short press does nothing there).
- Not adopted: a press pattern (OK three times), which a viewer can stumble into more easily than a
  hold; mapping a fixed app button, which differs per remote and may open its app before Telly sees it.

**Consequences.** S6 reads "hold OK (or MENU) for 4 s". Remotes with MENU work as before, 1 s sooner.

## ADR-040 Google TV's quick-settings panel behind a 4 s hold

**Context.** On the Kogan the TV's input can only be changed from Google TV's quick-settings panel
(Inputs): the remote has no Input button. Its gear button sends KEYCODE_NOTIFICATION (the key layout
calls it Dashboard), Settings does the same on other remotes, and Google TV opens the panel on the
key's release. The panel belongs to the stock home app, so in Simple mode the guard covered it within
half a second, and Telly can't open it itself (it needs STATUS_BAR_SERVICE).

**Decision.** In Simple mode the guard swallows Settings and the gear, except the release of a 4 s
hold, which reaches Google TV and opens the panel. For 2 minutes after that the guard leaves windows
of the panel (`launcherx.dashboard.*`) alone, never the home itself, and Settings and the gear are
Google TV's (a second press opens the panel if the release did not, or closes it). A short press
does nothing, on Telly's screen and over YouTube. The play build has no guard, so the panel opens as
on any Google TV.

While the panel is in front its keys are its own, over YouTube too (arrows, OK and BACK move
through and close it; channel keys don't change channel), except HOME and TV, which bring Telly back.
The 2 minutes run on the elapsed-time clock, and when they end a panel still on screen is covered.
A press keeps what its down got, so a hold that spans the end still agrees with its release. A gear
button the caregiver blocked stays blocked (S8).

Android 14 (the Kogan) acts on the release of both keys, and accepts a release whose press the guard
swallowed. Later Android versions may act on Settings' press: then the hold opens nothing, and a
second press within the 2 minutes opens the panel.

**Consequences.** A viewer won't open the panel by accident, and the household can switch inputs
without the web page. From the panel the household can also reach Google TV's settings, as with the
5 s BACK hold (ADR-024). Settings no longer shows Telly's settings card in the sideload build; MENU,
an OK hold and a Menu button still do.
