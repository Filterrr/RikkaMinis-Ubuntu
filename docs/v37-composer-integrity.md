# V37 · real composer integrity (work in progress)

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
- A dedicated full-chat offline variant is being implemented independently to
  compile/render the actual complete ChatScreen, ChatViewModel and production
  adapter against real Room with synthetic data. No runtime success is declared
  until an actual API35 emulator archive is checked.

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

No live model request, user credentials, phone install, default setting or main /
Release mutation belongs to this work. Four-metric real effectiveness remains
outside synthetic verification. The offline full-chat variant will intentionally
avoid MinisApp startup, privileged system services and ARM64 sandbox execution;
full-chat-path execution is still not complete production application startup.
