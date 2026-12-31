# V34 — correction and learning integrity

* Resolve both ends of a correction in the same option group. Reject self-contradictions and ask when a reference cannot be resolved. The high-impact guard still applies.
* Keep record-managed topics identity-managed after Undo, Forget and Clear. A fresh link requires a current, explicit, whole-record choice in the dialog, action handler and storage mutation. A slash command stays local; a natural correction can instead be sent once without saving. The selected record is not itself a fact confirmation. Review and audit labels are provided in English and Chinese.
* Resolve the original meaning graph before considering votes. Direct independent votes remain direct. Inherited feedback must come from the terminal topic through fully approved hops, not a partially filtered chain. Bound, unavailable and withdrawn meanings cannot silently trigger analogous suggestions.
* All ranking modes revalidate the whole project lesson snapshot before dispatch. A failed initial project read disables automatic daily recall for this attempt, not ordinary chat. The independently read policy must match the initial snapshot before recall. A prepared project fragment without a verifiable snapshot is rejected. A virgin non-null book with no version is valid; unbound chats do not require project storage.

## Offline regression scope

`LearningClosureTest` injects a transient storage read error, recovers independently, recalls a synthetic daily entry, pauses the prepared attempt, clears the association and checks that the stale fragment is rejected. Separate checks cover changed policy snapshots, disabled/unbound memory and the request call site. `BindingReapprovalTest` separates local-only, send-once, save-and-send, stale and cancelled callbacks. `OptionCorrectionTest` covers contradictions and numeric combinations. `ProjectRecordBindingInstrumentedTest` adds persistence and reopen checks.

Run `scripts/test-turn-intent-jvm.sh` with the dependencies documented by that script. Host-side tests and the source wiring guard do not run Compose on a physical device, contact a model, measure user outcomes or establish an atomic transaction with network dispatch. No model, ranking, memory or trial default is changed.
