#!/usr/bin/env python3
"""Execute only the fresh synthetic full-chat APK pair on a CI API35 emulator."""
from __future__ import annotations
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import subprocess as sp
import sys
import uuid

sys.dont_write_bytecode = True
ROOT = Path(__file__).resolve().parents[2]
import source_inputs as source
sys.path.insert(0, str(ROOT / 'scripts/android-learning'))
from verification import parse_instrumentation, validate_serial, validate_junit, write_junit

TARGET = 'com.rikkaminis.verification.fullchat'
TEST = TARGET + '.test'
RUNNER = 'androidx.test.runner.AndroidJUnitRunner'
CLASS = 'com.openminis.app.verification.fullchat.FullChatOfflineTest'
EXPECTED = {
    'actualEditableUpdatesRealOwnerAndRevision',
    'sameTurnImeBurstThenShortEditCannotBeOverwrittenByDelayedEffects',
    'sameTurnImeBurstThenClearCannotResurrectDraft',
    'approvalEditorRevisionInvalidatesCapturedSave',
    'lessonSaveThroughComposerAndProductionActionsSurvivesIndependentRoomReopen',
    'localPreferenceSaveUsesProductionReplyRoomWithoutProvider',
    'ordinarySendStopsAtRealNoProviderGateBeforePersistenceAndReturnsIdle',
    'approvalDoesNotReplayOnLifecycleResume',
}
REPORTS = ROOT / 'verification/fullchat/reports'
APKS = [ROOT / 'src/android/app/build/outputs/apk/verification/app-verification.apk',
        ROOT / 'src/android/app/build/outputs/apk/androidTest/verification/app-verification-androidTest.apk']


def command(args, timeout=120):
    r = sp.run([str(a) for a in args], capture_output=True, text=True, timeout=timeout)
    source.require(r.returncode == 0, 'Command failed: ' + shlex.join([str(a) for a in args]) + '\n' + r.stdout + r.stderr)
    return r.stdout


def apk_binding(preflight):
    source.require(len(preflight['apks']) == 2, 'APK pair required')
    for item, path, package in zip(preflight['apks'], APKS, (TARGET, TEST)):
        source.require(item['package'] == package and item['sha256'] == source.sha(path) and
                       item['bytes'] == path.stat().st_size, 'APK differs from preflight')


def validate_effect_threads(record):
    main, worker, resume = (record.get(key) for key in ('mainThreadId', 'effectWorkerThreadId', 'effectResumeThreadId'))
    source.require(all(type(value) is int and value > 0 for value in (main, worker, resume)),
                   'Missing effect thread witness')
    source.require(resume == main and worker != main, 'Composition did not return from worker to Main')


def provenance(reports):
    result = {}
    for path in sorted(reports.rglob('*')):
        source.require(not any(p.is_symlink() for p in (path, *path.parents)), 'Symlink evidence')
        if path.is_file() and path.name != 'provenance.json':
            result[str(path.relative_to(reports))] = source.sha(path)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('mode', choices=('preflight', 'run'))
    parser.add_argument('--serial', default='emulator-5554')
    parser.add_argument('--reports', type=Path, default=REPORTS)
    parser.add_argument('--apkanalyzer', default=str(Path(os.environ.get('ANDROID_HOME', '/missing-sdk')) / 'cmdline-tools/latest/bin/apkanalyzer'))
    args = parser.parse_args()
    reports = args.reports
    frozen = source.validate(reports)
    source.require(json.loads((reports / 'source-after.json').read_text())['inputs_unchanged'] is True, 'Missing post-build source check')
    if args.mode == 'preflight':
        gate_args = [sys.executable, ROOT / 'verification/fullchat/check_apks.py', '--apkanalyzer', args.apkanalyzer,
                     '--target', APKS[0], '--test', APKS[1], '--out', reports / 'apk-check']
        if os.environ.get('FULLCHAT_GRAPHICS_AAR'):
            gate_args += ['--graphics-aar', os.environ['FULLCHAT_GRAPHICS_AAR']]
        command(gate_args)
        preflight = json.loads((reports / 'apk-check' / 'apk-preflight.json').read_text())
        apk_binding(preflight)
        sdk = Path(os.environ.get('ANDROID_HOME', '/missing-sdk'))
        signers = []
        for label, path in zip(('target', 'test'), APKS):
            log = command([sdk / 'build-tools/36.0.0/apksigner', 'verify', '--verbose', '--print-certs', path])
            with (reports / f'{label}-signature.txt').open('x') as f:
                f.write(log)
            digests = re.findall(r'^Signer #1 certificate SHA-256 digest: ([0-9a-fA-F]+)$', log, re.M)
            source.require(len(digests) == 1, 'Missing unique signing certificate')
            source.require('Verified using v2 scheme (APK Signature Scheme v2): true' in log, 'Missing APK v2 signature')
            signers.append(digests[0].lower())
        source.require(len(set(signers)) == 1, 'Different target/test certificate')
        source.save(reports / 'preflight-result.json', {'success': True, 'source_commit': frozen['source_commit'],
                    'run_id': frozen['run_id'], 'apk_preflight_sha256': source.sha(reports / 'apk-check' / 'apk-preflight.json'),
                    'signer_sha256': signers[0]})
        print('FULLCHAT_PREFLIGHT=PASS', flush=True)
        return 0
    source.require(os.environ.get('GITHUB_ACTIONS') == 'true' and
                   os.environ.get('GITHUB_REPOSITORY') == 'Filterrr/RikkaMinis-Ubuntu' and
                   os.environ.get('GITHUB_REF') == 'refs/heads/feat/v37-composer-integrity',
                   'CI feature-ref emulator only; never a phone')
    previous = provenance(reports)
    source.require(not (reports / 'run-result.json').exists() and not (reports / 'run-started.json').exists(), 'No replay/overwrite')
    before = json.loads((reports / 'preflight-result.json').read_text())
    source.require(before['success'] is True and before['run_id'] == frozen['run_id'] and
                   before['source_commit'] == frozen['source_commit'] and
                   before['apk_preflight_sha256'] == source.sha(reports / 'apk-check' / 'apk-preflight.json'), 'Preflight binding changed')
    apk_binding(json.loads((reports / 'apk-check' / 'apk-preflight.json').read_text()))
    serial = args.serial
    source.require(re.fullmatch(r'emulator-[0-9]+', serial) is not None, 'Physical serial forbidden')
    def adb(*parts, timeout=120):
        if parts and parts[0] == 'shell':
            return command(['adb', '-s', serial, 'shell', shlex.join(parts[1:])], timeout)
        return command(['adb', '-s', serial, *parts], timeout)
    validate_serial(serial, command(['adb', 'devices']), adb('shell', 'getprop', 'ro.kernel.qemu'),
                    adb('shell', 'getprop', 'ro.build.version.sdk'), adb('shell', 'getprop', 'ro.product.cpu.abi'))
    installed = set(adb('shell', 'pm', 'list', 'packages').splitlines())
    source.require(f'package:{TARGET}' not in installed and f'package:{TEST}' not in installed, 'Fresh app identity required')
    nonce = str(uuid.uuid4())
    source.save(reports / 'run-started.json', {'run_id': frozen['run_id'], 'nonce': nonce, 'source_commit': frozen['source_commit'],
                'expected_class': CLASS, 'expected_methods': sorted(EXPECTED), 'serial': serial})
    success, error = False, None
    try:
        # Application has no permission; also disable both emulator network transports.
        adb('shell', 'svc', 'wifi', 'disable')
        adb('shell', 'svc', 'data', 'disable')
        source.save(reports / 'emulator.json', {'serial': serial, 'api': 35, 'abi': 'x86_64', 'qemu': True,
                    'fresh_identity': True, 'snapshot': False, 'physical_device': False,
                    'wifi_disabled': True, 'mobile_data_disabled': True, 'app_internet_permission': False,
                    'provider_config': 'fresh-empty-no-account'})
        for apk in APKS:
            adb('install', '--no-streaming', '-t', str(apk))
        runners = adb('shell', 'pm', 'list', 'instrumentation').splitlines()
        source.require(f'instrumentation:{TEST}/{RUNNER} (target={TARGET})' in runners, 'Installed runner mismatch')
        argsv = ['adb', '-s', serial, 'shell', 'am', 'instrument', '-w', '-r',
                 '-e', 'verificationRunId', frozen['run_id'], '-e', 'verificationNonce', nonce,
                 '-e', 'class', CLASS, f'{TEST}/{RUNNER}']
        with (reports / 'fullchat.instrumentation.txt').open('x') as out:
            r = sp.run(argsv, text=True, stdout=out, stderr=sp.STDOUT, timeout=480)
        source.require(r.returncode == 0, 'Instrumentation shell command failed')
        passed = parse_instrumentation((reports / 'fullchat.instrumentation.txt').read_text(), EXPECTED, CLASS)
        write_junit(reports / 'TEST-fullchat.xml', 'fullchat', CLASS, passed)
        validate_junit(reports / 'TEST-fullchat.xml', EXPECTED, CLASS)
        success = True
    except sp.TimeoutExpired as exc:
        error = type(exc).__name__ + ': ' + str(exc)
        print(error, file=sys.stderr, flush=True)
        # Synthetic CI process only. Preserve a Java thread dump, not another
        # twenty-minute blind retry; no timeout can turn into a passing method.
        try:
            pid = adb('shell', 'pidof', TARGET).strip()
            source.require(re.fullmatch(r'[0-9]+', pid) is not None, 'No unique synthetic process')
            adb('shell', 'kill', '-3', pid)
            adb('shell', 'am', 'wait-for-broadcast-idle', timeout=15)
            adb('pull', '/data/anr', str(reports / 'timeout-anr'), timeout=40)
        except Exception as diagnostic:
            source.save(reports / 'timeout-diagnostic.json', {'error': type(diagnostic).__name__ + ': ' + str(diagnostic)})
    except Exception as exc:
        error = type(exc).__name__ + ': ' + str(exc)
        print(error, file=sys.stderr, flush=True)
    finally:
        collection = []
        try:
            with (reports / 'emulator-filtered-logcat.txt').open('x') as f:
                f.write(adb('logcat', '-d', '-v', 'threadtime', 'FullChatVerification:V', 'TestRunner:V', 'AndroidRuntime:E', '*:S'))
            remote = f'/sdcard/Android/data/{TARGET}/files/fullchat-evidence'
            exists = sp.run(['adb', '-s', serial, 'shell', 'test', '-d', remote], capture_output=True, timeout=30)
            if exists.returncode == 0:
                adb('pull', remote, str(reports / 'screenshots'))
            elif success:
                raise RuntimeError('Missing per-method synthetic UI witnesses')
            if success:
                records = sorted((reports / 'screenshots').glob('*.json'))
                source.require({p.stem for p in records} == EXPECTED, 'Incomplete per-method witnesses')
                source.require({p.stem for p in (reports / 'screenshots').glob('*.png')} == EXPECTED, 'Incomplete screenshots')
                for path in records:
                    record = json.loads(path.read_text())
                    validate_effect_threads(record)
                    source.require(record['runId'] == frozen['run_id'] and record['nonce'] == nonce and
                                   record['test'] == path.stem and record['pid'] > 0 and record['fixtureId'].startswith('fullchat-'),
                                   'Wrong method/run witness')
            adb('shell', 'am', 'force-stop', TARGET)
            source.validate(reports)
            apk_binding(json.loads((reports / 'apk-check' / 'apk-preflight.json').read_text()))
            source.require(all(source.sha(reports / name) == digest for name, digest in previous.items()), 'Prior evidence changed')
        except Exception as exc:
            collection.append(type(exc).__name__ + ': ' + str(exc))
            success = False
        source.save(reports / 'collection.json', {'errors': collection, 'scope': 'ephemeral synthetic emulator only'})
        source.save(reports / 'run-result.json', {'success': success, 'error': error, 'collection_errors': collection,
                    'run_id': frozen['run_id'], 'source_commit': frozen['source_commit'], 'tests': len(EXPECTED),
                    'scope': 'real complete ChatScreen/ChatViewModel/Room offline path; not full startup/native/provider/real benefit'})
        source.save(reports / 'provenance.json', {'schema': 1, 'run_id': frozen['run_id'],
                    'source_commit': frozen['source_commit'], 'source_tree': frozen['source_tree'],
                    'provider_requests': False, 'physical_device': False, 'full_startup': False,
                    'evidence_sha256': provenance(reports)})
    print('FULLCHAT_RUNTIME=' + ('PASS' if success else 'FAIL'), flush=True)
    return 0 if success else 1


if __name__ == '__main__':
    raise SystemExit(main())
