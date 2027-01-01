#!/usr/bin/env python3
"""Host-only adversarial guards; never reported as Android runtime acceptance."""
import importlib.util
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import source_inputs as source
spec = importlib.util.spec_from_file_location('fullchat_runner', HERE / 'run.py')
runner = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runner)


class FullChatGuards(unittest.TestCase):
    def test_exact_expected_methods_match_actual_instrumentation(self):
        path = HERE.parents[1] / 'src/android/app/src/androidTestVerification/java/com/openminis/app/verification/fullchat/FullChatOfflineTest.kt'
        methods = re.findall(r'@Test\s+fun\s+(\w+)\(', path.read_text())
        self.assertEqual(8, len(methods))
        self.assertEqual(set(methods), runner.EXPECTED)
        self.assertEqual(len(methods), len(set(methods)))

    def test_same_turn_bursts_use_ui_thread_semantics_and_keep_owner_assertions(self):
        path = HERE.parents[1] / 'src/android/app/src/androidTestVerification/java/com/openminis/app/verification/fullchat/FullChatOfflineTest.kt'
        text = path.read_text()
        # fetchSemanticsNode returns a live config: reading its actions on the
        # instrumentation thread can race AndroidComposeView layout/draw.
        self.assertNotRegex(text, r'fetchSemanticsNode\(\)\.config')
        helper = text.split('private fun <T : Function<Boolean>> uiAction(', 1)[1].split('private fun text(', 1)[0]
        self.assertIn('val semantics = node.fetchSemanticsNode()', helper)
        main = helper.split('rule.runOnIdle {', 1)[1]
        self.assertIn('block(checkNotNull(semantics.config[key].action))', main)
        self.assertNotIn('semantics.config', helper.split('rule.runOnIdle {', 1)[0])
        for name, expected in (
                ('sameTurnImeBurstThenShortEditCannotBeOverwrittenByDelayedEffects', 'short'),
                ('sameTurnImeBurstThenClearCannotResurrectDraft', '')):
            body = text.split('@Test fun ' + name + '()', 1)[1].split('@Test fun ', 1)[0]
            self.assertIn('editInOneUiTurn { edit ->', body)
            self.assertEqual(2, body.count('assertTrue(edit(AnnotatedString('))
            self.assertIn('assertTrue(vm.projectInput().revision >= before + 2)', body)
            self.assertIn('assertEquals("' + expected + '", vm.inputText.value)', body)
            self.assertIn('afterDebounce()', body)
            self.assertIn('editor().assertTextEquals("' + expected + '")', body)
            self.assertIn('assertNoWrites()', body)
            self.assertNotIn('vm.setInputText', body)
        clear = text.split('@Test fun sameTurnImeBurstThenClearCannotResurrectDraft()', 1)[1].split('@Test fun ', 1)[0]
        self.assertLess(clear.index('text("existing synthetic draft")'),
                        clear.index('editInOneUiTurn'))

    def test_composition_uses_queued_dispatcher_with_main_thread_roundtrip_witness(self):
        root = HERE.parents[1] / 'src/android/app/src'
        test = (root / 'androidTestVerification/java/com/openminis/app/verification/fullchat/FullChatOfflineTest.kt').read_text()
        host = (root / 'verification/java/com/openminis/app/verification/fullchat/FullChatVerificationActivity.kt').read_text()
        self.assertRegex(test, r'createAndroidComposeRule<FullChatVerificationActivity>\(\s*effectContext\s*=\s*StandardTestDispatcher\(\)')
        self.assertNotIn('UnconfinedTestDispatcher', test)
        self.assertIn('LaunchedEffect(Unit)', host)
        self.assertIn('effectWorkerThreadId = withContext(Dispatchers.Default)', host)
        self.assertIn('effectResumeThreadId = Thread.currentThread().id', host)
        self.assertIn('assertEquals(Looper.getMainLooper().thread.id, activity.effectResumeThreadId)', test)
        self.assertIn('assertNotEquals(activity.effectResumeThreadId, activity.effectWorkerThreadId)', test)
        self.assertIn('.put("effectWorkerThreadId", activity.effectWorkerThreadId)', test)
        self.assertIn('.put("effectResumeThreadId", activity.effectResumeThreadId)', test)

    def test_effect_thread_witness_refuses_missing_inline_or_malformed_threads(self):
        valid = {'mainThreadId': 2, 'effectWorkerThreadId': 45, 'effectResumeThreadId': 2}
        runner.validate_effect_threads(valid)
        for bad in ({}, valid | {'mainThreadId': True}, valid | {'effectWorkerThreadId': 0},
                    valid | {'effectWorkerThreadId': 2}, valid | {'effectResumeThreadId': 45},
                    valid | {'effectResumeThreadId': '2'}):
            with self.subTest(record=bad), self.assertRaises(RuntimeError):
                runner.validate_effect_threads(bad)

    def test_verification_overlay_removes_actual_transitive_auth_activity(self):
        import xml.etree.ElementTree as ET
        root = ET.parse(HERE.parents[1] / 'src/android/app/src/verification/AndroidManifest.xml').getroot()
        app = root.find('application')
        tools = '{http://schemas.android.com/tools}'
        android = '{http://schemas.android.com/apk/res/android}'
        removals = {n.get(android + 'name') for n in app.findall('activity')
                    if n.get(tools + 'node') == 'remove'}
        self.assertIn('com.google.android.gms.common.api.GoogleApiActivity', removals)
        kept = [n for n in app.findall('activity') if n.get(tools + 'node') != 'remove']
        self.assertEqual([runner.TARGET.replace('com.rikkaminis.verification', 'com.openminis.app.verification') +
                          '.FullChatVerificationActivity'], [n.get(android + 'name') for n in kept])
        self.assertEqual('false', kept[0].get(android + 'exported'))

    def test_instrumentation_rejects_partial_duplicate_skip_and_crash(self):
        methods = {'first', 'second'}
        lines = []
        for name in sorted(methods):
            for code in (1, 0):
                lines.extend((f'INSTRUMENTATION_STATUS: class={runner.CLASS}',
                              f'INSTRUMENTATION_STATUS: test={name}',
                              'INSTRUMENTATION_STATUS: numtests=2',
                              f'INSTRUMENTATION_STATUS_CODE: {code}'))
        text = '\n'.join(lines + ['OK (2 tests)', 'INSTRUMENTATION_CODE: -1'])
        self.assertEqual(sorted(methods), runner.parse_instrumentation(text, methods, runner.CLASS))
        for bad in (text.replace('OK (2 tests)', 'OK (1 test)'),
                    text.replace('INSTRUMENTATION_STATUS_CODE: 0', 'INSTRUMENTATION_STATUS_CODE: -3', 1),
                    text.replace('test=second', 'test=first'), text + '\nProcess crashed',
                    text.replace('INSTRUMENTATION_CODE: -1', ''),
                    text.replace('numtests=2', 'numtests=3')):
            with self.subTest(bad=bad[-100:]), self.assertRaises(RuntimeError):
                runner.parse_instrumentation(bad, methods, runner.CLASS)

    def test_physical_or_wrong_emulators_refused(self):
        runner.validate_serial('emulator-5554', 'List of devices attached\nemulator-5554\tdevice\n', '1', '35', 'x86_64')
        for serial, devices, qemu, sdk, abi in (
                ('phone', 'List of devices attached\nphone\tdevice\n', '0', '35', 'arm64-v8a'),
                ('emulator-5554', 'List of devices attached\nemulator-5554\toffline\n', '1', '35', 'x86_64'),
                ('emulator-5554', 'List of devices attached\nemulator-5554\tdevice\nphone\tdevice\n', '1', '35', 'x86_64'),
                ('emulator-5554', 'List of devices attached\nemulator-5554\tdevice\n', '1', '34', 'x86_64')):
            with self.assertRaises(RuntimeError):
                runner.validate_serial(serial, devices, qemu, sdk, abi)

    def test_apk_pair_bound_to_exact_bytes_and_identity(self):
        with tempfile.TemporaryDirectory() as tmp:
            files = [Path(tmp) / 'target.apk', Path(tmp) / 'test.apk']
            for i, path in enumerate(files):
                path.write_bytes(b'host hash fixture only ' + str(i).encode())
            record = {'apks': [{'package': package, 'sha256': source.sha(path), 'bytes': path.stat().st_size}
                      for package, path in zip((runner.TARGET, runner.TEST), files)]}
            with patch.object(runner, 'APKS', files):
                runner.apk_binding(record)
                files[0].write_bytes(b'changed fixture')
                with self.assertRaises(RuntimeError):
                    runner.apk_binding(record)

    def test_provenance_rejects_symlink_and_excludes_own_report(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / 'result.txt').write_text('synthetic')
            (root / 'provenance.json').write_text('{}')
            self.assertEqual({'result.txt': source.sha(root / 'result.txt')}, runner.provenance(root))
            (root / 'alias').symlink_to(root / 'result.txt')
            with self.assertRaises(RuntimeError):
                runner.provenance(root)

    def test_source_freeze_requires_tracked_exact_complete_inputs(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            def git(*args):
                return subprocess.check_output(['git', *args], cwd=root, stderr=subprocess.DEVNULL).decode().strip()
            git('init', '-q')
            git('config', 'user.name', 'Synthetic test')
            git('config', 'user.email', 'synthetic@example.invalid')
            folder = root / 'src/android/app/src/main/java'
            folder.mkdir(parents=True)
            # Small host fixtures, never compiled or substituted for production files.
            for i in range(501):
                (folder / f'input{i}.txt').write_text(str(i))
            shared = root / 'src/shared/core/src/main/kotlin'
            shared.mkdir(parents=True)
            (shared / 'SharedInput.kt').write_text('package synthetic\nclass SharedInput\n')
            git('add', '.')
            git('commit', '-qm', 'synthetic tracked host fixtures')
            actual = source.ROOT
            with patch.object(source, 'ROOT', root), patch.dict(os.environ, {'GITHUB_SHA': git('rev-parse', 'HEAD')}):
                frozen = source.snapshot()
                self.assertEqual(502, len(frozen['inputs_sha256']))
                self.assertIn('src/shared/core/src/main/kotlin/SharedInput.kt', frozen['inputs_sha256'])
                # Shared-core is now a real app compiler input, so ignored Kotlin,
                # Java and resource files must not escape the exact source freeze.
                for relative in ('src/shared/core/src/main/kotlin/ignored.kt',
                                 'src/shared/core/src/main/java/ignored.java',
                                 'src/shared/core/src/main/resources/ignored.txt'):
                    unexpected = root / relative
                    unexpected.parent.mkdir(parents=True, exist_ok=True)
                    unexpected.write_text('ignored shared compiler input')
                    (root / '.git/info/exclude').write_text('/' + relative + '\n')
                    with self.subTest(relative=relative), self.assertRaisesRegex(RuntimeError, 'Untracked compiler input'):
                        source.snapshot()
                    unexpected.unlink()
                (folder / 'ignored.kt').write_text('ignored host fixture')
                # Even an ignored unexpected compiler input must be rejected.
                (root / '.git/info/exclude').write_text('ignored.kt\n')
                with self.assertRaisesRegex(RuntimeError, 'Untracked compiler input'):
                    source.snapshot()
                (folder / 'ignored.kt').unlink()
                (folder / 'input0.txt').write_text('changed')
                git('update-index', '--assume-unchanged', 'src/android/app/src/main/java/input0.txt')
                with self.assertRaisesRegex(RuntimeError, 'differs from exact Git blob'):
                    source.snapshot()
            self.assertEqual(actual, source.ROOT)

    def test_evidence_write_refuses_overwrite_and_symlink(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'result.json'
            source.save(path, {'pass': False})
            with self.assertRaises(FileExistsError):
                source.save(path, {'pass': True})
            link = Path(tmp) / 'linked'
            link.symlink_to(path)
            with self.assertRaises(RuntimeError):
                source.save(link, {})
            self.assertEqual({'pass': False}, json.loads(path.read_text()))


if __name__ == '__main__':
    unittest.main(verbosity=2)
