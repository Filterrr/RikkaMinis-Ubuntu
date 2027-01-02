# Building RikkaMinis Desktop

Run these commands from `src/desktop` with Node 22.12+ / npm, JDK 17 and a desktop OS. This builds the JVM service and the same Kotlin shared core used by Android; no Android SDK is needed. On Windows use `gradlew.bat` in place of `bash ./gradlew` (or use Git Bash).

```sh
bash ./gradlew :shared-core:test :service:test :service:installDist
npm ci
npm test
npm start
```

Use `RIKKA_JAVA` to select a Java executable, `RIKKA_SERVICE_HOME` to select an installed service directory containing `lib/*.jar`, and `RIKKA_DESKTOP_DATA` to select the data directory. Normally the app stores data under Electron's user-data directory. The separate development-only command `npm start -- --fixture=reference --view=chat --theme=light` opens the fixed reference fixture without launching the JVM or touching service data. Views: `chat`, `artifact`, `settings`; themes: `light`, `dark`.

## Packages

```sh
npm run runtime       # optional; bundle a runtime from the installed, trusted JDK
npm run pack          # unpacked native application
npm run dist          # native platform installer formats
npm run dist -- --linux zip  # portable Linux archive as well
```

If `runtime/` is absent, the system needs Java 17+ on `PATH` (or `RIKKA_JAVA`). Build each OS/architecture on a matching host/JDK when bundling Java. Remove the generated `runtime/` before switching JDK/platform/architecture. Linux targets AppImage and deb; Ubuntu 24.04 needs GTK 3 (`libgtk-3-0t64`) and other standard Electron desktop libraries. AppImage mounts require FUSE 2 (`libfuse2t64` on Ubuntu 24.04) or can be extracted with `--appimage-extract`; packaging uses `xz-utils`. Windows targets NSIS; macOS targets DMG and ZIP. Neither Windows publisher signing nor Apple notarization is configured; OS warnings are expected.

Mobile and Desktop share `.github/workflows/build-apk.yml`, with `target=all|mobile|desktop` (default `all`). Native runners build Windows x64 NSIS/ZIP, Linux x64 AppImage/deb/ZIP and macOS ARM64 DMG/ZIP, with Java bundled. CI injects `base-version-beta.<run-number>` into Desktop app metadata and filenames without changing the source package/lockfile. All builds retain verified Actions artifacts. Only main + all, after the APK and every Desktop platform succeeds, publishes eight packages together to the legacy `android-latest` release URL, with combined `SHA256SUMS` and `BUILD-INFO.json`. Single-target or feature-branch runs never update that release. Existing Git tags are not force-moved: use the source SHA in BUILD-INFO, not the automatic tag archive, to identify the binaries. Rolling asset replacement is not atomic. See `docs/desktop/BUILD-CI.md` in the source tree for provenance, retry and signing limits. Package checks are not native installer/GUI acceptance or Mobile/Desktop feature parity.

To regenerate installer icons, install Python 3 with Pillow and run `npm run icons`: the sole input is the repository launcher-p2 manifest's active B1 source. PNG/ICO/ICNS are checked in; Python is not required to package them.

## Explicit host-tool permissions

Normal chat has no write/command grant. Enabling `file_write` or `shell_execute` requires a send-scoped risk review, an additional host-scope confirmation and a separate approval for every complete native call. Write creates project text or replaces unchanged content by SHA-256. Host shell runs as the current OS user: **project cwd is NOT an OS sandbox**; it may change/delete files outside the project, access user-readable secrets or use the network. Stop/timeouts are best-effort cancellation, not rollback. Calls/results enter visible history/backups and may be resent to providers; restart/import never restores execution grants. Secure-directory support is required even for host-command binding, and unsupported platforms fail closed. This build does not claim Windows/macOS runtime acceptance or Mobile/Desktop feature parity. See `docs/desktop/HOST-TOOLS.md` in the corresponding source.

## Licenses

RikkaMinis is GPL-3.0-only (`LICENSE-RikkaMinis.txt` in packaged resources). Electron (MIT) and Chromium third-party notices are retained as `LICENSE.electron.txt` and `LICENSES.chromium.html` in the distribution. `jlink` retains the JDK legal directory; the OpenJDK runtime is GPLv2 with the Classpath Exception, with module-specific notices. Renderer fonts retain their own notices. Electron Builder (MIT) is a build dependency, not a runtime dependency. If redistributing binaries independently, accompany them with corresponding source and any required third-party notices/source for the exact binaries and JDK distribution chosen.
