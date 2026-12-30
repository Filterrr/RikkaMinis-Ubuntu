# V20 source-slice candidate — development freeze

Parent V19: `d6354d9c502b1b9ee71681fc660b53d0b1c875c8`. This candidate fixes the known `原文引用：` identity escape and a narrow ancillary-field overrejection, not generic Chinese NLU or unrestricted free-form note display.

## Bounded source safety

- Recognize the complete colon-terminated `原文引用` control before splitting evidence. Reuse existing NFKC, bullet, block and literal-name distinctions. A quotation cannot become a current observation by losing its prefix.
- Only the legacy query-frame broad substring veto may consume a closed ancillary eligibility view, and only for explicit typed quantity/price questions. External withdrawal, lifecycle and date controls still inspect the complete original observation record.
- Supported non-answer fields are deliberately enumerated: `装订方式/排版样式/包装方案` with `未定/待确认/尚未确定/暂未确定` and optional `请核对/请确认/请检查`; or repeated matching check-only packaging/binding/layout tasks. Labels are `备注/附记/便笺` or a bounded literal owner followed by `便笺`. The entire segment must match. An owner overlapping the question or requested ancillary domain is not exempt.
- Such an ancillary field gains neither proof nor display permission. Unknown tails, record/answer uncertainty, instructions and values cannot be treated as metadata. Existing source-span, closed presentation/date display rules remain unchanged.
- Preserve the original punctuation and line endings of every unknown segment exactly. Independent review found and a failing test reproduced a regression where a naïve eligibility view split `旧版已作废；本条记录有效。` across lines; the view was corrected before freeze.
- Do not rescue short prefixes of clipped original lines. An exploratory clipping change violated five inherited tests and was reverted. The original `MAX_LINE=2048` conservative contract and 4096-byte automatic budget remain unchanged.

## Development evidence, not independent acceptance

Project-local evidence is in sibling `v20-source/probes/` and `validation-source/`.

- Before production edits, 11 new development tests had 6 failures.
- First integrated source attempt: 177 tests, 5 inherited clipping failures; retained and not called passing.
- Corrected clipping contract: 177/177.
- Reviewer boundary regression: 12 new tests, 1 reproduced failure before its fix.
- Corrected source safety suite: 178/178, source identities unchanged.
- Standard host regression: 754/754, exact inputs unchanged.
- API35 regression with Android/AndroidX host stubs stripped: 447 tests, 0 failures/ignores/assumptions; source identities unchanged. Native runtime execution is not a physical UI test.
- Full integrated Room/P1/scan/tooling/Android CI/APK delivery are separate gates; not preclaimed here. Initial dispatched aggregate gate was interrupted externally, so the retained per-stage results, not an incomplete aggregate status file, are authoritative.

## Historical scores and remaining gaps

V19 first-open remains **80/86, accept=false**. Its three within-group-order label failures are not repaired by numeric sorting and the historical score is not revised. V18/V17 failures also remain historical failures. Opened examples only become development regressions, never a new blind score.

A fresh independent source-slice package is being prepared under a separate frozen two-role protocol, with group-order rather than within-group-value-order constraints. It cannot establish completion of the original broader recall roadmap, unrestricted original-row display, stable-record association, physical-device UI, live-provider behavior, real-user quality/correction rates or first-token latency gains.

Stable user-selected MemoryRecord association is a separate isolated implementation under review. This source commit does not claim it is integrated or complete. No main/default/provider/install/formal Release changes.
