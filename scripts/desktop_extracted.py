#!/usr/bin/env python3
"""Verify a delivery in a fresh extraction directory, then launch the extracted application.

Uses host Node/JDK caches/Playwright/Xvfb for tests, not the original application build.
No downloaded dependencies, paid providers, or original node_modules/service build are used.
"""
from __future__ import annotations
import argparse
import hashlib
import importlib.util
import json
import os
import shutil
from pathlib import Path
import stat
import tarfile

ROOT = Path(__file__).resolve().parents[1]
PROJECT = ROOT.parent
DELIVERY = PROJECT / 'deliveries/automation-20270102'
OUT = PROJECT / 'continuation-evidence/automation-extracted-20270102'
ENV = dict(os.environ)
node = PROJECT / 'toolchains/node-v22.24.0-linux-arm64/bin'
if node.is_dir():
    ENV['PATH'] = str(node) + os.pathsep + ENV.get('PATH', '')


def sha(path):
    h = hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            h.update(chunk)
    return h.hexdigest()


def source_flags(source):
    return {'sourceHasGitMetadata': (source / '.git').exists(),
            'sourceHasNodeModules': (source / 'src/desktop/node_modules').exists(),
            'sourceHasServiceBuild': (source / 'src/desktop/service/build').exists()}


def load_runner(source):
    helper = source / 'scripts/acceptance_process.py'
    if not helper.is_file():
        raise RuntimeError('Extracted source has no scripts/acceptance_process.py; create a new delivery, do not modify old archives')
    spec = importlib.util.spec_from_file_location('extracted_acceptance_process', helper)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module.run_command


def run_steps(source, out, steps, extracted, runner, timeout):
    results = []
    report = {'passed': False, 'archives': extracted, 'steps': results,
              'expected': len(steps), 'completed': 0, **source_flags(source),
              'scope': 'Linux ARM64 Android PRoot explicit --no-sandbox; no install/OS sandbox/cross-platform claim'}

    def save():
        report.update(source_flags(source))
        (out / 'EXTRACTED-VERIFICATION.json').write_text(json.dumps(report, indent=2) + '\n')

    save()
    try:
        if any(source_flags(source).values()):
            raise RuntimeError('Extracted source contains .git, node_modules or service/build')
        for name, command in steps:
            print('EXTRACTED CHECK ' + name, flush=True)
            log = out / (name + '.log')
            with log.open('x') as stream:
                outcome = runner(command, cwd=out, env=ENV, stdout=stream, timeout=timeout,
                                 terminate_grace=15, cleanup_timeout=10)
            results.append({'name': name, 'command': command, **outcome,
                            'log': log.name, 'logSHA256': sha(log)})
            report['completed'] = len(results)
            save()
            if outcome['exitCode']:
                raise RuntimeError('Extracted verification failed: ' + name + '; see ' + str(log))
            if any(source_flags(source).values()):
                raise RuntimeError('Extracted source cleanliness changed during ' + name)
        report['passed'] = len(results) == len(steps)
    except Exception as exc:
        report.update(passed=False, failure={'type': type(exc).__name__, 'message': str(exc)})
        raise
    finally:
        save()
    return report


def verify(out, delivery_dir, timeout):
    delivery = json.loads((delivery_dir / 'DELIVERY.json').read_text())
    extracted = []
    for info in delivery['archives']:
        path = delivery_dir / info['file']
        if sha(path) != info['sha256']:
            raise RuntimeError('Archive hash changed')
        with tarfile.open(path, 'r:gz') as archive:
            archive.extractall(out, filter='data')
        root = out / info['prefix']
        records = json.loads((delivery_dir / info['manifest']).read_text())['files']
        names = set()
        for record in records:
            file = root / record['path']
            names.add(record['path'])
            if stat.S_IMODE(file.lstat().st_mode) != int(record['mode'], 8):
                raise RuntimeError('Extracted mode mismatch: ' + record['path'])
            if record['type'] == 'symlink':
                if not file.is_symlink() or os.readlink(file) != record['target']:
                    raise RuntimeError('Extracted link mismatch: ' + record['path'])
            elif not file.is_file() or file.is_symlink() or file.stat().st_size != record['bytes'] or sha(file) != record['sha256']:
                raise RuntimeError('Extracted file mismatch: ' + record['path'])
        actual = {p.relative_to(root).as_posix() for p in root.rglob('*') if p.is_file() or p.is_symlink()}
        if names != actual:
            raise RuntimeError('Extracted member set mismatch')
        extracted.append({'archive': info['file'], 'members': len(records), 'allExtractedBytesModesAndLinksMatch': True})
    source = out / 'RikkaMinis-source'
    application = out / 'RikkaMinis-0.1.0-linux-arm64'
    # Install LOCKED test dependencies from the host npm cache into a separate tree.
    # Never borrow the original node_modules or dirty the extracted source snapshot.
    dependencies = out / 'verification-node-deps'
    dependencies.mkdir()
    for name in ('package.json', 'package-lock.json'):
        shutil.copy2(source / 'src/desktop' / name, dependencies / name)
    ENV['NODE_PATH'] = str(dependencies / 'node_modules')
    steps = [
        ('standalone-verifier', ['python3', '-S', str(delivery_dir / 'verification-tools/desktop_delivery.py'), 'verify', str(delivery_dir)]),
        ('extracted-delivery-negative', ['python3', '-m', 'unittest', 'discover', '-s', str(source / 'tests'), '-p', 'test_desktop_delivery.py', '-v']),
        ('extracted-acceptance-process', ['python3', '-m', 'unittest', 'discover', '-s', str(source / 'tests'), '-p', 'test_acceptance_process.py', '-v']),
        ('relocated-android-prompt', ['python3', str(source / 'scripts/test_shared_prompt_context.py')]),
        ('relocated-shared-automation', ['python3', str(source / 'scripts/test_shared_automation.py')]),
        ('extracted-automation-fixture', ['python3', '-m', 'unittest', 'discover', '-s', str(source / 'src/desktop/tests'), '-p', 'test_native_automation_fixture.py', '-v']),
        ('extracted-workflow', ['python3', str(source / 'scripts/test_unified_build_workflow.py'), '-v']),
        ('extracted-shared-core', ['python3', str(source / 'scripts/check_shared_core.py')]),
        ('extracted-node-deps', ['npm', '--prefix', str(dependencies), 'ci', '--offline', '--ignore-scripts', '--no-audit', '--no-fund']),
        ('extracted-node-ui', ['npm', '--prefix', str(source / 'src/desktop'), 'test']),
        ('extracted-package-native', ['python3', str(source / 'src/desktop/tests/package_smoke.py'), '--unpacked', str(application),
                                      '--groups', '--subagents', '--context', '--tools', '--mcp-resources', '--host-tools', '--automation', '--no-sandbox', '--output', str(out / 'package-native')]),
    ]
    return run_steps(source, out, steps, extracted, load_runner(source), timeout)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, default=OUT)
    parser.add_argument('--delivery', type=Path, default=DELIVERY)
    parser.add_argument('--timeout', type=float, default=300)
    args = parser.parse_args()
    out, delivery_dir = args.output.resolve(), args.delivery.resolve()
    out.mkdir(parents=True, exist_ok=False)
    try:
        report = verify(out, delivery_dir, args.timeout)
    except Exception as exc:
        evidence = out / 'EXTRACTED-VERIFICATION.json'
        if not evidence.exists():
            evidence.write_text(json.dumps({'passed': False, 'steps': [], 'completed': 0,
                'failure': {'type': type(exc).__name__, 'message': str(exc)}}, indent=2) + '\n')
        raise
    print(json.dumps(report), flush=True)


if __name__ == '__main__':
    main()
