#!/usr/bin/env python3
"""Freeze a clean, tracked checkout before building; verify exact staged bytes."""
from pathlib import Path
import argparse
import fnmatch
import json
import os
import re
import subprocess
import uuid
import sys

# Direct CLI invocations must not dirty the checkout with imported bytecode.
sys.dont_write_bytecode = True

from verification import (require, sha256, save_json, report_files,
                          BEFORE_FILES, AFTER_FILES, check_path)

ROOT = Path(__file__).resolve().parents[2]
PROJECT = ROOT / "verification/android-learning"
REPORTS = PROJECT / "reports"


def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT).decode().strip()


def identity():
    require(not git("status", "--porcelain=v1", "--untracked-files=all", "--ignore-submodules=none"),
            "Clean git tree required (including untracked files)")
    commit, tree = git("rev-parse", "HEAD"), git("rev-parse", "HEAD^{tree}")
    require(os.environ.get("GITHUB_SHA", commit) == commit, "GITHUB_SHA must equal exact HEAD")
    return {"source_commit": commit, "source_tree": tree}


def inputs(reports=REPORTS):
    files = set()
    for folder in (ROOT / "src/android/app/src/main/java", PROJECT, ROOT / "scripts/android-learning"):
        for path in folder.rglob("*"):
            if path == reports or reports in path.parents:
                continue
            if any(part in {"build", ".gradle", "reports", "__pycache__"} for part in path.relative_to(folder).parts):
                continue
            check_path(path)
            if path.is_file():
                files.add(path)
    files.update((ROOT / "scripts/test_android_learning_verification.py",
                  ROOT / "scripts/test_android_learning_processes.py",
                  ROOT / ".github/workflows/verify-learning-android.yml"))
    android = ROOT / "src/android"
    # The invoked Gradle wrapper and its pinned distribution are build inputs too.
    files.update(android / p for p in ("gradlew", "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties"))
    files.update(p for p in android.iterdir() if p.is_file() and
                 (p.name.endswith((".gradle", ".gradle.kts", ".properties")) or p.name == "gradlew.bat"))
    files.update(p for p in (android / "gradle").rglob("*") if p.is_file())
    for locale in ("values", "values-zh"):
        files.add(ROOT / f"src/android/app/src/main/res/{locale}/strings.xml")
    result = {}
    for path in sorted(files):
        check_path(path)
        relative = str(path.relative_to(ROOT))
        require(path.is_file(), f"Missing frozen input: {relative}")
        # HEAD membership AND exact blob comparison: ignored/untracked or index-only
        # inputs, assume-unchanged bits and checkout filters cannot supply other bytes.
        entry = git("ls-tree", "HEAD", "--", relative).split()
        require(len(entry) >= 3 and entry[0] in {"100644", "100755"} and entry[1] == "blob",
                f"Frozen input must be tracked in HEAD: {relative}")
        require(git("hash-object", "--no-filters", str(path)) == entry[2],
                f"Frozen input differs from HEAD: {relative}")
        result[relative] = sha256(path)
    return result


def verify_staged():
    build = (PROJECT / "app/build.gradle.kts").read_text()
    block = build.split("val productionPatterns = listOf(", 1)[1].split("\n)", 1)[0]
    patterns = re.findall(r'"([A-Za-z0-9_/*.-]+\.kt)"', block)
    require(bool(patterns), "No selected production patterns")
    source = ROOT / "src/android/app/src/main/java/com/openminis/app"
    expected = {str(p.relative_to(source)): sha256(p) for p in source.rglob("*.kt")
                if any(fnmatch.fnmatchcase(str(p.relative_to(source)), pattern) for pattern in patterns)}
    def staged_files(folder):
        check_path(folder)
        result = {}
        for p in folder.rglob("*"):
            check_path(p)
            require(p.is_file() or p.is_dir(), f"Non-regular staged input: {p}")
            if p.is_file():
                result[str(p.relative_to(folder))] = sha256(p)
        return result
    # Include every staged file, not just *.kt: extra injected files are not evidence.
    actual = staged_files(PROJECT / "app/build/generated/production/java")
    require(actual == {"com/openminis/app/" + k: v for k, v in expected.items()} and bool(actual),
            "Staged production sources are missing, extra or byte-different")
    actual_res = staged_files(PROJECT / "app/build/generated/production/res")
    expected_res = {f"{locale}/strings.xml": sha256(ROOT / f"src/android/app/src/main/res/{locale}/strings.xml") for locale in ("values", "values-zh")}
    require(actual_res == expected_res, "Staged production resources differ")
    return {"production_files": expected, "resources": expected_res}


def load_frozen(reports):
    frozen = json.loads((reports / "source-inputs.json").read_text())
    require(str(uuid.UUID(frozen["run_id"])) == frozen["run_id"], "Invalid run ID")
    require(identity() == {k: frozen[k] for k in ("source_commit", "source_tree")}, "Git identity changed since freeze")
    require(inputs(reports) == frozen["inputs_sha256"], "Verification inputs changed since freeze")
    started = json.loads((reports / "source-before.started.json").read_text())
    require(started == {"run_id": frozen["run_id"]}, "Source initialization run ID mismatch")
    return frozen


def binding(reports, frozen):
    return {k: frozen[k] for k in ("run_id", "source_commit", "source_tree")} | {
        "source_freeze_sha256": sha256(reports / "source-inputs.json")}


def validate_context(reports):
    frozen = load_frozen(reports)
    staged = json.loads((reports / "staged-production.json").read_text())
    require(staged == {**binding(reports, frozen), "inputs_unchanged": True, **verify_staged()},
            "Staged evidence changed or belongs to another source/run")
    require(json.loads((reports / "source-after.started.json").read_text()) == binding(reports, frozen),
            "Staging phase run mismatch")
    return frozen


def before(reports):
    check_path(reports)
    require(not reports.exists() or (reports.is_dir() and not any(reports.iterdir())),
            "New or empty report directory required; never erase old evidence")
    source = identity()
    current = inputs(reports)
    outputs = PROJECT / "app/build/outputs"
    check_path(outputs)
    for path in outputs.rglob("*"):
        check_path(path)
        require(path.suffix.lower() != ".apk", "Preexisting APK outputs; fresh workspace required")
    require(identity() == source, "Git changed during initialization")
    reports.mkdir(parents=True, exist_ok=True)
    # Exclusive marker arbitrates simultaneous initializers even for an empty dir.
    run_id = str(uuid.uuid4())
    save_json(reports / "source-before.started.json", {"run_id": run_id})
    save_json(reports / "source-inputs.json", {"schema": 2, "run_id": run_id, **source, "inputs_sha256": current})
    return current


def after(reports):
    report_files(reports, BEFORE_FILES)
    frozen = load_frozen(reports)
    save_json(reports / "source-after.started.json", binding(reports, frozen))
    staged = verify_staged()
    # A final check also catches changes while stage verification was running.
    load_frozen(reports)
    save_json(reports / "staged-production.json", {**binding(reports, frozen), "inputs_unchanged": True, **staged})
    report_files(reports, AFTER_FILES)
    return frozen["inputs_sha256"]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("phase", choices=("before", "after"))
    parser.add_argument("--reports", type=Path, default=REPORTS)
    args = parser.parse_args()
    reports = args.reports.absolute()
    current = before(reports) if args.phase == "before" else after(reports)
    print("SOURCE_INPUTS_" + args.phase.upper() + "=PASS", len(current))


if __name__ == "__main__":
    main()
