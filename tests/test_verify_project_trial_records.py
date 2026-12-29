"""Synthetic anonymous fixtures only. No real-use evidence or source authentication."""
import copy
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'scripts'))
from compare_project_trials import FIELDS, read_pairs
from review_project_trials import review
from verify_project_trial_manifest import verify_manifest
import verify_project_trial_records as records


def sha(content):
    return hashlib.sha256(content).hexdigest()


def synthetic_fixture(root, count=2):
    """Write strictly SYNTHETIC data to an existing empty local demonstration directory."""
    root = Path(root)
    rows = [','.join(FIELDS)]
    for number in range(1, count + 1):
        for arm in ('baseline', 'feedback'):
            if number > 30:
                rows.append(f'{number},{arm},1,1,0,0,0,0,')
            else:
                corrected = int(number <= 10 and arm == 'baseline')
                rows.append(f'{number},{arm},0,0,1,{corrected},1,1,210')
    labels = root / 'labels.csv'
    labels.write_text('\n'.join(rows) + '\n', encoding='utf-8')
    pairs = read_pairs(io.StringIO(labels.read_text()))
    data = dict(schema=2, study_id='synthetic-demo', data_kind='synthetic',
                registered_at='2026-12-28T10:00:00Z', labels_sha256=sha(labels.read_bytes()),
                outcome_definition_sha256='e' * 64, observations=[],
                builds={arm: dict(source_commit=str(i + 1) * 40, apk_sha256=str(i + 3) * 64)
                        for i, arm in enumerate(('baseline', 'feedback'))})
    conditions = dict(provider='synthetic-provider', model='synthetic-model', device='synthetic-device',
                      prompt_sha256='a' * 64, sampling_sha256='b' * 64, tools_sha256='c' * 64)
    for pair in pairs:
        for arm, row in pair.items():
            number = int(row['pair'])
            item = dict(pair=number, arm=arm, run_id=f'synthetic-run-{number}-{arm}',
                        task_sha256=sha(f'synthetic-task-{number}'.encode()),
                        started_at='2026-12-29T10:00:00Z', finished_at='2026-12-29T10:00:01Z',
                        conditions=copy.deepcopy(conditions), rater='synthetic-rater',
                        evidence_file=f'{number}-{arm}.json', evidence_sha256='0' * 64)
            raw = {key: copy.deepcopy(data[key]) for key in records.HEADER_FIELDS}
            raw.update({key: copy.deepcopy(item[key]) for key in records.LINK_FIELDS})
            raw.update(schema=2, build=copy.deepcopy(data['builds'][arm]), metrics=records.metrics_for(row))
            content = json.dumps(raw, allow_nan=False).encode()
            (root / item['evidence_file']).write_bytes(content)
            item['evidence_sha256'] = sha(content)
            data['observations'].append(item)
    path = root / 'manifest.json'
    path.write_text(json.dumps(data), encoding='utf-8')
    return path, labels, pairs, data


class RecordsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.path, self.labels, self.pairs, self.data = synthetic_fixture(self.root)

    def save(self):
        self.path.write_text(json.dumps(self.data), encoding='utf-8')

    def verify(self):
        self.save()
        return verify_manifest(self.path, self.labels, self.pairs)

    def raw_bytes(self, content, index=0):
        item = self.data['observations'][index]
        (self.root / item['evidence_file']).write_bytes(content)
        item['evidence_sha256'] = sha(content)

    def change_raw(self, edit, index=0):
        item = self.data['observations'][index]
        raw = json.loads((self.root / item['evidence_file']).read_text())
        edit(raw)
        self.raw_bytes(json.dumps(raw).encode(), index)

    def assert_bad(self):
        with self.assertRaises((ValueError, OSError, UnicodeError)):
            self.verify()

    def test_valid_schema2_linkage_only(self):
        result = self.verify()
        self.assertEqual('raw_metric_linkage_verified', result['status'])
        self.assertEqual(4, result['observations'])
        self.assertFalse(result['policy_changed'])
        self.assertNotIn('metric_binding_verified', result)
        for word in ('not source authentication', 'answer correctness', 'preregistration', 'Replay detection is limited'):
            self.assertIn(word, result['limitations'])

    def test_empty_raw(self):
        self.raw_bytes(b'')
        self.assert_bad()

    def test_non_json_raw(self):
        self.raw_bytes(b'synthetic not JSON')
        self.assert_bad()

    def test_non_object_raw(self):
        for content in (b'[]', b'null', b'1', b'"text"'):
            with self.subTest(content=content):
                self.raw_bytes(content)
                self.assert_bad()

    def test_duplicate_raw_key(self):
        self.raw_bytes(b'{"schema":2,"schema":2}')
        self.assert_bad()

    def test_duplicate_nested_key(self):
        self.raw_bytes(b'{"metrics":{"hit":1,"hit":1}}')
        self.assert_bad()

    def test_duplicate_manifest_key(self):
        self.save()
        self.path.write_text(self.path.read_text().replace('"schema": 2', '"schema": 2, "schema": 2', 1))
        with self.assertRaises(ValueError):
            verify_manifest(self.path, self.labels, self.pairs)

    def test_nonfinite_raw_json(self):
        for constant in ('NaN', 'Infinity', '-Infinity'):
            self.raw_bytes(('{"schema":' + constant + '}').encode())
            self.assert_bad()

    def test_nonfinite_manifest_json(self):
        self.save()
        self.path.write_text(self.path.read_text().replace('"schema": 2', '"schema": 2, "extra": NaN', 1))
        with self.assertRaises(ValueError):
            verify_manifest(self.path, self.labels, self.pairs)

    def test_extra_raw_keys_privacy_text_forbidden(self):
        self.change_raw(lambda raw: raw.update(answer_text='synthetic-forbidden-text'))
        self.assert_bad()

    def test_extra_manifest_keys(self):
        self.data['text'] = 'synthetic-forbidden-text'
        self.assert_bad()

    def test_extra_observation_keys(self):
        self.data['observations'][0]['project_id'] = 'forbidden'
        self.assert_bad()

    def test_extra_condition_keys(self):
        self.data['observations'][0]['conditions']['api_key'] = 'forbidden'
        self.assert_bad()

    def test_extra_raw_metric_keys(self):
        self.change_raw(lambda raw: raw['metrics'].update(note='forbidden'))
        self.assert_bad()

    def test_missing_raw_field(self):
        self.change_raw(lambda raw: raw.pop('run_id'))
        self.assert_bad()

    def test_missing_metric(self):
        self.change_raw(lambda raw: raw['metrics'].pop('hit'))
        self.assert_bad()

    def test_all_csv_metrics_bound(self):
        original = copy.deepcopy(self.data)
        original_content = (self.root / self.data['observations'][0]['evidence_file']).read_bytes()
        for field in FIELDS[2:]:
            with self.subTest(field=field):
                self.data = copy.deepcopy(original)
                self.raw_bytes(original_content)
                self.change_raw(lambda raw: raw['metrics'].__setitem__(field, 211 if field == 'first_text_ms' else 1 - raw['metrics'][field]))
                self.assert_bad()

    def test_bool_float_string_metric_types_rejected(self):
        original = (self.root / self.data['observations'][0]['evidence_file']).read_bytes()
        for field in ('hit', 'first_text_ms'):
            for value in (True, 1.0, '1', None):
                with self.subTest(field=field, value=value):
                    self.raw_bytes(original)
                    self.change_raw(lambda raw: raw['metrics'].__setitem__(field, value))
                    self.assert_bad()

    def test_wrong_raw_pair_arm_run_id_task(self):
        original = (self.root / self.data['observations'][0]['evidence_file']).read_bytes()
        for field, value in (('pair', 2), ('arm', 'feedback'), ('run_id', 'other'), ('task_sha256', '0' * 64)):
            self.raw_bytes(original)
            self.change_raw(lambda raw: raw.__setitem__(field, value))
            self.assert_bad()

    def test_raw_pair_bool_and_float_rejected(self):
        original = (self.root / self.data['observations'][0]['evidence_file']).read_bytes()
        for value in (True, 1.0):
            self.raw_bytes(original)
            self.change_raw(lambda raw: raw.update(pair=value))
            self.assert_bad()

    def test_wrong_raw_build_commit_and_apk(self):
        original = (self.root / self.data['observations'][0]['evidence_file']).read_bytes()
        for field, value in (('source_commit', '0' * 40), ('apk_sha256', '0' * 64)):
            self.raw_bytes(original)
            self.change_raw(lambda raw: raw['build'].__setitem__(field, value))
            self.assert_bad()

    def test_wrong_raw_conditions(self):
        original = (self.root / self.data['observations'][0]['evidence_file']).read_bytes()
        for field in records.CONDITIONS:
            self.raw_bytes(original)
            self.change_raw(lambda raw: raw['conditions'].__setitem__(field, '0' * 64 if field.endswith('sha256') else 'wrong'))
            self.assert_bad()

    def test_cross_study_labels_outcome_registration_replay(self):
        original = (self.root / self.data['observations'][0]['evidence_file']).read_bytes()
        for field, value in (('study_id', 'different'), ('data_kind', 'real'), ('labels_sha256', '0' * 64),
                             ('outcome_definition_sha256', '0' * 64), ('registered_at', '2026-12-27T10:00:00Z')):
            self.raw_bytes(original)
            self.change_raw(lambda raw: raw.__setitem__(field, value))
            self.assert_bad()

    def test_wrong_raw_timestamps_and_rater(self):
        original = (self.root / self.data['observations'][0]['evidence_file']).read_bytes()
        for field, value in (('started_at', '2026-12-29T10:00:01Z'), ('finished_at', '2026-12-29T10:00:02Z'), ('rater', 'other')):
            self.raw_bytes(original)
            self.change_raw(lambda raw: raw.__setitem__(field, value))
            self.assert_bad()

    def test_wrong_paired_conditions_even_with_matching_raw(self):
        self.data['observations'][1]['conditions']['model'] = 'other'
        self.change_raw(lambda raw: raw['conditions'].update(model='other'), 1)
        self.assert_bad()

    def test_wrong_paired_task_even_with_matching_raw(self):
        self.data['observations'][1]['task_sha256'] = '0' * 64
        self.change_raw(lambda raw: raw.update(task_sha256='0' * 64), 1)
        self.assert_bad()

    def test_reused_run_id(self):
        run_id = self.data['observations'][0]['run_id']
        self.data['observations'][1]['run_id'] = run_id
        self.change_raw(lambda raw: raw.update(run_id=run_id), 1)
        self.assert_bad()

    def test_reused_same_path(self):
        self.data['observations'][1]['evidence_file'] = self.data['observations'][0]['evidence_file']
        self.assert_bad()

    def test_reused_hardlink(self):
        first, second = self.data['observations'][:2]
        target = self.root / second['evidence_file']
        target.unlink()
        os.link(self.root / first['evidence_file'], target)
        second['evidence_sha256'] = first['evidence_sha256']
        self.assert_bad()

    def test_reused_copied_content(self):
        first, second = self.data['observations'][:2]
        self.raw_bytes((self.root / first['evidence_file']).read_bytes(), 1)
        self.assert_bad()

    def test_missing_extra_duplicate_unknown_observations(self):
        original = copy.deepcopy(self.data)
        for mode in ('missing', 'extra', 'duplicate', 'unknown'):
            self.data = copy.deepcopy(original)
            if mode == 'missing':
                self.data['observations'].pop()
            elif mode == 'extra':
                self.data['observations'].append(copy.deepcopy(self.data['observations'][0]))
            elif mode == 'duplicate':
                self.data['observations'][1] = copy.deepcopy(self.data['observations'][0])
            else:
                self.data['observations'][0]['pair'] = 999999
            self.assert_bad()

    def test_wrong_labels_digest(self):
        self.labels.write_text(self.labels.read_text() + '\n')
        self.assert_bad()

    def test_caller_pairs_cannot_replace_csv(self):
        self.pairs[0]['baseline']['hit'] = 0
        self.assert_bad()

    def test_missing_file(self):
        (self.root / self.data['observations'][0]['evidence_file']).unlink()
        self.assert_bad()

    def test_path_traversal_absolute_and_aliases(self):
        for value in ('../outside.json', '/tmp/outside.json', 'x/../1-baseline.json',
                      './1-baseline.json', 'x//1-baseline.json', '', 'a/' * 9 + 'b', 'a' * 161):
            self.data['observations'][0]['evidence_file'] = value
            self.assert_bad()

    def test_symlinks_inside_and_outside_scope_not_followed(self):
        first = self.data['observations'][0]
        for destination in (self.root / first['evidence_file'], self.root.parent / 'missing'):
            target = self.root / 'link.json'
            target.symlink_to(destination)
            first['evidence_file'] = target.name
            self.assert_bad()
            target.unlink()
            first['evidence_file'] = '1-baseline.json'

    def test_symlink_directory_not_followed(self):
        (self.root / 'dir').symlink_to(self.root, target_is_directory=True)
        self.data['observations'][0]['evidence_file'] = 'dir/1-baseline.json'
        self.assert_bad()

    def test_labels_symlink_rejected(self):
        alias = self.root / 'alias.csv'
        alias.symlink_to(self.labels)
        self.labels = alias
        self.assert_bad()

    def test_manifest_symlink_rejected(self):
        self.save()
        alias = self.root / 'alias.json'
        alias.symlink_to(self.path)
        with self.assertRaises((OSError, ValueError)):
            verify_manifest(alias, self.labels, self.pairs)

    def test_labels_outside_scope_rejected(self):
        with tempfile.TemporaryDirectory() as other:
            target = Path(other) / 'labels.csv'
            target.write_bytes(self.labels.read_bytes())
            self.labels = target
            self.assert_bad()

    def test_fifo_raw_rejected_without_blocking(self):
        item = self.data['observations'][0]
        target = self.root / item['evidence_file']
        target.unlink()
        os.mkfifo(target)
        self.assert_bad()

    def test_oversized_manifest_raw_labels(self):
        self.raw_bytes(b'x' * (records.MAX_RAW_BYTES + 1))
        self.assert_bad()
        self.save()
        self.path.write_bytes(b' ' * (records.MAX_MANIFEST_BYTES + 1))
        with self.assertRaises(ValueError):
            verify_manifest(self.path, self.labels, self.pairs)
        self.labels.write_bytes(b'x' * (records.MAX_LABEL_BYTES + 1))
        self.assert_bad()

    def test_total_byte_budget(self):
        with patch.object(records, 'MAX_TOTAL_BYTES', 100):
            self.assert_bad()

    def test_observation_count_budget(self):
        with patch.object(records, 'MAX_OBSERVATIONS', 2):
            self.assert_bad()

    def test_deep_raw_json(self):
        self.raw_bytes(b'[' * 1000 + b'0' + b']' * 1000)
        self.assert_bad()

    def test_deep_manifest_json(self):
        self.path.write_bytes(b'[' * 10000 + b'0' + b']' * 10000)
        with self.assertRaises(ValueError):
            verify_manifest(self.path, self.labels, self.pairs)

    def test_invalid_utf8(self):
        self.raw_bytes(b'\xff')
        self.assert_bad()

    def test_bad_timestamp_and_time_bounds(self):
        original = copy.deepcopy(self.data)
        for start, finish in (('2026-12-27T00:00:00Z', '2026-12-27T00:00:01Z'),
                              ('2026-12-29T10:00:01Z', '2026-12-29T10:00:00Z'),
                              ('2026-12-29T10:00:00Z', '2026-12-31T10:00:00Z'),
                              ('2028-12-29T10:00:00Z', '2028-12-29T10:00:01Z'),
                              ('2026-12-29T10:00:00+00:00', '2026-12-29T10:00:01Z'),
                              ('2026-02-30T10:00:00Z', '2026-12-29T10:00:01Z')):
            self.data = copy.deepcopy(original)
            self.data['observations'][0].update(started_at=start, finished_at=finish)
            self.assert_bad()

    def test_latency_exceeds_run_duration(self):
        item = self.data['observations'][0]
        item['finished_at'] = item['started_at']
        self.change_raw(lambda raw: raw.update(finished_at=item['finished_at']))
        self.assert_bad()

    def test_null_unanswered_latency(self):
        self.path, self.labels, self.pairs, self.data = synthetic_fixture(self.root, 31)
        self.assertEqual(62, self.verify()['observations'])
        self.change_raw(lambda raw: raw['metrics'].update(first_text_ms=0), 60)
        self.assert_bad()

    def test_valid_zero_answered_latency(self):
        self.labels.write_text(self.labels.read_text().replace(',210\n', ',0\n'))
        self.pairs = read_pairs(io.StringIO(self.labels.read_text()))
        self.data['labels_sha256'] = sha(self.labels.read_bytes())
        for index in range(len(self.data['observations'])):
            self.change_raw(lambda raw: (raw.update(labels_sha256=self.data['labels_sha256']),
                                         raw['metrics'].update(first_text_ms=0)), index)
        self.assertEqual('raw_metric_linkage_verified', self.verify()['status'])

    def test_maximum_year_does_not_overflow(self):
        self.data['registered_at'] = '9999-12-30T10:00:00Z'
        for index, item in enumerate(self.data['observations']):
            item.update(started_at='9999-12-31T10:00:00Z', finished_at='9999-12-31T10:00:01Z')
            self.change_raw(lambda raw: raw.update(registered_at=self.data['registered_at'],
                started_at='9999-12-31T10:00:00Z', finished_at='9999-12-31T10:00:01Z'), index)
        self.assertEqual('raw_metric_linkage_verified', self.verify()['status'])

    def test_oversized_labels_with_current_digest(self):
        self.labels.write_bytes(b'x' * (records.MAX_LABEL_BYTES + 1))
        self.data['labels_sha256'] = sha(self.labels.read_bytes())
        self.assert_bad()

    def test_directory_instead_of_raw_file(self):
        self.data['observations'][0]['evidence_file'] = 'raw-directory'
        (self.root / 'raw-directory').mkdir()
        self.assert_bad()

    def test_manifest_fifo_rejected_at_dispatch(self):
        fifo = self.root / 'manifest-fifo.json'
        os.mkfifo(fifo)
        with self.assertRaises((ValueError, OSError)):
            verify_manifest(fifo, self.labels, self.pairs)

    def test_invalid_labels_and_build_format(self):
        original = copy.deepcopy(self.data)
        for field, value in (('run_id', 'private text'), ('rater', 'x' * 81), ('task_sha256', 'bad'), ('pair', True)):
            self.data = copy.deepcopy(original)
            self.data['observations'][0][field] = value
            self.assert_bad()
        self.data = copy.deepcopy(original)
        self.data['builds']['baseline']['source_commit'] = 'bad'
        self.assert_bad()

    def test_wrong_raw_schema_and_boolean_manifest_schema(self):
        self.change_raw(lambda raw: raw.update(schema=True))
        self.assert_bad()
        self.data['schema'] = True
        self.assert_bad()

    def test_cli_valid_and_private_error(self):
        self.save()
        script = Path(records.__file__)
        command = [sys.executable, str(script), str(self.labels), '--manifest', str(self.path)]
        process = subprocess.run(command, capture_output=True, text=True, timeout=10)
        self.assertEqual(0, process.returncode, process.stderr)
        self.assertEqual('raw_metric_linkage_verified', json.loads(process.stdout)['status'])
        self.change_raw(lambda raw: raw.update(answer_text='SYNTHETIC-SENTINEL-NOT-TO-ECHO'))
        self.save()
        process = subprocess.run(command, capture_output=True, text=True, timeout=10)
        self.assertNotEqual(0, process.returncode)
        self.assertEqual('', process.stdout)
        self.assertNotIn('SYNTHETIC-SENTINEL', process.stderr)
        self.assertNotIn(str(self.root), process.stderr)
        self.assertNotIn('Traceback', process.stderr)

    def test_real_schema2_never_opens_review_gate_even_with_good_numbers(self):
        self.path, self.labels, self.pairs, self.data = synthetic_fixture(self.root, 40)
        # A fabricated real declaration is deliberately insufficient, even with coherent linkage.
        self.data['data_kind'] = 'real'
        for index in range(len(self.data['observations'])):
            self.change_raw(lambda raw: raw.update(data_kind='real'), index)
        evidence = self.verify()
        self.assertEqual('raw_metric_linkage_verified', evidence['status'])
        result = review(self.pairs, evidence)
        self.assertTrue(result['gates']['paired_coverage'])
        self.assertTrue(result['gates']['clear_answer_gain'])
        self.assertFalse(result['gates']['declared_conditions_and_raw_evidence'])
        self.assertEqual('collect_verified_conditions', result['recommendation'])
        self.assertFalse(result['changed_policy'])
        process = subprocess.run([sys.executable, str(Path(records.__file__).with_name('review_project_trials.py')),
                                  str(self.labels), '--manifest', str(self.path)],
                                 capture_output=True, text=True, timeout=10)
        self.assertEqual(0, process.returncode, process.stderr)
        result = json.loads(process.stdout)
        self.assertEqual('raw_metric_linkage_verified', result['evidence']['status'])
        self.assertEqual('collect_verified_conditions', result['recommendation'])
        self.assertFalse(result['gates']['declared_conditions_and_raw_evidence'])
        self.assertFalse(result['changed_policy'])


if __name__ == '__main__':
    unittest.main()
