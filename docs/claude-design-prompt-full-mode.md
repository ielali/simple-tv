# Claude Design brief: Telly Full mode on the TV

Paste everything below the line into Claude Design. Companion to `claude-design-prompt.md` (the
caregiver web page); this one is the TV screens.

---

## What you are designing

Design the **TV interface for Telly's Full mode**: a calm, household IPTV player for Android TV and
Google TV, driven entirely by a TV remote from a sofa three metres away. Start with **UI direction**:
three distinct visual directions shown on the same screen, so one can be chosen before every screen
is drawn. Then take the chosen direction across the screens listed below.

## The product in one paragraph

Telly turns an Android TV box into a television. Each TV runs in one of two modes. **Simple mode**
already exists and is in daily use by an elderly viewer: one full-screen channel, number keys and
channel up/down, a huge banner, no menus. **Full mode** is new: a player for a whole household, with
Live TV, a programme guide, films, series and search, all built on the same engine. Channels come
from the household's own IPTV subscription (a server address with a username and password, or a
playlist link) and from YouTube. Telly ships with no content of its own. A web page served by the TV
lets someone set it up from a phone, but in Full mode everything a household needs day to day must
also work with the remote alone.

## Who uses it

- **A household**: adults, teenagers, sometimes children. Not IPTV enthusiasts. They want to find
  something to watch quickly and get back to it next time.
- **The person who set it up** (often the same people) adds a subscription, picks favourite channels
  and sets a PIN.
- **Simple-mode viewers never see Full mode.** But the two modes share a family resemblance and one
  brand, and a TV can be switched between them.

Their subscriptions are large and messy: 10,000+ live channels in hundreds of categories, thousands
of films and series, channel names in English and Arabic (often mixed in one name, with prefixes like
"AR |", "UK:", "FHD", "4K"), missing or low-resolution logos, posters missing for some titles, guide
data missing for many channels.

## Core concepts the design must make obvious

- **My channels.** A short, numbered, hand-picked list (typically 10 to 40). It is the first category
  in Live TV, the list the number keys tune, and exactly what Simple mode plays. Adding a channel to
  My channels gives it the next free number. Everything else in the subscription is browsable but
  has no number of ours.
- **Subscriptions → categories → channels.** With one subscription, show its categories directly.
  With several, the subscription comes first.
- **Live, Films, Series** are separate worlds from the same subscription.
- **Resume.** Films and series remember where you stopped; series remember the episode.
- **Hidden adult categories.** Hidden by default; the PIN shows them for the session. The design
  needs a quiet way to say "some categories are hidden" without advertising what they are.
- **The PIN is never displayed on the TV.** When someone forgets it, the web page asks the TV to show
  a one-time code for 2 minutes.

## Hard constraints

- **Canvas**: 1920×1080 frames, specified in dp at 960×540 (Android TV's density). Keep content inside
  a 5% safe area (48dp left and right, 27dp top and bottom); backgrounds and video may bleed.
- **Remote only.** D-pad (up, down, left, right), OK, BACK, HOME, MENU, and on some remotes number
  keys, channel up/down, INFO and coloured keys. **Many Google TV remotes have no number keys**, so
  nothing may depend on them; digits are a shortcut. Every screen needs a single, unmistakable
  **focus state** visible from three metres, and a predictable path for the D-pad: show the focus
  order and where focus lands when a screen opens and when you come back to it.
- **Text sizes**: body 18–24sp, titles 28–32sp, nothing below 16sp. Light text on dark backgrounds,
  no thin weights. (Simple mode uses 32–96sp; Full mode is a normal TV interface, not a large-print one.)
- **Right to left.** The TV runs in English or Arabic. Every screen must mirror correctly in Arabic:
  rails, rows, progress bars and arrows flip; video and clocks do not. Leave room for longer strings.
- **Built with Jetpack Compose and `androidx.tv` Material** (navigation drawer, cards, immersive list,
  carousel, chips, buttons). Prefer layouts those components can express. No Leanback look.
- **An Apple TV version will follow in SwiftUI**, and an iPhone/iPad version with touch. Prefer
  patterns that also work with tvOS's focus engine (focusable cards and rows, no custom cursor), and
  note where an iPhone layout would differ. Do not draw the Apple versions now.
- **Performance on a cheap box.** The reference device is a slow Google TV dongle. Avoid designs that
  need blur, large translucent layers over playing video, or many animated elements at once. Poster
  grids must page or virtualise.
- **No content, no brands.** Use fictional channel names, logos, films and posters in mock-ups; do not
  draw real broadcasters' logos or real film artwork. Do not imitate any existing IPTV app's look.
- **Every word translatable**: no text in images.

## Visual starting point

The brand already exists on the TV and on the web page: deep navy `#1B2A41`, near-black `#0B1220`,
warm gold `#FFC857` for channel numbers and the single most important accent, off-white `#F2F4F8`
text. The banner in Simple mode is a near-black band at 80% opacity with a gold number. The web
page is calm, warm and confident, "a well-made home appliance, not an IPTV hacker tool". Full mode
should feel like the same family: an appliance, not a streaming-service clone, and not a dense
power-user grid.

## Step 1: three directions (deliver first)

Show the **Live TV** screen (below) in three distinct directions, each with a short paragraph on its
idea, its type choices, how focus looks, and how it scales to the guide and the poster screens.
Examples of axes to vary: how much video stays on screen while browsing; list-led versus
poster-led; how the side rail behaves (always visible, collapsed to icons, hidden until left is
pressed); how strong the gold accent is. Include one frame of each in Arabic.

## Step 2: screens in the chosen direction

1. **Side rail**: Live TV (start screen), Guide, Films, Series, Search, Settings. Collapsed and
   expanded, with focus.
2. **Live TV**: three panes, categories, channels and a preview window playing the focused channel
   after a moment, with now and next from the guide and a progress bar. My channels first, with
   numbers. A channel without a logo, without guide data, and one that is failing.
3. **Full-screen playback**: the info banner after a channel change (number if it is in My channels,
   name, logo, now and next), the "No signal, still trying" state, and the mini channel list that
   up/down or OK can bring up without leaving the video.
4. **Guide grid**: times across, channels down, opening on My channels with a category switcher;
   the current time line; a programme with focus; a channel with no data; right to left.
5. **Films**: rows by category, a details screen (poster, year, rating, length, description, Play,
   Resume from 42:10, Start over, trailer), and a poster without artwork.
6. **Series**: a series page with seasons and episodes, watched and in-progress marks, "Continue
   S2 E5".
7. **Search**: one field across live channels, films and series, results grouped by kind, with
   typing by the TV keyboard and the "type on your phone" QR code beside it.
8. **My channels editing**: add the focused channel to My channels (which number it gets), remove,
   and reorder with the remote.
9. **PIN entry**: four to six digits with the D-pad (an on-screen number pad, since many remotes have
   no digits) and with number keys; wrong PIN; locked for 5 minutes after 5 tries. Used for showing
   hidden categories and for leaving Simple mode.
10. **One-time sign-in code**: a full-screen card the web page triggers, a large 6-digit code and the
    page's address, counting down 2 minutes.
11. **Settings** (Full mode only): language, mode ("Switch this TV to Simple mode" with a plain
    explanation of what the viewer will get), PIN, web page on or off with its address and QR code,
    subscriptions, about.
12. **Typing on the TV**: a form field (for example a subscription's server address) with the system
    keyboard up, and the QR code that opens the same form on a phone; the moment the phone sends it
    and the TV fills in.
13. **First run** on a new TV: language; add a subscription (on the TV or with a phone by QR); pick a
    few channels for My channels (skippable); "Who is this TV for?" with two clear choices, Me (Full
    mode) and "Someone who wants it simple" (Simple mode); set a PIN. Include the waiting state while
    a big subscription downloads, and a wrong-password error in plain words.
14. **States**: loading a 10,000-channel category, empty category, subscription expired, provider not
    answering, a very long mixed-script channel name, and hidden categories present.

For each screen: the frame in English, the key frames in Arabic, the focus path, and a note on which
`androidx.tv` component it maps to.

## Step 3: the few Simple-mode screens that change

Simple mode stays as it is, but four of its screens change with Full mode. Draw them in Simple
mode's own style, not Full mode's: banner number 96sp, names 48sp, nothing below 32sp, near-black
band at 80% over the video, gold number, no menus, no on-screen keyboard.

1. **The MENU overlay** today shows the setup page's address, a QR code and the PIN. It loses the
   PIN: address and QR code only, read-only.
2. **Leaving Simple mode**: after MENU is held for 5 s, a PIN prompt typed with the remote's number
   keys only (Simple-mode remotes have them). Dots for digits, wrong PIN, locked for 5 minutes. It must
   not look inviting to a viewer who wanders into it; BACK cancels it.
3. **The one-time sign-in code** (the same card as Full mode's, at Simple mode's sizes) over the
   video.
4. **"Switched to Simple mode"**: what the TV shows the first time it plays in Simple mode, if
   anything at all. A plain channel banner may be the right answer.


## Tone of the words

Short, warm and concrete. "Your subscription ended on 12 March" not "Account expired". "This
channel isn't answering. Still trying." not "Error 503". Never show "M3U", "Xtream", "stream URL",
"EPG" or "User-Agent" on the TV; say "TV guide", "subscription", "server address".

## Out of scope

Simple mode's screens other than the four in Step 3, the caregiver web page (its own brief, with an
update section for Full mode), YouTube browsing (YouTube channels just play), catch-up and recordings,
profiles, and anything needing a cloud account.
