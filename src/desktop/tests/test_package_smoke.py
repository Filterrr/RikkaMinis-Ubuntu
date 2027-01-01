"""Offline tests of package verification, not real Windows/macOS runtime claims."""
import json
from pathlib import Path
import plistlib
import struct
import tempfile
import unittest
import zipfile
from package_smoke import architectures, binary_platform, inspect


class PackageSmoke(unittest.TestCase):
    def executable(self, path, target='linux', arch='arm64'):
        path.parent.mkdir(parents=True, exist_ok=True)
        if target == 'linux':
            data = bytearray(64)
            data[:6] = b'\x7fELF\x02\x01'
            struct.pack_into('<H', data, 18, {'arm64': 183, 'x64': 62}[arch])
        elif target == 'win32':
            data = bytearray(128)
            data[:2] = b'MZ'
            struct.pack_into('<I', data, 0x3c, 64)
            data[64:68] = b'PE\x00\x00'
            struct.pack_into('<H', data, 68, {'arm64': 0xaa64, 'x64': 0x8664}[arch])
        else:
            data = bytearray(64)
            data[:4] = b'\xcf\xfa\xed\xfe'
            struct.pack_into('<I', data, 4, {'arm64': 0x100000c, 'x64': 0x1000007}[arch])
        path.write_bytes(data)

    def package(self, directory, target='linux'):
        root = Path(directory) / ('RikkaMinis.app' if target == 'darwin' else 'unpacked')
        resources = root / ('Contents/Resources' if target == 'darwin' else 'resources')
        resources.mkdir(parents=True)
        app = root / ({'linux': 'rikkaminis', 'win32': 'RikkaMinis.exe', 'darwin': 'Contents/MacOS/RikkaMinis'}[target])
        self.executable(app, target)
        if target == 'darwin':
            with (root / 'Contents/Info.plist').open('wb') as f:
                plistlib.dump({'CFBundleExecutable': 'RikkaMinis'}, f)
        java = resources / 'runtime/bin' / ('java.exe' if target == 'win32' else 'java')
        self.executable(java, target)
        entries = {'files': {'package.json': {'size': 0, 'offset': '0'},
                            'renderer': {'files': {'index.html': {'size': 0, 'offset': '0'}}},
                            'electron': {'files': {name: {'size': 0, 'offset': '0'} for name in
                                                   ('main.cjs', 'preload.cjs', 'policy.cjs', 'service.cjs')}}}}
        header = json.dumps(entries).encode()
        (resources / 'app.asar').write_bytes(struct.pack('<4I', 4, len(header) + 8, len(header) + 4, len(header)) + header)
        libs = resources / 'service/lib'
        libs.mkdir(parents=True)
        for name, classes in [('service.jar', ['com/rikkaminis/desktop/MainKt.class']),
                              ('shared-core.jar', ['com/openminis/core/ProviderProtocol.class'])]:
            with zipfile.ZipFile(libs / name, 'w') as z:
                for cls in classes:
                    z.writestr(cls, b'test fixture')
        return root, resources

    def test_supported_layouts_and_binary_headers(self):
        for target in ('linux', 'win32', 'darwin'):
            with self.subTest(target=target), tempfile.TemporaryDirectory() as temp:
                root, resources = self.package(temp, target)
                _, report = inspect(root)
                self.assertTrue(report['staticPassed'])
                self.assertTrue(report['staticDoesNotProveRuntime'])
                self.assertEqual(report['platform'], target)
                self.assertEqual(report['appBinaryPlatform'], target)
                self.assertEqual(report['javaBinaryPlatform'], target)
                self.assertEqual(report['javaArch'], ['arm64'])

    def test_wrong_java_platform_with_same_architecture_fails(self):
        for target in ('linux', 'win32', 'darwin'):
            for other in ('linux', 'win32', 'darwin'):
                if target == other:
                    continue
                with self.subTest(target=target, java_platform=other), tempfile.TemporaryDirectory() as temp:
                    root, resources = self.package(temp, target)
                    java = resources / 'runtime/bin' / ('java.exe' if target == 'win32' else 'java')
                    self.executable(java, other)
                    self.assertEqual(architectures(java), {'arm64'})
                    self.assertEqual(binary_platform(java), other)
                    with self.assertRaisesRegex(RuntimeError, 'Bundled JVM platform mismatches app'):
                        inspect(root)

    def test_wrong_app_platform_even_with_matching_java_fails(self):
        # Both binaries can agree with each other and still contradict the package layout.
        for target in ('linux', 'win32', 'darwin'):
            for other in ('linux', 'win32', 'darwin'):
                if target == other:
                    continue
                with self.subTest(target=target, binary_platform=other), tempfile.TemporaryDirectory() as temp:
                    root, resources = self.package(temp, target)
                    app = root / {'linux': 'rikkaminis', 'win32': 'RikkaMinis.exe',
                                  'darwin': 'Contents/MacOS/RikkaMinis'}[target]
                    java = resources / 'runtime/bin' / ('java.exe' if target == 'win32' else 'java')
                    self.executable(app, other)
                    self.executable(java, other)
                    self.assertEqual(architectures(app), architectures(java))
                    with self.assertRaisesRegex(RuntimeError, 'App executable platform mismatches package layout'):
                        inspect(root)

    def test_unrecognized_binary_formats_fail(self):
        for name in ('app', 'java'):
            with self.subTest(binary=name), tempfile.TemporaryDirectory() as temp:
                root, resources = self.package(temp)
                binary = root / 'rikkaminis' if name == 'app' else resources / 'runtime/bin/java'
                binary.write_bytes(b'not an executable')
                with self.assertRaisesRegex(RuntimeError, 'Unrecognized executable platform'):
                    inspect(root)

    def test_wrong_java_architecture_fails(self):
        with tempfile.TemporaryDirectory() as temp:
            root, resources = self.package(temp)
            self.executable(resources / 'runtime/bin/java', arch='x64')
            with self.assertRaisesRegex(RuntimeError, 'architecture mismatches'):
                inspect(root)

    def test_fat_app_requires_java_for_all_architectures(self):
        with tempfile.TemporaryDirectory() as temp:
            root, _ = self.package(temp, 'darwin')
            binary = root / 'Contents/MacOS/RikkaMinis'
            header = bytearray(48)
            header[:8] = struct.pack('>II', 0xcafebabe, 2)
            struct.pack_into('>I', header, 8, 0x1000007)
            struct.pack_into('>I', header, 28, 0x100000c)
            binary.write_bytes(header)
            self.assertEqual(architectures(binary), {'x64', 'arm64'})
            with self.assertRaisesRegex(RuntimeError, 'architecture mismatches'):
                inspect(root)

    def test_missing_service_main_fails(self):
        with tempfile.TemporaryDirectory() as temp:
            root, resources = self.package(temp)
            (resources / 'service/lib/service.jar').unlink()
            with self.assertRaisesRegex(RuntimeError, 'main class missing'):
                inspect(root)

    def test_missing_shared_library_fails(self):
        with tempfile.TemporaryDirectory() as temp:
            root, resources = self.package(temp)
            (resources / 'service/lib/shared-core.jar').unlink()
            with self.assertRaisesRegex(RuntimeError, 'Shared core JAR missing'):
                inspect(root)

    def test_missing_asar_and_corrupt_jar_fail(self):
        with tempfile.TemporaryDirectory() as temp:
            root, resources = self.package(temp)
            (resources / 'service/lib/shared-core.jar').write_bytes(b'not a jar')
            with self.assertRaises(zipfile.BadZipFile):
                inspect(root)
            (resources / 'app.asar').write_bytes(b'truncated')
            with self.assertRaisesRegex(RuntimeError, 'Truncated'):
                inspect(root)


if __name__ == '__main__':
    unittest.main()
