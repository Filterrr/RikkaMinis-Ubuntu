# Contributing

This personal fork of [OpenMinis/OpenMinis](https://github.com/OpenMinis/OpenMinis)
builds an Android Mobile app and a Windows/Linux/macOS Desktop app. Both consume
`src/shared/core`; platform adapters and data directories remain separate. Build,
application, shared-core, UI and documentation improvements are welcome.

## Where to report issues

Report fork-specific behavior, packaging, CI and documentation problems in
[this repository's issue tracker](https://github.com/Filterrr/RikkaMinis-Ubuntu/issues).
Do not assume a problem belongs upstream just because it appears in a chat screen:
this fork changes application code. If reproducible in an unmodified upstream
build too, include that evidence and link the relevant upstream issue.

Include:

- Mobile: device model, Android version and ABI; Desktop: OS version and CPU
  architecture, package format, and whether the system blocked an unsigned build.
- Package version, source SHA from `BUILD-INFO.json` when available, download URL
  or local build commands, and the failing Actions run/job URL.
- Minimal reproduction, expected/actual behavior and sanitized logs. Use
  `adb logcat` for Android runtime failures or Desktop service/host logs as relevant.
- Never attach API keys, environment values, keystores, raw credential-bearing
  backups, or private chat/file content.

## Build and validate

Read [BUILDING.md](BUILDING.md), the [Desktop guide](src/desktop/README.md) and
[unified build/release contract](docs/desktop/BUILD-CI.md). The only main build
entry is `.github/workflows/build-apk.yml`:

- `all` builds Mobile and all three Desktop targets; only main + all with every
  gate successful may jointly publish to the legacy `android-latest` URL.
- `mobile` / `desktop`, or feature branches, retain Actions artifacts only.
- Shared changes must compile against both real consumers. Do not copy the
  shared business library into either platform or restore a second build workflow.
- Use a feature branch and PR. Do not commit generated distributions, signing
  material, dependency caches or private customization values.

Useful offline checks from the repository root:

```sh
python3 scripts/test_unified_build_workflow.py -v
python3 scripts/test_release_bundle.py -v
python3 scripts/test_shared_regression_inputs.py -v
python3 scripts/check_shared_core.py
python3 scripts/generate_desktop_tokens.py --check
git diff --check
```

These checks are not a substitute for the affected platform's JVM/Node/native
build gates. Clearly separate static package validation from actual installer,
GUI and device acceptance; do not reuse an old result as evidence for new source.

## Native components and credentials

- **Never commit a keystore.** Android CI reads `DEBUG_KEYSTORE_B64` from repository
  secrets; the existing fixed debug signing identity is for upgrade continuity,
  not hardened production signing. Desktop has no publisher signing/notarization.
- **Do not casually re-enable `externalNativeBuild`.** PRoot and the crash handler
  are rebuilt through the repository's NDK scripts; AGP's native build could
  overwrite the intended W^X-patched inputs. Preserve `Verify APK contents`.
- Preserve exact same-run artifact/checksum/provenance and rollback guards when
  editing release tooling. Digest consistency is not publisher authentication.

## Syncing upstream

Follow [docs/SYNCING_UPSTREAM.md](docs/SYNCING_UPSTREAM.md), preserving local
shared-core adapters, tests, Desktop packaging and unified release boundaries.
Review JNI compatibility and refresh official vendored helpers when required;
PRoot still builds from its pinned source. Do not blindly reset a dirty tree.

## License

Contributions are accepted under the project's [GPLv3](LICENSE) license.
