# V35 · Offline Android learning verification

## Scope

A separate Android project under `verification/android-learning` compiles a bounded set of **the current production** conversation, recall, lifecycle, Room database and learning-dialog sources. Gradle `Sync` tasks select files from the main tree; there are no policy, recall or storage substitutes. The namespace remains `com.openminis.app` for `R` and internal visibility. The install identity is **`com.rikkaminis.verification.learning`**, not the daily app.

The app has no INTERNET permission, credentials, provider SDK, MinisApp startup, sandbox native libraries, background services, mounted folders or backup imports. The only activity is non-exported. An ephemeral API35 x86_64 emulator is the intended execution target. Host scripts must refuse physical devices, another target package, network permissions, incomplete instrumentation output, zero tests, skips and failed assertions.

## Native dependency correction after the first failed CI

The original blanket **zero native libraries** rule rejected the successfully built APK before any emulator test ran. The production Compose BOM 2025.09.00 resolves UI 1.9.1 and `androidx.graphics:graphics-path:1.0.1`; that dependency's `PathIteratorImpl` statically calls `System.loadLibrary` even for API34+ conic conversion. Removing the `.so` or pretending a newer API avoids it would create a latent runtime failure. Downgrading Compose would change the production UI dependency under test.

This revision explicitly **does not claim zero native code**. It retains the production Compose dependency and limits this separate host to x86_64. Target APK preflight requires exactly `lib/x86_64/libandroidx.graphics.path.so`, version `1.0.1`, 10760 bytes, SHA-256 `4e56c996f13670e70082658de7880c4020eabf4f25e43387f88ed78a713fc9f0`. These bytes were independently matched to the fixed official Google Maven AAR, whose SHA-256 is `8ca4032b6d79b351f0b59ad4b580eddbb9423e1652f7c958830687f1eee2ec03`. Source URLs and source archive digest are in `scripts/android-learning/graphics-path-1.0.1.json`, a frozen build input. APK provenance records the permitted entry and digest, not merely its filename. Every other native library, ABI, assets entry, altered byte/version and duplicate ZIP entry is rejected; the instrumentation APK still permits no native library. The no-network, no-provider, standalone-identity and ephemeral-emulator requirements are unchanged. First-round failed evidence is retained and is not relabeled as a pass.

## Production change

`ProjectLessonLabels.kt` contains the unchanged display functions previously in `ProjectActionDialogs.kt`. `LessonsDialog` now takes a required composable `trialPanel` slot instead of a full ChatViewModel. The production caller explicitly supplies the existing `TrialPanel`; the isolated host supplies an empty slot. Selection, confirmation, cancellation, enablement, parsing and persistence behavior are not replaced. Existing source-wiring guards follow the relocated functions.

## Planned checks (results are separate evidence)

- Actual Compose taps: local save versus send-event capture, original record preview, required-record enablement, cancel, single-use callbacks, stale record text, edited composer, changed project and disabled controls.
- English and Chinese labels and revoked-link audit. Screenshots capture only the Compose dialog node, never the full emulator display.
- Disabled controls: raw pointer taps on record, save, cancel and send-once controls plus Android Back. The dialog must remain visible, the record unselected, all external callbacks at zero and Room unchanged.
- Real production Room-generated DAO plus Android SQLite and lifecycle files. Automatic recall and explicit `memory_get` use the selected exact record rather than another matching label.
- Three independent `am instrument` launches with force-stop between them: persist a link, reopen in a new process/session and revoke it, reopen again and verify the tombstone and absence of old record injection. Saved PID and per-process UUID must change; reopening a DB alone is not called a process restart.
- Project B must not gain project A's approvals or markers.

### Source and run attribution

Before any APK build the host requires a clean tracked Git checkout, matching
`GITHUB_SHA`/HEAD and commit tree, a new or empty report directory and no preexisting
APK outputs. It freezes the wrapper, build files, test/scripts, production sources
and resources under a UUID run context. After build it checks unchanged inputs and
byte-identical staged production sources/resources. Preflight and execution bind
that context to both APK digests and exact test methods, validate it before and
after use, and reject stale reports, symlinks and repeated phases. Failure evidence
is retained, never overwritten. This is provenance hygiene, not proof of hermetic
compilation against a malicious host.

## Reproduce (on an explicitly isolated emulator only)

```sh
sh src/android/gradlew -p verification/android-learning \
  :app:assembleDebug :app:assembleDebugAndroidTest --stacktrace
python3 -m unittest discover -s scripts -p 'test_android_learning_verification.py'
# See scripts/android-learning/ and the dedicated workflow for fail-closed APK and emulator checks.
```

## Not proved

This is **not the full production APK** and does not start ChatViewModel, MinisApp, the sandbox or a provider. A captured `ProjectResult.Send` is an event only, not an actual request. The optional trial UI slot and full chat screen lifecycle are outside this host. The input/project-change tests mutate a fixture snapshot, deliberately retain the dialog and verify `ProjectActions.EXPIRED`; they do **not** drive the real composer or prove `ProjectActionDialogs` auto-dismiss subscriptions. The production host's busy guard, RESUMED checks, paused/destroyed-host dispatch suppression and repeated concurrent actions are not exercised. A mutation removing those host guards would not be caught here; extracting a shared production controller and adding lifecycle tests is a separate follow-up. x86_64 Android emulation is not physical ARM64/OEM coverage. No live model, user data, long-term correction rate, recall benefit or latency conclusion follows. Device reboots, full-app cold starts, live request contents and longitudinal outcome trials remain separate work and require the existing isolation/authorization conditions.
