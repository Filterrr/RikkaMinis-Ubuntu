# V37: scope-local explicit body revocation

## Identity is unchanged

`fingerprint(section)` still hashes the normalized **complete section**, including its timestamp.
`occurrence` still disambiguates identical sections within one file. UUID generation and
`RecordBinding` checks are unchanged. Body keys are not locators, aliases, ranks or semantic matches.

## New human approval policy

Only a newly prepared and explicitly approved `MemoryChange.Revoke` writes a
`revokedBodyFingerprint` on its target record. Only that target changes persisted state to
REVOKED. Other active same-body records retain their UUID, fingerprint, occurrence, timestamps
and ACTIVE state, but become ineffective through derived `REVOKED_IDENTICAL_BODY` invalidation.
The preview lists every changed persisted record and every live record whose effective status or
invalidation changes, with complete before/after originals and status labels.
`MemoryApproval.blocksFutureIdenticalBody` is read-only and derived from the Revoke operation.
The English and Chinese warning precedes the review checkbox.

The key policy is `stamped-body-v1`:

1. Normalize CRLF and bare CR to LF.
2. Remove at most one offset-zero line matching exactly
   `<!-- YYYY-MM-DD HH:MM:SS -->` **including its following LF**. Indented markers,
   embedded markers and marker text without a following newline are not removed.
3. Apply the existing `trimEnd` behavior to the remaining body.
4. SHA-256 the UTF-8 bytes of `stamped-body-v1` + LF + remaining body.

No case, internal whitespace, comment, Unicode, synonym or scope folding occurs.
A second timestamp-looking line is body content, not another wrapper to strip.
No key is inferred from PENDING, validity, SUPERSEDED, old editor removal or whole-file deletion.
Those paths retain the historical exact-section exclusions. The exclusion predicate, list,
binding checks, task recall, recent injection, rollup safety and manual status all observe
scope-local body revocation. Global/user-owned text and other scopes are not reclassified.

## Storage and migration limits

Schema v2 requires root `bodyKeyAlgorithm: "stamped-body-v1"` and requires
`revokedBodyFingerprint` on **every** record. Absence of a body key is explicit JSON null.
A non-null key must be a lowercase 64-hex hash and the record must be REVOKED.
Unknown versions (including 3), algorithms, fields, malformed types and missing required fields
are rejected. When an exact file/fingerprint/occurrence original is available, both normal reads
and incoming restore validate the stored key against that original before any write.
A detached hash cannot be recomputed without its source; its validated tombstone is retained,
not silently downgraded. Corrupt reads fail closed for automatic recall and refuse normal writes.

Strict v1 root/record parsing is retained with **no** new fields accepted. Read-only listing
does not migrate sidecar bytes. An otherwise permitted normal write or portable export may emit
v2, retaining IDs, locators and old tombstones with null keys. Old keyless REVOKED rows are labeled
`revocation=exact source only`. **There is no lossless full migration of old revocations.**
In particular, detached v1 tombstones cannot reveal the old body from a section hash. They continue
to exclude exact sections only. A fresh preview of a present eligible original and a new human
Revoke are required to authorize the broader body policy; no historical approval is retroactively
upgraded. Already inactive history is not made activatable or rebound by this change.

Tombstones are preserved across deleting all originals, restart, later appends, export and manual
restore into a fresh scope. Restore rebinds scope only; it preserves the body key and identity.
Divergent managed target history is still rejected rather than merged.

## Approval integrity

Before/after blocked sets combine saved detached history with current entries **overriding by ID**.
This avoids stale saved PENDING rows blocking their own Activate preview. Application persists
only actual record metadata changes, never a derived invalidation. Owner, scope, revision and
single-use capability checks remain intact. An append (including a new timestamp with identical
body), source edit, deletion or metadata change after prepare invalidates the approval.

## Validation scope

Added deterministic lifecycle tests seed different fixed seconds directly, covering complete
previews, unchanged identities, list/task/recent/binding suppression, deletion/restart/append,
fresh-scope restore, body normalization boundaries, scope separation, non-Revoke negative cases,
v1 exact-only and detached tombstones, v1-to-v2 identity preservation, malformed/mismatched keys
and restore rejection, canceled/stale/cross-instance/replayed approvals. The existing 12-writer
concurrency test is retained without relaxation. The backup unknown-version test now uses 3.

The first integration review also exposed a pre-existing whole-source boundary mismatch:
recall accepted VT/FF around timestamp markers while lifecycle did not. The unchanged original
could therefore be split after approval and leak a sub-section. A separate frozen regression
was executed against the first patched production jar and failed, then passed after correction.
Recall now uses the lifecycle's space/tab-only marker whitespace and Java MULTILINE line
terminators (LF, CR/CRLF, NEL, LS and PS), preserving non-CR/LF separators rather than rewriting
body bytes. Deterministic tests compare complete normalized section lists across all six newline
forms and verify VT/FF prefix/suffix pseudo-markers cannot leak any revoked source.

Local preflight has actually compiled and run 1026 JVM tests successfully, with source hashes
unchanged during compilation. Three frozen different-second regressions changed from 3 failures
to 3 passes on actual production Repository/Lifecycle/Recall classes; the independent boundary
regression likewise changed from 1 failure to 1 pass. These are synthetic host JVM results,
not API35, Room-generated DAO, complete-chat emulator, physical-device or provider results.
Final frozen full regression and remote Android evidence are reported separately.
