# Telly Full mode: TV build handover for Claude Code

You are building **Full mode** for the Telly Android TV app: a remote-only household IPTV player (Live TV, Guide, Films, Series, Search) that sits beside the existing **Simple mode**. This folder holds the approved design, tokens, draft strings and a build plan. The design is final for direction and structure; sizes are to be checked on a real device.

- Design canvas (live): https://claude.ai/artifact/2mnX3Zy5145tZXfa1h6M6E
- Build spec doc (tables, open items): https://claude.ai/artifact/Xd7c1XQEDJQdFfmiYAqvyg
- Caregiver web page (shares brand and PIN rules): https://claude.ai/artifact/2Bxh6MVfneqBeoCFdjvta3

## 1. What exists and what to leave alone

- **Simple mode** is in daily use by an elderly viewer. Do not change its behaviour, key handling or looks. It plays only the My channels list, full screen.
- The TV already serves the caregiver web page over HTTP on the LAN, and is installed via adb.
- Full mode is new code behind a mode switch. A TV runs in exactly one mode.

## 2. Hard constraints (from the brief)

- Android TV and Google TV, **Jetpack Compose** with **`androidx.tv` Material**. No Leanback look.
- Remote only: D-pad, OK, BACK, HOME, MENU. Many Google TV remotes have **no number keys**, so digits are only a shortcut and nothing may depend on them.
- Every screen has one landing focus and a predictable D-pad path. BACK returns to the item you came from.
- Text: nothing below 16 sp. Body 18 to 24 sp, titles 28 to 32 sp. Light text on dark.
- English and Arabic. Arabic is right to left and must mirror correctly. See section 6.
- Reference device is a slow Google TV dongle: no blur, no translucent layers over playing video, few animated elements, paged or lazy lists everywhere.
- No bundled content and no real brands. Mock names and logos in the design are fictional.
- All text is translatable: no text inside images.

## 3. The model the UI is built on

- **Subscriptions → categories → channels.** One subscription: show its categories directly. Several: the source picker comes first. YouTube is a source too.
- **My channels** is a short numbered list (typically 10 to 40), the first category in Live TV, the list that number keys tune, and exactly what Simple mode plays. Adding a channel gives it the **next free number**. Everything else is browsable but has no number.
- **Live, Films, Series** are separate worlds from the same subscription.
- **Resume:** films and series remember position; series remember the episode.
- **Hidden adult categories:** hidden by default. The PIN reveals them for a session. The UI only says "Some categories are hidden", never what they are.
- **PIN:** never shown on the TV. 5 tries then a 5 minute lock, the same as the web page. When forgotten, the web page asks the TV to show a **one-time code for 2 minutes**.
- Data is large and messy: 10,000+ channels, hundreds of categories, mixed English and Arabic names, prefixes such as `AR |`, `UK:`, `FHD`, `4K`, missing logos, missing posters, missing guide data. Clean the name for display and move prefixes into chips (see `design/Categories.dc.html`).
- Daily catalog refresh at 21:00 by default, changeable on the web page.

## 4. Tokens

`kotlin/theme/Tokens.kt` has colours, dimensions and type sizes. The one focus rule, blue buttons included: **the focused item turns white with dark text and lifts 6%**. There are no focus rings. Gold means your place: channel numbers, Resume, the next free number, the now line in the Guide. Blue is the main action only; an active tab, a selected category or a selected chip uses the slate `Selected` fill. Sky is a live source, violet is YouTube, mint is "on now", alert red is a wrong PIN or an offline source.

The logo mark is `assets/telly-mark.svg` (the D2 face, dark-panel version). Fonts: Inter for Latin, Noto Sans Arabic for Arabic; the rounded "telly" wordmark is still not final.

## 5. Screens

Source files are in `design/` as `*.dc.html` (the design tool's own format; read them for exact spacing, colours and copy, but port the layout to Compose, do not run them). Each has an Arabic twin named `*-AR.dc.html`. `design/canvas.json` lists every board and its title. Frames are 960×540 dp.

| Screen | Design file | Focus lands on | Build with |
| --- | --- | --- | --- |
| Home (Live TV) | `B-Hero` | Playing channel in My channels | `TabRow`, video in its own 384×216 dp window, `Card` in a `LazyRow` |
| Sources | `Sources`, `Sources-offline` | Source last used | `LazyRow` of `Card` |
| Categories and channels | `Categories` | Category last used | two `LazyColumn`s of `ListItem`, paged by 50, Filter button |
| Guide | `Guide` | Programme airing now | custom grid, shared horizontal scroll, now line |
| Channel options | `Options` | Add to My channels (or Watch) | `Dialog`, `ListItem` |
| Films | `Films` | Last film in Continue watching | `ImmersiveList`, poster rows |
| Series | `Series` | Resume | `Button`, `FilterChip`, episode list |
| Search | `Search` | First key | custom key grid (English and Arabic layouts), results list |
| Now playing banner | `Playing` | none (INFO or OK, 5 s) | solid overlay over the player |
| Enter PIN | `Pin`, `Pin-wrong`, `Pin-locked` | the 5 key (Forgot PIN when locked) | `Dialog` with a key grid |
| One-time code | `Forgot-PIN` | Done | `Dialog`, countdown bar, closes after 2 min |
| Settings | `Settings` | First section | two lists |
| TV mode | `Mode` | Current mode | `Dialog` with two `Card`s, confirm before switching |
| First run | `First-run` | Enter details with the remote | `Button`, real QR bitmap |
| States | `Loading`, `No-signal`, `Empty-mine` | see the spec doc | one spinner only |

Explored and rejected: `Main` (drawer and rails) and `C-Split` (numbered list). They use an older neutral palette. Do not build them.

## 5a. Changes from the design review (30 Nov 2026)

The designs were reviewed against Apple's accessibility, colour, type, layout, focus and right-to-left guidance. The files in `design/` already include these changes.

- **Home:** video plays in its own window beside the hero. No text, gradient or scrim sits over video anywhere.
- **Surfaces:** cards are `#1F2C4A`. Guide cells also get a 1 dp `#3C557A` outline so programme boundaries show on poor panels.
- **Long lists:** only 6 channels fit on screen. Hold on the D-pad must accelerate, channel up/down (where the remote has them) page the list, and the Filter button narrows the open category by name.
- **Text scaling:** rows use minimum heights, not fixed ones. Check every screen at font scale 1.3; secondary text may truncate, primary text may not.
- **Focus:** one treatment and one lift (1.06) on every focusable item.
- **Colour roles:** blue is the main action; slate is "selected"; the Guide now line is gold.
- **PIN:** empty dots use `#AAB4C6`.
- **Arabic:** the smallest text is 18 sp, not 16.
- **TalkBack (not drawn):** every icon-only control needs a content description, and the Guide grid and key grids need a sensible reading order and row/column semantics.

## 5d. More Full mode screens (brief Step 2)

| Screen | Design file | Focus lands on |
| --- | --- | --- |
| Settings entry | every screen with tabs | The settings button is the last item in the tab row |
| Film details | `Film-details` | Resume, or Play when there is nothing to resume |
| Channel list over video | `Mini-list` | The playing channel. Solid side panel, nothing translucent |
| No signal | `No-signal` | none. Up and down still change channel |
| Options for a My channels entry | `Mine-options` | Move |
| Reorder My channels | `Mine-reorder` | The moving row. Up and down move it, OK keeps, BACK reverts |
| Typing | `Typing`, `Typing-filled` | First empty field; Connect once the phone has filled the form |
| First run | `Run-language`, `First-run`, `Run-wrong`, `Run-download`, `Run-pick`, `Run-who`, `Run-pin`, `Run-pin2` | In that order. The PIN step has no skip and is entered twice; if the two differ, start again |
| States | `State-loading`, `State-empty`, `State-expired`, `State-names` | The one action on screen |

Decided: a channel that fails shows the `No-signal` banner, which keeps retrying. There is no dialog. Loading turns into this banner after 15 seconds.

## 5e. Setup web page (November 2026 update)

`design-web/` holds the updated web page design: `Main.dc.html` is one component and the small files beside it choose a screen. New screens: `Mode-*`, `Backup-*`, `Cats-*`, `Page-*`, `SetPin-phone`, `Forgot-phone`. Changed: the lineup is called My channels, the PIN is required and never shown on the TV, and Forgot PIN asks the TV for a one-time code. December 2026: TV settings in four sections, `Settings-*` (built in M7c with a fifth, Advanced; ADR-036). Canvas: https://claude.ai/artifact/2Bxh6MVfneqBeoCFdjvta3

## 5b. Simple-mode screens that change (brief Step 3)

Drawn at Simple mode's sizes (number 96 sp, names 48 sp, nothing under 32 sp) on its 80% near-black band over the video. Everything else in Simple mode stays as it is.

| Screen | Design file | Behaviour |
| --- | --- | --- |
| MENU overlay | `Simple-menu` | Address and QR code only. The PIN is no longer shown. Nothing takes focus; BACK closes. |
| PIN to leave | `Simple-pin`, `Simple-pin-wrong`, `Simple-pin-locked` | After MENU is held 5 s. Number keys then OK, no pad, no gold. Does not say what the PIN unlocks. BACK or 20 s without a key returns to the channel. 5 tries, then 5 minutes. |
| One-time sign-in code | `Simple-code` | Asked for by the web page. 2 minutes, bar drains, BACK closes early. |
| First play after switching | `Simple-first` | Recommendation: nothing new. The ordinary channel banner, held 8 s. |

Decided: the leave-PIN band returns to the channel after 20 s without a key, and the first banner holds for 8 s.

## 5c. Apple TV and iPhone later (do not build now)

The brief asks for patterns that also suit tvOS's focus engine. What carries over, and what will differ:

- **Carries over:** focusable cards and rows, tabs along the top (a tvOS tab bar), no custom cursor, video in its own window on Home.
- **Focus look:** keep one treatment per platform. On tvOS use the system focus effect, not the white inversion.
- **MENU key:** the Siri Remote has no options key. "MENU opens Channel options" becomes a long press on the item.
- **No number, channel or INFO keys** on the Siri Remote, so nothing may depend on them (already true here).
- **Search and typing:** use the system keyboard and dictation on tvOS, not the custom key grid.
- **PIN pad:** a focusable number pad works on both.
- **iPhone/iPad:** tabs become a bottom tab bar, the two-column Categories screen becomes two pushed lists, the Guide scrolls by touch, and hint bars disappear.

## 6. Right to left

Set layout direction from the TV language. Mirrors: tabs, rails, rows, the first card, progress bars, the Guide timeline, arrows. Does not mirror: the clock, digits, PIN and number pads, the one-time code, video, addresses. Arabic search uses its own key grid with the same positions. Text runs longer: truncate with an ellipsis, keep card widths.

`res/values/strings.xml` and `res/values-ar/strings.xml` hold the UI strings used in the designs. **The Arabic is a draft and needs a native reader.** Strings with numbers inside (counts, times) should become format strings with plurals.

## 7. Suggested build order

1. Theme, tokens, `LocalLayoutDirection` wiring, a focus-aware `TellySurface` (white fill, dark text, 6% lift) used by every item.
2. Mode switch plumbing and an empty Full mode shell with the tab row. Simple mode untouched.
3. Data layer: subscriptions, categories (paged), channels (paged), My channels with next-free-number, resume store, hidden-category flag.
4. Home with My channels and the player, then channel change and the now-playing banner.
5. Categories and channels, Channel options, Sources.
6. Guide.
7. Films, Series, Resume.
8. Search with both key layouts.
9. PIN, one-time code, Settings, TV mode, first run.
10. States: loading, not playing, empty, offline, wrong and locked PIN.
11. Arabic pass, slow-dongle pass.

## 8. Not yet defined (ask before assuming)

- Decided: hidden categories stay visible for the session (until Telly is closed or the TV sleeps), on the TV and in the web page's wording.
- PIN length is 4 to 6 digits (brief). The pad shows six slots and OK confirms, so the length is not given away.
- What BACK does on Home.
- Whether number keys tune My channels from every screen or only from Live TV.
- API for the one-time code and for "what is playing" reporting. Not drawn; propose it alongside the web page's existing API.
- Guide window: drawn as 2.5 hours; paging rules.
- Real QR on first run, wordmark font, Arabic copy review.

## 9. Done means

- Every screen above reachable and usable with only D-pad, OK, BACK and MENU, in English and Arabic.
- Landing focus and BACK behave as in section 5 on every screen.
- No text under 16 sp (18 sp in Arabic); contrast as in the tokens; no translucent layer over video; usable at font scale 1.3 and with TalkBack.
- Smooth enough on the slow dongle: scrolling lists of 10,000 channels pages, not loads.
- Simple mode behaves exactly as before.
- Layouts checked against the design at 1080p on a real device; the design itself has not been rendered or tested on a TV.
