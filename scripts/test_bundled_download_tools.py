#!/usr/bin/env python3
"""Negative tests: a byte/hash check is worthless unless bad bundles fail."""
import hashlib
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
import warnings
import zipfile

SCRIPT = Path(__file__).with_name('check_bundled_download_tools.py')
spec = importlib.util.spec_from_file_location('bundle_check', SCRIPT)
checker = importlib.util.module_from_spec(spec)
spec.loader.exec_module(checker)


class BundleCheckTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.assets = Path(self.temp.name) / 'assets'
        self.bundle = self.assets / checker.REL
        self.bundle.mkdir(parents=True)
        rootfs = b'test factory rootfs'
        (self.assets / checker.ROOTFS).write_bytes(rootfs)
        packages = []
        for name in ('curl', 'wget'):
            raw = b'!<arch>\n' + name.encode()
            filename = name + '_1_arm64.deb'
            (self.bundle / filename).write_bytes(raw)
            packages.append(dict(package=name, version='1', architecture='arm64', filename=filename, size=len(raw), sha256=hashlib.sha256(raw).hexdigest()))
        self.manifest = dict(schema=1, architecture='arm64', rootfs_sha256=hashlib.sha256(rootfs).hexdigest(), packages=packages)
        self.write_manifest()
        self.apk = Path(self.temp.name) / 'test.apk'

    def write_manifest(self):
        (self.assets / checker.MANIFEST).write_text(json.dumps(self.manifest))

    def make_apk(self, omit=None, extra=None, duplicate=None, change_manifest=False):
        with zipfile.ZipFile(self.apk, 'w') as z:
            for path in self.assets.rglob('*'):
                if path.is_file():
                    name = 'assets/' + path.relative_to(self.assets).as_posix()
                    if name != omit:
                        raw = path.read_bytes()
                        z.writestr(name, raw + b' ' if change_manifest and name.endswith('manifest.json') else raw)
            if extra:
                z.writestr(extra, b'!<arch>\nextra')
            if duplicate:
                with warnings.catch_warnings():
                    warnings.simplefilter('ignore')
                    z.writestr(duplicate, b'duplicate')

    def test_source_and_apk_pass(self):
        self.make_apk()
        self.assertEqual(checker.verify(self.assets, self.apk)[0], 2)

    def test_missing_source_deb_fails(self):
        (self.bundle / 'curl_1_arm64.deb').unlink()
        with self.assertRaisesRegex(ValueError, 'source deb set mismatch'):
            checker.verify(self.assets)

    def test_extra_source_deb_fails(self):
        (self.bundle / 'surprise_1_arm64.deb').write_bytes(b'bad')
        with self.assertRaisesRegex(ValueError, 'source deb set mismatch'):
            checker.verify(self.assets)

    def test_corrupted_bytes_fail(self):
        path = self.bundle / 'curl_1_arm64.deb'
        path.write_bytes(path.read_bytes()[:-1] + b'X')
        with self.assertRaisesRegex(ValueError, 'SHA256 mismatch'):
            checker.verify(self.assets)

    def test_duplicate_manifest_entry_fails(self):
        self.manifest['packages'].append(self.manifest['packages'][0])
        self.write_manifest()
        with self.assertRaisesRegex(ValueError, 'duplicate deb'):
            checker.verify(self.assets)

    def test_unsafe_filename_fails(self):
        self.manifest['packages'][0]['filename'] = '../curl_1_arm64.deb'
        self.write_manifest()
        with self.assertRaisesRegex(ValueError, 'unsafe deb filename'):
            checker.verify(self.assets)

    def test_wrong_architecture_fails(self):
        self.manifest['packages'][0]['architecture'] = 'amd64'
        self.write_manifest()
        with self.assertRaisesRegex(ValueError, 'wrong package architecture'):
            checker.verify(self.assets)

    def test_wrong_rootfs_fails(self):
        (self.assets / checker.ROOTFS).write_bytes(b'new rootfs')
        with self.assertRaisesRegex(ValueError, 'factory rootfs changed'):
            checker.verify(self.assets)

    def test_missing_apk_deb_fails(self):
        self.make_apk(omit='assets/' + checker.REL + 'curl_1_arm64.deb')
        with self.assertRaisesRegex(ValueError, 'APK deb set mismatch'):
            checker.verify(self.assets, self.apk)

    def test_extra_apk_deb_fails(self):
        self.make_apk(extra='assets/' + checker.REL + 'surprise_1_arm64.deb')
        with self.assertRaisesRegex(ValueError, 'APK deb set mismatch'):
            checker.verify(self.assets, self.apk)

    def test_nested_apk_deb_fails(self):
        self.make_apk(extra='assets/' + checker.REL + 'nested/surprise.deb')
        with self.assertRaisesRegex(ValueError, 'APK deb set mismatch'):
            checker.verify(self.assets, self.apk)

    def test_duplicate_apk_entry_fails(self):
        self.make_apk(duplicate='assets/' + checker.REL + 'curl_1_arm64.deb')
        with self.assertRaisesRegex(ValueError, 'duplicate ZIP entry'):
            checker.verify(self.assets, self.apk)

    def test_modified_apk_manifest_fails(self):
        self.make_apk(change_manifest=True)
        with self.assertRaisesRegex(ValueError, 'APK manifest differs'):
            checker.verify(self.assets, self.apk)

    def test_duplicate_json_key_fails(self):
        with self.assertRaisesRegex(ValueError, 'duplicate JSON key'):
            checker.load_manifest('{"schema":1,"schema":1}')


if __name__ == '__main__':
    unittest.main()
