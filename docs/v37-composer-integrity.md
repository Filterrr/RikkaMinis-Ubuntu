# V37 · real composer integrity and bounded offline verification

## Defect in the actual ChatScreen path

Before this change `ChatInputArea` stored large IME edits in a local string and
scheduled `setInputText` after 150 ms. Ordinary/small edits did not cancel that
job, and clear/send/external rewrite could not see it. Consequently an old burst
could overwrite a newer short edit, resurrect a cleared draft, or remain outside
the authoritative approval revision until its timer fired. The V36 shared-host
owner fixture did not execute this production input path.

## Repair

Every real BasicTextField edit now calls the real ChatViewModel IME method, which
publishes owner text and the monotonic approval revision synchronously. The new
`ComposerInputEffects` coalesces only expensive draft persistence and slash/mention
scans; it NEVER writes owner text. External `setInputText` cancels its pending
identity, and delayed/cancelled callbacks compare identity plus current text. A
new edit, clear, external rewrite, or A→B→A cannot replay an old effect. Selection
only updates a pending caret without restarting its deadline or writing disk.
Send gestures read the latest owner instead of captured composition text, and
submit/pause/disposal flush pending effects exactly once. Existing draft length
caps, ordered Room writes, and explicit caret intent remain.

## Verification levels (do not conflate)

- Eleven deterministic JVM effect-queue scenarios exercise ordinary edit, clear,
  external rewrite, ABA, late noncancellable continuations, 30-burst coalescing,
  flush-once, pending caret, clamping and mismatched owner.
- Static production wiring assertions guard the actual BasicTextField→owner call,
  synchronous revision/text ordering, external cancellation and live-text sends.
- Existing P1 real-method draft/SQLite tests include the actual new effect helper,
  not a replacement queue. These are not the full ChatViewModel/Android runtime.
- A dedicated full-chat offline variant compiles/renders the actual complete
  ChatScreen, ChatViewModel and production adapter against real Room with synthetic
  data. The checked API35 emulator runs below establish only their recorded
  offline methods, not arbitrary production startup, provider or device coverage.

## Continuation fixes and retained first failures

First full-chat CI `53146733925`, commit `61523c44`, actually compiled all production sources
and instrumentation and passed the post-build input freeze. It did not run instrumentation:
the strict final APK gate correctly rejected a transitive
`com.google.android.gms.common.api.GoogleApiActivity` from Play Services. The next candidate
removes that Activity in the verification-only manifest overlay; the one-Activity final APK
allowlist remains unchanged and has an explicit regression for this real failure.

The first local full gate's 12-writer memory regression also failed after successful independent
UUID/write checks. Timestamped full-section identities allowed different-second copies to escape
revocation. The candidate adds separately persisted, explicitly previewed scope-local body
revocation, preserves old IDs/locators and documents v1 exact-only migration limits in
`v37-body-revocation.md`. It also closes the reviewed task-recall/lifecycle segmentation mismatch.
Original failed CI/archive and local results must be preserved, not overwritten or relabeled.

Second full-chat CI `53154134685`, commit `f3d3b61b`, passed full-source compilation,
post-build freeze, the unchanged APK isolation gate and both v2 signatures. All eight
instrumentation methods ran: six passed, while the short-burst method hit a cross-thread
`SnapshotStateObserver` exception and the clear-burst method did not receive its second
edit. Its original failure/archive is retained.

The test-only continuation uses Compose 1.9.1's `performSemanticsAction`: its documented
implementation reads the live node action and invokes it inside `runOnUiThread`. Merely
fetching `node.config[action]` on the instrumentation thread can observe layout state on
that wrong thread, even when the saved callback is later invoked with `runOnIdle`. The
stale-approval callback is now captured the same safe way and still replayed after real
editor invalidation. For the clear burst, the initial draft is nonempty: the legacy
`BasicTextField(TextFieldValue)` wrapper suppresses a value exactly equal to its captured
frame input, so empty → long → empty through one saved SetText action did not deliver
that last clear to application code. Both long/short and long/clear callbacks must now
advance the real owner revision twice, update its text within the same UI turn, and
retain their final text after the original 150 ms effect window. No owner setter, fake
input port, skipped method or weakened final assertion replaces those editor actions.
This is an application callback race regression, not proof of arbitrary IME/selection
or framework-internal same-frame ABA behavior.

Third full-chat CI `53159714239`, commit `2032c51b`, compiled and passed APK
preflight but timed out after twenty minutes in the short-burst method, after only
the preference method completed. Its 128474509-byte archive is retained as failure.
The official action helper also calls `requireSemantics` on the test thread before
its UI-thread invocation; it was therefore not a complete guarantee that live config
was read only on Main. The next test-only candidate captures only the semantics node
outside Main, reads and invokes its action entirely inside one `runOnIdle` block,
and logs each boundary. Both edits and all original owner/revision/final-state assertions
remain. This is a candidate explanation, not a proven cause of that timeout. A tighter
eight-minute failure timeout now collects the synthetic Java thread dump rather than
blindly waiting twenty minutes again. No timeout or missing test is accepted as success.

Fourth full-chat CI `53205704758`, commit `fc2ba840`, finished all eight
methods with five passing and three failing, not a timeout. Both burst failures
point into the real initial-row `scrollToItem` at `ChatScreen.kt:3507`, resumed
through the test continuation interceptors on a CoroutineScheduler Worker. The
short-edit callback itself ran on Main and its captured owner witness remained
`short`, revision 2; that is not a passing test or evidence of a text rollback.
The ordinary-edit failure reports an observer conflict with previous thread 45,
whose identity is not dynamically established. The complete 128943802-byte failed
archive was downloaded, matched to GitHub SHA-256, and preserved unchanged.

The next test-only candidate supplies `StandardTestDispatcher()` through the
official 1.9.1 rule `effectContext` API. The default is an unconfined test
dispatcher, whose non-dispatching continuation wrapper can resume a composition
effect on the worker completing `withContext(Default)`. The queued dispatcher is
driven by the existing MainTestClock on Main; no test manually pumps its scheduler
from a background thread. No production scroll, owner, assertion or thread check
is replaced or disabled. Each isolated host also executes an actual composition
Default round trip; all eight methods assert that its worker differs from Main
and its continuation returns to Main, with the thread IDs included in run-bound
JSON witnesses and checked by the runner. The real owner debounce still uses the
original wall-time wait. Host checks are not API35 runtime proof: the candidate
requires a fresh full eight-method passing archive before acceptance.

Fifth full-chat CI `53208548215`, commit `a1789170`, passed all eight
original methods. The 129136648-byte archive SHA-256 is
`778ee867b9570eab4c6de2074a683725a208ed10b360c27d5c7e0320bf907f14`.
Local independent replay of the evidence checks bound 1840 Git inputs, 34 report
hashes, raw method start/pass events, all screenshot/witness challenges, manifests
and both v2 signatures. A separate read-only review reproduced the narrow checks;
it did not rerun the emulator. JUnit is derived from the same raw instrumentation,
and the thread witness is a host composition probe, not instrumentation in every
production UI continuation. No phone installation was performed by local review;
CI did install the isolated pair on its ephemeral emulator.

The first full-App candidate `53210049386` (#828) then correctly failed its
full unit-test gate: 6297 reported cases, one failure and eleven skipped cases.
`PorcelainLayoutWiringTest` still required the pre-V37 captured-text expression
`performSendOrEnqueue(inputText)`, contrary to the already device-tested live-owner
send path. The exact original Kotlin test was compiled locally and reproduced the
same line-153 failure (13 methods, one failure). Only this stale source guard is
updated: enabled/indication/clip/no-long-click checks remain, with additional
checks requiring live-owner lookup, effect flushing, production adapter wiring,
and rejection of the old captured-text call. The same complete 13-method class
then passed. No production source or original eight instrumented method body is
changed for this correction. A fresh commit must repeat both remote workflows;
the failed full-App run is retained and must never be labeled delivered.

## Frozen pre-merge acceptance and complete APK delivery

The sixth full-chat run [53211862129](https://github.com/Filterrr/RikkaMinis-Ubuntu/actions/runs/53211862129)
passed the same eight original methods at commit
`a78930dcf4f9932fea7a52a4225d117b18d08498`, tree
`755e6f1a05a766f36da0646dfaaa4b225ddacc38`. Its 129128202-byte original archive
SHA-256 is `f46966959b363f572b0e0b842f9f9cebcad83959df88ae9ed4cd95a26ed4cdd1`.
An independent local evidence replay rechecked 1840 Git inputs, 34 evidence-file
hashes, eight raw instrumentation methods, eight screenshots and per-method
UUID/nonce witnesses, final zero-permission manifests and both v2 signatures.
The local continuous engineering gate also passed 13/13 stages with unchanged
inputs: JVM 1026, API35 Robolectric 718 and generated Room/SQLite 47. These sets
overlap and must not be summed.

The same commit's complete release-variant APK
[build #829 / run 53211865761](https://github.com/Filterrr/RikkaMinis-Ubuntu/actions/runs/53211865761)
completed successfully. The original artifact digest, full unit-test/P1/compile
logs, R8 task, package/version/arm64 ABI, bundled assets and v2 signature were
checked locally. The APK is 108917013 bytes; SHA-256
`0d13b937b93711c5dac3d2e892143d703d50faa2664c7928a1be4f7bc315d5d1`.
Its signer matches build #816. Isolated host/test activities and thread probes
are absent from its DEX. Release staging/publication were skipped; neither this
APK nor the verification pair was installed on the physical device.

## Synchronizing this PR with the newer shared-core main

After that frozen acceptance, main advanced to `f27a4fbc` with the desktop/shared
workspace. This branch merges that main without rewriting either history. The
only textual merge conflict was the P1 source-list relocation: the resolution
keeps main's offline `--check-sources` and canonical shared ThinkingLevel while
retaining the actual `ComposerInputEffects` dependency. Existing shared modules,
desktop sources and the unified build workflow are not reverted.

The full-chat source freeze already inventories tracked `src/shared` inputs; its
unexpected compiler-input scan now also rejects ignored/untracked shared-core
Kotlin, Java and resources, with negative regression coverage. New head/merge
verification results belong to their own commit and CI run. The pre-merge
numbers/APK above are historical evidence, not acceptance of the updated tree;
never relabel them as a rerun after main synchronization.

No live model request, user credentials, phone install, default setting or main /
Release mutation belongs to this work. Four-metric real effectiveness remains
outside synthetic verification. The offline full-chat variant will intentionally
avoid MinisApp startup, privileged system services and ARM64 sandbox execution;
full-chat-path execution is still not complete production application startup.
