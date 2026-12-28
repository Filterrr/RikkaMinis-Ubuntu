# Upgrade from #776: project lesson storage

`src/android/app/src/androidTest/assets/lessons-776.b64` is a synthetic L2 file produced with the #776 writer (`e51fadab0dc50a3684709afabdb28589e0f047aa`), not an export of anyone's settings. It belongs to the test APK only. To read it in a separate JVM using the original source, run from the repository root (Java 17, Kotlin 2.1, `JARS` as for `scripts/test-turn-intent-jvm.sh`):

```sh
KOTLINC=kotlinc JARS=/tmp/jars sh scripts/intent-acceptance/fixture.sh
```

The old commit must be in local git history. `--generate` is for creating a missing fixture, never for overwriting it. Version and confirmation identifiers are random. On a disposable test device or emulator with the project's Android build dependencies configured, run:

```sh
cd src/android
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.openminis.app.conversation.ProjectLessonStorageInstrumentedTest,com.openminis.app.conversation.ProjectUpgrade776Test
```

Expect 14 tests, none ignored. This command installs debug and test packages; do not point it at a user's everyday device. Both suites use fresh per-test storage. The old writer, test DB, and results are not part of the production APK. Compiling the instrumentation sources alone does not run these tests.

Regression control: run the same tests with only `ProjectLessons.kt` and `ProjectLessonDatabase.kt` taken from `8be280a` (#779) in a separate checkout. `firstImportRolledBackByCallerCanRetryFromOriginalBytes` and `nestedFirstWriteKeepsOldBytesUntilOutermostCommitIsKnown` should expose the premature cleanup. An ordinary committed read must still remove the file, and a subsequent read must prefer committed withdrawals over stale file contents. No new schema version or downgrade support is implied.
