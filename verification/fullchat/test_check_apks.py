"""Offline adversarial fixtures; no synthetic native binaries/stubs are generated.

Set FULLCHAT_GRAPHICS_AAR to an existing official cached AAR to run positive
native/CLI tests. Missing cache is an explicit skip, never fabricated success.
"""
import contextlib
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import stat
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import warnings
import zipfile

SPEC = importlib.util.spec_from_file_location('gate', Path(__file__).with_name('check_apks.py'))
gate = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(gate)


def manifest(target=True):
    package = gate.TARGET if target else gate.TARGET + '.test'
    activity = f'<activity android:name="{gate.ACTIVITY}" android:exported="false"/>' if target else ''
    runner = '' if target else f'<instrumentation android:name="{gate.RUNNER}" android:targetPackage="{gate.TARGET}"/>'
    return f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{package}">
      <uses-sdk android:minSdkVersion="26" android:targetSdkVersion="35"/>{runner}
      <application android:name="android.app.Application" android:allowBackup="false"
        android:usesCleartextTraffic="false" android:debuggable="true" {'android:testOnly="true"' if not target else ''}>
        {activity}</application></manifest>'''


class ApkGateTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=Path(__file__).resolve().parent)
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.serial = 0

    def apk(self, entries=()):
        self.serial += 1
        path = self.root / f'fixture-{self.serial}.apk'
        with warnings.catch_warnings(), zipfile.ZipFile(path, 'w') as archive:
            warnings.simplefilter('ignore', UserWarning)
            archive.writestr('AndroidManifest.xml', b'not a binary manifest: decoder is mocked in unit tests')
            for name, data in entries:
                archive.writestr(name, data)
        return path

    def official(self):
        value = os.environ.get('FULLCHAT_GRAPHICS_AAR')
        if not value:
            self.skipTest('FULLCHAT_GRAPHICS_AAR not set: positive native tests require real cached official bytes')
        path = Path(value)
        gate.verify_graphics_aar(path)
        with zipfile.ZipFile(path) as archive:
            return path, archive.read(gate.GRAPHICS['aar_entry'])

    def assert_bad_manifest(self, xml, target=True):
        with self.assertRaises(gate.GateError):
            gate.validate_manifest(xml, target)

    def test_01_manifest_positive_and_test_activity_allowlist(self):
        self.assertFalse(gate.validate_manifest(manifest())['test_only'])
        self.assertTrue(gate.validate_manifest(manifest(False), False)['test_only'])
        for name in sorted(gate.TEST_ACTIVITIES):
            with self.subTest(name=name):
                activity = f'''<activity android:name="{name}" android:exported="true" android:theme="@0x7f090008">
                  <intent-filter android:priority="4294967196"><category android:name="android.intent.category.LAUNCHER"/></intent-filter>
                  </activity>'''
                good = manifest(False).replace('</application>', activity + '</application>')
                gate.validate_manifest(good, False)
                self.assert_bad_manifest(good.replace('android.intent.category.LAUNCHER', 'android.intent.category.DEFAULT'), False)
                self.assert_bad_manifest(good.replace('android:theme=', 'android:parentActivityName="evil.Hook" android:theme='), False)
        self.assert_bad_manifest(manifest(False).replace('android:testOnly="true"', ''), False)
        self.assert_bad_manifest(manifest().replace('android:debuggable="true"', 'android:debuggable="@bool/debug"'))
        with self.assertRaises(gate.GateError):
            gate.validate_manifest(manifest().replace('android:debuggable="true"', ''), require_debuggable=True)

    def test_02_permission_components_metadata_and_malformed_xml(self):
        # Actual first CI failure: this Google Play Services transitive survived
        # compilation/merging. Never fix it by widening the packaged allowlist.
        transitive = manifest().replace('</application>',
            '<activity android:name="com.google.android.gms.common.api.GoogleApiActivity" '
            'android:exported="false"/></application>')
        with self.assertRaisesRegex(gate.GateError, 'only FullChatVerificationActivity'):
            gate.validate_manifest(transitive)
        for target in (True, False):
            xml = manifest(target)
            fragments = [f'<{tag} android:name="example.Bad"/>' for tag in
                         ('uses-permission', 'uses-permission-sdk-23', 'uses-permission-sdk-m',
                          'provider', 'service', 'receiver', 'activity-alias', 'meta-data',
                          'property', 'uses-native-library')]
            fragments += ['<uses-permission android:name="android.permission.INTERNET"/>',
                          '<x:provider xmlns:x="urn:spoof"/>', '<application/>']
            for fragment in fragments:
                with self.subTest(target=target, fragment=fragment):
                    self.assert_bad_manifest(xml.replace('</application>', fragment + '</application>'), target)
            self.assert_bad_manifest(xml + '<manifest/>', target)
            self.assert_bad_manifest('<!DOCTYPE manifest [<!ENTITY a "bad">]>' + xml, target)
            self.assert_bad_manifest(xml.replace('<uses-sdk', '<uses-sdk/><uses-sdk'), target)
            self.assert_bad_manifest(xml.replace('<manifest ', '<manifest android:sharedUserId="android.uid.system" '), target)
        self.assert_bad_manifest(manifest().replace('android:exported="false"', 'android:exported="true"'))
        self.assert_bad_manifest(manifest().replace('/>\n', '/>\n<activity android:name="evil.Second"/>', 1))
        self.assert_bad_manifest(manifest().replace('android:exported="false"/>',
            'android:exported="false"><intent-filter/></activity>'))

    def test_03_identity_application_instrumentation_spoof(self):
        for target in (True, False):
            xml = manifest(target)
            for old, new in [('package="' + gate.TARGET, 'package="evil'),
                             ('android.app.Application', '.Application'),
                             ('android.app.Application', 'evil.MinisApp'),
                             ('<application ', '<application android:appComponentFactory="evil.Factory" '),
                             ('<application ', '<application android:backupAgent="evil.Agent" '),
                             ('<application ', '<application android:process=":worker" ')]:
                with self.subTest(target=target, change=new):
                    self.assert_bad_manifest(xml.replace(old, new), target)
        xml = manifest(False)
        for bad in (xml.replace(gate.RUNNER, '.AndroidJUnitRunner'),
                    xml.replace('android:targetPackage="' + gate.TARGET + '"', 'android:targetPackage="evil"'),
                    xml.replace('android:targetPackage=', 'android:targetProcesses="*" android:targetPackage='),
                    xml.replace('<instrumentation', '<instrumentation android:handleProfiling="true"'),
                    xml.replace('<application ', '<instrumentation android:name="evil.Duplicate"/><application '),
                    xml.replace('<instrumentation', '<application/><instrumentation'),
                    xml.replace('<instrumentation ', '<notinstrumentation ')):
            self.assert_bad_manifest(bad, False)
        self.assert_bad_manifest(manifest().replace('</manifest>', '<instrumentation/></manifest>'))
        self.assert_bad_manifest(manifest(False).replace('<instrumentation ', '<instrumentationX '), False)

    def test_04_zip_paths_duplicates_and_nonregular(self):
        paths = ['../escape', '/absolute', 'C:/drive', 'a\\b', 'a//b', './x', 'a/../b',
                 'a/./b', 'a/', 'control\nname', 'NUL\x00trailing']
        for path in paths:
            with self.subTest(path=repr(path)):
                apk = self.apk([(path, b'x')])
                # zipfile's writer truncates NUL before writing: inject raw NUL in filename bytes.
                if '\x00' in path:
                    apk = self.apk([('NULXtrailing', b'x')])
                    apk.write_bytes(apk.read_bytes().replace(b'NULXtrailing', b'NUL\x00trailing'))
                with self.assertRaises(gate.GateError):
                    gate.validate_apk_contents(apk, False)
        with self.assertRaises(gate.GateError):
            gate.validate_apk_contents(self.apk([('same', b'1'), ('same', b'2')]), False)
        for mode in (stat.S_IFLNK, stat.S_IFIFO, stat.S_IFSOCK, stat.S_IFDIR):
            info = zipfile.ZipInfo('special')
            info.create_system = 3
            info.external_attr = (mode | 0o777) << 16
            with self.subTest(mode=mode), self.assertRaises(gate.GateError):
                gate.validate_apk_contents(self.apk([(info, b'target')]), False)
        with patch.object(gate, 'MAX_ENTRY', 1), self.assertRaises(gate.GateError):
            gate.validate_apk_contents(self.apk(), False)

    def test_05_native_abi_elf_hash_version_and_sandbox(self):
        _, library = self.official()
        base = [(gate.GRAPHICS['apk_entry'], library), (gate.GRAPHICS['version_entry'], b'1.0.1\n')]
        self.assertEqual(1, len(gate.validate_apk_contents(self.apk(base))['native_libraries']))
        for name in ('lib/arm64-v8a/libbad.so', 'lib/armeabi-v7a/libbad.so', 'lib/x86/libbad.so',
                     'assets/libbad.so', 'assets/hidden-elf', 'lib/x86_64/libproot.so',
                     'lib/x86_64/libpty_bridge.so', 'lib/x86_64/libjieba_jni.so',
                     'lib/x86_64/libgojni.so', 'lib/x86_64/libminis_crash_handler.so'):
            with self.subTest(name=name), self.assertRaises(gate.GateError):
                gate.validate_apk_contents(self.apk(base + [(name, library)]))
        # Mutate actual official header bytes only in memory as negative parser input; no stub .so is built.
        for offset, data in ((4, b'\x01'), (5, b'\x02'), (18, b'\xb7\x00'), (18, b'\x03\x00'),
                             (16, b'\x02\x00'), (52, b'\x00\x00'), (0, b'BAD!')):
            bad = bytearray(library[:64])
            bad[offset:offset + len(data)] = data
            with self.subTest(offset=offset, data=data), self.assertRaises(gate.GateError):
                gate.validate_elf(bytes(bad), 'in-memory negative ELF header', len(library))
        with self.assertRaises(gate.GateError):
            gate.validate_elf(library[:20], 'truncated', 20)
        changed = library[:-1] + bytes([library[-1] ^ 1])
        with self.assertRaises(gate.GateError):
            gate.validate_apk_contents(self.apk([(gate.GRAPHICS['apk_entry'], changed), base[1]]))
        for version in (b'9.9.9', b'', b'1.0.1\x00'):
            with self.subTest(version=version), self.assertRaises(gate.GateError):
                gate.validate_apk_contents(self.apk([base[0], (gate.GRAPHICS['version_entry'], version)]))
        with self.assertRaises(gate.GateError):
            gate.validate_apk_contents(self.apk(base), False)
        with self.assertRaises(gate.GateError):
            gate.validate_apk_contents(self.apk())
        with self.assertRaises(gate.GateError):
            gate.verify_graphics_aar(self.apk())
        # Official non-sandbox x86_64 transitives are permitted, not a blanket native ban.
        transitive = [(f'lib/x86_64/lib{name}.so', library) for name in ('onnxruntime', 'termux', 'datastore_shared_counter')]
        self.assertEqual(4, len(gate.validate_apk_contents(self.apk(base + transitive))['native_libraries']))

    def test_06_inspect_decoder_failure_and_changed_apk(self):
        _, library = self.official()
        apk = self.apk([(gate.GRAPHICS['apk_entry'], library), (gate.GRAPHICS['version_entry'], b'1.0.1')])
        with patch.object(gate.subprocess, 'run', return_value=subprocess.CompletedProcess([], 1, '', 'decoder failed')):
            with self.assertRaises(gate.GateError): gate.inspect(apk, 'unused')
        with patch.object(gate.subprocess, 'run', side_effect=subprocess.TimeoutExpired('decoder', 120)):
            with self.assertRaises(subprocess.TimeoutExpired): gate.inspect(apk, 'unused')
        result = subprocess.CompletedProcess([], 0, manifest(), '')
        with patch.object(gate.subprocess, 'run', return_value=result) as run:
            info, raw = gate.inspect(apk, 'unused')
            self.assertEqual(gate.TARGET, info['package'])
            self.assertEqual(manifest(), raw)
            self.assertEqual(['unused', 'manifest', 'print', str(apk)], run.call_args.args[0])
        with patch.object(gate.subprocess, 'run', return_value=result), patch.object(gate, 'sha256_file', side_effect=['before', 'after']):
            with self.assertRaises(gate.GateError): gate.inspect(apk, 'unused')

    def test_07_cli_output_contract_fail_closed_and_legacy_alias(self):
        aar, library = self.official()
        target = self.apk([(gate.GRAPHICS['apk_entry'], library), (gate.GRAPHICS['version_entry'], b'1.0.1')])
        test = self.apk()
        analyzer = self.root / 'decoder-path-with-spaces'
        analyzer.write_text('#!/bin/sh\nexit 99\n')
        analyzer.chmod(0o700)
        args = ['--apkanalyzer', str(analyzer), '--app', str(target), '--test', str(test),
                '--graphics-aar', str(aar), '--require-debuggable']
        out = self.root / 'evidence'
        def decode(command, **kwargs):
            return subprocess.CompletedProcess(command, 0, manifest(Path(command[-1]) == target), '')
        with patch.object(gate.subprocess, 'run', side_effect=decode), contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(0, gate.main(args + ['--out', str(out)]))
        report = json.loads((out / 'apk-preflight.json').read_text())
        self.assertEqual('passed', report['status'])
        self.assertEqual('full-chat-offline-not-full-startup', report['scope'])
        self.assertEqual([gate.TARGET, gate.TARGET + '.test'], [a['package'] for a in report['apks']])
        self.assertEqual(hashlib.sha256(target.read_bytes()).hexdigest(), report['apks'][0]['sha256'])
        self.assertEqual(manifest(), (out / 'target.manifest.xml').read_text())
        self.assertEqual(manifest(False), (out / 'test.manifest.xml').read_text())
        with contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(1, gate.main(args + ['--out', str(out)]))
        badout = self.root / 'failed'
        with patch.object(gate.subprocess, 'run', return_value=subprocess.CompletedProcess([], 0, '<manifest/>', '')), contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(1, gate.main(args + ['--out', str(badout)]))
        self.assertFalse(badout.exists())

    def test_08_crc_pin_and_no_optimization_bypass(self):
        apk = self.apk([('asset.txt', b'unique payload for crc')])
        apk.write_bytes(apk.read_bytes().replace(b'unique payload for crc', b'changed payload 4 crc!'))
        with self.assertRaises((zipfile.BadZipFile, gate.GateError)):
            gate.validate_apk_contents(apk, False)
        source = Path(gate.__file__).read_text()
        self.assertNotIn('assert ', source)
        pin_path = os.environ.get('FULLCHAT_GRAPHICS_PIN')
        if pin_path:
            pin = json.loads(Path(pin_path).read_text())
            for key, value in pin.items():
                if key in gate.GRAPHICS:
                    self.assertEqual(value, gate.GRAPHICS[key], key)
            self.assertEqual(gate.GRAPHICS['source_pin_sha256'], hashlib.sha256(Path(pin_path).read_bytes()).hexdigest())


if __name__ == '__main__':
    unittest.main(verbosity=2)
