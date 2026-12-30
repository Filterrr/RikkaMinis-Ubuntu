# V15 pre-freeze acceptance record — 2026-12-30

This is an **experimental integration**, not completion of the original intelligence roadmap. The preceding uncommitted scope notes have been preserved in `original-plan-continuation-status.md`. It continues #790/V10.4 plus the bounded task, checkpoint, project preference/experience, memory lifecycle and backup work already committed on this branch.

## Assertion-safety repair

- Evidence splitting now uses equal-UTF-16-offset boundary masks and slices the original input; user-controlled sentinel text is never decoded into an array index or replaced by a quoted name.
- Unknown unproved clauses no longer ride along with a proved row merely because a heuristic fails to recognize a claim. Only independently proved spans and the closed display-only tags `最新` / `附注 <0–999>` (optional final punctuation) can retain the original row. Tags produce no coverage bits.
- Known-object values, hierarchical model identifiers, local explicit corrections and the existing bounded battery-only continuation remain subject to the original proof checks. No general coreference or unrestricted relation extraction is claimed.

## Executed before I opening

| Check | Actual result |
|---|---|
| Fresh host JVM source compilation and assertions | 587/587 |
| API35 Robolectric regression, platform stubs removed | 280/280, no failures/skips |
| Separate Android JSON implementation diagnostic | 1/1; observed permissive Android parsing is not a strict-parser guarantee |
| Real Room 2.6.1 processor / native SQLite tests | 14/14 |
| P1 data-integrity regressions | 33/33 |
| Scan gates | 6/6 |
| Trial-script / trial-record Python tests | 21/21 and 59/59 |
| Bundled-tool tests / exact source integrity | 22/22 and passed |
| Native ICU74 semantic wire patterns | 288 accepted, 1152 malformed structural controls rejected |
| New independent fixed task-entry cases | 35/35, including 24 required non-null positives |
| Parent-authored fixed properties | 140/140 |
| Final independent focused task-entry review | 10/10, including 9 required retrievals and 1 safe-null control |

Test counts overlap and must not be added into a claimed online accuracy. Robolectric, native SQLite and native ICU are not physical-device/UI or provider tests.

## Unchanged development audits and limitations

The original 130 known, hand-authored cases were rerun without changing their inputs or expectations. Of 85 cases, 73 pass and 12 remain conservative recall failures. Of 32 independent cases, 21 pass, 9 are safe-null controls and 2 remain positive-recall failures (an existing upper-bound paraphrase and a multi-value listing that no longer inherits unproved sibling values). The additional 13 cases pass. The new multi-value miss is retained explicitly instead of restoring the unsafe whole-row exception. No statistical or representative-quality claim follows from these development fixtures.

The preregistered I test is separate: `continue-20261230/PROTOCOL-I.md` and hash-bound `blind-I.py`. At this document commit I has not been opened. Its eventual first-open result must be reported in the external delivery evidence, including failure; neither passing engineering gates nor producing an APK substitutes for I acceptance. No code may be tuned against I after opening.

## Delivery boundary

Push only `feat/original-plan-completion-v15`, dispatch the experimental build once, require the formal Release step to be skipped, and verify the APK locally against source assets and the previous certificate. Do not merge main, install over the running app, send real provider messages or change default BGE/semantic/feedback switches. The existing debug-key signing policy establishes compatibility, not publisher authenticity. Complete Android Gradle/packaging and APK checks remain separate from the pre-freeze results above.
