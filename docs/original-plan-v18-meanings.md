# V18: bounded user-confirmed whole-topic meaning inheritance

## What changed

`ProjectMeanings` composes directed, whole-topic ALIAS associations inside one immutable `LessonBook`. Two or more independently confirmed associations can resolve to a terminal label. The resolver is shared by `LessonBook.aliasFor`, `ProjectRecallPolicy.canonical(query): String?`, and `LessonBook.hint`; the existing production canonical callback already feeds both `MemoryTools.executeMemoryGet` and automatic task-daily recall. No provider call, implicit/model learning, inferred persistent edge, new preference, or new default is introduced.

The provider hint lists the separately approved path as project observations, explicitly not instructions or authorization. It does not copy recalled evidence into a new fact. Recall continues to retrieve original daily entries at the terminal literal label. BASELINE and SHADOW keep manual literal meanings while suppressing adaptive method feedback.

## Closed scope and bounds

- At most 96 history rows and 8 directed edges per resolution; existing 2048-record tombstone/source budget and 3 MiB serialized envelope remain.
- Topic/value bounds remain 32/80 UTF-16 units; query matching retains the existing whole-query punctuation and `请` / `帮我` wrappers. No substring replacement, fuzzy matching, reverse edge, or free-form semantic inference.
- NFKC plus locale-independent case folding supplies graph identity. Self-loops, cycles, over-deep writes, and new normalized-key collisions are rejected without mutation. Imported malformed graphs fail closed during resolution too.
- Exact same raw topic retains explicit last-value supersession. Distinct raw topics with the same normalized identity are ambiguous, even if their values happen to agree. No newest-wins tie-breaking repairs that ambiguity.
- Resolve selects the current exact-raw row **before** validating provenance. An invalid/revoked newest row never silently falls back to an older row. Every selected composed edge needs a distinct non-revoked confirmation and, when attached, a valid distinct non-revoked source; trace scope and confirmation must agree.
- Existing null-provenance and deterministic v3 migration approvals retain one-hop read compatibility, but cannot establish any composed path. New saves use the existing v4 confirmation identity.
- Literal content guards apply before hint interpolation, including normalized fullwidth-sensitive strings. Multiline, URLs/punctuation payloads, oversized text, and existing secret markers remain rejected. Literal labels never grant execution authority.

## Lifecycle and persistence

Composer save/once/cancel/stale-scope behavior remains in `ProjectActions` unchanged by this change. Merely parsing a proposal or using “once” never saves an edge.

Forget/source withdrawal suppresses an intermediate rather than silently treating that intermediate as a newly approved terminal. Undo is different: removing a newly appended edge can restore its explicitly prior graph state, including a previous terminal label; its removed approval/source remains revoked. A small `restoredTerminalTopics` set distinguishes that explicit restoration from a withdrawal. Old revoked sources are still checked on every remaining edge. Only an ALIAS add/withdrawal may invalidate a normalized terminal-restoration marker; saving, undoing or forgetting OK/FAIL method feedback with the same topic cannot change literal meaning permissions. New cross-kind regressions cover case/fullwidth-equivalent topics and Room reopen/manual/automatic recall.

The payload preserves the exact L1/L2/L3 read contracts. Unchanged L2/L3 snapshots still encode byte-for-byte as before, including the actual #776 fixture. Local snapshots needing revoked-confirmation IDs use explicit **L4**; Room snapshots needing terminal-restoration metadata use explicit **L5** (Room L3 already stores revoked IDs). L4/L5 retain the new metadata rather than appending an undocumented tail under an old version. Room uses the same chunked transaction API and table schema; no table migration is needed. **Old application builds cannot read an L4/L5 snapshot and must fail closed; binary downgrade of learned state is not supported.** Policy BASELINE rollback is separate and remains supported. Never auto-install/downgrade over a live user's database.

## Engineering tests

New JVM tests:

- `conversation.ProjectMeaningInheritanceTest`: confirmation/once/cancel/project isolation, two/three hops, snapshot consistency, exact wrappers, supersession/undo, intermediate forget, cycles/depth, normalized ambiguity/permutations, duplicate/revoked approvals and sources, source/trace scope, legacy one-hop versus forbidden legacy composition, BASELINE/SHADOW, resource/content bounds, local replay tombstones.
- `data.repository.ProjectMeaningRecallTest`: actual `ProjectActions` confirmations and local storage followed by actual `MemoryTools` and automatic daily recall; terminal originals only, no similar-label evidence, no other-project evidence; terminal replacement, undo, withdrawal, and rollback modes.

The parent owns runner additions and actual Android/Room integration. Add `conversation/ProjectMeanings.kt` to explicit production compilation lists and both new test files/classes to explicit JVM lists. No existing runner was edited here. JVM engineering regression results do not claim sealed-evaluation, Android/device, or live-provider acceptance.
