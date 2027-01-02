#!/usr/bin/env python3
"""Fresh local build/acceptance with input fingerprints taken BEFORE compilation.

Run stages in order: kotlin, regression, native, package. Outputs must be new.
No remote CI or paid provider; native scenarios use loopback mocks.
"""
from __future__ import annotations
import argparse
import os
from pathlib import Path
import shutil
import sys
import time

from acceptance_process import run_command

from desktop_delivery import (ROOT, RECHECK_SPECS, NON_PYTHON_CHECKS, compare_inputs, compare_runtime_records, digest,
                              manifest, need, production_inputs, read_json, tree_files, write_json)

STAGES = ('kotlin', 'regression', 'native', 'package')


def acceptance_inputs(repo):
    files = tree_files(repo / 'src/desktop/tests') + tree_files(repo / 'src/desktop/scripts')
    files += tree_files(repo / 'src/desktop/service/src/test')
    files += tree_files(repo / 'src/shared/core/src/test')
    files += [repo / 'scripts/desktop_delivery.py', repo / 'scripts/desktop_acceptance.py',
              repo / 'scripts/test_shared_prompt_context.py', repo / 'tests/test_desktop_delivery.py']
    files += [repo / 'scripts/acceptance_process.py', repo / 'scripts/desktop_extracted.py',
              repo / 'tests/test_acceptance_process.py']
    # Freeze every gate executable before compilation, not just the UI tests.
    # Runtime dependencies/caches are deliberately outside this source manifest.
    for _, arguments, _ in RECHECK_SPECS:
        for argument in arguments:
            candidate = repo / argument
            if candidate.is_file():
                files.append(candidate)
    files += [repo / '.github/workflows/build-apk.yml', repo / 'scripts/release_bundle.py',
              repo / 'scripts/test_shared_group_routing.py', repo / 'scripts/run_subagent_tests.sh',
              repo / 'scripts/test-turn-intent-jvm.sh']
    files += tree_files(repo / 'scripts/p1-regression') + tree_files(repo / 'scripts/subagent-no-token-regression')
    # Standalone portability harnesses compile/read real Android production and test sources.
    # Freeze transitive inputs too; their script filename alone cannot bind the tested DTO.
    files += tree_files(repo / 'src/android/app/src')
    for relative in ('settings.gradle.kts', 'build.gradle.kts', 'app/build.gradle.kts',
                     'gradle/wrapper/gradle-wrapper.jar', 'gradle/wrapper/gradle-wrapper.properties'):
        path = repo / 'src/android' / relative
        if path.is_file():
            files.append(path)
    for relative in ('docs/desktop/AUTOMATION.md', 'docs/desktop/qa/AUTOMATION-ACCEPTANCE.md'):
        path = repo / relative
        if path.is_file():
            files.append(path)
    # Python writes __pycache__ while running; those are caches, not test inputs.
    return manifest(set(p for p in files if '__pycache__' not in p.parts), repo)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('stage', choices=STAGES)
    parser.add_argument('--repo', type=Path, default=ROOT)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--no-sandbox', action='store_true', help='Explicit local PRoot launch only')
    args = parser.parse_args()
    repo, out = args.repo.resolve(), args.output.resolve()
    desktop = repo / 'src/desktop'
    if args.stage == 'kotlin':
        need(not out.exists(), 'Use a new output directory')
        out.mkdir(parents=True)
        provenance = {'schema': 1, 'passed': False, 'createdBeforeCompilation': True,
                      'startedAt': time.time(), 'productionInputsBefore': production_inputs(repo),
                      'acceptanceInputsBefore': acceptance_inputs(repo), 'stages': [],
                      'noSandboxExplicit': args.no_sandbox}
        write_json(out / 'BUILD-PROVENANCE.json', provenance)
    else:
        provenance = read_json(out / 'BUILD-PROVENANCE.json')
    need(provenance['createdBeforeCompilation'] is True, 'Missing build-time input manifest')
    index = STAGES.index(args.stage)
    need([item['stage'] for item in provenance['stages']] == list(STAGES[:index]), 'Stages must run once in order')
    need(provenance['noSandboxExplicit'] == args.no_sandbox, 'Launch scope changed between stages')
    before = provenance['productionInputsBefore']
    tests_before = provenance['acceptanceInputsBefore']
    need(production_inputs(repo) == before, 'Production source changed since compilation began')
    need(acceptance_inputs(repo) == tests_before, 'Acceptance inputs changed since compilation began')
    flag = ['--no-sandbox'] if args.no_sandbox else []
    steps = {
        'kotlin': [('kotlin-final', ['bash', './gradlew', '--offline', '--no-daemon', '--rerun-tasks',
                                   ':shared-core:test', ':service:test', ':service:installDist'], desktop)],
        'regression': [(name, list(arguments) if name in NON_PYTHON_CHECKS else [sys.executable, *arguments], repo / cwd)
                       for name, arguments, cwd in RECHECK_SPECS],
        'native': [('native-final', [sys.executable, 'tests/native_smoke.py', '--groups', '--subagents', '--context', '--tools', '--mcp-resources', '--host-tools', '--automation',
                                     *flag, '--output', str(out / 'native')], desktop)],
        'package': [
            ('package-build', ['npm', 'run', 'pack', '--', '--linux', '--arm64'], desktop),
            ('package-static', [sys.executable, '-S', 'tests/package_smoke.py', '--unpacked', 'dist/linux-arm64-unpacked',
                                '--static-only', '--output', str(out / 'package')], desktop),
            ('package-native', [sys.executable, 'tests/package_smoke.py', '--unpacked', 'dist/linux-arm64-unpacked',
                                '--groups', '--subagents', '--context', '--tools', '--mcp-resources', '--host-tools', '--automation', *flag, '--output', str(out / 'package')], desktop),
        ],
    }[args.stage]
    need(not (out / (args.stage + '-results.json')).exists(), 'Do not overwrite previous stage evidence; use a new output directory')
    records = []
    report = {'passed': False, 'completed': 0, 'expected': len(steps), 'stage': args.stage, 'steps': records}
    result_path = out / (args.stage + '-results.json')
    # Once a stage starts, every exception (including late input drift and
    # artifact finalization) must leave a failed report, not a stale green one.
    write_json(result_path, report)
    try:
        for name, command, cwd in steps:
            need(production_inputs(repo) == before and acceptance_inputs(repo) == tests_before, 'Input drift before ' + name)
            print('START ' + name, flush=True)
            log = out / (name + '.log')
            started = time.time()
            with log.open('x', encoding='utf-8') as stream:
                stream.write('cwd: ' + cwd.relative_to(repo).as_posix() + '\ncommand: ' + ' '.join(command) + '\n')
                stream.flush()
                try:
                    outcome = run_command(command, cwd=cwd, stdout=stream, timeout=600,
                                          terminate_grace=15, cleanup_timeout=10)
                except Exception as exc:
                    outcome = {'exitCode': 125, 'timedOut': False, 'cleanupComplete': False,
                               'error': {'type': type(exc).__name__, 'message': str(exc)}}
                    stream.write('\nRUNNER ERROR: ' + type(exc).__name__ + ': ' + str(exc) + '\n')
                if outcome.get('timedOut'):
                    stream.write('\nTIMEOUT\n')
            code = outcome['exitCode']
            record = {'name': name, 'command': command, 'cwd': cwd.relative_to(repo).as_posix(),
                      **outcome, 'log': log.name, 'logSHA256': digest(log),
                      'elapsedSeconds': round(time.time() - started, 2)}
            records.append(record)
            report['completed'] = len(records)
            write_json(result_path, report)  # progress is deliberately never green
            print(str(record), flush=True)
            need(code == 0 and outcome.get('cleanupComplete', True), 'Acceptance failed: ' + name + '; see ' + str(log))
            need(production_inputs(repo) == before and acceptance_inputs(repo) == tests_before, 'Input drift after ' + name)
        if args.stage == 'kotlin':
            for name, relative in (('shared-core', 'src/shared/core'), ('service', 'src/desktop/service')):
                destination = out / 'junit' / name
                destination.mkdir(parents=True)
                for path in (repo / relative / 'build/test-results/test').glob('TEST-*.xml'):
                    shutil.copy2(path, destination / path.name)
            libraries = desktop / 'service/build/install/rikka-service/lib'
            provenance['installedJarsAfterCompilation'] = manifest(sorted(libraries.glob('*.jar')), libraries)
        provenance['productionInputsAfter'] = production_inputs(repo)
        provenance['acceptanceInputsAfter'] = acceptance_inputs(repo)
        need(provenance['productionInputsAfter'] == before and provenance['acceptanceInputsAfter'] == tests_before,
             'Input drift during stage finalization')
        if args.stage == 'package':
            unpacked = desktop / 'dist/linux-arm64-unpacked'
            equality = compare_inputs(repo, unpacked)
            write_json(out / 'package-input-equality.json', equality)
            provenance.update(passed=True, completedAt=time.time(), appAsarSHA256=equality['appAsarSHA256'],
                              packageJars=manifest(sorted((unpacked / 'resources/service/lib').glob('*.jar')), unpacked / 'resources/service/lib'),
                              packageJavaSHA256=digest(unpacked / 'resources/runtime/bin/java'),
                              packageExecutableSHA256=digest(unpacked / 'rikkaminis'))
            provenance['jarModeNormalizations'] = compare_runtime_records(provenance['installedJarsAfterCompilation'],
                                                                         provenance['packageJars'])
        report['passed'] = True
        write_json(result_path, report)
        provenance['stages'].append({'stage': args.stage, 'resultSHA256': digest(result_path),
                                    'productionInputsUnchanged': True, 'acceptanceInputsUnchanged': True})
        write_json(out / 'BUILD-PROVENANCE.json', provenance)
    except BaseException as exc:
        report.update(passed=False, failure={'type': type(exc).__name__, 'message': str(exc)})
        write_json(result_path, report)
        raise
    print('PASS ' + args.stage, flush=True)


if __name__ == '__main__':
    main()
