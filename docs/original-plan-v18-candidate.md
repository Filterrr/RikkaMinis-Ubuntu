# V18 frozen experimental candidate — pre-acceptance record

## Purpose and authorization boundary

This candidate continues original user request to make project-local assistance better at understanding intended tasks and learning from explicitly confirmed use. It closes the adopted plan's concrete preference provenance/Room gap and adds bounded confirmed-literal meaning composition and safer evidence recall. It does not establish general NLU or autonomous learning from model/tool output.

Experimental branch only: `feat/original-plan-v18-finish`. Baseline is V17 `dd3d84fd6a34600e3a2986ad6a221b7a9fd0bcae`. No main merge/push, formal Release replacement, current-device app install/start, provider request or default-mode change is part of this delivery.

## Implemented closure

- Preferences: fixed existing vocabulary/hints; dedicated Room audit/head/materialization transaction; honest local composer approval provenance; exactly-once confirmation; stale composer/scope/profile rejection; remove/clear tombstones; one-time R1/R2/R3 import; no legacy fallback on corruption/unknown persisted enum; retirement cleanup.
- Meanings: finite same-project whole-label chains composed only from separately confirmed associations; cycles/ambiguity/revoked or duplicate provenance fail closed; explicit undo restores its prior terminal without reviving revoked sources. Method OK/FAIL feedback cannot change these literal meaning permissions.
- Recall: preserve withdrawn/uncertain/expired/not-yet-effective qualifiers; validate explicit dates; literal repeated-character price subjects; keep complete original evidence and output budget.
- Existing tests are retained. New explicit host runner and P1 dependency entries compile the new code; host database/platform stubs do not replace real Room or full-app gates.

Details: [preferences](project-preferences-v18.md), [meanings](original-plan-v18-meanings.md), and the existing original-plan V17 documents.

## Engineering gates executed before this source freeze

Exact project-local evidence: `v18-closeout/validation/` (sibling of the source repository in the bound project).

| Gate | Result |
|---|---:|
| Host JVM regression | 722 tests, 0 failures |
| API35 platform regression (Android/AndroidX host stubs stripped) | 415 tests, 0 failures/ignores/assumptions |
| Actual Room 2.6.1 KAPT/generated DAO + API35 native SQLite | 31 tests, 0 failures/ignores/assumptions |
| P1 data integrity | pass, all 7 production-method lifecycle groups |
| Structural scanner | 6 passed, 0 failed |
| Trial/evidence tooling | 21 + 59 tests passed |
| Bundled download tooling | 22 tests passed |
| Asset consistency, resource XML, diff whitespace | pass |
| Source fingerprints before/after all gates | identical |

The actual Room run includes unchanged #776 byte-compatibility tests (7), lesson storage (7), meaning lifecycle (6), preference storage (8), and preference lifecycle (3). New preference storage coverage mutates each persisted enum column to an unknown value and checks no fallback, audit rewrite or legacy mutation. A medium-severity final review finding was first reproduced by 2 failing new tests, then fixed; both OK/FAIL feedback orderings survive Room reopen, manual/automatic recall and hints. Failed and interrupted attempts are retained separately, not overwritten as one clean first attempt.

Generic android-dev doctor reports NEED_BOOTSTRAP for its historical local-SDK paths. This is not a local full APK build claim. Cached Java17/Kotlin, actual Room processor and pinned offline Robolectric API35/native SQLite perform the gates above. Whole-app Android build uses the existing x86_64 CI workflow as a separate gate.

## Fresh independent acceptance protocol — still unopened at freeze

Package seal (SHA-256 of SHA256SUMS): `ce23f3511e8e5ac232cc9c231429af3350ef9a1bb006c0b093995e05ad4f820d`.

The independent author used only the public contract, not candidate production or prior test literals. Only public runner/scorer/selftests have been reviewed; public stub selftests passed 155 checks/70 actual Kotlin stub calls. These are **not product scores**. The package has 104 synthetic scenes with 4 dependent order permutations each: 63 answerable, 33 supported-negative, 8 out-of-contract probes. Strict acceptance requires every execution to pass. Freeze both clean full Git roots and source inventories together before exclusive FIRST_OPEN; run both roles once; reveal only after BOTH_FINISHED. No tuning on this acceptance after reveal. The old V17 85/94 remains an unchanged failed historical acceptance and is not rescored or relabeled.

The final recall outcome and Android CI/APK evidence are intentionally not preclaimed here; they belong to the post-freeze closeout report pinned to this commit.

## Gates that remain separate

- Native API35 host execution is not physical Compose/project-switch UI evidence.
- CI instrumented-test compilation is not a device instrumented run.
- APK signatures/ZIP/assets/DEX markers establish packaging facts, not runtime semantics or authorship when using the retained debug signing identity.
- No live-provider or long-term task-success/user-benefit study is claimed. The evidence review gate must remain conservative, not be forced green from file hashes.
- Literal chain inheritance is not binding an explicitly selected stable memory-record identity, arbitrary cross-record semantic supersession, or unrestricted cross-task experience induction.
