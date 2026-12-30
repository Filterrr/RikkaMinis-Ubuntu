# Historical task-checkpoint evidence

The existing production `ChatViewModel.restoreTaskBoard` path rebuilds `TaskCheckpoint` from the original session history, then calls `TodoStore.restore(..., board.items, board.local)`. `TodoSheet` displays its historical status, commit prefix, recent writes, test status and historical artifact locations. None of these fields is a live disk check or tool permission.

## Evidence contract

- Scope must exactly match the committed turn's session, project and binding revision. Callers must supply only that original session's persisted history, never model summaries or a combined-session list. `LLMMessage` does not carry a session id; `rebuildAgentHistory(sid)` remains the trusted history loader.
- Restoration builds one linear index of the **whole original session**, capped at 4,096 rows, 16,384 structured parts total and 64 parts per row. It no longer authenticates only the last 192 rows. Tool and DB ids are bounded and must be unambiguous across this complete indexed history, so an old duplicate cannot disappear outside a suffix. Any cap overflow fails closed, even if the recent tail looks valid. The already loaded original messages are not copied or re-parsed; maps retain bounded ids/counts/positions only. Matching requires an adjacent assistant call / user tool-result row, matching tool name and unique id, and a persisted non-error result. Assistant prose is never evidence.
- The board and current owner must have an original, uniquely identified plain-text user boundary. Explicit continuations may cross only other explicit continuations; orphan continuations, missing roots, summaries and attached/mixed tool content cannot authenticate an owner. A bare persisted receipt id never supplies a missing boundary.
- The persisted message parser accepts success only as an explicit JSON boolean `true`. Missing, null, string-valued or otherwise malformed success cannot become a successful historical checkpoint or command.
- HEAD is accepted only for narrowly allowlisted, single-command revision queries with a pure hexadecimal response. Test commands are likewise exact single-command forms; chained commands, environment prefixes and arbitrary commands never contribute success.
- A successful test means only that the recorded command exited successfully. It does not mean coverage, test-count sufficiency or current code correctness. Error receipts are classified conservatively as `TIMEOUT` only for the existing executor timeout suffix, otherwise `NOT_OK`. Build/suite categories remain in the enum for compatibility, but are no longer guessed from arbitrary log text. Timeout is still a historical textual wrapper convention, not independently persisted structured failure metadata.
- A later file write/edit, patch, background shell or unrecognized shell receipt makes an earlier test `STALE`, including rejected/private paths, failed/ambiguous writes and operations on explicit continuation turns. Multiple operations in one batch have no trusted execution ordering: a test and a write in one batch are stale. A later independent recognized test can supersede a stale result.
- A new acknowledged todo list on an explicit continuation replaces the displayed board but not the verified original task boundary. Historical revision, test and artifact receipts remain visible across that board update; all later observed writes still invalidate earlier tests. An intervening new task does not inherit those receipts, and global duplicate-id checks still apply.
- Safe display paths come only from successful matched `file_write` / `file_edit` receipts with the exact tool-generated first-line shape. Project paths use `project/`, never `workspace/`; workspace and shared roots remain distinct. Foreign projects, traversal, hidden segments, control/format characters, long ids and likely secrets are omitted. Lists are each bounded to five paths. Artifacts are a conservative extension-filtered subset of those successful writes, not arbitrary prose or shell logs.
- These labels are inert text. They are not verified existence, canonical/symlink safety or open/export/download authorization. Existing artifact-center policies still own actual file access.
- Model hints receive only the existing closed-vocabulary task summary/counts, never local paths, artifacts, commit output, logs or historical command lines. No settings, skills, permission grants or model-side instructions are learned from receipts.

## Explicit remaining gaps

1. **Very long or missing history:** original owners and pinned pairs older than 192 rows now restore when the full original session is available within the explicit caps. More than 4,096 rows / 16,384 parts still fails closed; there is no unbounded scan or new durable snapshot schema. Missing original task roots or pairs cannot be reconstructed from a summary. `loadContextHistory(sid)` currently loads all persisted session messages without a row cut; provider-side token trimming/compaction is separate. This caller boundary is required: a fabricated mixed-session list or truncated list is not self-authenticating because `LLMMessage` has no per-row session id.
2. Commit and test commands operate in the historical shell's working directory, which is not persisted in `ToolResult`. They are shown only as historical command evidence in this project-scoped chat, not as an assertion about the current project repository.
3. Shell-produced binaries, `apply_patch` path summaries and other tool providers do not contribute artifact locations without a narrow structured receipt contract. Patches do invalidate tests. This intentionally loses evidence instead of scraping arbitrary logs.
4. Staleness is conservative for observed modifying receipts; it cannot detect out-of-band filesystem changes. UI always states historical/not rechecked.
5. Unit tests exercise production checkpoint extraction, parser and TodoStore plus source-wiring guards. Local API35/Room tests do not execute full Compose UI or a physical device; full Android/Compose build and instrumented-test compilation are separate CI gates.

## Verification

From repository root:

```sh
_JAVA_OPTIONS='-Xmx448m -XX:+UseSerialGC -XX:ActiveProcessorCount=2 -XX:TieredStopAtLevel=1' \
KOTLINC=/tmp/kotlinc/bin/kotlinc sh scripts/test-turn-intent-jvm.sh

_JAVA_OPTIONS='-Xmx448m -XX:+UseSerialGC -XX:ActiveProcessorCount=2 -XX:TieredStopAtLevel=1' \
python3 scripts/p1-regression/run.py

sh scripts/scan/scan.sh
```

Observed before experimental APK dispatch: current integrated JVM `OK (472 tests)` (419 baseline plus 53 integrated regressions), P1 `33` scenarios plus all seven production-method lifecycle groups passed, static scan `6 passed, 0 failed`, Python `43` tests passed, API35 Robolectric `86` regressions passed (zero failures/skips), and Room/native SQLite `14` tests passed. Source fingerprints prevent the host harness from silently reusing a jar after Kotlin edits. Native ICU74 separately accepted 288 valid protocol shapes and rejected 1,152 malformed structural controls; Robolectric Java Regex alone is not an ICU-equivalence check. These are engineering regressions, not real-device UI, live model or long-term quality evidence. Full app/build status belongs to the pinned Actions run and external delivery evidence, not this host-only test count. Pre-existing compiler and translation warnings remain. No heldout-I acceptance data was opened and no APK was installed.
