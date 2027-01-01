"""Offline adversarial tests: delivery bytes/modes/links, not GUI or publisher trust."""
import copy
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import struct
import sys
import tarfile
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location('desktop_delivery', ROOT / 'scripts/desktop_delivery.py')
delivery = importlib.util.module_from_spec(spec)
spec.loader.exec_module(delivery)


class DeliveryArchiveTests(unittest.TestCase):
    def fixture(self, temporary):
        base = Path(temporary) / 'tree'
        (base / 'bin').mkdir(parents=True)
        (base / 'lib').mkdir()
        (base / 'bin/app').write_bytes(b'#!/bin/sh\nexit 0\n')
        (base / 'bin/app').chmod(0o755)
        (base / 'lib/notice').write_text('license\n', encoding='utf-8')
        (base / 'lib/license').symlink_to('notice')
        paths = delivery.tree_files(base)
        records = delivery.manifest(paths, base)
        archive = Path(temporary) / 'test.tar.gz'
        delivery.make_archive(archive, paths, base, 'application', records)
        return archive, records

    def rewrite(self, archive, mutate):
        with tarfile.open(archive, 'r:gz') as source:
            items = [(copy.copy(member), source.extractfile(member).read() if member.isfile() else None)
                     for member in source]
        mutate(items)
        with tarfile.open(archive, 'w:gz') as output:
            for member, data in items:
                output.addfile(member, None if data is None else io.BytesIO(data))

    def test_round_trip_checks_every_member_and_mode(self):
        with tempfile.TemporaryDirectory() as temporary:
            archive, records = self.fixture(temporary)
            report = delivery.verify_archive(archive, records, 'application')
            self.assertEqual(report['members'], 3)
            self.assertTrue(report['allMemberHashesModesAndLinksMatch'])
            self.assertTrue(next(r for r in records if r['path'] == 'bin/app')['mode'].endswith('755'))

    def test_changed_bytes_same_size_fails(self):
        with tempfile.TemporaryDirectory() as temporary:
            archive, records = self.fixture(temporary)
            def change(items):
                member, data = items[0]
                items[0] = member, b'X' * len(data)
            self.rewrite(archive, change)
            with self.assertRaisesRegex(ValueError, 'bytes changed'):
                delivery.verify_archive(archive, records, 'application')

    def test_execute_bit_loss_fails(self):
        with tempfile.TemporaryDirectory() as temporary:
            archive, records = self.fixture(temporary)
            self.rewrite(archive, lambda items: setattr(items[0][0], 'mode', 0o644))
            with self.assertRaisesRegex(ValueError, 'mode changed'):
                delivery.verify_archive(archive, records, 'application')

    def test_changed_symlink_fails(self):
        with tempfile.TemporaryDirectory() as temporary:
            archive, records = self.fixture(temporary)
            def change(items):
                next(member for member, _ in items if member.issym()).linkname = '../bin/app'
            self.rewrite(archive, change)
            with self.assertRaisesRegex(ValueError, 'symlink changed'):
                delivery.verify_archive(archive, records, 'application')

    def test_escaping_symlink_fails(self):
        with tempfile.TemporaryDirectory() as temporary:
            archive, records = self.fixture(temporary)
            def change(items):
                next(member for member, _ in items if member.issym()).linkname = '../../outside'
            self.rewrite(archive, change)
            with self.assertRaisesRegex(ValueError, 'Escaping symlink'):
                delivery.verify_archive(archive, records, 'application')

    def test_duplicate_and_extra_archive_members_fail(self):
        for extra in (False, True):
            with self.subTest(extra=extra), tempfile.TemporaryDirectory() as temporary:
                archive, records = self.fixture(temporary)
                def change(items):
                    member, data = items[0]
                    member = copy.copy(member)
                    if extra:
                        member.name = 'application/unexpected'
                    items.append((member, data))
                self.rewrite(archive, change)
                with self.assertRaisesRegex(ValueError, 'Unexpected/duplicate'):
                    delivery.verify_archive(archive, records, 'application')

    def test_missing_archive_member_fails(self):
        with tempfile.TemporaryDirectory() as temporary:
            archive, records = self.fixture(temporary)
            self.rewrite(archive, lambda items: items.pop())
            with self.assertRaisesRegex(ValueError, 'missing manifest'):
                delivery.verify_archive(archive, records, 'application')

    def test_path_traversal_member_fails(self):
        with tempfile.TemporaryDirectory() as temporary:
            archive, records = self.fixture(temporary)
            self.rewrite(archive, lambda items: setattr(items[0][0], 'name', 'application/../escape'))
            with self.assertRaisesRegex(ValueError, 'Unsafe relative'):
                delivery.verify_archive(archive, records, 'application')

    def test_privileged_mode_rejected_before_archiving(self):
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / 'app'
            path.write_bytes(b'test')
            path.chmod(0o4755)
            with self.assertRaisesRegex(ValueError, 'Privileged mode'):
                delivery.manifest([path], Path(temporary))

    def test_live_symlink_escape_rejected(self):
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / 'app'
            path.symlink_to('/etc/passwd')
            with self.assertRaisesRegex(ValueError, 'Unsafe symlink'):
                delivery.manifest([path], Path(temporary))

    def test_file_cannot_be_another_member_ancestor(self):
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / 'app'
            path.mkdir()
            (path / 'notice').write_bytes(b'x')
            with self.assertRaisesRegex(ValueError, 'Not a regular'):
                delivery.manifest([path, path / 'notice'], Path(temporary))

    def test_duplicate_manifest_paths_fail(self):
        with tempfile.TemporaryDirectory() as temporary:
            archive, records = self.fixture(temporary)
            with self.assertRaisesRegex(ValueError, 'Duplicate archive manifest'):
                delivery.verify_archive(archive, records + [records[0]], 'application')


class AsarInputTests(unittest.TestCase):
    def archive(self, temporary, entry=None, content=b'data'):
        header = json.dumps({'files': {'a': entry or {'size': len(content), 'offset': '0'}}}).encode()
        padding = b'\0' * ((4 - len(header) % 4) % 4)
        total = len(header) + len(padding) + 8
        path = Path(temporary) / 'app.asar'
        path.write_bytes(struct.pack('<4I', 4, total, total - 4, len(header)) + header + padding + content)
        return path

    def test_reads_packed_file(self):
        with tempfile.TemporaryDirectory() as temporary:
            self.assertEqual(delivery.Asar(self.archive(temporary)).read('a'), b'data')

    def test_truncated_header_rejected(self):
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / 'app.asar'
            path.write_bytes(b'bad')
            with self.assertRaisesRegex(ValueError, 'Truncated ASAR'):
                delivery.Asar(path)

    def test_range_outside_archive_rejected(self):
        for entry in ({'size': 4, 'offset': '-1'}, {'size': 4, 'offset': '99999'}, {'size': -1, 'offset': '0'}):
            with self.subTest(entry=entry), tempfile.TemporaryDirectory() as temporary:
                with self.assertRaisesRegex(ValueError, 'Invalid ASAR file range'):
                    delivery.Asar(self.archive(temporary, entry)).read('a')

    def test_links_and_unpacked_entries_rejected(self):
        for entry in ({'link': 'other'}, {'unpacked': True, 'size': 4, 'offset': '0'}):
            with self.subTest(entry=entry), tempfile.TemporaryDirectory() as temporary:
                with self.assertRaisesRegex(ValueError, 'Unsupported ASAR'):
                    delivery.Asar(self.archive(temporary, entry)).read('a')


class RuntimePermissionsTests(unittest.TestCase):
    def record(self, mode='0o600'):
        return {'path': 'bin/java', 'type': 'file', 'bytes': 1, 'sha256': 'a' * 64, 'mode': mode}

    def test_known_builder_normalization_is_recorded_not_called_equal(self):
        before, after = self.record('0o711'), self.record('0o755')
        self.assertEqual(delivery.compare_runtime_records([before], [after]),
                         [{'path': 'bin/java', 'sourceMode': '0o711', 'packedMode': '0o755'}])
        self.assertEqual(delivery.compare_runtime_records([before], [before]), [])

    def test_executable_loss_addition_and_writable_modes_rejected(self):
        for source, packed in (('0o711', '0o644'), ('0o600', '0o755'), ('0o600', '0o666'), ('0o711', '0o777')):
            with self.subTest(source=source, packed=packed), self.assertRaisesRegex(ValueError, 'permission change'):
                delivery.compare_runtime_records([self.record(source)], [self.record(packed)])

    def test_bytes_or_link_target_changes_are_never_normalization(self):
        before = self.record()
        after = {**before, 'sha256': 'b' * 64}
        with self.assertRaisesRegex(ValueError, 'bytes/links differ'):
            delivery.compare_runtime_records([before], [after])
        link = {'path': 'legal/link', 'type': 'symlink', 'target': '../notice', 'mode': '0o777'}
        with self.assertRaisesRegex(ValueError, 'bytes/links differ'):
            delivery.compare_runtime_records([link], [{**link, 'target': '../other'}])
        with self.assertRaisesRegex(ValueError, 'permission change'):
            delivery.compare_runtime_records([link], [{**link, 'mode': '0o755'}])


class EvidenceAndChecksumTests(unittest.TestCase):
    def test_relative_names_must_be_canonical(self):
        for name in ('', '/absolute', '../parent', 'a/../b', 'a//b', './a', 'a\\b', 'a\nb'):
            with self.subTest(name=name), self.assertRaises(ValueError):
                delivery.relative_name(name)

    def recheck_fixture(self, root):
        steps = []
        for name, arguments, cwd in delivery.RECHECK_SPECS:
            log = root / (name + '.log')
            log.write_bytes(('pass:' + name).encode())
            command = list(arguments) if name in delivery.NON_PYTHON_CHECKS else [sys.executable, *arguments]
            steps.append({'name': name, 'exitCode': 0, 'command': command, 'cwd': cwd,
                          'timedOut': False, 'cleanupComplete': True, 'cleanupDeadlineExceeded': False,
                          'remainingPIDs': [], 'cleanupErrors': [],
                          'log': log.name, 'logSHA256': delivery.digest(log)})
        return {'passed': True, 'completed': len(steps), 'expected': len(steps), 'steps': steps,
                'productionInputsBefore': [], 'productionInputsAfter': []}

    def test_zero_exit_cannot_hide_failed_or_missing_cleanup(self):
        for field, value in (('timedOut', True), ('cleanupComplete', False),
                             ('cleanupDeadlineExceeded', True), ('remainingPIDs', [123]),
                             ('cleanupErrors', [{'error': 'scan'}]), ('cleanupComplete', None)):
            with self.subTest(field=field, value=value), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                report = self.recheck_fixture(root)
                if value is None:
                    report['steps'][0].pop(field)
                else:
                    report['steps'][0][field] = value
                with self.assertRaisesRegex(ValueError, 'command supervision'):
                    delivery.validate_rechecks(root, report)

    def test_recheck_rejects_changed_log(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            report = self.recheck_fixture(root)
            delivery.validate_rechecks(root, report)
            (root / report['steps'][0]['log']).write_bytes(b'fail')
            with self.assertRaisesRegex(ValueError, 'Failed/changed delivery recheck'):
                delivery.validate_rechecks(root, report)

    def test_recheck_rejects_source_drift_and_incomplete_steps(self):
        for changed in (True, False):
            with self.subTest(changed=changed), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                report = self.recheck_fixture(root)
                if changed:
                    report['productionInputsAfter'] = [{'changed': True}]
                else:
                    report['steps'].pop()
                with self.assertRaises(ValueError):
                    delivery.validate_rechecks(root, report)

    def test_recheck_rejects_duplicate_omitted_reordered_and_shared_logs(self):
        for mode in ('duplicate', 'omitted', 'reordered', 'shared-log', 'ten-old-records'):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                report = self.recheck_fixture(root)
                if mode == 'duplicate':
                    report['steps'][-1] = report['steps'][0]
                elif mode == 'omitted':
                    report['steps'].pop()
                    report['expected'] = report['completed'] = 12
                elif mode == 'reordered':
                    report['steps'].reverse()
                elif mode == 'shared-log':
                    report['steps'][-1]['log'] = report['steps'][0]['log']
                else:
                    report['steps'] = [report['steps'][0]] * 10
                    report['expected'] = report['completed'] = 10
                with self.assertRaises(ValueError):
                    delivery.validate_rechecks(root, report)

    def test_recheck_rejects_changed_command_working_directory_and_log_identity(self):
        for field, value in (('command', ['python3', '-c', 'pass']), ('cwd', 'other'), ('log', 'unrelated.log')):
            with self.subTest(field=field), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                report = self.recheck_fixture(root)
                report['steps'][0][field] = value
                with self.assertRaises(ValueError):
                    delivery.validate_rechecks(root, report)

    def test_checksums_reject_missing_extra_and_changed_files_before_metadata(self):
        for mode in ('missing', 'extra', 'changed'):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                file = root / 'file'
                file.write_bytes(b'data')
                (root / 'SHA256SUMS').write_text(delivery.digest(file) + '  file\n')
                if mode == 'missing':
                    file.unlink()
                elif mode == 'extra':
                    (root / 'extra').write_bytes(b'x')
                else:
                    file.write_bytes(b'evil')
                with self.assertRaisesRegex(ValueError, 'missing or unexpected|checksum mismatch'):
                    delivery.verify_delivery(root)

    def test_checksums_reject_duplicate_and_escaping_names(self):
        for content in ('0' * 64 + '  ../outside\n', ('0' * 64 + '  a\n') * 2,
                        '0' * 64 + '  SHA256SUMS\n'):
            with self.subTest(content=content), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                (root / 'SHA256SUMS').write_text(content)
                with self.assertRaises(ValueError):
                    delivery.verify_delivery(root)

    def test_missing_junit_evidence_is_not_pass(self):
        with tempfile.TemporaryDirectory() as temporary:
            with self.assertRaisesRegex(ValueError, 'Missing archived JUnit'):
                delivery.junit_summary(Path(temporary))


class BuildProvenanceTests(unittest.TestCase):
    def test_no_post_hoc_fingerprint_can_replace_build_time_manifest(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            with self.assertRaises(FileNotFoundError):
                delivery.audit_build_provenance(root)
            delivery.write_json(root / 'BUILD-PROVENANCE.json', {'passed': True, 'createdBeforeCompilation': False})
            with self.assertRaisesRegex(ValueError, 'build-time source provenance'):
                delivery.audit_build_provenance(root)

    def test_production_or_test_drift_during_build_rejected(self):
        for kind in ('productionInputs', 'acceptanceInputs'):
            with self.subTest(kind=kind), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                data = {'passed': True, 'createdBeforeCompilation': True,
                        'productionInputsBefore': [], 'productionInputsAfter': [],
                        'acceptanceInputsBefore': [], 'acceptanceInputsAfter': []}
                data[kind + 'After'] = [{'changed': True}]
                delivery.write_json(root / 'BUILD-PROVENANCE.json', data)
                with self.assertRaisesRegex(ValueError, 'source drift'):
                    delivery.audit_build_provenance(root)

    def test_missing_build_stages_rejected(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            delivery.write_json(root / 'BUILD-PROVENANCE.json', {
                'passed': True, 'createdBeforeCompilation': True,
                'productionInputsBefore': [], 'productionInputsAfter': [],
                'acceptanceInputsBefore': [], 'acceptanceInputsAfter': [], 'stages': []})
            with self.assertRaisesRegex(ValueError, 'Incomplete provenance stages'):
                delivery.audit_build_provenance(root)


class ControlledToolsEvidenceTests(unittest.TestCase):
    FIRST = ('realPreload', 'defaultOff', 'explicitOptInCheckbox', 'perCallReadConfirmation',
             'fixedDirectoryAndFullArgumentsVisible', 'readBytesCreatedAfterPending',
             'approvedReadAndListRoundTrip', 'htmlEscaped',
             'duplicateCrossSessionWrongRunAndExtraFieldsRejected', 'denialReturnsErrorWithoutData',
             'stopCancelsApproval', 'settingsUnsavedInputPreserved', 'draftOptInIsolated',
             'followUpToolsOffWithVisibleHistory', 'pendingLeftForColdRestart')
    SECOND = ('realPreload', 'noAutomaticResend', 'oldDecisionRejected', 'noApprovalAuthorityRestored',
              'draftOptInNotPersisted', 'approvedHistoryVisibleAndEscaped')
    SHOTS = ('tools-read-pending.png', 'tools-approval-requires-checkbox.png',
             'tools-approved-escaped-result.png', 'tools-denied-no-file-data.png',
             'tools-stopped-no-approval.png', 'tools-cold-restart-no-authority.png')

    def fixture(self, root):
        first = {key: True for key in self.FIRST}
        first.update(loopbackRequests=12, evidence='tools-evidence.json')
        second = {key: True for key in self.SECOND}
        second.update(loopbackRequestsUnchanged=12, evidence='tools-evidence.json', recoveredApprovalStatus='cancelled',
                      shutdownScope='Real graceful window close and cold restart; not a SIGKILL/crash test')
        runs = [{'controlledTools': first}, {'controlledTools': second}]
        evidence = {'privateReasoningCaptured': False, 'fixtureErrors': [], 'readFixtureCreatedAfterPending': True,
                    'loopbackRequests': [{} for _ in range(12)], 'screenshots': list(self.SHOTS),
                    'runs': [{'coldStart': i, 'passed': True, 'checks': copy.deepcopy(run['controlledTools'])}
                             for i, run in enumerate(runs, 1)]}
        for name in self.SHOTS:
            (root / name).write_bytes(b'synthetic-screenshot-fixture-not-a-gui-claim')
        delivery.write_json(root / 'tools-evidence.json', evidence)
        return runs, evidence

    def test_requires_tools_not_only_prior_context_native_acceptance(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            runs, _ = self.fixture(root)
            self.assertTrue(delivery.audit_controlled_tools(root, runs)['perCallApproval'])
            with self.assertRaisesRegex(ValueError, 'evidence incomplete'):
                delivery.audit_controlled_tools(root, [{}, {}])

    def test_every_required_tools_assertion_and_recovery_flag_is_mandatory(self):
        for round_index, names in ((0, self.FIRST), (1, self.SECOND)):
            for name in names:
                with self.subTest(round=round_index, flag=name), tempfile.TemporaryDirectory() as temporary:
                    root = Path(temporary)
                    runs, _ = self.fixture(root)
                    runs[round_index]['controlledTools'][name] = False
                    with self.assertRaisesRegex(ValueError, 'evidence incomplete'):
                        delivery.audit_controlled_tools(root, runs)

    def test_private_reasoning_fixture_error_and_summary_drift_rejected(self):
        for mode in ('privacy', 'fixture-error', 'mismatch', 'requests', 'run-count'):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                runs, evidence = self.fixture(root)
                if mode == 'privacy': evidence['privateReasoningCaptured'] = True
                elif mode == 'fixture-error': evidence['fixtureErrors'] = ['error']
                elif mode == 'mismatch': evidence['runs'][0]['checks']['defaultOff'] = False
                elif mode == 'requests': evidence['loopbackRequests'].pop()
                else: evidence['runs'].pop()
                delivery.write_json(root / 'tools-evidence.json', evidence)
                with self.assertRaises(ValueError):
                    delivery.audit_controlled_tools(root, runs)

    def test_missing_screenshots_replay_counts_and_claimed_crash_recovery_rejected(self):
        for mode in ('screenshot', 'count', 'scope', 'restored-status'):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                runs, _ = self.fixture(root)
                if mode == 'screenshot': (root / self.SHOTS[0]).unlink()
                elif mode == 'count': runs[1]['controlledTools']['loopbackRequestsUnchanged'] = 13
                elif mode == 'scope': runs[1]['controlledTools']['shutdownScope'] = 'crash recovery'
                else: runs[1]['controlledTools']['recoveredApprovalStatus'] = 'pending'
                with self.assertRaises(ValueError):
                    delivery.audit_controlled_tools(root, runs)


class McpResourcesEvidenceTests(unittest.TestCase):
    FIRST = ('realPreload', 'defaultOff', 'previewNoNetwork', 'explicitMcpOnlyScopeWithoutLocalDirectory',
             'perCallEndpointApproval', 'listReadNativeRoundTrip', 'denialZeroMcpRequests',
             'rawTextLfCrlfAndHtmlSafe', 'stopDuringInitializePreventsFurtherDispatch',
             'followUpNoToolsWithHistory', 'portableHistoryNoRuntimeEndpoint', 'pendingLeftForColdRestart')
    SECOND = ('realPreload', 'noAutomaticConnection', 'oldDecisionRejected', 'noAuthorityRestored', 'safeVisibleTextHistory')
    SHOTS = ('mcp-resources-explicit-endpoint-review.png', 'mcp-resources-per-call-approval.png',
             'mcp-resources-native-mcp-read-complete.png', 'mcp-resources-cold-history-no-authority.png')

    def fixture(self, root):
        first = {key: True for key in self.FIRST}
        first['evidence'] = 'mcp-resources-evidence.json'
        second = {key: True for key in self.SECOND}
        second.update(evidence='mcp-resources-evidence.json', shutdownScope='Graceful window close and new cold launch, not crash/SIGKILL')
        runs = [{'mcpResources': first}, {'mcpResources': second}]
        requests = []
        for task, count in (('native-mcp-default-off', 1), ('native-mcp-deny', 2), ('native-mcp-list', 2),
                            ('native-mcp-read', 2), ('native-mcp-follow-up', 1), ('native-mcp-stop', 1), ('native-mcp-recovery', 1)):
            for _ in range(count):
                enabled = task not in ('native-mcp-default-off', 'native-mcp-follow-up')
                requests.append({'task': task, 'hasTools': enabled,
                                 'toolNames': ['mcp_resources_list', 'mcp_resource_read'] if enabled else [],
                                 'serverEnums': [['selected'], ['selected']] if enabled else []})
        methods = ('initialize', 'notifications/initialized', 'resources/list', 'initialize',
                   'notifications/initialized', 'resources/read', 'initialize')
        evidence = {'privateReasoningCaptured': False, 'fixtureErrors': [], 'screenshots': list(self.SHOTS),
                    'selectedServerId': 'selected', 'mcpRequests': [{'method': name} for name in methods], 'modelRequests': requests,
                    'runs': [{'coldStart': i, 'passed': True, 'checks': copy.deepcopy(run['mcpResources'])}
                             for i, run in enumerate(runs, 1)]}
        for name in self.SHOTS:
            (root / name).write_bytes(b'synthetic-screenshot-fixture-not-a-gui-claim')
        delivery.write_json(root / 'mcp-resources-evidence.json', evidence)
        return runs, evidence

    def test_mcp_evidence_is_required_not_replaced_by_prior_tools(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            runs, _ = self.fixture(root)
            result = delivery.audit_mcp_resources(root, runs)
            self.assertFalse(result['remoteToolsCallAllowed'])
            self.assertFalse(result['remoteSideEffectsGuaranteedAbsent'])
            with self.assertRaises(ValueError):
                delivery.audit_mcp_resources(root, [{'controlledTools': {}}, {'controlledTools': {}}])

    def test_each_resource_and_recovery_assertion_is_mandatory(self):
        for index, names in ((0, self.FIRST), (1, self.SECOND)):
            for name in names:
                with self.subTest(index=index, flag=name), tempfile.TemporaryDirectory() as temporary:
                    root = Path(temporary)
                    runs, _ = self.fixture(root)
                    runs[index]['mcpResources'][name] = False
                    with self.assertRaises(ValueError):
                        delivery.audit_mcp_resources(root, runs)

    def test_wrong_method_replay_count_and_model_scope_are_rejected(self):
        for mode in ('tool-call', 'replay', 'model-count', 'missing-task', 'local-tool', 'no-enum', 'changed-enum'):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                runs, evidence = self.fixture(root)
                if mode == 'tool-call': evidence['mcpRequests'][2]['method'] = 'tools/call'
                elif mode == 'replay': evidence['mcpRequests'].append({'method': 'initialize'})
                elif mode == 'model-count': evidence['modelRequests'].pop()
                elif mode == 'missing-task': evidence['modelRequests'][0]['task'] = 'unrelated-task'
                elif mode == 'local-tool': evidence['modelRequests'][1]['toolNames'].append('file_read')
                elif mode == 'no-enum': evidence['modelRequests'][1]['serverEnums'] = []
                else: evidence['modelRequests'][1]['serverEnums'] = [['selected'], ['another']]
                delivery.write_json(root / 'mcp-resources-evidence.json', evidence)
                with self.assertRaises(ValueError):
                    delivery.audit_mcp_resources(root, runs)

    def test_model_tools_are_mandatory_for_each_tool_task_and_absent_when_off(self):
        modes = ('all-off', 'missing-flag', 'false-flag', 'numeric-flag', 'string-flag',
                 'duplicate-definition', 'both-wrong-enums', 'missing-server', 'blank-server',
                 'off-has-tools', 'off-has-definitions', 'off-has-enums')
        for mode in modes:
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                runs, evidence = self.fixture(root)
                enabled = evidence['modelRequests'][1]
                off = evidence['modelRequests'][0]
                if mode == 'all-off':
                    for request in evidence['modelRequests']:
                        request.update(hasTools=False, toolNames=[], serverEnums=[])
                elif mode == 'missing-flag': enabled.pop('hasTools')
                elif mode == 'false-flag': enabled['hasTools'] = False
                elif mode == 'numeric-flag': enabled['hasTools'] = 1
                elif mode == 'string-flag': enabled['hasTools'] = 'true'
                elif mode == 'duplicate-definition':
                    enabled['toolNames'].append('mcp_resource_read')
                    enabled['serverEnums'].append(['selected'])
                elif mode == 'both-wrong-enums': enabled['serverEnums'] = [['unselected'], ['unselected']]
                elif mode == 'missing-server': evidence.pop('selectedServerId')
                elif mode == 'blank-server': evidence['selectedServerId'] = ''
                elif mode == 'off-has-tools': off['hasTools'] = True
                elif mode == 'off-has-definitions': off['toolNames'] = ['mcp_resource_read']
                else: off['serverEnums'] = [['selected']]
                delivery.write_json(root / 'mcp-resources-evidence.json', evidence)
                with self.assertRaises(ValueError):
                    delivery.audit_mcp_resources(root, runs)

    def test_native_fixture_scope_check_is_unconditional_before_tool_response(self):
        # Import the real helper without constructing servers or launching a GUI.
        directory = ROOT / 'src/desktop/tests'
        sys.path.insert(0, str(directory))
        try:
            spec = importlib.util.spec_from_file_location('mcp_scope_fixture', directory / 'native_mcp_resources.py')
            module = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(module)
        finally:
            sys.path.pop(0)
        fixture = object.__new__(module.NativeMcpResources)
        fixture.server_id = 'selected'
        valid = {'task': 'native-mcp-read', 'hasTools': True,
                 'toolNames': ['mcp_resources_list', 'mcp_resource_read'], 'serverEnums': [['selected'], ['selected']]}
        fixture._validate_model_scope(valid)
        for flag in (False, None, 1, 'true'):
            with self.subTest(flag=flag), self.assertRaises((AssertionError, RuntimeError)):
                fixture._validate_model_scope({**valid, 'hasTools': flag})
        for change in ({'toolNames': []}, {'serverEnums': []}, {'serverEnums': [['other'], ['other']]},
                       {'toolNames': ['mcp_resources_list', 'mcp_resource_read', 'mcp_resource_read']},
                       {'task': 'native-mcp-default-off'}):
            with self.subTest(change=change), self.assertRaises((AssertionError, RuntimeError)):
                fixture._validate_model_scope({**valid, **change})
        fixture._validate_model_scope({'task': 'native-mcp-follow-up', 'hasTools': False,
                                      'toolNames': [], 'serverEnums': []})
        source = (directory / 'native_mcp_resources.py').read_text()
        self.assertLess(source.index('owner._validate_model_scope(hit)'),
                        source.index('if task in owner.TASKS and not results:'))

    def test_missing_media_privacy_error_summary_drift_and_crash_claim_fail(self):
        for mode in ('screenshot', 'privacy', 'fixture-error', 'summary', 'crash'):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                runs, evidence = self.fixture(root)
                if mode == 'screenshot': (root / self.SHOTS[0]).unlink()
                elif mode == 'privacy': evidence['privateReasoningCaptured'] = True
                elif mode == 'fixture-error': evidence['fixtureErrors'] = ['error']
                elif mode == 'summary': evidence['runs'][0]['checks']['defaultOff'] = False
                else: runs[1]['mcpResources']['shutdownScope'] = 'crash-proof'
                delivery.write_json(root / 'mcp-resources-evidence.json', evidence)
                with self.assertRaises(ValueError):
                    delivery.audit_mcp_resources(root, runs)


if __name__ == '__main__':
    unittest.main()
