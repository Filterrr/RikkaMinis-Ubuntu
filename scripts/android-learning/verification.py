#!/usr/bin/env python3
"""Fail-closed checks for the isolated, synthetic Android learning harness."""
from __future__ import annotations

import hashlib
import json
import re
import subprocess
import xml.etree.ElementTree as ET
import zipfile
import uuid
from pathlib import Path

TARGET = "com.rikkaminis.verification.learning"
TEST = TARGET + ".test"
RUNNER = "androidx.test.runner.AndroidJUnitRunner"
UI = "com.openminis.app.verification.LearningDialogInteractionTest"
HOST = "com.openminis.app.verification.ProjectSubmitHostInteractionTest"
RESTART = "com.openminis.app.verification.LearningRestartTest"
ANDROID = "{http://schemas.android.com/apk/res/android}"
FORBIDDEN_PERMISSIONS = {"android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE", "android.permission.CHANGE_NETWORK_STATE"}
NATIVE_PIN = json.loads(Path(__file__).with_name("graphics-path-1.0.1.json").read_text())


class VerificationError(RuntimeError):
    pass


def require(condition: bool, message: str) -> None:
    if not condition:
        raise VerificationError(message)


def command(args: list[str], timeout: int = 120) -> str:
    result = subprocess.run(args, capture_output=True, text=True, timeout=timeout)
    require(result.returncode == 0, f"Command failed ({result.returncode}): {args!r}\n{result.stdout}\n{result.stderr}")
    return result.stdout


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def validate_manifest(xml: str, test: bool) -> dict:
    root = ET.fromstring(xml)
    expected = TEST if test else TARGET
    require(root.tag == "manifest" and root.get("package") == expected, f"Unexpected APK identity, wanted {expected}")
    permissions = {node.get(ANDROID + "name", "") for node in root.iter() if node.tag.startswith("uses-permission")}
    require(not permissions & FORBIDDEN_PERMISSIONS, f"Network permission forbidden: {permissions}")
    # Both artifacts must remain offline, not just the target.
    require(all(not p.endswith((".INTERNET", ".ACCESS_NETWORK_STATE", ".CHANGE_NETWORK_STATE")) for p in permissions), "Network permission alias")
    app = root.find("application")
    require(app is not None, "Missing application")
    require(root.get(ANDROID + "sharedUserId") is None, "Shared user identity forbidden")
    require(app.get(ANDROID + "testOnly") == "true" if test else True, "Test APK must be testOnly")
    instrumentation = root.findall("instrumentation")
    if test:
        require(len(instrumentation) == 1, "Expected exactly one instrumentation runner")
        require(instrumentation[0].get(ANDROID + "name") == RUNNER, "Wrong runner")
        require(instrumentation[0].get(ANDROID + "targetPackage") == TARGET, "Wrong instrumentation target")
    else:
        require(not instrumentation, "Target contains instrumentation")
    return {"package": expected, "permissions": sorted(permissions), "runner": RUNNER if test else None}


def validate_apk_contents(apk: zipfile.ZipFile, test: bool) -> list[dict]:
    """One pinned upstream graphics dependency, never a filename-only allowlist."""
    names = apk.namelist()
    require(len(names) == len(set(names)), "Duplicate APK entries forbidden")
    require(apk.testzip() is None, "Corrupt APK entry")
    require(not any(n.startswith("assets/") for n in names), "Native/full-app assets forbidden")
    native = {n for n in names if n.startswith("lib/") or n.lower().endswith(".so")}
    if test:
        require(not native, "Instrumentation native libraries forbidden")
        return []
    pin = NATIVE_PIN
    require(native == {pin["apk_entry"]}, "Only the pinned x86_64 graphics-path entry is allowed")
    require(pin["version_entry"] in names and apk.read(pin["version_entry"]).decode("ascii").strip() == pin["version"],
            "graphics-path dependency version mismatch")
    library = apk.read(pin["apk_entry"])
    digest = hashlib.sha256(library).hexdigest()
    require(len(library) == pin["library_bytes"] and digest == pin["library_sha256"],
            "graphics-path library differs from the fixed official AAR")
    return [{"entry": pin["apk_entry"], "coordinate": pin["coordinate"],
             "sha256": digest, "bytes": len(library),
             "artifact_url": pin["artifact_url"], "artifact_sha256": pin["artifact_sha256"]}]


def inspect_apk(path: Path, analyzer: str, test: bool) -> dict:
    check_path(path)
    require(path.is_file(), f"Missing APK: {path}")
    with zipfile.ZipFile(path) as apk:
        native = validate_apk_contents(apk, test)
    info = validate_manifest(command([analyzer, "manifest", "print", str(path)]), test)
    info.update({"file": path.name, "sha256": sha256(path), "bytes": path.stat().st_size,
                 "native_libraries": native})
    return info


def parse_instrumentation(text: str, expected: set[str], class_name: str) -> list[str]:
    """Require a completed start/pass pair per expected method, plus exact totals."""
    require(bool(expected), "Zero expected tests forbidden")
    require(not re.search(r"FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|Process crashed|shortMsg=|INSTRUMENTATION_RESULT: (?:shortMsg|longMsg)=", text, re.I), "Instrumentation failure marker")
    require(re.findall(r"^INSTRUMENTATION_CODE: (-?\d+)\s*$", text, re.M) == ["-1"], "Missing successful final instrumentation code")
    totals = re.findall(r"^OK \((\d+) tests?\)\s*$", text, re.M)
    require(totals == [str(len(expected))], "Missing or wrong JUnit completion total")
    bundle: dict[str, str] = {}
    started: set[str] = set()
    passed: list[str] = []
    for line in text.splitlines():
        match = re.fullmatch(r"INSTRUMENTATION_STATUS: ([A-Za-z]+)=(.*)", line)
        if match:
            bundle[match[1]] = match[2]
        status = re.fullmatch(r"INSTRUMENTATION_STATUS_CODE: (-?\d+)", line)
        if not status:
            continue
        code = int(status[1])
        require(code in (0, 1), f"Skipped/failed/unknown test status {code}")
        method = bundle.get("test", "")
        require(bundle.get("class") == class_name and method in expected, "Unexpected test identity")
        require(bundle.get("numtests") == str(len(expected)), "Partial/wrong run count")
        if code == 1:
            require(method not in started, "Duplicate test start")
            started.add(method)
        else:
            require(method in started and method not in passed, "Missing start or duplicate completion")
            passed.append(method)
        bundle = {}
    require(set(passed) == expected and started == expected, "Incomplete test run")
    return passed


def write_junit(path: Path, phase: str, class_name: str, passed: list[str]) -> None:
    root = ET.Element("testsuite", name=phase, tests=str(len(passed)), failures="0", errors="0", skipped="0")
    for method in passed:
        ET.SubElement(root, "testcase", classname=class_name, name=method)
    check_path(path)
    with path.open("xb") as stream:
        ET.ElementTree(root).write(stream, encoding="utf-8", xml_declaration=True)


def validate_junit(path: Path, expected: set[str], class_name: str) -> None:
    root = ET.parse(path).getroot()
    require(root.tag in ("testsuite", "testsuites"), "Wrong JUnit root")
    suites = [n for n in root.iter("testsuite")]
    require(bool(suites), "Missing suites")
    for node in suites:
        for field in ("failures", "errors", "skipped"):
            require(node.get(field) == "0", f"JUnit nonzero/missing {field}")
        require(node.get("tests", "").isdigit(), "Missing JUnit count")
    cases = list(root.iter("testcase"))
    require(len(cases) == len(expected) > 0, "Zero/partial/duplicate JUnit tests")
    require(sum(int(s.get("tests", "0")) for s in suites) == len(cases), "JUnit total mismatch")
    require({c.get("name") for c in cases} == expected, "JUnit methods mismatch")
    require(all(c.get("classname") == class_name and not list(c) for c in cases), "JUnit failed/skipped/wrong class")


def validate_serial(serial: str, devices: str, qemu: str, api: str, abi: str) -> None:
    require(re.fullmatch(r"emulator-[0-9]+", serial) is not None, "Physical/non-emulator serial forbidden")
    rows = [line.split() for line in devices.splitlines()[1:] if line.strip()]
    require(rows == [[serial, "device"]], "Expected exclusively one authorized ephemeral emulator")
    require(qemu.strip() == "1" and api.strip() == "35" and abi.strip() == "x86_64", "Wrong emulator isolation/API/ABI")


# Finite phase-owned paths prevent accidentally laundering stale evidence.
BEFORE_FILES = {"source-before.started.json", "source-inputs.json", "build.log"}
AFTER_FILES = BEFORE_FILES | {"source-after.started.json", "staged-production.json"}
PREFLIGHT_FILES = AFTER_FILES | {"preflight.started.json", "apk-preflight.json", "preflight-result.json", "preflight-provenance.json"}
PHASES = ("ui", "host", "seed", "restart", "revoked-restart")
PROCESS_PHASES = {"seed": "seeded", "restart": "revoked", "revoked-restart": "complete"}
RUN_FILES = PREFLIGHT_FILES | {"run.started.json", "stage-challenges.json", "emulator.json", "collection.json", "emulator-filtered-logcat.txt", "run-result.json", "provenance.json"} | {
    name for phase in PHASES for name in (f"{phase}.instrumentation.txt", f"TEST-{phase}.xml")}


def check_path(path: Path) -> None:
    path = path.absolute()
    require(not any(p.is_symlink() for p in (path, *path.parents)), f"Symlink forbidden: {path}")


def report_files(report_dir: Path, allowed: set[str]) -> dict[str, str]:
    check_path(report_dir)
    require(report_dir.is_dir(), "Missing initialized report directory")
    evidence = {}
    for path in sorted(report_dir.rglob("*")):
        check_path(path)
        name = str(path.relative_to(report_dir))
        if path.is_dir():
            require("run.started.json" in allowed and name in {"screenshots", "processes"}, f"Unexpected evidence directory: {name}")
            continue
        require(path.is_file(), f"Non-regular evidence: {name}")
        screenshot = ("run.started.json" in allowed and re.fullmatch(r"screenshots/[A-Za-z0-9_-]+\.png", name))
        witness = ("run.started.json" in allowed and name in {
            "processes/seeded.json", "processes/revoked.json", "processes/complete.json"})
        require(name in allowed or screenshot or witness, f"Unexpected/stale evidence: {name}")
        evidence[name] = sha256(path)
    return evidence


def validate_uuid(value: object) -> None:
    require(isinstance(value, str) and str(uuid.UUID(value)) == value, "Invalid canonical UUID")


def validate_process_witness(path: Path, phase: str, run_id: str, nonce: str) -> dict:
    """Check an export immediately, before launching the next process."""
    validate_uuid(run_id)
    validate_uuid(nonce)
    def unique(pairs):
        value = {}
        for key, item in pairs:
            require(key not in value, "Duplicate process witness key")
            value[key] = item
        return value
    fields = {"recordId", "fingerprint", "confirmationId", "version", "phase", "pid", "processToken", "runId", "nonce"}
    check_path(path)
    require(path.is_file() and path.stat().st_size <= 8192, "Missing/oversize process witness")
    value = json.loads(path.read_text(), object_pairs_hook=unique)
    require(isinstance(value, dict) and set(value) == fields and value["phase"] == phase, "Wrong process witness shape/phase")
    require(type(value["pid"]) is int and value["pid"] > 0, "Invalid process PID")
    for field in ("recordId", "confirmationId", "version", "processToken", "runId", "nonce"):
        validate_uuid(value[field])
    require(value["runId"] == run_id and value["nonce"] == nonce, "Process witness run/challenge mismatch")
    require(isinstance(value["fingerprint"], str) and re.fullmatch(r"[0-9a-f]{64}", value["fingerprint"]) is not None,
            "Invalid record fingerprint")
    return value


def validate_process_identities(records: list[dict]) -> None:
    require(len({r["pid"] for r in records}) == len(records) and
            len({r["processToken"] for r in records}) == len(records), "Independent process identities required")
    for field in ("recordId", "fingerprint", "confirmationId", "version"):
        require(len({r[field] for r in records}) == 1, "Restart witness lost approved identity")


def validate_process_witnesses(report_dir: Path, run_id: str, phase_nonces: dict[str, str]) -> dict:
    """Require exactly three independent exports bound to this run's challenges."""
    validate_uuid(run_id)
    require(set(phase_nonces) == set(PROCESS_PHASES), "Wrong process challenge stages")
    for nonce in phase_nonces.values():
        validate_uuid(nonce)
    require(len(set(phase_nonces.values())) == 3, "Independent stage challenges required")
    folder = report_dir / "processes"
    check_path(folder)
    require(folder.is_dir() and {p.name for p in folder.iterdir()} ==
            {name + ".json" for name in PROCESS_PHASES.values()}, "Expected exactly three process witness files")
    records = [validate_process_witness(folder / f"{name}.json", name, run_id, phase_nonces[phase])
               for phase, name in PROCESS_PHASES.items()]
    validate_process_identities(records)
    return {"phases": [r["phase"] for r in records], "pids": [r["pid"] for r in records],
            "process_tokens": [r["processToken"] for r in records]}


def make_provenance(apks: list[dict], report_dir: Path, frozen: dict, mode: str = "run") -> dict:
    require(re.fullmatch(r"[0-9a-f]{40}", frozen["source_commit"]) is not None, "Missing exact source commit")
    require(re.fullmatch(r"[0-9a-f]{40}", frozen["source_tree"]) is not None, "Missing exact source tree")
    require(len(apks) == 2 and {a["package"] for a in apks} == {TARGET, TEST}, "Wrong provenance APK identities")
    for apk in apks:
        require(re.fullmatch(r"[0-9a-f]{64}", apk["sha256"]) is not None, "Invalid APK digest")
    evidence = report_files(report_dir, RUN_FILES if mode == "run" else PREFLIGHT_FILES)
    evidence.pop("provenance.json", None)
    if mode == "preflight":
        evidence.pop("preflight-provenance.json", None)
    return {"schema": 2, **{k: frozen[k] for k in ("run_id", "source_commit", "source_tree")},
            "source_freeze_sha256": sha256(report_dir / "source-inputs.json"),
            "staged_production_sha256": sha256(report_dir / "staged-production.json"),
            "scope": "synthetic-standalone-offline-emulator-only", "physical_device": False,
            "full_app": False, "provider_requests": False, "apks": apks, "evidence_sha256": evidence}


def validate_preflight(report_dir: Path, binding: dict) -> None:
    evidence = report_files(report_dir, PREFLIGHT_FILES)
    result = json.loads((report_dir / "preflight-result.json").read_text())
    require(result["success"] is True, "Preflight did not succeed")
    provenance = json.loads((report_dir / "preflight-provenance.json").read_text())
    evidence.pop("preflight-provenance.json")
    require(provenance["evidence_sha256"] == evidence, "Preflight evidence changed")
    require(all(provenance[k] == value for k, value in binding.items()), "Preflight provenance source mismatch")
    require(json.loads((report_dir / "preflight.started.json").read_text()) == binding, "Preflight start mismatch")


def save_json(path: Path, data: object) -> None:
    check_path(path)
    with path.open("x") as stream:
        stream.write(json.dumps(data, indent=2, sort_keys=True) + "\n")
