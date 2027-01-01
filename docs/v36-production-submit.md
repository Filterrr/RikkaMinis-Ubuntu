# V36 · Shared production submit host and run-bound evidence

## What changes

`ProjectActionDialogs.kt` owns the production `rememberProjectSubmit` implementation
through a narrow `ProjectSubmitPort`. `ProjectSubmitViewModel.kt` adapts the actual
ChatViewModel flows and actions without copied state. The full application keeps its
existing `TrialPanel`; the standalone host supplies an empty slot. The same host
handles lesson/preference/resume dialogs, duplicate gestures, stale callbacks,
composition disposal and lifecycle cancellation.

The owner publishes a monotonic composer revision in addition to the text flow.
Text edits, actual attachment-list changes and manual memory toggles all advance
that revision. A→B→A within one UI turn cannot make a previously captured approval
valid again. Attachment add/remove/clear, chat clearing and no-provider restoration
all use one versioned helper. Same-list updates do not create spurious revisions.
Both asynchronous entry paths establish their cancellation `try/finally` before
dispatch, so a cancellation before the first suspension cannot strand `busy=true`.
They explicitly use `Dispatchers.Main.immediate` for continuation resumption:
the first real emulator round exposed saved-action Toast calls resuming on an IO
worker under the Compose test interceptor. The correction covers state, send and
navigation effects, not just Toast. Captured send/open callbacks assert the actual
Android main Looper. The failed first-round archive is retained independently;
this documents the failure and repair, not a claim of full-app reproduction.

## Planned runtime coverage, not a result declaration

The exact manifest pins 12 existing dialog methods, 18 shared-host methods and
three separately invoked restart methods. The added host cases use a real Compose
text field, owner StateFlows, real production ProjectActions, generated Room DAOs,
Android SQLite and synthetic memory records. They cover save/send-once/cancel,
exact record trace, text and attachment/memory ABA, project changes, repeated entry,
session-load/preparation/confirmation cancellation, disposal, preferences and
resume-without-send. Footer controls are clicked directly; only scroll-area
controls use `performScrollTo()`.

Saved old callbacks are intentionally invoked after invalidation to prove they
cannot write or send. The attachment/memory ABA cases deliberately drive the owner
state synchronously while the modal dialog is open; they test external owner
changes, not a claim that a user can physically tap behind a modal window.

## Evidence contract

The standalone workflow is branch-restricted to `feat/v36-production-submit` and
uses read-only credentials. It refuses physical devices, existing target installs,
network permissions, alternate identities, unexpected native entries, stale report
files, missing/extra/failed/skipped methods and changed frozen inputs. The fixed
production Compose BOM and official pinned x86_64 graphics dependency are unchanged.

Five instrumentation invocations run UI, shared host, seed, restart and revoked
restart. Three restart phases export record/approval identity, PID and process UUID.
The runner supplies the frozen run UUID and a fresh per-phase challenge; exported
witnesses must match both. Restart methods reject a witness from another run or a
reused challenge. Raw phase outputs, derived JUnit and immediately collected
witnesses must stay present and byte-identical through final validation. Final
validation reparses each phase rather than merely hashing whatever files remain.
This prevents accidental stale/mixed-run attribution and tested tampering; it does
not authenticate a malicious runner or make dependency resolution hermetic.

## Boundaries that remain

- The standalone Android module compiles the shared host, not ChatViewModel,
  ProjectSubmitViewModel or the full ChatScreen. Its `HostPort` supplies no plan or
  option choices, so these branches are not claimed as runtime-covered here.
- A separate feature-ref full-app build can validate production adapter compilation,
  but compilation is not full-app lifecycle/provider integration.
- Captured send/open events are not network requests. Neither app credentials nor
  user data, mounted files, backups or provider requests are used.
- x86_64 API35 emulation is not ARM64/OEM, device reboot, complete-app cold-start or
  long-term usage coverage. No four-metric effectiveness result follows.
- Cancellation before persistence is tested at a deterministic suspension point.
  It does not promise rollback of an already-started disk transaction.
- Test counts, successful runs, archive digests and local rechecks belong in the
  accompanying final report, not inferred from this design document.
