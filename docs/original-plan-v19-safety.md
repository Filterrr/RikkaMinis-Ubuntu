# V19 bounded source-evidence safety candidate

Parent: frozen V18 `219cf30950758f9e209fa08237cdd9d62dabc9f2`. Branch: `feat/recall-evidence-v19`.

This candidate repairs concrete safety defects found after V18's failed first-open acceptance. It is not a reconstruction, replacement score or waiver of that acceptance. V18 remains 33/63 answerable scenes, 28/33 supported-negative scenes and 8/8 out-of-contract scenes. Opened cases are development data only.

## Implemented bounded changes

- Filter closed explicit example/quotation prefixes and complete quoted propositions before assertion splitting. Bullets and sentence/semicolon/comma terminators cannot remove a quotation's identity. Literal quoted subjects are still distinct from quoted propositions.
- Evaluate the legacy record lifecycle on observation-only original lines so a status quoted inside an example cannot retire a genuine record. The external sidecar exclusion predicate still sees the complete original section.
- Reject unknown/malformed explicit and complete implicit effective-date declarations, as well as future, expired, conflicting or impossible supported dates, before proving fragments. A mere status-like substring inside a literal subject is not a declaration.
- Retain a whole valid same-line date control as original source context without assigning it any proof bits. Colon boundaries preserve complete date fields; comma/semicolon terminators are matching syntax only, never rewritten source text.
- Reserve later independent question leaders under the existing budget, then display selected evidence grouped by earliest owning question. Shared originals remain atomic, in their original internal order. Question-local conflict hints survive budget exclusion of a complete conflicting tail.
- Accept complete typed assertions terminated by a semicolon for matching only; unknown adjacent notes/claims do not gain display rights.
- Reject natural-language per-unit monetary rates for standard whole-subject price questions. Malformed repeated price-property words fail closed rather than dropping into loose bag matching. No arbitrary typo repair is promised.

## Engineering evidence before freeze

Fresh exact-source logs reside in the project `v19-safety/validation/`; no source changed during the run. New source-safety and validity tests are registered in the host runner and included in real-platform regression.

| Gate | Result |
|---|---:|
| Pure JVM regression (selected production logic; platform/DB harness stubs declared) | 742/742 |
| API35 Robolectric regression with Android/AndroidX stubs removed | 435/435, no skips |
| Actual Room processor + API35 native SQLite | 31/31, no skips |
| P1 data-integrity | pass |
| Static scan | 6/6 |
| Trial/recommendation/record tooling, bundled tools/assets | pass |
| XML parsing | 58 files |
| Diff whitespace and source identity | pass, unchanged |

Three extra production-entry defects were first reproduced with failing tests, then fixed: quote-wrapper escape, malformed implicit date escape and example-status retirement through the legacy gate. Exact development outputs are retained under `v19-safety/probes/`. Passing these tests is not independent acceptance.

## Separate gates and known gaps

- A fresh independently authored V19 safety-slice package must freeze both source identities and run once before reveal. This slice cannot establish completion of the broader V18 corpus, generic Chinese NLU, arbitrary semantic supersession or real-world user improvement.
- General free-form attached notes and unrelated clauses in shared originals remain an explicit proof/display contract gap. They are not silently permitted to satisfy complete-row labels.
- No physical-device UI, live provider, real-user quality, correction-rate or first-token-latency claim follows from JVM, Robolectric, native SQLite or host microbenchmarks.
- Full Android CI and local APK integrity, provenance and certificate checks are separate pending delivery gates at this commit. Retained debug-key compatibility is not production publisher authenticity.

## Delivery boundary

Only the experimental branch may be pushed. Do not merge/push main, overwrite a formal Release, install/start over the running app, send provider requests or enable learning/semantic/feedback defaults. The V18 #797 build and locally verified APK remain separate frozen evidence; no result is relabelled as V19.
