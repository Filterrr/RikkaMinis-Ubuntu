# Building Mobile & Desktop

This repository builds an **arm64-v8a Android APK** and **Windows x64 / Linux x64 /
macOS arm64 Desktop packages**. Both directly depend on `src/shared/core` and use
one [.github/workflows/build-apk.yml](.github/workflows/build-apk.yml).

- **Mobile:** the Android instructions below require Gradle plus source-built
  native components, the PRoot submodule, NDK and Go/gomobile. A plain Gradle
  invocation on a fresh clone is insufficient.
- **Desktop:** use Node 22.12+, JDK 17 and the matching native host; no Android SDK.
  See [Desktop development](src/desktop/README.md) and
  [package/runtime requirements](src/desktop/resources/BUILD.md).
- **Joint CI/release policy:** see [the unified guide](docs/desktop/BUILD-CI.md).

```sh
git clone --recurse-submodules https://github.com/Filterrr/RikkaMinis-Ubuntu.git
cd RikkaMinis-Ubuntu
```

For an existing checkout, initialize its pinned submodules with
`git submodule update --init --recursive`. Run the preparation commands from
the repository root unless stated otherwise.

If you only want to *install* the app, use the
[Mobile/Desktop release](https://github.com/Filterrr/RikkaMinis-Ubuntu/releases/tag/android-latest).
See the signing and upgrade notes below before replacing an existing install.

---

## Requirements

| Tool | Version / purpose |
|---|---|
| Host | Linux x86_64 (CI uses Ubuntu); scripts also select the macOS NDK toolchain. Linux ARM64 / on-device builds are not supported by these scripts. |
| JDK | **17** (Temurin recommended) |
| Android SDK | Command-line tools (`sdkmanager`), platform-tools, **platform 36**, Android build-tools; compileSdk 36, targetSdk 35, minSdk 26 |
| Android NDK | **r28, `28.0.12433566`**, matching CI |
| Go | **1.26**, matching CI and the current gomobile requirement |
| gomobile | `golang.org/x/mobile/cmd/gomobile@latest`, as installed by CI |
| Gradle | **8.11.1**, provided by the wrapper; do not install separately |
| Host tools | Git, Bash, make, a host C/C++ build toolchain, curl, tar, unzip, Python 3, and standard Unix tools (including awk, sed, patch and file) |

Install host dependencies through your OS package manager (for example,
`build-essential` on Ubuntu supplies make and the host compiler). Android
Studio can manage the SDK, but does not replace the native/Go preparation.
Set `JAVA_HOME` to JDK 17 and `ANDROID_HOME` to the SDK; if you use
`ANDROID_SDK_ROOT`, keep it consistent with `ANDROID_HOME`. Put the SDK's
command-line tools and platform-tools on `PATH`.

### Prepare native dependencies and build

With `sdkmanager`, Go 1.26 and the host tools available:

```sh
# Review and accept the SDK licenses interactively.
sdkmanager --licenses
sdkmanager "platform-tools" "platforms;android-36" "ndk;28.0.12433566"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.0.12433566"
# AGP installs its required SDK build-tools when needed; allow network access.

# Run from the repository root, in the same order as CI.
sh scripts/scan/scan.sh
./deps/build_proot.sh clean

export PATH="$PATH:$(go env GOPATH)/bin"
command -v gomobile >/dev/null || go install golang.org/x/mobile/cmd/gomobile@latest
gomobile init
./deps/build_rclone_android.sh
mkdir -p src/android/app/libs
cp deps/build/rclone/rclone.aar src/android/app/libs/rclone.aar

./deps/build_crash_handler.sh

# The public tree lacks this private debug-skill input directory.
mkdir -p .claude/skills/debug-server
```

Before testing, configure `app/provider-customization.properties` as described
under **Build-time customization**. The full unit suite needs a non-empty
OAuth identifier prompt; an API-key-only APK can be assembled without it.
Do not treat CI's test placeholder as working production OAuth configuration.

```sh
cd src/android
./gradlew testReleaseUnitTest --stacktrace
./gradlew compileDebugAndroidTestKotlin --stacktrace
./gradlew clean --stacktrace
# Before distributing: remove test-only OAuth customization or supply real values.
./gradlew assembleRelease --stacktrace
```

`compileDebugAndroidTestKotlin` is a **compilation gate**, not an on-device test
run. The APK lands in
`src/android/app/build/outputs/apk/release/app-release.apk` (repository-relative).
The bundled rootfs and offline packages are already in the tree; no separate
rootfs generation is required for this path.

### Bundled curl / wget

`assets/deb-offline/download-tools/` ships native Ubuntu noble arm64 `curl`
and `wget` plus the dependency closure missing from `ubuntu-base.tar.gz`.
`manifest.json` records archive-verified SHA-256, size, version, URL and the
factory-rootfs hash. HTTPS trust comes from the existing offline CA bootstrap.
The raw rootfs tarball is unchanged; RootfsManager installs these debs locally
on fresh extraction/reset and on boot for existing installations. A successful
`--version` run of both absolute `/usr/bin` binaries is the health gate, not
file presence. There is no network or apt call in this installer, no dependency
override and no global `dpkg --configure -a`. Newer installed packages and user
conffiles are preserved. A failed install is logged and retried on the next boot
without making the terminal unusable. An already-newer but broken package may
still need user-directed repair; the installer will not downgrade it.

From the repository root:

```sh
python3 scripts/test_bundled_download_tools.py
python3 scripts/check_bundled_download_tools.py
# After assembleRelease: checks the APK manifest and every deb byte too.
python3 scripts/check_bundled_download_tools.py \
  --apk src/android/app/build/outputs/apk/release/app-release.apk
```

CI runs these source checks before compilation and the APK check before upload.
When refreshing the bundle, resolve against the **original tarball's** dpkg
status, not the developer machine; use signed Ubuntu apt metadata to verify the
archives. Recheck the full install in an isolated arm64 rootfs with CA bootstrap,
`dpkg --refuse-downgrade --force-confdef --force-confold -i /tmp/deb-download-tools/*.deb`,
then `curl --version`, `wget --version` and `dpkg --audit`. A hash gate alone
does not prove that dependencies or ELF libraries work. Smoke-test script and
details: [bundled-download-tools.md](docs/bundled-download-tools.md).

---

## Debug vs release

After the dependency preparation above, run from `src/android`:

```sh
./gradlew assembleDebug      # no R8 code shrinking; development build
./gradlew assembleRelease    # R8-minified; the variant CI publishes
```

Prefer `assembleRelease` unless you are actively debugging. Debug builds also
include a local JSON-RPC debug server on `127.0.0.1:5321`; release builds compile
it out. APK size depends on bundled assets and dependencies; measure the actual
artifact rather than relying on a fixed estimate.

Both variants currently use the **`debug` signing config**. Local builds use
AGP's default debug keystore unless `MINIS_KEYSTORE_PATH` points to another
compatible keystore. CI restores a fixed keystore separately; a locally generated
key will generally differ from it.

An in-place upgrade that preserves app data requires the **same applicationId,
a compatible signing identity, and a versionCode accepted by Android** (not a
downgrade). The default applicationId is `com.rikkaminis.app`;
`MINIS_APP_ID_OVERRIDE` changes it and creates a separate install, not a data
migration. Local versionCode defaults to `22`; CI uses
`220000000 + GITHUB_RUN_NUMBER` and adds a `-beta.<run>` versionName suffix.
Use `MINIS_VERSION_CODE` / `MINIS_VERSION_NAME_SUFFIX` when appropriate for
local upgrades. VersionName alone does not control upgrade acceptance.

Back up/export data before changing installation identity or signing keys.
Do **not** uninstall as a routine upgrade fix: uninstalling deletes app-private
data. A dedicated, privately managed release signing key is recommended for
production, but **is not implemented in the current release configuration**;
changing keys requires a deliberate migration plan.

---

## Sandbox binaries are built from source

The app runs a Linux sandbox via PRoot. Its engine, `libproot.so`, needs
upstream's Android 10+ W^X bypass patches plus OpenMinis' private extensions
(native offloads, ashmem-backed memory). A plain recompile — e.g. the AGP
CMake path — builds cleanly and then fails the moment the terminal opens:

```
execve("/bin/sh"): Permission denied
```

So this fork builds PRoot from the correct source, using the same makefile
pipeline as upstream's private builds:

```
deps/proot/          OpenMinis' PRoot fork (git submodule, patches included)
deps/talloc/         vendored talloc sources
deps/build_proot.sh  NDK r28 build script used by this fork
```

CI runs `./deps/build_proot.sh clean` before Gradle on every build, producing
`libproot.so` plus the independent loaders (`libproot-loader.so` /
`libproot-loader32.so`) into `src/android/app/src/main/jniLibs/arm64-v8a/`.
**No prebuilt sandbox binaries are committed to the repository.**

Three settings in `app/build.gradle.kts` protect the setup:

- `externalNativeBuild` is **disabled**. Enabling the generic AGP CMake path
  would also overwrite native helpers outside the supported script pipeline.
- `packaging { jniLibs { keepDebugSymbols += "**/*.so" } }` stops AGP running
  the NDK's `strip` over the proot build products.
- `useLegacyPackaging = true` keeps the libraries extracted to
  `nativeLibraryDir` at install time. This is load-bearing: `RootfsManager`
  executes `libproot.so` as a **binary** from that directory, and that is
  precisely the mechanism that sidesteps W^X.

**Consequence:** Gradle does not automatically compile `src/main/cpp/`.
However, CI **does rebuild `crash_handler.cpp`** using
`./deps/build_crash_handler.sh` before Gradle, producing
`libminis_crash_handler.so`. Re-run that script after changing its source.
Other helper changes need their own compatible rebuild/sync process; do not
re-enable the generic CMake path as a shortcut for the supported PRoot build.
CMake is not required by the script-based build above.

---

## Upgrading PRoot

The `deps/proot` submodule pins the exact PRoot revision the app is built
from. To upgrade:

```sh
git -C deps/proot fetch origin
git -C deps/proot checkout <new-tag-or-commit>
git add deps/proot && git commit
```

Pushing that commit triggers a full rebuild — `deps/**` is part of the CI
trigger set, and `build_proot.sh` runs on every build. If upstream's build
script changes, mirror it into `deps/build_proot.sh` as well.

---

## Refreshing the vendored helper libraries

PRoot, the rclone AAR and the crash handler are built from source in CI.
Other helper libraries, including `libpty_bridge.so`, `libjieba_jni.so` and
runtime dependencies, are vendored from an official upstream release APK.
Refresh them from the repository root:

```sh
./scripts/sync_official_binaries.sh              # newest upstream Android release
./scripts/sync_official_binaries.sh 0.22-preview # a specific compatible tag
./deps/build_crash_handler.sh                   # restore the source-built handler
```

The sync script requires curl, unzip and Python 3. It updates the helper `.so`
files **including the crash handler**, plus `assets/ubuntu-base.tar.gz`, and
prints their hashes. It leaves `versionName` / `versionCode` unchanged and
does **not** touch PRoot or its loaders. Rebuilding the crash handler after a
sync matches CI and ensures local source changes are not replaced by the
extracted upstream binary.

After rebasing onto upstream, keep Kotlin/JNI signatures and vendored helpers
in sync; see [docs/SYNCING_UPSTREAM.md](docs/SYNCING_UPSTREAM.md). Choose an
upstream release compatible with the source revision rather than assuming the
newest APK always matches.

---

## Build-time customization

Paths here are relative to `src/android`. For production Claude OAuth, copy
`app/provider-customization.properties.example` to
`app/provider-customization.properties` and supply the real private value:

- `ANTHROPIC_OAUTH_IDENTIFIER_PROMPT` — required for Claude **OAuth** credentials,
  not for API-key authentication.

The public tree does not provide that private value. **API-key builds are
supported** without it: leaving it empty does not prevent APK assembly or
API-key use, but the OAuth path fails when the missing value is required.

The workflow creates a non-empty deterministic placeholder to satisfy unit
tests. That placeholder is **test-only, not valid production OAuth setup**;
passing tests or assembling a release with it does not establish OAuth support.
For a local full-suite run without the private input, you can write a test-only
properties file from an explicitly supplied non-empty variable:

```sh
# From src/android; set this variable privately before invoking the command.
# This overwrites the local customization file: do not use over real values.
: "${MINIS_TEST_OAUTH_IDENTIFIER_PROMPT:?Set a non-empty test-only value}"
printf 'ANTHROPIC_OAUTH_IDENTIFIER_PROMPT=%s\n' \
  "$MINIS_TEST_OAUTH_IDENTIFIER_PROMPT" > app/provider-customization.properties
```

Use only a single-line, properties-safe test value. Remove the test-only file
before assembling a distributable API-key-only APK, or replace its contents
with authorized production configuration for OAuth. Do not commit private
customization values, keystores or credentials, or print them in build logs.

---

## Continuous integration

`.github/workflows/build-apk.yml` runs on every push to `main` that touches
`src/android/`, `src/desktop/`, `src/shared/`, `deps/`, release tooling or other
listed input paths. README/image-only edits do not trigger builds. Manual runs
choose `target=all|mobile|desktop` (default `all`). Routing selects the build scope,
not a separate workflow.

1. `workflow-check` runs offline workflow/release contracts, shared-source and
   token gates, plus the upstream learning/fullchat host guards.
2. Mobile `prepare` checks out recursive submodules, scans the tree, sets up
   JDK 17 / SDK / NDK `28.0.12433566`, and builds PRoot, rclone AAR (Go 1.26)
   and the crash handler once. It shares only verified same-run native inputs.
3. Mobile `checks` and `build` run in parallel. Checks execute `:shared-core:test`,
   full `testReleaseUnitTest`, P1 regressions and compile-only instrumented tests.
   Build restores the fixed signing key, injects the CI version, assembles release
   with R8 (no redundant clean), and verifies its certificate and native contents.
   It waits for same-SHA checks before staging a checksummed APK artifact.
4. Desktop's native Windows/Linux/macOS matrix independently runs shared-core /
   service tests, Android-consumer compatibility guards, locked npm tests, jlink,
   electron-builder, and static unpacked package validation. CI injects a Desktop
   `base-version-beta.<run-number>` without editing package/lockfiles. Each platform
   uploads its exact package set, checksum manifest and provenance.
5. Only **main + all**, after every dependency succeeds, enters the isolated
   `release` job (the only `contents: write` job). It downloads four exact same-run
   artifacts, verifies checksums, source/run/attempt and eight expected packages,
   and publishes **one APK + seven Desktop packages**, `BUILD-INFO.json` and a
   combined `SHA256SUMS` to the legacy `android-latest` URL. Single-target runs and
   feature branches remain artifacts-only; no partial-platform release occurs.

Publishing rejects older run numbers, preserves manually attached unknown assets,
and cleans recognized stale Desktop versions only after verifying uploads. A
failed job rerun may reuse successful artifact attempts from the same run/SHA,
recorded per artifact. Rolling asset changes are separate API calls, not an atomic
transaction. The existing tag is not force-moved: identify source using the SHA in
`BUILD-INFO.json`, not the automatic tag archive. See the [release contract and
recovery guide](docs/desktop/BUILD-CI.md), including manual intervention for corrupt
uploaded provenance. Desktop packages are unsigned/not notarized previews;
packaging checks are not native installer/GUI acceptance or platform parity.

### Signing in CI

`DEBUG_KEYSTORE_B64` holds a base64-encoded `debug.keystore`. It is a **repo
secret, not a file in the tree** — keystores are credentials and must not be
committed.

The workflow decodes it to `$RUNNER_TEMP/ci-signing.keystore` and exports
`MINIS_KEYSTORE_PATH`; `build.gradle.kts` reads that variable and points the
`debug` signing config at it.

That indirection is necessary, not decorative. AGP's default is
`$HOME/.android/debug.keystore`, but `actions/checkout` temporarily overrides
`HOME` on the runner — so a keystore written to `~/.android/` is restored to a
path Gradle never reads, and AGP quietly generates a throwaway key instead. The
build succeeds, the APK looks fine, and it then refuses to install over an
existing one with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`. This bit us once; the
`Verify APK signature` step exists so it cannot happen silently again. It
compares the certificate embedded in the built APK against the keystore, using
`scripts/apk_cert_sha256.py`.

Losing the key breaks upgrade continuity for existing installations. Back it
up securely; do not rotate it casually or tell users to uninstall as a default
workaround. Before any migration, export a backup and confirm how it will be
restored. A new applicationId can coexist with the old app, but does not inherit
its private data.

The current Gradle configuration expects the Android debug alias/password
conventions when `MINIS_KEYSTORE_PATH` is set. Supplying a dedicated release
key therefore needs **both** secure provisioning and a change to the signing
configuration; it is a recommended follow-up, not an existing feature. Default
debug conventions do not by themselves reveal the private key, but the present
debug-signing setup should not be presented as hardened production signing.
Keep the actual key material and secret values out of source control and logs.

---

## Troubleshooting

**`SDK location not found`** — set `ANDROID_HOME`, or create
`src/android/local.properties` containing `sdk.dir=/path/to/Android/sdk`.

**`Failed to install ... INSTALL_FAILED_UPDATE_INCOMPATIBLE`** — compare the
installed app's signing certificate with the new APK and confirm the
applicationId. Rebuild with the original compatible signing key if authorized;
changing versionCode cannot fix a certificate mismatch. Preserve the existing
installation and export a backup before any migration. Uninstalling deletes
app-private data and is not the default fix.

**`INSTALL_FAILED_VERSION_DOWNGRADE`** — use the same applicationId and signing
identity, with a versionCode Android accepts (normally higher for a new release).
A local default of `22` is below CI's version range; set `MINIS_VERSION_CODE`
appropriately before rebuilding. Do not uninstall merely to bypass this check.

**NDK/toolchain not found, or unsupported host** — check `ANDROID_NDK_HOME`
points to SDK `ndk/28.0.12433566`, and that its LLVM prebuilt directory contains
executable compiler tools for your host. The PRoot script accepts Linux x86_64
or macOS, not Linux ARM64. Use a supported host rather than substituting an
unpatched generic CMake build.

**`gomobile` missing or rclone classes unresolved** — use Go 1.26, add
`$(go env GOPATH)/bin` to `PATH`, install and initialize gomobile, rerun
`./deps/build_rclone_android.sh`, then copy its AAR into `src/android/app/libs/`.
A failed rclone build must be fixed, not silently omitted.

**Unit tests fail on the OAuth identifier prompt** — provide the private value
or a deliberately test-only non-empty value as described above. This does not
make a test placeholder suitable for production OAuth.

**Terminal opens then immediately reports `Permission denied`** — the proot
build products are missing or incomplete, usually because the build ran
without `deps/build_proot.sh` (plain AGP CMake compiles PRoot without the
W^X patches and fails at runtime), or the independent loader files
(`libproot-loader.so` / `libproot-loader32.so`) were not produced — without
them PRoot falls back to extracting its embedded loader into the app's
noexec cache directory and dies within ~20 ms. Re-run
`./deps/build_proot.sh clean`; CI's verify step (`test -s libproot-loader.so`)
guards against this on the release path.

**App builds but crashes on launch after a sync** — likely a JNI signature
mismatch between new Kotlin and the committed native libs (`libpty_bridge.so`,
`libjieba_jni.so`, …). `adb logcat` will name the missing method; if the
mismatch is in a vendored lib, rebuild it from its source or wait for an
upstream release that matches.

**Gradle runs out of memory** — raise the heap in `src/android/gradle.properties`:
`org.gradle.jvmargs=-Xmx4096m`.
