# Full mode design handover (30 Nov 2026)

The Claude Design handover for Full mode's TV screens, the four Simple-mode screens that change, and
the setup web page's Full mode update. It answers `docs/claude-design-prompt-full-mode.md` and the
update section of `docs/claude-design-prompt.md`. ADR-036 records what it decides.

Read `HANDOVER.md` first: constraints, the screen table with landing focus, right to left, the build
order and the open questions (its section 8). Where it differs from CLAUDE.md or an ADR, the repo
wins: CLAUDE.md's product rules, ADR-033's mode rules and the backlog's milestone order.

- Design canvas: https://claude.ai/artifact/2mnX3Zy5145tZXfa1h6M6E
- Build spec: https://claude.ai/artifact/Xd7c1XQEDJQdFfmiYAqvyg
- Web page canvas: https://claude.ai/artifact/2Bxh6MVfneqBeoCFdjvta3

## What is here

- `design/`: TV boards, 960×540 dp, each with an `-AR` Arabic twin. `canvas.json` names every
  board. `B-Hero` is the chosen direction; `Main` (drawer and rails) and `C-Split` (numbered list)
  were rejected and use an older palette: do not build them. `Simple-*` are the Simple-mode screens
  (M3). `Tokens.dc.html` is the token sheet.
- `design-web/`: the setup page's update. `Main.dc.html` is one component; the small files choose a
  screen, size and theme. Port it into `app/src/main/assets/config/index.html` as was done with
  `docs/design/handoff`.
- `kotlin/theme/Tokens.kt`: colours, dimensions and type sizes. Its package (`app.telly.tv.full.theme`)
  is the design tool's; move it under `com.ielali.simpletv` when M3 adds the theme.
- `res/values*/strings.xml`: the words in the boards, as a reference. Many hold sample data
  ("24 channels", "Resume at 41:12"); turn those into format strings and plurals rather than
  copying them. The Arabic is a draft for a native reader.
- `assets/telly-mark.svg`: the logo mark (same as `docs/design/telly-handover`).

The `*.dc.html` files are the design tool's format and load a `support.js` that is not included:
read them for spacing, colour and copy, and port the layout to Compose. Do not run or serve them.
The design tool's own CLAUDE.md is left out; its rules are in `HANDOVER.md` sections 2 and 8.
The mock address `192.168.1.20:8080` stands for the TV's.
