"""Host-only negative tests: no adb, network, SDK, or user data access."""
from __future__ import annotations

import importlib.util
import json
import hashlib
import os
from contextlib import ExitStack
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

SCRIPTS = Path(__file__).parent / "android-learning"
sys.dont_write_bytecode = True
sys.path.insert(0, str(SCRIPTS))
import verification as v
import source_inputs as source
spec = importlib.util.spec_from_file_location("learning_run", SCRIPTS / "run.py")
run = importlib.util.module_from_spec(spec)
spec.loader.exec_module(run)


def manifest(test=False, package=None, extra="", app=""):
    package = package or (v.TEST if test else v.TARGET)
    instrument = f'<instrumentation android:name="{v.RUNNER}" android:targetPackage="{v.TARGET}"/>' if test else ""
    return f'<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{package}">{extra}<application {app} {"android:testOnly=\"true\"" if test else ""}/>{instrument}</manifest>'


def output(methods=("one",), cls=v.UI):
    lines = []
    for method in methods:
        for code in (1, 0):
            lines += [f"INSTRUMENTATION_STATUS: class={cls}", f"INSTRUMENTATION_STATUS: test={method}", f"INSTRUMENTATION_STATUS: numtests={len(methods)}", f"INSTRUMENTATION_STATUS_CODE: {code}"]
    return "\n".join(lines + [f"OK ({len(methods)} tests)", "INSTRUMENTATION_CODE: -1", ""])


class InstrumentationTests(unittest.TestCase):
    def test_valid_exact_methods(self):
        self.assertEqual(v.parse_instrumentation(output(("one", "two")), {"one", "two"}, v.UI), ["one", "two"])

    def test_zero(self):
        with self.assertRaises(v.VerificationError):
            v.parse_instrumentation(output(()), set(), v.UI)

    def test_skip_fail_and_unknown_status(self):
        for code in (-1, -2, -3, -4, 2):
            with self.subTest(code=code), self.assertRaises(v.VerificationError):
                v.parse_instrumentation(output().replace("STATUS_CODE: 0", f"STATUS_CODE: {code}"), {"one"}, v.UI)

    def test_partial_wrong_duplicate_and_unstarted(self):
        texts = [output().replace("INSTRUMENTATION_CODE: -1", ""), output().replace("OK (1 tests)", ""), output().replace("numtests=1", "numtests=2"), output(cls=v.RESTART), output(("one", "one")), output().split("INSTRUMENTATION_STATUS_CODE: 1\n")[1], output() + "INSTRUMENTATION_CODE: -1\n"]
        for text in texts:
            with self.subTest(text=text), self.assertRaises(v.VerificationError):
                v.parse_instrumentation(text, {"one"}, v.UI)

    def test_failure_markers_even_with_success_tail(self):
        for marker in ("FAILURES!!!", "INSTRUMENTATION_FAILED", "INSTRUMENTATION_ABORTED", "Process crashed", "INSTRUMENTATION_RESULT: shortMsg=crashed"):
            with self.subTest(marker=marker), self.assertRaises(v.VerificationError):
                v.parse_instrumentation(marker + "\n" + output(), {"one"}, v.UI)

    def test_missing_expected_method(self):
        with self.assertRaises(v.VerificationError):
            v.parse_instrumentation(output(), {"one", "two"}, v.UI)


class ManifestTests(unittest.TestCase):
    def test_standalone_test_source_explicitly_marks_test_only(self):
        path = SCRIPTS.parents[1] / "verification/android-learning/app/src/androidTest/AndroidManifest.xml"
        root = v.ET.parse(path).getroot()
        app = root.find("application")
        self.assertIsNotNone(app)
        self.assertEqual(app.get(v.ANDROID + "testOnly"), "true")
        self.assertEqual(app.get(v.ANDROID + "allowBackup"), "false")
        removed = {node.get(v.ANDROID + "name") for node in root.findall("uses-permission")
                   if node.get("{http://schemas.android.com/tools}node") == "remove"}
        self.assertEqual(removed, v.FORBIDDEN_PERMISSIONS)

    def test_two_correct_identities(self):
        self.assertEqual(v.validate_manifest(manifest(), False)["package"], v.TARGET)
        self.assertEqual(v.validate_manifest(manifest(True), True)["package"], v.TEST)

    def test_user_or_malicious_identity(self):
        for name in ("com.rikkaminis.app", "com.openminis.app", v.TARGET + ".evil", "$(id)", "com.rikkaminis.verification.learning;rm"):
            with self.subTest(name=name), self.assertRaises(v.VerificationError):
                v.validate_manifest(manifest(package=name), False)

    def test_network_permission_in_either_apk(self):
        for test in (False, True):
            for permission in v.FORBIDDEN_PERMISSIONS:
                for tag in ("uses-permission", "uses-permission-sdk-23"):
                    with self.subTest(test=test, permission=permission, tag=tag), self.assertRaises(v.VerificationError):
                        v.validate_manifest(manifest(test, extra=f'<{tag} android:name="{permission}"/>'), test)

    def test_wrong_target_runner_and_shared_uid(self):
        texts = [manifest(True).replace(v.RUNNER, "evil.Runner"), manifest(True).replace(f'targetPackage="{v.TARGET}"', 'targetPackage="com.openminis.app"'), manifest(True).replace('android:testOnly="true"', ''), manifest().replace('<application', '<instrumentation/><application'), manifest().replace('package=', 'android:sharedUserId="android.uid.system" package=')]
        for i, text in enumerate(texts):
            with self.subTest(i=i), self.assertRaises(v.VerificationError):
                v.validate_manifest(text, i < 3)

    def test_no_native_libraries_or_assets(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "test.apk"
            for entry in ("lib/x86_64/libevil.so", "assets/model.bin", "res/raw/evil.so"):
                with zipfile.ZipFile(path, "w") as apk:
                    apk.writestr(entry, b"synthetic")
                with self.subTest(entry=entry), self.assertRaises(v.VerificationError):
                    v.inspect_apk(path, "unused", False)

    def test_apk_digest_matches_inspected_file(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "app-debug-androidTest.apk"
            with zipfile.ZipFile(path, "w") as apk:
                apk.writestr("classes.dex", b"synthetic")
            with patch.object(v, "command", return_value=manifest(True)):
                info = v.inspect_apk(path, "apkanalyzer", True)
            self.assertEqual(info["sha256"], v.sha256(path))
            self.assertEqual(info["bytes"], path.stat().st_size)
            self.assertEqual(info["native_libraries"], [])


class NativePinTests(unittest.TestCase):
    # The positive unit fixture is synthetic. No downloaded binary or patched APK
    # is promoted to Android execution evidence by these host-only checks.
    data = b"synthetic-fixed-graphics-library"

    def pin(self):
        return {**v.NATIVE_PIN, "library_bytes": len(self.data),
                "library_sha256": hashlib.sha256(self.data).hexdigest()}

    def apk(self, path, entries=None):
        pin = self.pin()
        entries = entries if entries is not None else {
            pin["apk_entry"]: self.data, pin["version_entry"]: b"1.0.1\n"}
        with zipfile.ZipFile(path, "w") as apk:
            for name, data in entries.items():
                apk.writestr(name, data)

    def test_exact_synthetic_pin_is_recorded_with_upstream_source(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "app-debug.apk"; self.apk(path)
            with patch.object(v, "NATIVE_PIN", self.pin()), patch.object(v, "command", return_value=manifest()):
                info = v.inspect_apk(path, "unused", False)
            self.assertEqual(info["native_libraries"][0]["sha256"], self.pin()["library_sha256"])
            self.assertEqual(info["native_libraries"][0]["coordinate"], "androidx.graphics:graphics-path:1.0.1")
            self.assertEqual(info["native_libraries"][0]["artifact_sha256"], v.NATIVE_PIN["artifact_sha256"])

    def test_correct_filename_never_allows_wrong_bytes_or_version(self):
        pin = self.pin()
        for library, version in ((b"tampered", b"1.0.1"), (self.data, b"1.0.2"), (self.data + b"x", b"1.0.1")):
            with self.subTest(version=version), tempfile.TemporaryDirectory() as tmp:
                path = Path(tmp) / "app.apk"
                self.apk(path, {pin["apk_entry"]: library, pin["version_entry"]: version})
                with patch.object(v, "NATIVE_PIN", pin), self.assertRaises(v.VerificationError):
                    v.inspect_apk(path, "unused", False)

    def test_other_abis_extra_library_assets_and_missing_version_rejected(self):
        pin = self.pin()
        valid = {pin["apk_entry"]: self.data, pin["version_entry"]: b"1.0.1"}
        cases = [dict(valid, **{name: self.data}) for name in (
            "lib/arm64-v8a/libandroidx.graphics.path.so", "lib/x86_64/libother.so",
            "res/raw/hidden.SO", "assets/model.bin")]
        cases += [{pin["apk_entry"]: self.data}, {pin["version_entry"]: b"1.0.1"}, {}]
        for entries in cases:
            with self.subTest(entries=list(entries)), tempfile.TemporaryDirectory() as tmp:
                path = Path(tmp) / "app.apk"; self.apk(path, entries)
                with patch.object(v, "NATIVE_PIN", pin), self.assertRaises(v.VerificationError):
                    v.inspect_apk(path, "unused", False)

    def test_instrumentation_cannot_contain_even_the_pinned_library(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "test.apk"; self.apk(path)
            with patch.object(v, "NATIVE_PIN", self.pin()), self.assertRaises(v.VerificationError):
                v.inspect_apk(path, "unused", True)

    def test_duplicate_zip_entries_rejected(self):
        import warnings
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "test.apk"; self.apk(path)
            with warnings.catch_warnings():
                warnings.simplefilter("ignore", UserWarning)
                with zipfile.ZipFile(path, "a") as apk:
                    apk.writestr(self.pin()["apk_entry"], self.data)
            with patch.object(v, "NATIVE_PIN", self.pin()), self.assertRaises(v.VerificationError):
                v.inspect_apk(path, "unused", False)


class IsolationTests(unittest.TestCase):
    def test_only_api35_x86_64_emulator(self):
        v.validate_serial("emulator-5554", "List of devices attached\nemulator-5554\tdevice\n", "1\n", "35", "x86_64")

    def test_physical_or_wrong_emulator_state(self):
        valid = ("emulator-5554", "List of devices attached\nemulator-5554\tdevice\n", "1", "35", "x86_64")
        cases = [(0, "phone123"), (0, "emulator-5554;id"), (1, valid[1] + "physical\tdevice\n"), (1, valid[1].replace("\tdevice", "\toffline")), (2, "0"), (3, "34"), (4, "arm64-v8a")]
        for index, value in cases:
            args = list(valid); args[index] = value
            with self.subTest(index=index, value=value), self.assertRaises(v.VerificationError):
                v.validate_serial(*args)

    def test_serial_rejected_before_targeted_subprocess(self):
        emulator = run.Emulator.__new__(run.Emulator)
        emulator.serial = "physical"
        with patch.object(run, "command") as command:
            with self.assertRaises(v.VerificationError):
                emulator.adb("install", "never.apk")
            command.assert_not_called()


class EmulatorEvidenceTests(unittest.TestCase):
    def test_instrument_arguments_include_canonical_run_and_nonce(self):
        import uuid
        from types import SimpleNamespace
        with tempfile.TemporaryDirectory() as tmp:
            emulator = run.Emulator.__new__(run.Emulator)
            emulator.serial, emulator.reports = "emulator-5554", Path(tmp)
            run_id, nonce = str(uuid.uuid4()), str(uuid.uuid4())
            def execute(args, **kwargs):
                kwargs["stdout"].write(output(("seedState",), v.RESTART))
                return SimpleNamespace(returncode=0)
            with patch.object(run.subprocess, "run", side_effect=execute) as execute_mock:
                emulator.instrument("seed", v.RESTART, {"seedState"}, v.RESTART + "#seedState", run_id, nonce)
            args = execute_mock.call_args.args[0]
            self.assertEqual(args[:7], ["adb", "-s", "emulator-5554", "shell", "am", "instrument", "-w"])
            self.assertIn(["-e", "verificationRunId", run_id], [args[i:i+3] for i in range(len(args))])
            self.assertIn(["-e", "verificationNonce", nonce], [args[i:i+3] for i in range(len(args))])
            run.validate_stage(Path(tmp), "seed", (v.RESTART, {"seedState"}, "unused"))

    def test_stage_collection_uses_exec_out_and_exclusive_local_file(self):
        with tempfile.TemporaryDirectory() as tmp:
            emulator = run.Emulator.__new__(run.Emulator)
            emulator.serial, emulator.reports = "emulator-5554", Path(tmp)
            with patch.object(emulator, "adb", return_value='{"raw":true}\n') as adb:
                path = emulator.collect_process("seed")
                self.assertEqual(path.read_text(), '{"raw":true}\n')
                adb.assert_called_once_with("exec-out", "cat", f"/sdcard/Android/data/{v.TARGET}/files/verification-processes/seeded.json")
                with self.assertRaises(FileExistsError): emulator.collect_process("seed")
                self.assertEqual(adb.call_count, 1)

    def test_final_collect_does_not_pull_or_change_process_files(self):
        from types import SimpleNamespace
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp); (root / "processes").mkdir()
            path = root / "processes/seeded.json"; path.write_text("already frozen")
            emulator = run.Emulator.__new__(run.Emulator)
            emulator.serial, emulator.reports = "emulator-5554", root
            with patch.object(emulator, "adb", return_value="logs") as adb, patch.object(
                    run.subprocess, "run", return_value=SimpleNamespace(returncode=0)):
                emulator.collect()
            self.assertEqual(path.read_text(), "already frozen")
            self.assertTrue(any(call.args[0] == "pull" for call in adb.call_args_list))
            self.assertFalse(any("verification-processes" in str(call) for call in adb.call_args_list))


class ReportsTests(unittest.TestCase):
    def test_junit_roundtrip_and_reject_skip_partial_failure(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "TEST.xml"
            v.write_junit(path, "ui", v.UI, ["one"])
            v.validate_junit(path, {"one"}, v.UI)
            original = path.read_text()
            variants = [original.replace('skipped="0"', 'skipped="1"'), original.replace('failures="0"', 'failures="1"'), original.replace('tests="1"', 'tests="0"'), original.replace('name="one"', 'name="wrong"'), original.replace(' />', '><skipped/></testcase>', 1), original.replace(v.UI, v.RESTART), '<testsuite tests="0" failures="0" errors="0" skipped="0"/>']
            for xml in variants:
                path.write_text(xml)
                with self.subTest(xml=xml), self.assertRaises((v.VerificationError, v.ET.ParseError)):
                    v.validate_junit(path, {"one"}, v.UI)

    def test_provenance_digests_commit_and_scope(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "source-inputs.json").write_text("freeze")
            (root / "staged-production.json").write_text("stage")
            evidence = root / "ui.instrumentation.txt"; evidence.write_text("synthetic pass")
            frozen = {"source_commit": "f" * 40, "source_tree": "e" * 40, "run_id": "example"}
            apks = [{"package": v.TARGET, "sha256": "a" * 64}, {"package": v.TEST, "sha256": "b" * 64}]
            record = v.make_provenance(apks, root, frozen)
            self.assertEqual(record["evidence_sha256"][evidence.name], v.sha256(evidence))
            self.assertEqual(record["source_commit"], frozen["source_commit"])
            self.assertEqual(record["source_tree"], frozen["source_tree"])
            self.assertEqual(record["source_freeze_sha256"], v.sha256(root / "source-inputs.json"))
            self.assertFalse(record["physical_device"])
            self.assertFalse(record["full_app"])
            self.assertFalse(record["provider_requests"])
            evidence.write_text("tampered")
            self.assertNotEqual(record["evidence_sha256"][evidence.name], v.sha256(evidence))
            for bad_apks, commit in ((apks, "main"), (apks[:1], "f"*40), ([{"package": v.TARGET, "sha256": "x"}, apks[1]], "f"*40)):
                with self.assertRaises(v.VerificationError):
                    v.make_provenance(bad_apks, root, {**frozen, "source_commit": commit})

    def test_expected_manifest_matches_restart_and_ui(self):
        expected = run.load_expected(SCRIPTS / "expected-tests.json")
        self.assertEqual(len(expected[v.UI]), 12)
        self.assertEqual(len(expected[v.HOST]), 18)
        # The counts are not a substitute for the exact annotated source methods.
        import re
        folder = SCRIPTS.parents[1] / "verification/android-learning/app/src/androidTest/java/com/openminis/app/verification"
        for cls, methods in expected.items():
            text = (folder / (cls.rsplit(".", 1)[1] + ".kt")).read_text()
            annotated = re.findall(r"@Test\s+fun\s+([A-Za-z][A-Za-z0-9_]*)\s*\(", text)
            self.assertEqual(len(annotated), len(set(annotated)))
            self.assertEqual(set(methods), set(annotated), cls)
        self.assertEqual(len(expected[v.RESTART]), 3)

    def test_invalid_expected_manifests(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "expected.json"
            valid = run.load_expected(SCRIPTS / "expected-tests.json")
            for methods in ([], ["one", "one"], ["one;bad"], ["one#bad"]):
                path.write_text(json.dumps({**valid, v.UI: methods}))
                with self.assertRaises(v.VerificationError):
                    run.load_expected(path)


class Checkout:
    """Tiny checkout with an explicit mocked HEAD; no SDK, git writes or network."""
    def __init__(self, root):
        self.root = root
        self.project = root / "verification/android-learning"
        self.reports = self.project / "reports"
        self.expected = root / "scripts/android-learning/expected-tests.json"
        files = {
            "verification/android-learning/app/build.gradle.kts": 'val productionPatterns = listOf(\n    "conversation/*.kt",\n)\n',
            "src/android/app/src/main/java/com/openminis/app/conversation/A.kt": "class A",
            "scripts/test_android_learning_verification.py": "# test",
            "scripts/test_android_learning_processes.py": "# process witness tests",
            "scripts/android-learning/run.py": "# runner",
            ".github/workflows/verify-learning-android.yml": "# workflow",
            ".gitignore": "verification/android-learning/reports/\nbuild/\n",
            "src/android/gradlew": "wrapper",
            "src/android/gradle/wrapper/gradle-wrapper.jar": "jar",
            "src/android/gradle/wrapper/gradle-wrapper.properties": "pinned",
            "src/android/build.gradle.kts": "plugins {}",
            "src/android/settings.gradle.kts": "settings",
            "src/android/gradle.properties": "properties",
            "src/android/gradle/libs.versions.toml": "versions",
        }
        files["scripts/android-learning/expected-tests.json"] = (SCRIPTS / "expected-tests.json").read_text()
        files["scripts/android-learning/graphics-path-1.0.1.json"] = (SCRIPTS / "graphics-path-1.0.1.json").read_text()
        for locale in ("values", "values-zh"):
            files[f"src/android/app/src/main/res/{locale}/strings.xml"] = "<resources/>"
        for name, text in files.items():
            path = root / name; path.parent.mkdir(parents=True, exist_ok=True); path.write_text(text)
        self.head = {name: (root / name).read_bytes() for name in files}
        self.dirty = ""
        self.commit, self.tree = "f" * 40, "e" * 40

    @staticmethod
    def blob(data):
        return hashlib.sha1(b"blob " + str(len(data)).encode() + b"\0" + data).hexdigest()

    def git(self, *args):
        if args[0] == "status":
            return self.dirty
        if args[0] == "rev-parse":
            return self.tree if args[1] == "HEAD^{tree}" else self.commit
        if args[0] == "ls-tree":
            name = args[-1]
            return f"100644 blob {self.blob(self.head[name])}\t{name}" if name in self.head else ""
        if args[0] == "hash-object":
            return self.blob(Path(args[-1]).read_bytes())
        raise AssertionError(args)

    def patch(self):
        stack = ExitStack()
        for name, value in (("ROOT", self.root), ("PROJECT", self.project), ("git", self.git)):
            stack.enter_context(patch.object(source, name, value))
        stack.enter_context(patch.dict(os.environ, {}, clear=True))
        return stack

    def stage(self):
        java = self.project / "app/build/generated/production/java/com/openminis/app/conversation/A.kt"
        java.parent.mkdir(parents=True, exist_ok=True)
        java.write_bytes((self.root / "src/android/app/src/main/java/com/openminis/app/conversation/A.kt").read_bytes())
        for locale in ("values", "values-zh"):
            path = self.project / f"app/build/generated/production/res/{locale}/strings.xml"
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes((self.root / f"src/android/app/src/main/res/{locale}/strings.xml").read_bytes())

    def ready(self):
        source.before(self.reports)
        (self.reports / "build.log").write_text("synthetic build log")
        self.stage()
        source.after(self.reports)


class SourceTests(unittest.TestCase):
    def test_clean_freeze_wrapper_inputs_and_staging_binding(self):
        with tempfile.TemporaryDirectory() as tmp:
            checkout = Checkout(Path(tmp))
            with checkout.patch():
                checkout.ready()
                frozen = source.validate_context(checkout.reports)
                import uuid
                self.assertEqual(str(uuid.UUID(frozen["run_id"])), frozen["run_id"])
                for name in ("gradlew", "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties", "gradle/libs.versions.toml"):
                    self.assertIn("src/android/" + name, frozen["inputs_sha256"])
                self.assertIn("scripts/android-learning/graphics-path-1.0.1.json", frozen["inputs_sha256"])
                staged = json.loads((checkout.reports / "staged-production.json").read_text())
                self.assertEqual(staged["source_freeze_sha256"], v.sha256(checkout.reports / "source-inputs.json"))

    def test_native_dependency_pin_cannot_change_after_freeze(self):
        with tempfile.TemporaryDirectory() as tmp:
            c = Checkout(Path(tmp))
            with c.patch():
                c.ready()
                (c.root / "scripts/android-learning/graphics-path-1.0.1.json").write_text("{}")
                with self.assertRaises(v.VerificationError):
                    source.validate_context(c.reports)

    def test_dirty_untracked_and_mismatched_commit_rejected_before_init(self):
        for dirty, sha in ((" M tracked", None), ("?? untracked", None), ("", "a"*40), ("", "main")):
            with self.subTest(dirty=dirty, sha=sha), tempfile.TemporaryDirectory() as tmp:
                checkout = Checkout(Path(tmp)); checkout.dirty = dirty
                with checkout.patch(), patch.dict(os.environ, {"GITHUB_SHA": sha} if sha else {}):
                    with self.assertRaises(v.VerificationError):
                        source.before(checkout.reports)
                    self.assertFalse(checkout.reports.exists())

    def test_untracked_ignored_input_and_hidden_modification_rejected(self):
        for change in ("untracked", "modified"):
            with self.subTest(change=change), tempfile.TemporaryDirectory() as tmp:
                checkout = Checkout(Path(tmp))
                if change == "untracked":
                    del checkout.head["src/android/gradlew"]
                else:
                    (checkout.root / "src/android/gradlew").write_text("tampered")
                with checkout.patch(), self.assertRaises(v.VerificationError):
                    source.before(checkout.reports)

    def test_preexisting_apk_and_nonempty_or_symlink_reports(self):
        for stale in ("apk", "file", "symlink"):
            with self.subTest(stale=stale), tempfile.TemporaryDirectory() as tmp:
                checkout = Checkout(Path(tmp))
                if stale == "apk":
                    path = checkout.project / "app/build/outputs/old.apk"
                    path.parent.mkdir(parents=True); path.write_text("old")
                elif stale == "file":
                    checkout.reports.mkdir(); (checkout.reports / "old.log").write_text("old")
                else:
                    checkout.reports.symlink_to(checkout.root, target_is_directory=True)
                with checkout.patch(), self.assertRaises(v.VerificationError):
                    source.before(checkout.reports)

    def test_source_changes_commit_tree_staged_and_evidence_tamper(self):
        for change in ("source", "commit", "tree", "staged", "resource", "extra", "evidence", "symlink"):
            with self.subTest(change=change), tempfile.TemporaryDirectory() as tmp:
                c = Checkout(Path(tmp))
                with c.patch():
                    c.ready()
                    if change == "source":
                        (c.root / "src/android/gradlew").write_text("other")
                    elif change == "commit": c.commit = "b" * 40
                    elif change == "tree": c.tree = "c" * 40
                    else:
                        paths = {"staged": c.project / "app/build/generated/production/java/com/openminis/app/conversation/A.kt",
                                 "resource": c.project / "app/build/generated/production/res/values/strings.xml",
                                 "extra": c.project / "app/build/generated/production/java/extra.txt",
                                 "evidence": c.reports / "staged-production.json",
                                 "symlink": c.project / "app/build/generated/production/java/link"}
                        if change == "symlink": paths[change].symlink_to(c.root)
                        else: paths[change].write_text("tamper")
                    with self.assertRaises((v.VerificationError, json.JSONDecodeError)):
                        source.validate_context(c.reports)

    def test_before_and_after_replays_preserve_evidence(self):
        with tempfile.TemporaryDirectory() as tmp:
            c = Checkout(Path(tmp))
            with c.patch():
                c.ready()
                snapshot = v.report_files(c.reports, v.AFTER_FILES)
                for action in (source.before, source.after):
                    with self.assertRaises(v.VerificationError): action(c.reports)
                    self.assertEqual(snapshot, v.report_files(c.reports, v.AFTER_FILES))


class RunnerFlowTests(unittest.TestCase):
    def invoke(self, c, mode):
        args = ["run.py", mode, "--reports", str(c.reports), "--project", str(c.project), "--expected", str(c.expected)]
        with patch.object(sys, "argv", args):
            return run.main()

    def exercise(self, root, existing=False, tamper=False, before_run=None, during_run=None, replay=False,
                 stage_hook=None, witness_hook=None):
        c = Checkout(root)
        apks = [{"package": v.TARGET, "sha256": "a" * 64}, {"package": v.TEST, "sha256": "b" * 64}]
        emulator = unittest.mock.Mock()
        def adb(*args):
            if args[:4] == ("shell", "pm", "list", "packages"):
                return f"package:{v.TARGET}\n" if existing else "package:android\n"
            if args[:4] == ("shell", "pm", "list", "instrumentation"):
                return f"instrumentation:{v.TEST}/{v.RUNNER} (target={v.TARGET})\n"
            return "Success\n"
        emulator.adb.side_effect = adb
        import uuid
        base = {key: str(uuid.uuid4()) for key in ("recordId", "confirmationId", "version")}
        exported = {}
        events = []
        emulator.events = events
        def instrument(phase, cls, methods, selector, run_id, nonce):
            events.append(("instrument", phase))
            with (c.reports / f"{phase}.instrumentation.txt").open("x") as stream:
                stream.write(output(sorted(methods), cls))
            v.write_junit(c.reports / f"TEST-{phase}.xml", phase, cls, sorted(methods))
            if phase in v.PROCESS_PHASES:
                exported[phase] = {**base, "fingerprint": "a" * 64, "phase": v.PROCESS_PHASES[phase],
                    "pid": list(v.PROCESS_PHASES).index(phase) + 100, "processToken": str(uuid.uuid4()),
                    "runId": run_id, "nonce": nonce}
            if stage_hook:
                stage_hook(c, phase)
        emulator.instrument.side_effect = instrument
        def collect_process(phase):
            events.append(("process", phase))
            value = exported[phase]
            if witness_hook:
                witness_hook(value, phase)
            folder = c.reports / "processes"; folder.mkdir(exist_ok=True)
            with (folder / (v.PROCESS_PHASES[phase] + ".json")).open("x") as stream:
                stream.write(json.dumps(value))
        emulator.collect_process.side_effect = collect_process
        def collect():
            v.save_json(c.reports / "collection.json", {"errors": []})
            (c.reports / "emulator-filtered-logcat.txt").write_text("synthetic filtered logs")
            if during_run:
                during_run(c)
        emulator.collect.side_effect = collect
        with c.patch(), patch.object(run, "inspect_apk", side_effect=lambda p, a, test: apks[int(test)].copy()), patch.object(run, "Emulator", return_value=emulator):
            c.ready()
            self.assertEqual(self.invoke(c, "preflight"), 0)
            if tamper: apks[0]["sha256"] = "c" * 64
            if before_run: before_run(c)
            code = self.invoke(c, "run")
            if replay:
                snapshot = v.report_files(c.reports, v.RUN_FILES)
                for mode in ("preflight", "run"):
                    self.assertEqual(self.invoke(c, mode), 1)
                    self.assertEqual(snapshot, v.report_files(c.reports, v.RUN_FILES))
        return code, emulator, c.reports

    def test_collect_cannot_launder_changed_deleted_or_failed_stage_evidence(self):
        cases = [(f"{phase}.instrumentation.txt", action) for phase in v.PHASES
                 for action in ("valid-edit", "failure", "delete")]
        cases += [(f"TEST-{phase}.xml", action) for phase in v.PHASES
                  for action in ("valid-edit", "failure", "delete")]
        cases += [(name, action) for name in ("processes/seeded.json", "processes/revoked.json",
                  "processes/complete.json", "stage-challenges.json", "emulator.json", "run.started.json")
                  for action in ("valid-edit", "delete")]
        cases += [("collection.json", "delete"), ("emulator-filtered-logcat.txt", "delete")]
        for name, action in cases:
            with self.subTest(name=name, action=action), tempfile.TemporaryDirectory() as tmp:
                def inject(c):
                    path = c.reports / name
                    if action == "delete": path.unlink()
                    elif action == "valid-edit": path.write_text(path.read_text() + "\n")
                    elif name.endswith(".xml"):
                        path.write_text(path.read_text().replace('failures="0"', 'failures="1"'))
                    else: path.write_text("FAILURES!!!\n" + path.read_text())
                code, emulator, reports = self.exercise(Path(tmp), during_run=inject)
                self.assertEqual(code, 1)
                self.assertEqual(emulator.instrument.call_count, 5)
                result = json.loads((reports / "run-result.json").read_text())
                self.assertFalse(result["success"])
                self.assertIn("Final validation failure", result["error"])

    def test_missing_stage_output_fails_before_next_launch(self):
        for name in ("host.instrumentation.txt", "TEST-host.xml"):
            with self.subTest(name=name), tempfile.TemporaryDirectory() as tmp:
                def inject(c, phase):
                    if phase == "host": (c.reports / name).unlink()
                code, emulator, _ = self.exercise(Path(tmp), stage_hook=inject)
                self.assertEqual(code, 1)
                self.assertEqual(emulator.instrument.call_count, 2)
                emulator.collect_process.assert_not_called()

    def test_stage_witness_replay_rejected_before_next_launch(self):
        import uuid
        for field in ("runId", "nonce", "phase", "recordId", "pid"):
            with self.subTest(field=field), tempfile.TemporaryDirectory() as tmp:
                def inject(value, phase):
                    if phase == "restart":
                        value[field] = {"runId": str(uuid.uuid4()), "nonce": str(uuid.uuid4()),
                            "phase": "complete", "recordId": str(uuid.uuid4()), "pid": 100}[field]
                code, emulator, _ = self.exercise(Path(tmp), witness_hook=inject)
                self.assertEqual(code, 1)
                self.assertEqual(emulator.instrument.call_count, 4)
                self.assertEqual(emulator.collect_process.call_count, 2)

    def test_exact_five_launches_and_force_stops(self):
        with tempfile.TemporaryDirectory() as tmp:
            code, emulator, reports = self.exercise(Path(tmp))
            self.assertEqual(code, 0)
            self.assertEqual([call.args[0] for call in emulator.instrument.call_args_list], ["ui", "host", "seed", "restart", "revoked-restart"])
            self.assertEqual(emulator.stop.call_count, 4)
            self.assertEqual(emulator.events, [("instrument", "ui"), ("instrument", "host"),
                ("instrument", "seed"), ("process", "seed"), ("instrument", "restart"),
                ("process", "restart"), ("instrument", "revoked-restart"), ("process", "revoked-restart")])
            calls = emulator.instrument.call_args_list
            self.assertEqual(len({call.args[5] for call in calls}), 5)
            for call in calls:
                v.validate_uuid(call.args[4]); v.validate_uuid(call.args[5])
            emulator.collect.assert_called_once()
            self.assertFalse(any("clear" in call.args for call in emulator.adb.call_args_list))
            self.assertTrue(json.loads((reports / "run-result.json").read_text())["success"])
            provenance = json.loads((reports / "provenance.json").read_text())
            frozen = json.loads((reports / "source-inputs.json").read_text())
            self.assertEqual(provenance["run_id"], frozen["run_id"])
            self.assertEqual(provenance["evidence_sha256"], {k: v for k, v in v.report_files(reports, v.RUN_FILES).items() if k != "provenance.json"})

    def test_existing_identity_not_stopped_or_collected(self):
        with tempfile.TemporaryDirectory() as tmp:
            code, emulator, _ = self.exercise(Path(tmp), existing=True)
            self.assertEqual(code, 1)
            emulator.stop.assert_not_called(); emulator.collect.assert_not_called(); emulator.instrument.assert_not_called()

    def test_digest_tamper_prevents_install(self):
        with tempfile.TemporaryDirectory() as tmp:
            code, emulator, _ = self.exercise(Path(tmp), tamper=True)
            self.assertEqual(code, 1)
            emulator.adb.assert_not_called(); emulator.instrument.assert_not_called()

    def test_success_and_failure_phase_replay_preserve_results(self):
        for existing in (False, True):
            with self.subTest(existing=existing), tempfile.TemporaryDirectory() as tmp:
                self.exercise(Path(tmp), existing=existing, replay=True)

    def test_stale_files_rejected_before_device_or_result_ownership(self):
        for name in ("TEST-ui.xml", "ui.instrumentation.txt", "screenshots/old.png", "junk.json", "run.started.json"):
            with self.subTest(name=name), tempfile.TemporaryDirectory() as tmp:
                def stale(c):
                    path = c.reports / name; path.parent.mkdir(parents=True, exist_ok=True); path.write_text("stale")
                code, emulator, reports = self.exercise(Path(tmp), before_run=stale)
                self.assertEqual(code, 1)
                emulator.adb.assert_not_called()
                self.assertFalse((reports / "run-result.json").exists())
                self.assertEqual((reports / name).read_text(), "stale")

    def test_prior_evidence_and_source_tamper_rejected_before_device(self):
        for name in ("source-inputs.json", "staged-production.json", "build.log", "apk-preflight.json", "preflight-result.json", "preflight-provenance.json"):
            with self.subTest(name=name), tempfile.TemporaryDirectory() as tmp:
                code, emulator, reports = self.exercise(Path(tmp), before_run=lambda c: (c.reports / name).write_text("{}"))
                self.assertEqual(code, 1)
                emulator.adb.assert_not_called()
                self.assertFalse((reports / "run-result.json").exists())

    def test_final_validation_catches_source_and_owned_evidence_changes(self):
        for name in ("source", "staged", "evidence", "unexpected"):
            with self.subTest(name=name), tempfile.TemporaryDirectory() as tmp:
                def tamper(c):
                    path = {"source": c.root / "src/android/gradlew",
                            "staged": c.project / "app/build/generated/production/res/values/strings.xml",
                            "evidence": c.reports / "build.log", "unexpected": c.reports / "unknown.txt"}[name]
                    path.write_text("changed during run")
                code, _, reports = self.exercise(Path(tmp), during_run=tamper)
                self.assertEqual(code, 1)
                result = json.loads((reports / "run-result.json").read_text())
                self.assertFalse(result["success"])
                self.assertIn("Final validation failure", result["error"])

    def test_source_and_staged_tamper_before_after_and_preflight(self):
        for phase in ("after", "preflight"):
            for kind in ("source", "staged"):
                with self.subTest(phase=phase, kind=kind), tempfile.TemporaryDirectory() as tmp:
                    c = Checkout(Path(tmp))
                    with c.patch(), patch.object(run, "inspect_apk") as inspect, patch.object(run, "Emulator") as emulator:
                        source.before(c.reports)
                        c.stage()
                        if phase == "preflight": source.after(c.reports)
                        path = (c.root / "src/android/gradlew" if kind == "source" else
                                c.project / "app/build/generated/production/java/com/openminis/app/conversation/A.kt")
                        path.write_text("changed")
                        if phase == "after":
                            with self.assertRaises(v.VerificationError): source.after(c.reports)
                            self.assertFalse((c.reports / "staged-production.json").exists())
                        else:
                            self.assertEqual(self.invoke(c, "preflight"), 1)
                            self.assertFalse((c.reports / "preflight-result.json").exists())
                        inspect.assert_not_called(); emulator.assert_not_called()

    def test_failed_preflight_is_not_replayed_or_run(self):
        with tempfile.TemporaryDirectory() as tmp:
            c = Checkout(Path(tmp))
            with c.patch(), patch.object(run, "inspect_apk", side_effect=v.VerificationError("broken APK")), patch.object(run, "Emulator") as emulator:
                c.ready()
                self.assertEqual(self.invoke(c, "preflight"), 1)
                snapshot = v.report_files(c.reports, v.PREFLIGHT_FILES)
                self.assertFalse(json.loads((c.reports / "preflight-result.json").read_text())["success"])
                for mode in ("preflight", "run"):
                    self.assertEqual(self.invoke(c, mode), 1)
                    self.assertEqual(snapshot, v.report_files(c.reports, v.PREFLIGHT_FILES))
                emulator.assert_not_called()

    def test_source_and_staged_tamper_before_run(self):
        for kind in ("source", "staged"):
            with self.subTest(kind=kind), tempfile.TemporaryDirectory() as tmp:
                def tamper(c):
                    path = (c.root / "src/android/gradlew" if kind == "source" else
                            c.project / "app/build/generated/production/res/values/strings.xml")
                    path.write_text("tamper")
                code, emulator, reports = self.exercise(Path(tmp), before_run=tamper)
                self.assertEqual(code, 1)
                emulator.adb.assert_not_called()
                self.assertFalse((reports / "run-result.json").exists())

    def test_symlink_evidence_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            def tamper(c):
                path = c.reports / "build.log"; path.unlink(); path.symlink_to(c.expected)
            code, emulator, reports = self.exercise(Path(tmp), before_run=tamper)
            self.assertEqual(code, 1)
            emulator.adb.assert_not_called()
            self.assertFalse((reports / "run-result.json").exists())

if __name__ == "__main__":
    unittest.main()
