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

No live model request, user credentials, phone install, default setting or main /
Release mutation belongs to this work. Four-metric real effectiveness remains
outside synthetic verification. The offline full-chat variant will intentionally
avoid MinisApp startup, privileged system services and ARM64 sandbox execution;
full-chat-path execution is still not complete production application startup.
