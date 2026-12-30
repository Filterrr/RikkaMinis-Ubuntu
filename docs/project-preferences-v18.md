# V18 auditable project preferences

## Scope and guarantees

This change preserves the fixed ReplyKey/ReplyChoice vocabulary, current-turn filtering, and exact provider hint strings. It does not add arbitrary learned instructions, authorization, ranking votes, or general semantic understanding.

Production ChatViewModel injects a dedicated Room ReplyStorage into ProjectActions and request-time preference reads. No library is opened by a memory-disabled preference request: ReplyStorage is lazy and the existing project/session/memory gates precede all snapshots.

The separate noBackupFilesDir/project-replies.db database contains:

- project_reply_heads: one project ID and UUID revision, including cleared/imported-empty projects;
- project_reply_events: immutable-by-API SET/REMOVE/CLEAR/LEGACY_IMPORT audit rows and a globally unique confirmation identity;
- project_reply_active: active materialized values, linked to the establishing event.

RoomReplyStorage reads/validates the whole project snapshot and checks that audit replay equals the materialized state. SQL compare-and-set advances the head in the same transaction that appends the audit and replaces the active rows. No destructive migration or corruption recovery is enabled. Unknown enum values, malformed approval metadata, inconsistent audit/materialization, broken SQLite, and bad legacy checksums fail closed; they are not a signal to retry legacy or reset the store. A bounded 100,000-event limit refuses further writes rather than trimming history silently.

## Honest provenance and stale approvals

Preferences dialogs have independent UUID confirmation IDs. Only the existing pendingPreferences identity CAS plus valid(scope, project, composer revision, memory) path creates local approval events. Copies, duplicate callbacks, old dialogs, binding/composer A→B→A and stale profile revisions fail. The constructor retains the first four parameter positions; lookup remains the trailing lambda and an overload retains the original five-positional-argument form.

The source is LOCAL_COMPOSER_APPROVAL with captured session/draft ID, binding revision, composer revision and draft flag. A draft session identifier is expressly not a saved user message identifier. No chat message ID is invented, including intercepted /prefs and locally handled proposals. The UI displays local confirmation versus old import and its time. Provider hints include none of this metadata.

## Migration, revocation and retirement

R1/R2/R3 are loaded through the existing bounded, no-follow, CRC/canonical-encoding parser exactly once per persisted project head. Imported rows have LEGACY_IMPORT provenance and no confirmation ID; their timestamp is the time imported, not an asserted historical confirmation time.

Legacy bytes deliberately remain untouched after import. This is intentional: successful nested Room transactions may still be rolled back by an outer caller. The committed head is the import marker, not deletion of old bytes. Subsequent edits to legacy files cannot resurrect cleared/removed preferences. Damaged legacy bytes remain available for diagnosis, but are not trusted.

Project retirement installs its durable block marker before cleanup. ProjectStore writes an explicit retirement-only legacy tombstone under the durable marker (without parsing ignored legacy bytes), and, under the retirement lock, purges the dedicated preference Room rows alongside lessons. The marker prevents stale readers/writers and prevents import resurrection even after the Room rows are physically removed. User workspace files are unchanged. The dedicated database resides under noBackupFilesDir, outside workspace/ordinary memory backup.

## Tests and limitations

Added host class: ProjectPreferencesTest (approval provenance, single use/copies/ABA, zero reads with memory off, CAS, clear/remove, stale and corrupt storage).

Added Android instrumentation class: ProjectReplyStorageInstrumentedTest (actual generated Room DAO/SQLite: R1/R2/R3 imports/reopen/isolation, clear/remove persistence, nested transaction rollback, parallel writers, retirement after ignored legacy corruption, bad CRC/schema, unknown persisted key/choice/action/provenance without fallback or audit mutation, inconsistent active state and broken database).

Earlier staged verification passed 704 host tests and 7/7 preference Room tests. These are historical development results, not the final integrated-source count. The final continuation reruns the full host suite, API35 platform suite and actual Room 2.6.1 processor/native SQLite gates with source hashes and no skips; the closeout acceptance document records the exact final results. Native API35 Robolectric is not physical-device execution. Compose rendering, running-app installation, live-provider effects and long-term benefits are separate gates.
