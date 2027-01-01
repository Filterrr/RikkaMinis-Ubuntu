#!/usr/bin/env python3
"""Build artifact preflight and five independent offline emulator test launches.

Never installs a user/full app, contacts a provider, clears data between phases,
uses an unqualified adb command, or accepts a physical device.
"""
from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import shlex
import subprocess
import sys
import uuid
from pathlib import Path

sys.dont_write_bytecode = True

from verification import (TARGET, TEST, RUNNER, UI, HOST, RESTART,
                          command, inspect_apk, make_provenance, parse_instrumentation,
                          require, save_json, sha256, validate_junit, validate_serial,
                          write_junit, report_files, AFTER_FILES, PREFLIGHT_FILES, RUN_FILES,
                          validate_preflight, check_path, validate_process_witnesses,
                          validate_process_witness, validate_process_identities, validate_uuid,
                          PHASES, PROCESS_PHASES)
import source_inputs as source


def load_expected(path: Path) -> dict[str, list[str]]:
    expected = json.loads(path.read_text())
    require(set(expected) == {UI, HOST, RESTART}, "Wrong expected test classes")
    for methods in expected.values():
        require(isinstance(methods, list) and len(methods) > 0 and len(set(methods)) == len(methods), "Empty/duplicate expected methods")
        require(all(isinstance(m, str) and re.fullmatch(r"[A-Za-z][A-Za-z0-9_]*", m) for m in methods), "Invalid method identity")
    require(set(expected[RESTART]) == {"seedState", "verifyAfterProcessRestart", "verifyRevokedAfterProcessRestart"}, "Wrong restart phases")
    return expected


def stage_specs(expected: dict[str, list[str]]) -> dict[str, tuple[str, set[str], str]]:
    return {"ui": (UI, set(expected[UI]), UI), "host": (HOST, set(expected[HOST]), HOST),
            **{phase: (RESTART, {method}, RESTART + "#" + method) for phase, method in
               (("seed", "seedState"), ("restart", "verifyAfterProcessRestart"),
                ("revoked-restart", "verifyRevokedAfterProcessRestart"))}}


def validate_stage(reports: Path, phase: str, spec: tuple[str, set[str], str]) -> dict[str, str]:
    class_name, methods, _ = spec
    log = reports / f"{phase}.instrumentation.txt"
    junit = reports / f"TEST-{phase}.xml"
    for path in (log, junit):
        check_path(path)
        require(path.is_file(), f"Missing stage evidence: {path.name}")
    # Freeze before parsing and check again afterwards to bind exactly these bytes.
    digests = {path.name: sha256(path) for path in (log, junit)}
    parse_instrumentation(log.read_text(), methods, class_name)
    validate_junit(junit, methods, class_name)
    require(all(sha256(reports / name) == digest for name, digest in digests.items()),
            "Stage evidence changed during validation")
    return digests


def freeze_files(reports: Path, names) -> dict[str, str]:
    result = {}
    for name in names:
        path = reports / name
        check_path(path)
        require(path.is_file(), f"Missing frozen evidence: {name}")
        result[name] = sha256(path)
    return result


class Emulator:
    def __init__(self, serial: str, reports: Path):
        self.serial, self.reports = serial, reports
        validate_serial(serial, command(["adb", "devices"]), self.adb("shell", "getprop", "ro.kernel.qemu"), self.adb("shell", "getprop", "ro.build.version.sdk"), self.adb("shell", "getprop", "ro.product.cpu.abi"))
        self.isolated = True

    def adb(self, *args: str, timeout: int = 120) -> str:
        require(re.fullmatch(r"emulator-[0-9]+", self.serial) is not None, "Physical serial forbidden")
        if args and args[0] == "shell":
            return command(["adb", "-s", self.serial, "shell", shlex.join(args[1:])], timeout)
        return command(["adb", "-s", self.serial, *args], timeout)

    def stop(self) -> None:
        self.adb("shell", "am", "force-stop", TARGET)
        # Android pidof exits 1 when no process exists: preserve that distinction.
        result = subprocess.run(["adb", "-s", self.serial, "shell", "pidof", TARGET], capture_output=True, text=True, timeout=30)
        require(result.returncode == 1 and not result.stdout.strip() and not result.stderr.strip(), "Target process survived force-stop or pidof failed")

    def instrument(self, phase: str, class_name: str, methods: set[str], selector: str,
                   run_id: str, nonce: str) -> None:
        validate_uuid(run_id)
        validate_uuid(nonce)
        args = ["adb", "-s", self.serial, "shell", "am", "instrument", "-w", "-r",
                "-e", "verificationRunId", run_id, "-e", "verificationNonce", nonce,
                "-e", "class", selector, f"{TEST}/{RUNNER}"]
        output = self.reports / f"{phase}.instrumentation.txt"
        # Stream to disk so a host timeout does not erase the failure evidence.
        with output.open("x") as stream:
            result = subprocess.run(args, stdout=stream, stderr=subprocess.STDOUT, text=True, timeout=900)
        require(result.returncode == 0, f"Instrumentation command exited {result.returncode}: {phase}")
        passed = parse_instrumentation(output.read_text(), methods, class_name)
        junit = self.reports / f"TEST-{phase}.xml"
        write_junit(junit, phase, class_name, passed)
        validate_junit(junit, methods, class_name)

    def collect_process(self, phase: str) -> Path:
        require(phase in PROCESS_PHASES, "Unknown process stage")
        folder = self.reports / "processes"
        check_path(folder)
        folder.mkdir(exist_ok=True)
        name = PROCESS_PHASES[phase] + ".json"
        path = folder / name
        check_path(path)
        # Exclusive local write: collect must never replace a stage snapshot.
        with path.open("x") as stream:
            stream.write(self.adb("exec-out", "cat", f"/sdcard/Android/data/{TARGET}/files/verification-processes/{name}"))
        return path

    def collect(self) -> None:
        errors = []
        try:
            logs = self.adb("logcat", "-d", "-v", "threadtime", "LearningVerification:V", "TestRunner:V", "AndroidRuntime:E", "*:S")
            with (self.reports / "emulator-filtered-logcat.txt").open("x") as stream:
                stream.write(logs)
        except Exception as error:
            errors.append(str(error))
        for directory, local in (("verification-screenshots", "screenshots"),):
            remote = f"/sdcard/Android/data/{TARGET}/files/{directory}"
            try:
                exists = subprocess.run(["adb", "-s", self.serial, "shell", "test", "-d", remote], capture_output=True, text=True, timeout=30)
                if exists.returncode == 0:
                    self.adb("pull", remote, str(self.reports / local))
                else:
                    require(exists.returncode == 1, "Cannot check synthetic evidence directory")
            except Exception as error:
                errors.append(str(error))
        save_json(self.reports / "collection.json", {"errors": errors, "scope": "ephemeral-emulator synthetic app screenshots, process witnesses and filtered test logs only"})
        require(not errors, "Evidence collection failed: " + "; ".join(errors))


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("preflight", "run"))
    parser.add_argument("--project", type=Path, default=Path("verification/android-learning"))
    parser.add_argument("--reports", type=Path, default=Path("verification/android-learning/reports"))
    parser.add_argument("--expected", type=Path, default=Path(__file__).with_name("expected-tests.json"))
    parser.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL", "emulator-5554"))
    parser.add_argument("--apkanalyzer", default=shutil.which("apkanalyzer") or str(Path(os.environ.get("ANDROID_HOME", "/missing-sdk")) / "cmdline-tools/latest/bin/apkanalyzer"))
    args = parser.parse_args()
    args.reports = args.reports.absolute()
    # Ownership is acquired only after all prior-phase evidence is validated.
    owned = False
    frozen = None
    record = None
    initial_evidence = None
    emulator = None
    owns_identity = False
    apks: list[dict] = []
    success = False
    error_text = None
    stage_hashes = {}
    phase_nonces = {}
    process_records = []
    specs = {}
    try:
        report_files(args.reports, AFTER_FILES if args.mode == "preflight" else PREFLIGHT_FILES)
        require(args.project.resolve() == source.PROJECT.resolve(), "Only the frozen standalone project is allowed")
        require(args.expected.resolve() == (source.ROOT / "scripts/android-learning/expected-tests.json").resolve(), "Expected tests must be frozen input")
        frozen = source.validate_context(args.reports)
        link = {**source.binding(args.reports, frozen),
                "staged_production_sha256": sha256(args.reports / "staged-production.json")}
        if args.mode == "run":
            validate_preflight(args.reports, link)
        initial_evidence = report_files(args.reports, AFTER_FILES if args.mode == "preflight" else PREFLIGHT_FILES)
        save_json(args.reports / f"{args.mode}.started.json", link)
        owned = True
        expected = load_expected(args.expected)
        apk_paths = [args.project / "app/build/outputs/apk/debug/app-debug.apk", args.project / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"]
        apks = [inspect_apk(path, args.apkanalyzer, index == 1) for index, path in enumerate(apk_paths)]
        record = {**link, "apks": apks, "expected_tests_sha256": sha256(args.expected), "expected_tests": expected}
        preflight = args.reports / "apk-preflight.json"
        if args.mode == "preflight":
            save_json(preflight, record)
            success = True
        else:
            require(preflight.is_file() and json.loads(preflight.read_text()) == record, "APK/expected manifest changed since preflight")
            validate_uuid(frozen["run_id"])
            specs = stage_specs(expected)
            phase_nonces = {phase: str(uuid.uuid4()) for phase in PHASES}
            require(len(set(phase_nonces.values())) == len(PHASES), "Repeated stage challenge")
            save_json(args.reports / "stage-challenges.json", {"run_id": frozen["run_id"], "phase_nonces": phase_nonces})
            stage_hashes.update(freeze_files(args.reports, ("run.started.json", "stage-challenges.json")))
            emulator = Emulator(args.serial, args.reports)
            save_json(args.reports / "emulator.json", {"serial": args.serial, "api": 35, "abi": "x86_64", "qemu": True, "fresh_identity_required": True})
            packages = set(emulator.adb("shell", "pm", "list", "packages").splitlines())
            require(f"package:{TARGET}" not in packages and f"package:{TEST}" not in packages, "Fresh standalone identity required; refusing existing data")
            owns_identity = True
            emulator.adb("install", "--no-streaming", "-t", str(apk_paths[0]))
            emulator.adb("install", "--no-streaming", "-t", str(apk_paths[1]))
            runners = emulator.adb("shell", "pm", "list", "instrumentation")
            require(f"instrumentation:{TEST}/{RUNNER} (target={TARGET})" in runners.splitlines(), "Installed instrumentation identity mismatch")
            stage_hashes.update(freeze_files(args.reports, ("emulator.json",)))
            for phase, spec in specs.items():
                emulator.instrument(phase, *spec, frozen["run_id"], phase_nonces[phase])
                stage_hashes.update(validate_stage(args.reports, phase, spec))
                if phase in PROCESS_PHASES:
                    emulator.collect_process(phase)
                    name = f"processes/{PROCESS_PHASES[phase]}.json"
                    snapshot = freeze_files(args.reports, (name,))
                    process_records.append(validate_process_witness(args.reports / name,
                        PROCESS_PHASES[phase], frozen["run_id"], phase_nonces[phase]))
                    validate_process_identities(process_records)
                    require(freeze_files(args.reports, (name,)) == snapshot, "Process witness changed during validation")
                    stage_hashes.update(snapshot)
                    emulator.stop()
                require(freeze_files(args.reports, stage_hashes) == stage_hashes, "Earlier stage evidence changed")
            success = True
    except Exception as error:
        error_text = f"{type(error).__name__}: {error}"
        print(error_text, file=sys.stderr)
    finally:
        if emulator is not None and owns_identity:
            for action in (emulator.stop, emulator.collect):
                try:
                    action()
                except Exception as error:
                    success = False
                    error_text = (error_text or "") + f"\nCleanup/evidence failure: {error}"
        if owned:
            try:
                if args.mode == "run" and success:
                    validate_process_witnesses(args.reports, frozen["run_id"],
                                               {phase: phase_nonces[phase] for phase in PROCESS_PHASES})
                    for phase, spec in specs.items():
                        require(validate_stage(args.reports, phase, spec) ==
                                {name: stage_hashes[name] for name in
                                 (f"{phase}.instrumentation.txt", f"TEST-{phase}.xml")},
                                "Stage evidence changed after validation")
                    # Collection itself is required and must also survive to provenance.
                    stage_hashes.update(freeze_files(args.reports, ("collection.json", "emulator-filtered-logcat.txt")))
                    require(json.loads((args.reports / "collection.json").read_text())["errors"] == [],
                            "Collection reported errors")
                require(freeze_files(args.reports, stage_hashes) == stage_hashes, "Frozen run evidence changed")
                require(source.validate_context(args.reports) == frozen, "Source changed during phase")
                current = report_files(args.reports, RUN_FILES if args.mode == "run" else PREFLIGHT_FILES)
                require(all(current.get(k) == value for k, value in initial_evidence.items()), "Earlier phase evidence changed")
                if record is not None:
                    require([inspect_apk(path, args.apkanalyzer, index == 1) for index, path in enumerate(apk_paths)] == apks,
                            "APK changed during phase")
            except Exception as error:
                success = False
                error_text = (error_text or "") + f"\nFinal validation failure: {error}"
            # Each phase writes exactly once. A rejected replay owns nothing and
            # cannot replace an earlier pass, failure, or provenance record.
            try:
                provenance = make_provenance(apks, args.reports, frozen, args.mode)
                require(all(provenance["evidence_sha256"].get(name) == digest
                            for name, digest in {**initial_evidence, **stage_hashes}.items()),
                        "Evidence changed before provenance snapshot")
            except Exception as error:
                provenance = None
                success = False
                error_text = (error_text or "") + f"\nProvenance failure: {error}"
                print(f"Provenance failure: {error}", file=sys.stderr)
            try:
                result_path = args.reports / f"{args.mode}-result.json"
                save_json(result_path, {"success": success, "error": error_text,
                          "run_id": frozen["run_id"], "scope": "synthetic-standalone-offline-emulator-only; not physical/full app/model sending"})
                if provenance is not None:
                    provenance["evidence_sha256"][result_path.name] = sha256(result_path)
                    destination = "preflight-provenance.json" if args.mode == "preflight" else "provenance.json"
                    save_json(args.reports / destination, provenance)
            except Exception as error:
                success = False
                print(f"Result/provenance write failure: {error}", file=sys.stderr)
    return 0 if success else 1


if __name__ == "__main__":
    sys.exit(main())
