---
name: milestone
description: Build one Full mode milestone (M1–M8) slice by slice, with tests, a review by another model family, device checks and PRs into full-mode.
disable-model-invocation: true
argument-hint: <milestone, e.g. M1b>
---

# Milestone

Builds the milestone named in the arguments (`M1`, `M1b`, `M2` … `M8`) from `docs/BACKLOG.md`'s
Full mode section. Three gates belong to the human: the **plan**, the **Kogan check** and the
**merge to main**. Stop at each one and wait; everything between them runs on its own.

## 1. Load the milestone

Read the backlog item, its GitHub issue (number in the item), every ADR they cite, and for screen
work the boards and table rows in `docs/design/full-mode-handover/HANDOVER.md`. Check the item's
prerequisites (earlier milestones, backlog item 0, secrets only the human can create); if one is
missing, say which and stop.

Done when you can name every product rule (A, S, F in `CLAUDE.md`) the milestone could break.

## 2. Plan the slices — gate 1

Split the milestone into 2–5 **slices**, each one PR that leaves `full-mode` green and Simple mode
unchanged. For each slice write:

- **Scope**: what it builds, and the files or modules it touches.
- **Rules at risk**: the product rules and ADR decisions it must keep.
- **Tests**: the unit tests that prove it, written first.
- **Device check**: what to look at on the emulator, or "none" for pure logic.
- **Done**: a checkable condition.

Post the plan as a comment on the milestone's issue, show it to the human with `send_to_user`, and
stop. Open questions the handover's section 8 leaves for this milestone go in the plan as questions
with a recommended answer.

Done when the human approves the plan (possibly edited). Record their answers to open questions in
the plan comment before building.

## 3. Build each slice

In order, one slice at a time:

1. **Branch**: a worktree on `<milestone>/<slice-name>` from `origin/full-mode` (after the previous
   slice merged).
2. **Red, then green**: write the slice's tests first and see them fail, then make them pass. Pure
   logic gets unit tests (JUnit 4, virtual time); from M1b it lives in `:shared` common code.
3. **Checks**, all green before review:
   - `./gradlew testSideloadDebugUnitTest testPlayDebugUnitTest lintSideloadDebug lintPlayDebug assembleSideloadDebug assemblePlayDebug`, then `bash tools/test/flavour-manifests.sh`. Without an Android SDK, follow
     `CLAUDE.md`'s sandbox note and let CI be the Android gate; say so in the PR.
   - From M1b, the shared module's common tests, and `grep` its common sources for `java.` and
     `android.` imports.
   - `TranslationsTest` for any new on-screen string.
   - Simple mode: its existing tests pass unchanged (S8). A slice that edits a Simple-mode test
     says why in the PR.
4. **Review**: start a `delegate_task` on Codex, model `gpt-6.2-sol`, `reasoningEffort: high`, with
   the brief in [review-brief.md](review-brief.md). For M1, M3 and M7 (signing, export, PIN, mode
   switching) start a second one in the same call on Cursor, model `gemini-4-neon`, with the same
   brief plus its security paragraph. Wait for the results.
5. **Answer every finding**: fix it, or decline it with a one-line reason. Re-review (a new
   `delegate_task`) only when the fixes changed behaviour beyond the findings themselves.
6. **Device check** when the slice touches playback, keys, focus or screens: install on the
   Android TV emulator through the device tools, drive it with remote keys, screenshot in English
   and Arabic, and compare with the handover's boards (layout, landing focus, BACK). Note the
   device in the PR.
7. **PR into `full-mode`** with `pull_request_create`: what the slice does, the tests, the review
   table (finding → fixed / declined and why), the device check, and "Part of #n". Watch CI; when it
   is green, merge with a merge commit (squashing would fold a dependency commit back into the
   change) and tick the slice in the plan comment.

Done when every slice is merged into `full-mode` with CI green.

## 4. Finish — gates 2 and 3

1. On `full-mode`: move the backlog item to Done, and add or update an ADR for every choice made
   along the way (including section 8 answers). Push through a last small PR if needed.
2. **Gate 2, the Kogan check**: give the human a short checklist for the real TV: install the
   `full-mode` debug APK, what to try in Simple mode (unchanged, S8) and in the milestone's new
   behaviour, and the adb commands. Stop until they report back; fix what they find as new slices.
3. **Gate 3, merge to main**: open the `full-mode` → `main` PR with "Closes #n" and a summary of the
   milestone. Merge only when the human says so; `main` publishes the APK the Kogan installs.
