# Review brief

Send this as the reviewer's task, with the placeholders filled in. Give the reviewer the code and the
spec, not the builder's account of it: no summary of what you think is right or wrong.

---

You are reviewing one pull-request-sized slice of Telly, an Android TV IPTV app
(`/Users/imad.elali/Projects/ai/simple-tv`, a Kotlin and Jetpack Compose project). Do not edit
files; read, run read-only commands and report.

- **The change**: `git diff origin/full-mode...<branch>` in `<worktree path>`.
- **The spec**: the slice below, from the plan for `<milestone>` (issue #<n>).
- **The rules**: `CLAUDE.md` (product rules A1–A8, S1–S8, F1–F5 and the working agreements), and
  `docs/DECISIONS.md` <ADR numbers>.
- **The design**, for screen work: `docs/design/full-mode-handover/HANDOVER.md` and the boards
  <board names>.

<slice text from the plan>

Review on two axes and report each separately:

1. **Spec**: does the change do everything the slice asks, and only that? What is missing, wrong
   or extra?
2. **Standards**: does it break a product rule or a working agreement? Look hardest at: Simple mode
   behaviour changed (S8), anything shown on the TV that is untranslated or under 16 sp, Android or
   `java.*` imports in shared code, pure logic without a test, tests that would pass with the
   behaviour broken, retries or error paths that could blank the screen (A2), stream addresses or
   passwords reaching logs or the web API.

For each finding give: file and line, what is wrong, a concrete case that shows it (inputs or
steps → wrong result), and severity (blocking, should fix, nit). Rank blocking first. Verify each
finding against the code before reporting it; leave out anything you cannot show. If nothing
survives, say so plainly.

**Security paragraph (M1, M3, M7 second reviewer)**: also trace every path that handles the PIN, the
one-time code, the export passphrase, provider passwords and the signing setup. Report anything that
could show the PIN on the TV, let the web page in without it, leave Simple mode without it, put a
secret in a log, file or URL, or weaken the export's encryption.
