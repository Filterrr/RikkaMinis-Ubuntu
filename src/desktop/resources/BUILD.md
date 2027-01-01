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

If `runtime/` is absent, the system needs Java 17+ on `PATH` (or `RIKKA_JAVA`). Build each OS/architecture on a matching host/JDK when bundling Java. Remove the generated `runtime/` before switching JDK/platform/architecture. Linux targets AppImage and deb; Ubuntu 24.04 needs GTK 3 (`libgtk-3-0t64`) and other standard Electron desktop libraries. AppImage mounts require FUSE 2 (`libfuse2t64` on Ubuntu 24.04) or can be extracted with `--appimage-extract`; packaging uses `xz-utils`. Windows targets NSIS; macOS targets DMG and ZIP. Neither Windows signing nor macOS signing/notarization is configured. CI uses the same `.github/workflows/build-apk.yml` entry as mobile, with `target=all|mobile|desktop` (default `all`). It builds unsigned Windows x64 NSIS/ZIP, Linux x64 AppImage/deb/ZIP and macOS ARM64 DMG/ZIP on native runners, bundles Java, verifies package digests, and uploads artifacts only. Desktop does not overwrite the Android rolling release. See `docs/desktop/BUILD-CI.md` in the source tree. Build Windows/macOS installers on their native hosts; without signing they may trigger OS warnings.

To regenerate installer icons, install Python 3 with Pillow and run `npm run icons`: the sole input is the repository launcher-p2 manifest's active B1 source. PNG/ICO/ICNS are checked in; Python is not required to package them.

## Licenses

RikkaMinis is GPL-3.0-only (`LICENSE-RikkaMinis.txt` in packaged resources). Electron (MIT) and Chromium third-party notices are retained as `LICENSE.electron.txt` and `LICENSES.chromium.html` in the distribution. `jlink` retains the JDK legal directory; the OpenJDK runtime is GPLv2 with the Classpath Exception, with module-specific notices. Renderer fonts retain their own notices. Electron Builder (MIT) is a build dependency, not a runtime dependency. If redistributing binaries independently, accompany them with corresponding source and any required third-party notices/source for the exact binaries and JDK distribution chosen.
