# Historical task-checkpoint evidence

The existing production `ChatViewModel.restoreTaskBoard` path rebuilds `TaskCheckpoint` from the original session history, then calls `TodoStore.restore(..., board.items, board.local)`. `TodoSheet` displays its historical status, commit prefix, recent writes, test status and historical artifact locations. None of these fields is a live disk check or tool permission.

## Evidence contract

- Scope must exactly match the committed turn's session, project and binding revision. Callers must supply only that original session's persisted history, never model summaries or a combined-session list. `LLMMessage` does not carry a session id; `rebuildAgentHistory(sid)` remains the trusted history loader.
- The maximum inspected window is 192 original messages, with at most 64 structured parts per row. Tool and DB ids must be bounded and unambiguous within that window. Matching requires an adjacent assistant call / user tool-result row, matching tool name and unique id, and a persisted non-error result. Assistant prose is never evidence.
- The persisted message parser accepts success only as an explicit JSON boolean `true`. Missing, null, string-valued or otherwise malformed success cannot become a successful historical checkpoint or command.
- HEAD is accepted only for narrowly allowlisted, single-command revision queries with a pure hexadecimal response. Test commands are likewise exact single-command forms; chained commands, environment prefixes and arbitrary commands never contribute success.
- A successful test means only that the recorded command exited successfully. It does not mean coverage, test-count sufficiency or current code correctness. Error receipts are classified conservatively as `TIMEOUT` only for the existing executor timeout suffix, otherwise `NOT_OK`. Build/suite categories remain in the enum for compatibility, but are no longer guessed from arbitrary log text. Timeout is still a historical textual wrapper convention, not independently persisted structured failure metadata.
- A later file write/edit, patch, background shell or unrecognized shell receipt makes an earlier test `STALE`, including rejected/private paths, failed/ambiguous writes and operations on explicit continuation turns. Multiple operations in one batch have no trusted execution ordering: a test and a write in one batch are stale. A later independent recognized test can supersede a stale result.
- Safe display paths come only from successful matched `file_write` / `file_edit` receipts with the exact tool-generated first-line shape. Project paths use `project/`, never `workspace/`; workspace and shared roots remain distinct. Foreign projects, traversal, hidden segments, control/format characters, long ids and likely secrets are omitted. Lists are each bounded to five paths. Artifacts are a conservative extension-filtered subset of those successful writes, not arbitrary prose or shell logs.
- These labels are inert text. They are not verified existence, canonical/symlink safety or open/export/download authorization. Existing artifact-center policies still own actual file access.
- Model hints receive only the existing closed-vocabulary task summary/counts, never local paths, artifacts, commit output, logs or historical command lines. No settings, skills, permission grants or model-side instructions are learned from receipts.

## Explicit remaining gaps

1. **History older than 192 rows:** not solved by this change. If the committed owner row or pinned call/result pair falls outside the bounded window, restore fails closed. A bare persisted receipt id does not authenticate a missing original boundary. A future independently persisted, scoped checkpoint anchor would require schema/versioning and rollback semantics; this patch deliberately does not add unbounded scans or imply old boards survived.
2. Commit and test commands operate in the historical shell's working directory, which is not persisted in `ToolResult`. They are shown only as historical command evidence in this project-scoped chat, not as an assertion about the current project repository.
3. Shell-produced binaries, `apply_patch` path summaries and other tool providers do not contribute artifact locations without a narrow structured receipt contract. Patches do invalidate tests. This intentionally loses evidence instead of scraping arbitrary logs.
4. Staleness is conservative for observed modifying receipts; it cannot detect out-of-band filesystem changes. UI always states historical/not rechecked.
5. Unit tests exercise production checkpoint extraction, parser and TodoStore plus source-wiring guards. Full Android/Compose/instrumented build was not run in this environment (no configured Android SDK).

## Verification

From repository root:

```sh
_JAVA_OPTIONS='-Xmx448m -XX:+UseSerialGC -XX:ActiveProcessorCount=2 -XX:TieredStopAtLevel=1' \
KOTLINC=/tmp/kotlinc/bin/kotlinc sh scripts/test-turn-intent-jvm.sh

_JAVA_OPTIONS='-Xmx448m -XX:+UseSerialGC -XX:ActiveProcessorCount=2 -XX:TieredStopAtLevel=1' \
python3 scripts/p1-regression/run.py

sh scripts/scan/scan.sh
```

Observed: JVM `OK (431 tests)` (419 baseline +12); P1 editor/workflow/artifact scenarios and all seven production-method draft lifecycle groups passed; static scan `6 passed, 0 failed`. Pre-existing compiler warnings remain in `ToolLoopDetector` (shadowed extensions) and `BackupFormat` (experimental serialization opt-in). Existing locale translation coverage warnings are not new failures. No heldout acceptance data was opened, no shared source tree was modified, no git branch/commit/push operation was performed.
