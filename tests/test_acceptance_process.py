#!/usr/bin/env python3
"""Synthetic acceptance supervision tests: no network, Electron or dependencies."""
import importlib.util
import json
import os
from pathlib import Path
import signal
import subprocess
import sys
import tempfile
import textwrap
import time
import unittest
from unittest import mock

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'scripts'))
import acceptance_process as ap


class ProcessTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=os.environ.get('ACCEPTANCE_TEST_TMP'))
        self.root = Path(self.temp.name)
        self.addCleanup(self.temp.cleanup)

    def run_code(self, source, timeout=3, **kwargs):
        script = self.root / 'command.py'
        script.write_text(textwrap.dedent(source))
        log = self.root / 'output.log'
        with log.open('w') as stream:
            result = ap.run_command([sys.executable, '-u', str(script)], stdout=stream,
                                    timeout=timeout, terminate_grace=.3,
                                    cleanup_timeout=.8, poll_interval=.01, **kwargs)
        return result, log.read_text()

    def assert_clean(self, result):
        self.assertEqual(result['remainingPIDs'], [])
        self.assertEqual(result['cleanupErrors'], [])
        if sys.platform.startswith('linux'):
            for pid in getattr(self, 'pids', []):
                self.assertFalse(Path(f'/proc/{pid}').exists(), f'unreaped descendant {pid}')

    def test_success_and_complete_large_output(self):
        result, log = self.run_code("import sys; print('A'*200000); print('tail', file=sys.stderr)")
        self.assertEqual(result['exitCode'], 0)
        self.assertFalse(result['timedOut'])
        self.assertEqual(log, 'A'*200000 + '\ntail\n')
        self.assert_clean(result)

    def test_nonzero(self):
        result, log = self.run_code("import sys; print('failed'); sys.exit(7)")
        self.assertEqual(result['exitCode'], 7)
        self.assertEqual(log, 'failed\n')
        self.assert_clean(result)

    def test_command_exception_output(self):
        result, log = self.run_code("raise RuntimeError('synthetic error')")
        self.assertEqual(result['exitCode'], 1)
        self.assertIn('RuntimeError: synthetic error', log)
        self.assert_clean(result)

    def test_spawn_exception(self):
        with (self.root / 'output.log').open('w') as stream:
            result = ap.run_command(['/no/such/acceptance-command'], stdout=stream, timeout=2,
                                    terminate_grace=.2, cleanup_timeout=.5)
        self.assertEqual(result['exitCode'], 125)
        self.assertEqual(result['error']['type'], 'FileNotFoundError')
        self.assert_clean(result)

    def test_timeout_runs_finally(self):
        result, log = self.run_code('''
            import signal, time
            def stop(*args):
                raise SystemExit(0)
            signal.signal(signal.SIGTERM, stop)
            try:
                print('ready', flush=True)
                time.sleep(30)
            finally:
                print('finally-finished', flush=True)
        ''', timeout=1.5)
        self.assertEqual(result['exitCode'], 124)
        self.assertTrue(result['timedOut'])
        self.assertIn('finally-finished', log)
        self.assert_clean(result)

    @unittest.skipUnless(sys.platform.startswith('linux'), '/proc and subreaper test')
    def test_independent_sessions_cleanup_all_exit_paths(self):
        for mode in ('timeout', 'failure', 'exception', 'success', 'fast-orphan'):
            with self.subTest(mode=mode):
                pidfile = self.root / (mode + '.pids')
                child = "import os,signal,time; signal.signal(signal.SIGTERM,signal.SIG_IGN); print('descendant-ready',flush=True); time.sleep(30)"
                suffix = {'timeout': 'time.sleep(30)', 'failure': 'sys.exit(9)',
                          'exception': "raise RuntimeError('fixture')", 'success': 'sys.exit(0)',
                          'fast-orphan': 'sys.exit(3)'}[mode]
                result, log = self.run_code(f'''
                    import subprocess, sys, time, os
                    from pathlib import Path
                    children = [subprocess.Popen([sys.executable, '-u', '-c', {child!r}], start_new_session=True) for _ in range(2)]
                    Path({str(pidfile)!r}).write_text(' '.join(str(p.pid) for p in children))
                    {'time.sleep(.15)' if mode != 'fast-orphan' else ''}
                    {suffix}
                ''', timeout=1.5 if mode == 'timeout' else 5)
                self.pids = [int(x) for x in pidfile.read_text().split()]
                self.assertEqual(result['exitCode'], {'timeout':124, 'failure':9, 'exception':1, 'success':0, 'fast-orphan':3}[mode])
                self.assert_clean(result)

    @unittest.skipUnless(sys.platform.startswith('linux'), '/proc identity test')
    def test_unrelated_same_group_survives(self):
        unrelated = subprocess.Popen([sys.executable, '-c', 'import time; time.sleep(30)'])
        try:
            result, _ = self.run_code('import time; time.sleep(30)', timeout=.2)
            self.assert_clean(result)
            self.assertIsNone(unrelated.poll())
        finally:
            unrelated.terminate()
            unrelated.wait(timeout=2)

    def test_pid_reuse_is_not_signalled(self):
        tree = object.__new__(ap._Tree)
        tree.linux, tree.adopted = True, False
        tree.known, tree.fds, tree.errors = {12345: 10}, {}, []
        with mock.patch.object(ap, '_snapshot', return_value={12345: (1, 11, 'S')}), mock.patch.object(ap.os, 'kill') as kill:
            tree.send(12345, signal.SIGTERM)
            kill.assert_not_called()
            self.assertEqual(tree.live(), [])

    def test_pid_reuse_inside_owned_tree_is_rediscovered(self):
        tree = object.__new__(ap._Tree)
        tree.linux, tree.adopted = True, True
        tree.known, tree.fds, tree.errors = {100: 1, 12345: 10}, {12345: 77}, []
        snapshot = {100: (1, 1, 'S'), 12345: (100, 11, 'S'), 23456: (12345, 12, 'S')}
        with mock.patch.object(ap, '_snapshot', return_value=snapshot), \
                mock.patch.object(ap.os, 'pidfd_open', side_effect=OSError()), \
                mock.patch.object(ap.os, 'close') as close, mock.patch.object(ap.os, 'kill') as kill:
            self.assertEqual(sorted(tree.live()), [100, 12345, 23456])
            self.assertEqual(tree.known[12345], 11)
            close.assert_called_once_with(77)
            tree.send(12345, signal.SIGTERM)
            kill.assert_not_called()
            self.assertEqual(tree.errors, [{'pid': 12345, 'operation': 'signal', 'error': 'PidfdUnavailable'}])

    @unittest.skipUnless(hasattr(os, 'pidfd_open') and hasattr(signal, 'pidfd_send_signal'), 'pidfd test')
    def test_recycled_owned_pid_replaces_pidfd_once(self):
        tree = object.__new__(ap._Tree)
        tree.linux, tree.adopted = True, True
        tree.known, tree.fds, tree.errors = {100: 1, 12345: 10}, {12345: 77}, []
        snapshot = {100: (1, 1, 'S'), 12345: (100, 11, 'S')}
        with mock.patch.object(ap, '_snapshot', return_value=snapshot), \
                mock.patch.object(ap.os, 'pidfd_open', return_value=88) as opened, \
                mock.patch.object(ap.os, 'close') as close, \
                mock.patch.object(ap.signal, 'pidfd_send_signal') as send, \
                mock.patch.object(ap.os, 'kill') as kill:
            self.assertEqual(sorted(tree.live()), [100, 12345])
            self.assertEqual(sorted(tree.live()), [100, 12345])
            self.assertEqual(tree.known[12345], 11)
            self.assertEqual(tree.fds[12345], 88)
            opened.assert_called_once_with(12345)
            close.assert_called_once_with(77)
            tree.send(12345, signal.SIGTERM)
            send.assert_called_once_with(88, signal.SIGTERM)
            kill.assert_not_called()
            tree.close()
            self.assertEqual(close.call_args_list, [mock.call(77), mock.call(88)])

    def test_non_linux_fallback(self):
        with mock.patch.object(ap.sys, 'platform', 'other'):
            result, _ = self.run_code('import time; time.sleep(30)', timeout=.2)
        self.assertEqual(result['tracking'], 'direct-child-only')
        self.assertEqual(result['exitCode'], 124)
        self.assert_clean(result)

    def test_monitor_exception_still_cleans_command(self):
        original = ap._Tree.live
        calls = 0
        def fail_once(tree):
            nonlocal calls
            calls += 1
            if calls == 2:
                raise RuntimeError('synthetic monitor failure')
            return original(tree)
        with mock.patch.object(ap._Tree, 'live', fail_once):
            result, _ = self.run_code('import time; time.sleep(30)', timeout=3)
        self.assertEqual(result['exitCode'], 125)
        self.assertEqual(result['error']['type'], 'RuntimeError')
        self.assert_clean(result)

    def test_cleanup_scan_exception_is_reported_and_cleanup_continues(self):
        original_live, original_send = ap._Tree.live, ap._Tree.send
        signalled = injected = False
        def send(tree, pid, sig):
            nonlocal signalled
            signalled = True
            return original_send(tree, pid, sig)
        def live(tree):
            nonlocal injected
            if signalled and not injected:
                injected = True
                raise RuntimeError('synthetic cleanup scan error')
            return original_live(tree)
        with mock.patch.object(ap._Tree, 'live', live), mock.patch.object(ap._Tree, 'send', send):
            result, log = self.run_code('''
                import signal, time
                signal.signal(signal.SIGTERM, signal.SIG_IGN)
                print('ignoring-term', flush=True)
                time.sleep(30)
            ''', timeout=1.5)
        self.assertTrue(injected)
        self.assertEqual(result['exitCode'], 124)
        self.assertIn('ignoring-term', log)
        self.assertEqual(result['remainingPIDs'], [])
        self.assertFalse(result['cleanupComplete'])
        self.assertIn({'operation': 'scan', 'error': 'RuntimeError'}, result['cleanupErrors'])

    @unittest.skipUnless(sys.platform.startswith('linux'), 'Linux fail-closed test')
    def test_no_pidfd_support_does_not_launch_command(self):
        with mock.patch.object(ap, '_require_pidfds', side_effect=OSError('no pidfds')), \
                mock.patch.object(ap.subprocess, 'Popen') as spawn:
            result = ap.run_command(['must-not-launch'], timeout=1)
        spawn.assert_not_called()
        self.assertEqual(result['exitCode'], 125)
        self.assertEqual(result['tracking'], 'not-started')
        self.assertEqual(result['error']['type'], 'OSError')

    def test_cleanup_deadline_cannot_pass_after_final_fork_disappears(self):
        # Synthetic snapshots model a late generation escaping the final scan.
        # Empty remainingPIDs is not proof of success once reaping was forced.
        proc = mock.Mock(pid=100)
        proc.poll.return_value = None
        tree = mock.Mock(linux=True, adopted=True, known={100: 1, 101: 2}, errors=[])
        tree.live.side_effect = [[100, 101], [100, 102], [], []]
        with mock.patch.object(ap.time, 'monotonic', side_effect=[0, 1, 1, 1, 2, 2]), \
                mock.patch.object(ap.time, 'sleep'):
            result = ap._cleanup_command(proc, tree, terminate_grace=.5, cleanup_timeout=1, poll_interval=.1)
        self.assertTrue(result['cleanupDeadlineExceeded'])
        self.assertFalse(result['cleanupComplete'])
        self.assertIn({'operation': 'cleanup', 'error': 'CleanupDeadlineExceeded'}, tree.errors)
        self.assertIn(mock.call(102, ap._KILL), tree.send.call_args_list)

    def test_reject_unbounded_timeouts(self):
        for timeout in (0, -1, float('inf'), float('nan')):
            with self.assertRaises(ValueError):
                ap.run_command([sys.executable, '-c', 'pass'], timeout=timeout)


class ExtractedEntryTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        path = Path(os.environ.get('ACCEPTANCE_EXTRACTED_ENTRY', str(ROOT / 'scripts/desktop_extracted.py')))
        if not path.exists():
            raise AssertionError('Repository extraction entry is required')
        spec = importlib.util.spec_from_file_location('extracted_entry_under_test', path)
        cls.entry = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(cls.entry)

    def test_timeout_writes_failed_step(self):
        with tempfile.TemporaryDirectory(dir=os.environ.get('ACCEPTANCE_TEST_TMP')) as tmp:
            out = Path(tmp)
            def runner(command, **kw):
                kw.update(terminate_grace=.2, cleanup_timeout=.5)
                return ap.run_command(command, **kw)
            with self.assertRaises(RuntimeError):
                self.entry.run_steps(out / 'source', out, [('timeout', [sys.executable, '-u', '-c', "import time; print('logged'); time.sleep(30)"])], [], runner, 1.5)
            report = json.loads((out / 'EXTRACTED-VERIFICATION.json').read_text())
            self.assertFalse(report['passed'])
            self.assertEqual(report['completed'], 1)
            self.assertEqual(report['steps'][0]['exitCode'], 124)
            self.assertTrue(report['steps'][0]['timedOut'])
            self.assertEqual(report['steps'][0]['remainingPIDs'], [])
            self.assertEqual((out / 'timeout.log').read_text(), 'logged\n')

    def test_dirty_source_is_hard_failure(self):
        for relative in ('.git', 'src/desktop/node_modules', 'src/desktop/service/build'):
            with self.subTest(relative=relative), tempfile.TemporaryDirectory(dir=os.environ.get('ACCEPTANCE_TEST_TMP')) as tmp:
                out = Path(tmp)
                (out / 'source' / relative).mkdir(parents=True)
                runner = mock.Mock()
                with self.assertRaises(RuntimeError):
                    self.entry.run_steps(out / 'source', out, [('not-run', ['none'])], [], runner, 1)
                runner.assert_not_called()
                self.assertFalse(json.loads((out / 'EXTRACTED-VERIFICATION.json').read_text())['passed'])

    def test_helper_is_resolved_from_extracted_source(self):
        self.assertTrue(callable(self.entry.load_runner(ROOT)))


class DesktopEntryTests(unittest.TestCase):
    def test_runner_exception_and_post_step_drift_are_failed_reports(self):
        # Reuse the isolated entry fixture above with no GUI/build dependencies.
        import desktop_acceptance as entry
        for mode in ('runner-exception', 'source-drift'):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory(dir=os.environ.get('ACCEPTANCE_TEST_TMP')) as tmp:
                repo = Path(tmp)
                (repo / 'src/desktop').mkdir(parents=True)
                out = repo / 'evidence'
                out.mkdir()
                entry.write_json(out / 'BUILD-PROVENANCE.json', {
                    'createdBeforeCompilation': True, 'stages': [{'stage': 'kotlin'}, {'stage': 'regression'}],
                    'noSandboxExplicit': False, 'productionInputsBefore': [], 'acceptanceInputsBefore': []})
                changed = False
                def inputs(_):
                    return ['modified'] if changed else []
                def runner(command, **kwargs):
                    nonlocal changed
                    kwargs['stdout'].write('runner-log\n')
                    if mode == 'runner-exception':
                        raise RuntimeError('synthetic cleanup failure')
                    changed = True
                    return {'exitCode': 0, 'timedOut': False, 'remainingPIDs': [],
                            'cleanupErrors': [], 'cleanupComplete': True}
                argv = ['desktop_acceptance.py', 'native', '--repo', str(repo), '--output', str(out)]
                with mock.patch.object(sys, 'argv', argv), mock.patch.object(entry, 'run_command', side_effect=runner), \
                        mock.patch.object(entry, 'production_inputs', side_effect=inputs), \
                        mock.patch.object(entry, 'acceptance_inputs', return_value=[]):
                    with self.assertRaises(ValueError):
                        entry.main()
                report = json.loads((out / 'native-results.json').read_text())
                self.assertFalse(report['passed'])
                self.assertEqual(report['completed'], 1)
                self.assertIn('failure', report)
                self.assertIn('runner-log', (out / 'native-final.log').read_text())
                self.assertEqual(report['steps'][0]['exitCode'], 125 if mode == 'runner-exception' else 0)
                if mode == 'source-drift':
                    self.assertIn('Input drift after', report['failure']['message'])
                else:
                    self.assertIn('RuntimeError', (out / 'native-final.log').read_text())

    def test_timeout_is_recorded_and_not_overwritten(self):
        # Stage dependencies are irrelevant here; exercise real supervision and
        # actual report writing with a synthetic native command only.
        import types
        delivery = types.ModuleType('desktop_delivery')
        def need(condition, message):
            if not condition:
                raise RuntimeError(message)
        delivery.ROOT = ROOT
        delivery.RECHECK_SPECS = []
        delivery.NON_PYTHON_CHECKS = []
        delivery.need = need
        delivery.digest = lambda path: 'fixture-digest'
        delivery.production_inputs = lambda repo: []
        delivery.tree_files = lambda path: []
        delivery.manifest = lambda files, repo: []
        delivery.read_json = lambda path: json.loads(path.read_text())
        delivery.write_json = lambda path, value: path.write_text(json.dumps(value))
        delivery.compare_inputs = delivery.compare_runtime_records = lambda *args: {}
        spec = importlib.util.spec_from_file_location('desktop_acceptance_under_test', ROOT / 'scripts/desktop_acceptance.py')
        entry = importlib.util.module_from_spec(spec)
        with mock.patch.dict(sys.modules, desktop_delivery=delivery):
            spec.loader.exec_module(entry)
        with tempfile.TemporaryDirectory(dir=os.environ.get('ACCEPTANCE_TEST_TMP')) as tmp:
            repo = Path(tmp)
            (repo / 'src/desktop').mkdir(parents=True)
            out = repo / 'evidence'
            out.mkdir()
            delivery.write_json(out / 'BUILD-PROVENANCE.json', {
                'createdBeforeCompilation': True, 'stages': [{'stage': 'kotlin'}, {'stage': 'regression'}],
                'noSandboxExplicit': False, 'productionInputsBefore': [], 'acceptanceInputsBefore': []})
            def runner(command, **kwargs):
                kwargs.update(timeout=.25, terminate_grace=.2, cleanup_timeout=.5)
                return ap.run_command([sys.executable, '-u', '-c', "import time; print('native-log'); time.sleep(30)"], **kwargs)
            argv = ['desktop_acceptance.py', 'native', '--repo', str(repo), '--output', str(out)]
            with mock.patch.object(sys, 'argv', argv), mock.patch.object(entry, 'run_command', side_effect=runner):
                with self.assertRaisesRegex(RuntimeError, 'Acceptance failed'):
                    entry.main()
                evidence = out / 'native-results.json'
                previous = evidence.read_bytes()
                report = json.loads(previous)
                self.assertFalse(report['passed'])
                self.assertEqual(report['steps'][0]['exitCode'], 124)
                self.assertTrue(report['steps'][0]['timedOut'])
                self.assertEqual(report['steps'][0]['remainingPIDs'], [])
                with self.assertRaisesRegex(RuntimeError, 'Do not overwrite'):
                    entry.main()
                self.assertEqual(evidence.read_bytes(), previous)


if __name__ == '__main__':
    unittest.main()
