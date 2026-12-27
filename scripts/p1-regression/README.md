# P1 data-integrity regression harness

Run from the repository root:

```sh
python3 scripts/p1-regression/run.py
```

Requires Java 17 (set `JAVA_HOME` when needed), Python 3 and network access for the first dependency download. Kotlin compiler 2.1.0 and Maven JARs are cached in `P1_TOOLCHAIN` (default `/tmp/rma`). CI runs this after the full Gradle unit test suite and before instrumented-test compilation / release APK assembly.

The regression groups cover:

- Editor: input during a suspended save, duplicate saves, stale disk base, asynchronous selection changes, shortened-body candidate invalidation, late responses, reload invalidation, BOM/CRLF byte preservation.
- Workflow: fresh database rows expose an executable first step, duplicate clicks, next pending steps and manual confirmation, terminal-state persistence, mandatory acceptance failure, optional-step progression.
- Artifacts: project load/save/rollback with a same-named workspace file, export with the same root contract, session ownership and unknown-root rejection.
- Project deletion: the real `ProjectStore` clears only the deleted project's `ProjectReplies`, detaches its session, and preserves project and workspace files. The Android fixture provides a private `noBackupFilesDir`; `TurnInput` is a test-only data shape for `TaskFocus`, not a replacement for preference storage.
- Chat draft: full 14,009-character promotion/reopen, edits during insert, insert/post-insert/update failures and retries, serialized edits/clear, input-before-load protection.

The editor, artifact and workflow scenarios compile and execute the **actual production ViewModel files**, the original DAO `@Query` SQL, the original DDL, real filesystem operations and SQLite JDBC 3.45.1.0. `Db.kt` only binds the original DAO SQL to JDBC and provides an isolated minimum chat table. Android Context/lifecycle/Room annotations, FileProvider and the model gateway are fixtures. No live app database, account, provider, or device UI is used.

`generate_draft.py` extracts the named methods and restore block from the current large ChatViewModel, without rewriting their bodies, and supplies a small isolated SQLite repository / controllable session-creation fixture. This validates those production methods, not the complete Android ChatViewModel or Compose screen.

The fixture `.kt` files live outside Android source sets and must never be packaged into the app. Full Gradle tests/Room processing and Android instrumentation compilation remain separate required build gates.
