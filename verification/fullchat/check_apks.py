#!/usr/bin/env python3
"""Offline, fail-closed final APK gate. Standard library only; never installs APKs."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import struct
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile

ANDROID = '{http://schemas.android.com/apk/res/android}'
TARGET = 'com.rikkaminis.verification.fullchat'
RUNNER = 'androidx.test.runner.AndroidJUnitRunner'
ACTIVITY = 'com.openminis.app.verification.fullchat.FullChatVerificationActivity'
TEST_ACTIVITIES = {
    'androidx.test.core.app.InstrumentationActivityInvoker$BootstrapActivity',
    'androidx.test.core.app.InstrumentationActivityInvoker$EmptyActivity',
    'androidx.test.core.app.InstrumentationActivityInvoker$EmptyFloatingActivity',
}
# Copied from repo scripts/android-learning/graphics-path-1.0.1.json.
# Changing these requires a separately reviewed upstream artifact, NOT CLI overrides.
GRAPHICS = {
    'coordinate': 'androidx.graphics:graphics-path:1.0.1',
    'artifact_url': 'https://dl.google.com/dl/android/maven2/androidx/graphics/graphics-path/1.0.1/graphics-path-1.0.1.aar',
    'artifact_sha256': '8ca4032b6d79b351f0b59ad4b580eddbb9423e1652f7c958830687f1eee2ec03',
    'aar_entry': 'jni/x86_64/libandroidx.graphics.path.so',
    'apk_entry': 'lib/x86_64/libandroidx.graphics.path.so',
    'library_sha256': '4e56c996f13670e70082658de7880c4020eabf4f25e43387f88ed78a713fc9f0',
    'library_bytes': 10760,
    'version_entry': 'META-INF/androidx.graphics_graphics-path.version',
    'version': '1.0.1',
    'source_pin_sha256': '399ca8e96c5328b519f65ddad58cdce1c5545887dafc4f1c2b807b58e305cea2',
}
MAX_ENTRY = 256 * 1024 * 1024
MAX_TOTAL = 1024 * 1024 * 1024
MAX_ENTRIES = 100000
FORBIDDEN_NATIVE = ('proot', 'pty_bridge', 'jieba', 'gojni', 'minis_crash_handler')


class GateError(RuntimeError):
    pass


def require(condition, message):
    if not condition:
        raise GateError(message)


def sha256_file(path):
    digest = hashlib.sha256()
    with Path(path).open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            digest.update(chunk)
    return digest.hexdigest()


def validate_manifest(xml, target=True, require_debuggable=False):
    require(len(xml.encode('utf-8')) <= 1024 * 1024, 'manifest too large')
    require(not re.search(r'<!\s*(DOCTYPE|ENTITY)', xml, re.I), 'DTD/entities forbidden')
    try:
        root = ET.fromstring(xml)
    except ET.ParseError as exc:
        raise GateError(f'malformed manifest XML: {exc}') from exc
    expected = TARGET if target else TARGET + '.test'
    require(root.tag == 'manifest' and root.get('package') == expected, 'wrong manifest package/root')
    require(root.get(ANDROID + 'sharedUserId') is None, 'sharedUserId forbidden')
    require(root.get('split') is None and root.get(ANDROID + 'isFeatureSplit') is None,
            'standalone base APK required')
    # Unknown/namespaced tags are rejected, rather than overlooked by findall().
    allowed = {'manifest', 'application', 'uses-sdk', 'uses-feature', 'supports-screens',
               'compatible-screens', 'screen', 'queries', 'package', 'intent', 'action',
               'category', 'data', 'activity', 'intent-filter', 'instrumentation', 'uses-library'}
    for node in root.iter():
        require(isinstance(node.tag, str) and node.tag in allowed, f'forbidden manifest element: {node.tag}')
        for key in node.attrib:
            require(not key.startswith('{') or key.startswith(ANDROID), f'foreign attribute: {key}')
        require(node.get(ANDROID + 'process') is None, 'custom process forbidden')
    children = {
        'manifest': {'application', 'uses-sdk', 'uses-feature', 'supports-screens',
                     'compatible-screens', 'queries', 'instrumentation'},
        'application': {'activity', 'uses-library'},
        'activity': {'intent-filter'}, 'intent-filter': {'action', 'category', 'data'},
        'queries': {'package', 'intent'}, 'intent': {'action', 'category', 'data'},
        'compatible-screens': {'screen'},
    }
    for node in root.iter():
        require(all(child.tag in children.get(node.tag, set()) for child in node),
                f'invalid manifest nesting beneath {node.tag}')
        # Bare attribute lookalikes must not mask android:name/exported/etc.
        if node.tag in {'application', 'activity', 'instrumentation', 'uses-library'}:
            require(all(key.startswith(ANDROID) for key in node.attrib),
                    f'unnamespaced component attribute: {node.tag}')
    require(all(n.tag in {'application', 'uses-sdk', 'uses-feature', 'supports-screens',
                         'compatible-screens', 'queries', 'instrumentation'} for n in root),
            'unexpected top-level manifest element')
    require(len(root.findall('uses-sdk')) <= 1, 'duplicate uses-sdk')
    apps = root.findall('application')
    require(len(apps) == 1, 'exactly one application required')
    app = apps[0]
    app_name = app.get(ANDROID + 'name')
    require(app_name == 'android.app.Application' if target else app_name in (None, 'android.app.Application'),
            'custom/spoofed Application forbidden')
    for key in ('appComponentFactory', 'backupAgent', 'manageSpaceActivity', 'zygotePreloadName',
                'classLoader', 'restrictedAccountType', 'requiredAccountType'):
        require(app.get(ANDROID + key) is None, f'application hook forbidden: {key}')
    require(app.get(ANDROID + 'allowBackup') == 'false', 'allowBackup must be false')
    require(app.get(ANDROID + 'usesCleartextTraffic') == 'false', 'cleartext traffic must be false')
    if target:
        require(app.get(ANDROID + 'testOnly') in (None, 'true', 'false'), 'invalid testOnly flag')
    else:
        require(app.get(ANDROID + 'testOnly') == 'true', 'test APK testOnly must be true')
    debug = app.get(ANDROID + 'debuggable', 'false')
    require(debug in ('true', 'false'), 'unresolved debuggable flag')
    require(not require_debuggable or debug == 'true', 'debuggable must be true')
    require(all(n.tag in {'activity', 'uses-library'} for n in app), 'application component/initializer forbidden')
    for library in app.findall('uses-library'):
        require(not target and library.get(ANDROID + 'name') == 'android.test.runner',
                'unexpected shared library/initializer')
    require(len(app.findall('uses-library')) <= 1, 'duplicate shared library')
    activities = app.findall('activity')
    names = [n.get(ANDROID + 'name') for n in activities]
    require(len(names) == len(set(names)), 'duplicate activity')
    if target:
        require(names == [ACTIVITY], 'target must contain only FullChatVerificationActivity')
    else:
        require(set(names) <= TEST_ACTIVITIES, 'unexpected instrumentation Activity')
    for activity in activities:
        if target:
            require(set(activity.attrib) <= {ANDROID + k for k in
                    ('name', 'exported', 'theme', 'windowSoftInputMode')},
                    'unexpected target Activity attribute/hook')
            require(activity.get(ANDROID + 'exported') == 'false', 'target activity must not be exported')
            require(not list(activity), 'target activity intent filters/metadata forbidden')
        else:
            require(set(activity.attrib) <= {ANDROID + k for k in ('name', 'exported', 'theme')},
                    'unexpected test Activity attribute/hook')
            require(activity.get(ANDROID + 'exported') in ('true', 'false'), 'test Activity exported must be explicit')
            require(len(activity) <= 1 and all(n.tag == 'intent-filter' for n in activity),
                    'test activity initializer forbidden')
            for intent_filter in activity:
                require(set(intent_filter.attrib) <= {ANDROID + 'priority'}, 'test intent-filter attributes forbidden')
                require(intent_filter.get(ANDROID + 'priority') in (None, '-100', '4294967196'),
                        'unexpected test intent priority')
                require(len(intent_filter) == 1 and intent_filter[0].tag == 'category' and
                        intent_filter[0].attrib == {ANDROID + 'name': 'android.intent.category.LAUNCHER'} and
                        not list(intent_filter[0]), 'only stock test launcher category allowed')
    # Reject misplaced allowed tags (e.g. nested instrumentation/application spoof).
    for node in root.iter():
        if node.tag == 'application':
            require(node is app, 'nested application')
        if node.tag == 'activity':
            require(node in activities, 'misplaced activity')
    runners = root.findall('instrumentation')
    require(sum(1 for n in root.iter('instrumentation')) == len(runners), 'misplaced instrumentation')
    if target:
        require(not runners, 'target instrumentation forbidden')
    else:
        require(len(runners) == 1, 'exactly one instrumentation required')
        runner = runners[0]
        require(not list(runner), 'instrumentation children forbidden')
        require(runner.get(ANDROID + 'name') == RUNNER, 'wrong instrumentation runner')
        require(runner.get(ANDROID + 'targetPackage') == TARGET, 'wrong instrumentation target')
        require(runner.get(ANDROID + 'targetProcesses') in (None, TARGET), 'wrong targetProcesses')
        require(runner.get(ANDROID + 'handleProfiling', 'false') == 'false', 'profiling forbidden')
    return {'package': expected, 'permissions': [], 'application': app_name or 'android.app.Application',
            'test_only': app.get(ANDROID + 'testOnly') == 'true', 'debuggable': debug == 'true', 'activities': names,
            'providers': [], 'services': [], 'receivers': [], 'aliases': [], 'metadata': [],
            'instrumentation': None if target else {'name': RUNNER, 'target_package': TARGET}}


def validate_elf(header, name, size):
    require(size >= 64 and len(header) >= 64, f'truncated ELF: {name}')
    require(header[:7] == b'\x7fELF\x02\x01\x01', f'ELF64 little-endian required: {name}')
    elf_type, machine, version = struct.unpack_from('<HHI', header, 16)
    require(elf_type == 3 and machine == 62 and version == 1, f'ET_DYN EM_X86_64 required: {name}')
    require(struct.unpack_from('<H', header, 52)[0] == 64, f'invalid ELF header size: {name}')


def validate_apk_contents(path, target=True):
    inventory, native, versions = [], [], {}
    with zipfile.ZipFile(path) as archive:
        entries = archive.infolist()
        require(len(entries) <= MAX_ENTRIES, 'too many ZIP entries')
        seen, total = set(), 0
        for info in entries:
            name = info.filename
            require(info.orig_filename == name and '\x00' not in name, 'NUL/truncated ZIP path')
            require(name and not name.startswith('/') and '\\' not in name and ':' not in name,
                    f'unsafe ZIP path: {name!r}')
            require(all(part not in ('', '.', '..') for part in name.split('/')),
                    f'unsafe/noncanonical ZIP path: {name!r}')
            require(not any(ord(c) < 32 or ord(c) == 127 for c in name), 'control character in ZIP path')
            require(name not in seen, f'duplicate ZIP entry: {name}')
            seen.add(name)
            mode = info.external_attr >> 16
            require(not info.is_dir() and not info.external_attr & 0x10 and
                    stat.S_IFMT(mode) in (0, stat.S_IFREG), f'non-regular ZIP entry: {name}')
            require(not info.flag_bits & 1, f'encrypted ZIP entry: {name}')
            require(info.compress_type in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED), 'unsupported ZIP compression')
            total += info.file_size
            require(info.file_size <= MAX_ENTRY and total <= MAX_TOTAL, 'APK expanded-size limit exceeded')
            digest, head, size, small = hashlib.sha256(), b'', 0, bytearray()
            with archive.open(info) as stream:
                for chunk in iter(lambda: stream.read(1024 * 1024), b''):
                    size += len(chunk)
                    require(size <= MAX_ENTRY, 'ZIP stream size limit exceeded')
                    digest.update(chunk)
                    if len(head) < 64:
                        head += chunk[:64 - len(head)]
                    if name == GRAPHICS['version_entry']:
                        require(size <= 128, 'graphics version entry too large')
                        small.extend(chunk)
            require(size == info.file_size, 'ZIP size mismatch')
            item = {'entry': name, 'bytes': size, 'sha256': digest.hexdigest()}
            inventory.append(item)
            candidate = name.startswith('lib/') or name.lower().endswith('.so') or head.startswith(b'\x7fELF')
            if candidate:
                require(re.fullmatch(r'lib/x86_64/lib[^/]+\.so', name) is not None,
                        f'native entry outside canonical x86_64 location: {name}')
                require(not any(token in name.lower() for token in FORBIDDEN_NATIVE), f'sandbox native forbidden: {name}')
                require(target, 'instrumentation APK native libraries forbidden')
                validate_elf(head, name, size)
                native.append(dict(item, elf_class=64, endianness='little', machine='EM_X86_64'))
            if name == GRAPHICS['version_entry']:
                versions[name] = bytes(small)
        require('AndroidManifest.xml' in seen, 'packaged AndroidManifest.xml missing')
    graphics = next((n for n in native if n['entry'] == GRAPHICS['apk_entry']), None)
    if target:
        require(graphics is not None, 'fixed official graphics library missing')
        require(graphics['bytes'] == GRAPHICS['library_bytes'] and graphics['sha256'] == GRAPHICS['library_sha256'],
                'graphics library hash/size differs from fixed official AAR')
        require(versions.get(GRAPHICS['version_entry']) in (b'1.0.1', b'1.0.1\n', b'1.0.1\r\n'),
                'graphics dependency version mismatch/missing')
    return {'entries': inventory, 'native_libraries': native,
            'graphics': dict(GRAPHICS, apk_library_verified=True) if target else None}


def verify_graphics_aar(path):
    require(sha256_file(path) == GRAPHICS['artifact_sha256'], 'official graphics AAR SHA256 mismatch')
    with zipfile.ZipFile(path) as archive:
        require(archive.namelist().count(GRAPHICS['aar_entry']) == 1, 'AAR library missing/duplicate')
        library = archive.read(GRAPHICS['aar_entry'])
    require(len(library) == GRAPHICS['library_bytes'] and
            hashlib.sha256(library).hexdigest() == GRAPHICS['library_sha256'], 'AAR library SHA256 mismatch')
    return {'path': str(Path(path).resolve()), 'sha256': GRAPHICS['artifact_sha256'], 'verified': True}


def inspect(apk, apkanalyzer, target=True, require_debuggable=False):
    apk = Path(apk).resolve(strict=True)
    require(apk.is_file(), 'APK must be a regular file')
    before = sha256_file(apk)
    contents = validate_apk_contents(apk, target)
    result = subprocess.run([str(apkanalyzer), 'manifest', 'print', str(apk)],
                            capture_output=True, text=True, timeout=120, check=False)
    require(result.returncode == 0, f'apkanalyzer failed ({result.returncode}): {result.stderr[:2000]}')
    manifest = validate_manifest(result.stdout, target, require_debuggable)
    require(sha256_file(apk) == before, 'APK changed during inspection')
    return dict(contents, file=str(apk), package=manifest['package'], role='target' if target else 'test',
                bytes=apk.stat().st_size, sha256=before, manifest=manifest), result.stdout


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--apkanalyzer', required=True, type=Path)
    parser.add_argument('--target', '--app', dest='target', required=True, type=Path)
    parser.add_argument('--test', required=True, type=Path)
    parser.add_argument('--out', required=True, type=Path, help='new output directory; must not already exist')
    parser.add_argument('--graphics-aar', type=Path, help='optional cached official AAR; never downloaded')
    parser.add_argument('--require-debuggable', action='store_true', help='require both test-only APKs debuggable')
    args = parser.parse_args(argv)
    try:
        require(not args.out.exists(), 'output directory exists; refuse stale evidence/overwrite')
        analyzer = args.apkanalyzer.resolve(strict=True)
        require(analyzer.is_file() and os.access(analyzer, os.X_OK), 'apkanalyzer must be an executable file')
        require(args.target.resolve() != args.test.resolve(), 'target and test must be distinct APKs')
        aar = verify_graphics_aar(args.graphics_aar) if args.graphics_aar else {'verified': False, 'reason': 'not supplied; APK bytes still checked against immutable official pin'}
        target, target_xml = inspect(args.target, analyzer, True, args.require_debuggable)
        test, test_xml = inspect(args.test, analyzer, False, args.require_debuggable)
        report = {'schema_version': 1, 'status': 'passed', 'contract': 'full-chat-offline-not-full-startup',
                  'scope': 'full-chat-offline-not-full-startup',
                  'signature_verification': 'NOT PERFORMED: parent must run apksigner on these exact hashes',
                  'graphics_artifact': aar, 'apks': [target, test]}
        args.out.mkdir(parents=True, exist_ok=False)
        (args.out / 'target.manifest.xml').write_text(target_xml, encoding='utf-8')
        (args.out / 'test.manifest.xml').write_text(test_xml, encoding='utf-8')
        # Publish the pass marker last, only after both complete validations.
        (args.out / 'apk-preflight.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
        print(json.dumps({'status': 'passed', 'report': str(args.out / 'apk-preflight.json')}))
        return 0
    except (GateError, OSError, ValueError, zipfile.BadZipFile, RuntimeError, subprocess.SubprocessError) as exc:
        print(f'APK GATE FAILED: {exc}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    sys.exit(main())
