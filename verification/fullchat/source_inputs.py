#!/usr/bin/env python3
"""Freeze full-chat production inputs against Git, without copying any owner source."""
from __future__ import annotations
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import uuid

ROOT = Path(__file__).resolve().parents[2]
REPORTS = ROOT / 'verification/fullchat/reports'
PREFIXES = ('src/android', 'src/shared', 'deps', 'scripts', 'verification/fullchat', '.github/workflows/verify-fullchat-android.yml')


def require(ok, message):
    if not ok:
        raise RuntimeError(message)


def sha(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def save(path, value):
    path = Path(path)
    require(not any(p.is_symlink() for p in (path, *path.parents)), 'Symlink output')
    with path.open('x') as f:
        json.dump(value, f, ensure_ascii=False, sort_keys=True, indent=2)
        f.write('\n')


def git(*args):
    return subprocess.check_output(['git', *args], cwd=ROOT).decode().strip()


def snapshot():
    require(not git('status', '--porcelain=v1', '--untracked-files=all', '--ignore-submodules=none'), 'Clean checkout required')
    commit, tree = git('rev-parse', 'HEAD'), git('rev-parse', 'HEAD^{tree}')
    require(os.environ.get('GITHUB_SHA', commit) == commit, 'Wrong GITHUB_SHA')
    raw = subprocess.check_output(['git', 'ls-tree', '-rz', 'HEAD', '--', *PREFIXES], cwd=ROOT)
    frozen = {}
    for row in raw.split(b'\0'):
        if not row:
            continue
        meta, name = row.split(b'\t', 1)
        mode, kind, oid = meta.decode().split()
        if kind == 'commit':
            continue  # Native submodule is not executed or linked in this variant.
        require(kind == 'blob' and mode in ('100644', '100755'), 'Special input')
        name = name.decode()
        require('\n' not in name and '\r' not in name, 'Ambiguous input path')
        path = ROOT / name
        require(path.is_file() and not any(p.is_symlink() for p in (path, *path.parents)), 'Missing/symlink input: ' + name)
        data = path.read_bytes()
        actual = hashlib.sha1(b'blob ' + str(len(data)).encode() + b'\0' + data).hexdigest()
        require(actual == oid, 'Input differs from exact Git blob: ' + name)
        frozen[name] = hashlib.sha256(data).hexdigest()
    # Ignored extra sources must not be silently compiled into the full-chat claim.
    for folder in ('src/android/app/src/main/java', 'src/android/app/src/main/res',
                   'src/android/app/src/verification', 'src/android/app/src/androidTestVerification',
                   'src/shared/core/src/main/kotlin', 'src/shared/core/src/main/java',
                   'src/shared/core/src/main/resources'):
        for path in (ROOT / folder).rglob('*'):
            require(not path.is_symlink(), 'Symlink compiler input')
            if path.is_file():
                require(str(path.relative_to(ROOT)) in frozen, 'Untracked compiler input: ' + str(path))
    require(len(frozen) > 500, 'Incomplete full production source freeze')
    return {'source_commit': commit, 'source_tree': tree, 'inputs_sha256': frozen}


def validate(reports=REPORTS):
    frozen = json.loads((reports / 'source-inputs.json').read_text())
    require(str(uuid.UUID(frozen['run_id'])) == frozen['run_id'], 'Invalid run identity')
    now = snapshot()
    require(all(now[k] == frozen[k] for k in now), 'Inputs changed after freeze')
    return frozen


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('phase', choices=('before', 'after'))
    parser.add_argument('--reports', type=Path, default=REPORTS)
    args = parser.parse_args()
    out = args.reports
    if args.phase == 'before':
        require(not out.exists() or not any(out.iterdir()), 'Fresh evidence directory required')
        frozen = snapshot()
        for path in (ROOT / 'src/android/app/build/outputs').rglob('*.apk'):
            raise RuntimeError('Preexisting APK forbidden: ' + str(path))
        out.mkdir(parents=True, exist_ok=True)
        save(out / 'source-inputs.json', {'schema': 1, 'run_id': str(uuid.uuid4()), **frozen,
             'ci_run_id': os.environ.get('GITHUB_RUN_ID'), 'ci_run_attempt': os.environ.get('GITHUB_RUN_ATTEMPT'),
             'scope': 'complete-production-chat-path; synthetic offline API35 x86_64; not MinisApp/native/provider'})
    else:
        frozen = validate(out)
        save(out / 'source-after.json', {k: frozen[k] for k in ('run_id', 'source_commit', 'source_tree')} |
             {'source_freeze_sha256': sha(out / 'source-inputs.json'), 'inputs_unchanged': True})
    print('FULLCHAT_SOURCE_' + args.phase.upper() + '=PASS')


if __name__ == '__main__':
    main()
