# Isolated Android learning verification

This workflow verifies **synthetic standalone behavior only**. It does not install
or execute the user/full application, contact a provider, send a model request,
use a phone, create a Release, or preserve an emulator snapshot.

## Run from the repository root

```sh
# Use a clean tracked checkout with no existing APK outputs or old reports.
export PYTHONDONTWRITEBYTECODE=1
python3 -B -m unittest discover -s scripts -p 'test_android_learning*.py' -v
python3 -B scripts/android-learning/source_inputs.py before
bash src/android/gradlew -p verification/android-learning :app:assembleDebug :app:assembleDebugAndroidTest
python3 -B scripts/android-learning/source_inputs.py after
python3 -B scripts/android-learning/run.py preflight
# Only inside a NEW API 35/default/x86_64 emulator; never attach a phone.
python3 -B scripts/android-learning/run.py run --serial emulator-5554
```

`apkanalyzer` must be on PATH or under `$ANDROID_HOME/cmdline-tools/latest/bin`;
`--apkanalyzer` accepts an explicit SDK executable path. The two expected output
paths are `app/build/outputs/apk/debug/app-debug.apk` and
`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` under
`verification/android-learning`.

Both artifacts must have exact standalone package identities, no INTERNET or
network-state permission and no assets. The target must contain exactly the
fixed official x86_64 `graphics-path:1.0.1` JNI entry, version and SHA-256 recorded
in `graphics-path-1.0.1.json`; no other native library/ABI is accepted. The test
APK must contain no native library. This explicit correction replaces the first
failed run's blanket zero-native rule: production Compose UI 1.9.1 needs the
library even on API35, so neither stripping it nor changing Compose is honest
production-dependency verification. The test APK must
have the expected AndroidJUnitRunner targeting the standalone identity, and must
be marked test-only. APK hashes and the expected-test manifest hash are pinned by
preflight and rechecked immediately before installation. A UUID run ID, exact clean
HEAD commit/tree, wrapper/build/source/resource digests, byte-identical staged files,
APK hashes and report/evidence hashes are recorded across `source-inputs.json`,
`staged-production.json`, `preflight-provenance.json` and final `provenance.json`.
`GITHUB_SHA` must match HEAD; all frozen inputs must be tracked and match HEAD blobs.
Source and staged bytes are rechecked before and after each phase. Initialization
refuses old reports and preexisting APKs; exclusive markers make each phase single
use. A retry needs a separate clean checkout/report root and fresh emulator, never
cleanup that erases failed evidence. These checks prevent accidental stale-source
or mixed-run attribution, not a malicious-host hermetic build proof.

The frozen `--expected` JSON manifest names every allowed UI and restart
method. The checked-in default pins 12 dialog methods, 18 shared-host methods and
the exact 3 restart phases; update it deliberately if tests change. A run must complete every expected method
with a start/pass pair, exact runner count, a positive exact JUnit completion total,
and a successful final instrumentation code. Skips, assumption failures, duplicate
methods, incomplete output, crashes, nonzero exits and absent tests fail closed.
Host-generated JUnit XML is derived only from already-validated instrumentation
output and then independently checked. Raw instrumentation output is retained.
These are not Gradle connectedAndroidTest XML reports.

The five instrumentation invocations are dialog UI, shared submit host, seedState,
verifyAfterProcessRestart, and verifyRevokedAfterProcessRestart. Between restart
phases the host force-stops the target and requires `pidof` to prove absence. The
on-device tests independently verify different PID and process-token witnesses,
and export each phase with the frozen run ID and its fresh instrumentation
challenge. The runner collects and seals each witness before launching the next
phase; old three-file sets cannot be relabeled under a new run. Final validation
requires all five raw phase outputs/JUnit files and their original digests, and
reparses the exact method sets. No `pm clear` occurs. A pre-existing target/test
installation aborts before any install, force-stop or screenshot collection.

The runner requires exactly one attached device, an `emulator-N` serial,
`ro.kernel.qemu=1`, API 35 and x86_64. All target operations are serial-qualified.
The GitHub job uses a newly created AVD, no snapshots, 2048 MB and required KVM.
The host collects filtered test/error logcat and the synthetic app-owned screenshot
directory `/sdcard/Android/data/com.rikkaminis.verification.learning/files/verification-screenshots`.
Restart witnesses under the sibling `verification-processes` directory are read
individually and sealed immediately after their phase, never pulled again over the
sealed copies during cleanup. Images come from `onNode(isDialog()).captureToImage()`, so the
capture surface is the Compose dialog itself, not UiAutomation's entire display.
There are no whole-device screenshots or dumps. Missing screenshots
are allowed; collection failures for an existing screenshot directory are not.

The job is push-triggered only on `feat/v36-production-submit`; manual dispatch
is additionally guarded to that branch. Its token is read-only, checkout does not
persist credentials, and all actions are pinned to immutable official-repository
commits. No provider secrets or full-app native assets are configured. Artifact
upload runs even after failures and includes both debug APKs and whatever reports
exist. If a build fails before producing an APK, that missing APK cannot be uploaded.

## Validation limits

Host unit tests and workflow static checks can run without Android. A real KVM
emulator run must produce terminal CI results before success is claimed; this
ARM64 PRoot environment cannot supply a local KVM Android emulator. Local Kotlin
signature compilation is not APK assembly or Android UI execution. Git branch,
CI and artifact states must be read from their accompanying run reports rather
than inferred from this reproduction guide.

The host composes the production `ProjectActionDialogs` submit host through its
narrow port, together with the real dialogs, ProjectActions and Room storage.
A real Compose editor and owner StateFlows exercise invalidation, repeated entry,
RESUMED-state checks and cancellation/disposal. Deliberately retained callbacks
must not replay. The attachment/memory ABA cases synchronously mutate the owner
while a modal is open; they are not physical taps behind that window.

This is not ChatViewModel, its production adapter or the complete ChatScreen;
plan/option lookups return null in the fixture and their branches are not covered
by these host methods. A separate full-app compile is needed to check the adapter.
Captured send/open events are not actual model requests. See
`docs/v36-production-submit.md` for the current scope and remaining limits.
Gradle dependency resolution and SDK downloads require CI network access; the
built applications themselves must have no network permission. Any additional
Compose/AndroidX native entry, changed pinned library/version, other ABI or assets
still makes preflight reject the APK. The explicit dependency exception and exact
official archive/source digests are documented in `docs/v35-android-verification.md`;
the first failed run remains failed evidence, never relabeled after this revision.
