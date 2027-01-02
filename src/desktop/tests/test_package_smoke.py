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
        for name, classes in [('service.jar', ['com/rikkaminis/desktop/MainKt.class',
                                              'com/rikkaminis/desktop/DesktopAutomation.class',
                                              'com/rikkaminis/desktop/AutomationDefinitions.class',
                                              'com/rikkaminis/desktop/AutomationHistory.class']),
                              ('shared-core.jar', ['com/openminis/core/ProviderProtocol.class',
                                                   'com/openminis/core/AutomationPolicy.class'])]:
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


    def test_each_missing_automation_class_fails(self):
        for jar_name, entry in [('service.jar', 'com/rikkaminis/desktop/'+name+'.class') for name in
                                ('DesktopAutomation', 'AutomationDefinitions', 'AutomationHistory')] + [
                                ('shared-core.jar', 'com/openminis/core/AutomationPolicy.class')]:
            with self.subTest(entry=entry), tempfile.TemporaryDirectory() as temp:
                root, resources = self.package(temp)
                jar = resources / 'service/lib' / jar_name
                with zipfile.ZipFile(jar) as archive:
                    members = {name: archive.read(name) for name in archive.namelist() if name != entry}
                with zipfile.ZipFile(jar, 'w') as archive:
                    for name, content in members.items():
                        archive.writestr(name, content)
                with self.assertRaisesRegex(RuntimeError, 'Automation'):
                    inspect(root)

    def test_automation_class_in_wrong_jar_fails(self):
        for jar_name, entry, other in (
            ('service.jar', 'com/rikkaminis/desktop/DesktopAutomation.class', 'shared-core.jar'),
            ('shared-core.jar', 'com/openminis/core/AutomationPolicy.class', 'service.jar'),
        ):
            with self.subTest(entry=entry), tempfile.TemporaryDirectory() as temp:
                root, resources = self.package(temp)
                jar = resources / 'service/lib' / jar_name
                with zipfile.ZipFile(jar) as archive:
                    members = {name: archive.read(name) for name in archive.namelist() if name != entry}
                with zipfile.ZipFile(jar, 'w') as archive:
                    for name, content in members.items():
                        archive.writestr(name, content)
                with zipfile.ZipFile(resources / 'service/lib' / other, 'a') as archive:
                    archive.writestr(entry, b'test fixture')
                with self.assertRaisesRegex(RuntimeError, 'Automation'):
                    inspect(root)


class HostNativeFixtureContract(unittest.TestCase):
    """Validate the actual model fixture BEFORE it can emit any approved operation."""
    def fixture(self):
        from native_host_tools import NativeHostTools
        helper = NativeHostTools()
        self.addCleanup(helper.close)
        return helper

    def body(self, task):
        # Independent schemas: do not obtain expected fields from the implementation.
        import copy
        scopes = {
            'native-host-create': ('file_write',), 'native-host-overwrite': ('file_write',),
            'native-host-deny-write': ('file_write',),
            'native-host-read': ('file_list', 'file_read'), 'native-host-read-replaced': ('file_list', 'file_read'),
            'native-host-command': ('shell_execute',), 'native-host-deny-command': ('shell_execute',),
            'native-host-stop-pending': ('shell_execute',), 'native-host-stop-running': ('shell_execute',),
            'native-host-recovery': ('shell_execute',),
        }
        fields = {
            'file_list': {'path': {'type': 'string'}}, 'file_read': {'path': {'type': 'string'}},
            'file_write': {'path': {'type': 'string'}, 'content': {'type': 'string'}, 'expectedSha256': {'type': 'string'}},
            'shell_execute': {'command': {'type': 'string'}, 'timeoutSeconds': {'type': 'integer', 'minimum': 1, 'maximum': 120}},
        }
        body = {'messages': [{'role': 'user', 'content': task}]}
        if task in scopes:
            body['tools'] = [{'type': 'function', 'function': {
                'name': name, 'description': 'Synthetic schema contract', 'strict': True,
                'parameters': {'type': 'object', 'properties': copy.deepcopy(fields[name]),
                               'required': list(fields[name]), 'additionalProperties': False}}} for name in scopes[task]]
        return body

    def test_exact_scopes_and_text_only_baseline(self):
        helper = self.fixture()
        for task in ('native-host-create', 'native-host-overwrite', 'native-host-read', 'native-host-read-replaced',
                     'native-host-command', 'native-host-deny-write', 'native-host-deny-command',
                     'native-host-stop-pending', 'native-host-stop-running', 'native-host-recovery',
                     'native-host-default-off', 'native-host-follow-up', 'native-host-after-restart'):
            with self.subTest(task=task):
                helper._validate_model_scope(task, self.body(task))

    def test_missing_changed_and_extra_definitions_never_pass(self):
        import copy
        helper = self.fixture()
        bad = []
        item = self.body('native-host-create'); del item['tools']; bad.append(item)
        item = self.body('native-host-create'); item['tools'] = []; bad.append(item)
        item = self.body('native-host-create'); item['tools'] *= 2; bad.append(item)
        for key, value in (('strict', False), ('strict', 1), ('name', 'shell_execute')):
            item = self.body('native-host-create'); item['tools'][0]['function'][key] = value; bad.append(item)
        for key, value in (('required', ['path']), ('additionalProperties', True), ('additionalProperties', 0), ('type', 'array')):
            item = self.body('native-host-create'); item['tools'][0]['function']['parameters'][key] = value; bad.append(item)
        item = self.body('native-host-create'); item['tools'][0]['function']['parameters']['properties']['secret'] = {'type': 'string'}; bad.append(item)
        item = self.body('native-host-command'); item['tools'][0]['function']['parameters']['properties']['timeoutSeconds']['maximum'] = 121; bad.append(item)
        item = self.body('native-host-default-off'); item['tools'] = []; bad.append(item)
        item = self.body('native-host-read'); item['tools'].pop(); bad.append(item)
        for index, body in enumerate(bad):
            with self.subTest(index=index), self.assertRaises(AssertionError):
                helper._validate_model_scope(body['messages'][-1]['content'], copy.deepcopy(body))

    def test_real_http_rejects_missing_tools_before_emitting_call(self):
        import urllib.error
        import urllib.request
        helper = self.fixture()
        body = self.body('native-host-create'); del body['tools']
        request = urllib.request.Request(f'http://{helper.host}:{helper.server.server_port}/v1/chat/completions',
            data=json.dumps(body).encode(), headers={'Content-Type': 'application/json'})
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        with self.assertRaises(urllib.error.HTTPError) as error:
            opener.open(request, timeout=3)
        self.assertEqual(error.exception.code, 422)
        self.assertEqual(helper.hits, [])
        self.assertEqual(helper.fixture_errors, ['AssertionError'])

    def test_sse_preserves_authored_arguments_and_close_removes_only_own_fixture(self):
        import urllib.request
        helper = self.fixture()
        root = helper.root
        body = self.body('native-host-create')
        request = urllib.request.Request(f'http://{helper.host}:{helper.server.server_port}/v1/chat/completions',
            data=json.dumps(body).encode(), headers={'Content-Type': 'application/json'})
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        with opener.open(request, timeout=3) as response:
            wire = response.read().decode('utf-8')
        events = [json.loads(line[6:]) for line in wire.splitlines() if line.startswith('data: ') and line != 'data: [DONE]']
        calls = [call for event in events for call in event['choices'][0]['delta'].get('tool_calls', [])]
        arguments = json.loads(''.join(call['function'].get('arguments', '') for call in calls))
        self.assertEqual(arguments, {'path': 'host-中文.txt', 'content': helper.CONTENT, 'expectedSha256': ''})
        self.assertIn('\r\n', arguments['content']); self.assertIn('<script>', arguments['content'])
        self.assertFalse((root / 'host-中文.txt').exists())
        self.assertEqual(helper.fixture_errors, [])
        helper.close(); helper.close()
        self.assertFalse(root.exists()); self.assertIsNone(helper.server); self.assertIsNone(helper.thread)


if __name__ == '__main__':
    unittest.main()
