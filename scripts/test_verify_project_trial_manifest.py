import copy
import hashlib
import io
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from compare_project_trials import FIELDS, read_pairs
from review_project_trials import review
from verify_project_trial_manifest import verify_manifest


def sha(data):
    return hashlib.sha256(data).hexdigest()


class TrialManifestTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.labels = self.root / 'labels.csv'
        self.labels.write_text(','.join(FIELDS) + '\n1,baseline,0,0,1,1,1,0,240\n1,feedback,0,0,1,0,1,1,260\n')
        self.pairs = read_pairs(io.StringIO(self.labels.read_text()))
        self.path = self.root / 'manifest.json'
        conditions = dict(provider='provider-A', model='model-A', device='device-A',
                          prompt_sha256='a' * 64, sampling_sha256='b' * 64, tools_sha256='c' * 64)
        observations = []
        for arm in ('baseline', 'feedback'):
            content = ('synthetic observation ' + arm).encode()
            filename = arm + '.json'
            (self.root / filename).write_bytes(content)
            observations.append(dict(pair=1, arm=arm, task_sha256='d' * 64,
                started_at='2026-12-29T10:00:00Z', conditions=copy.deepcopy(conditions),
                rater='rater-A', evidence_file=filename, evidence_sha256=sha(content)))
        self.data = dict(schema=1, study_id='study-A', data_kind='synthetic',
            registered_at='2026-12-28T10:00:00Z', labels_sha256=sha(self.labels.read_bytes()),
            outcome_definition_sha256='e' * 64,
            builds={arm: dict(source_commit='f' * 40, apk_sha256='1' * 64) for arm in ('baseline', 'feedback')},
            observations=observations)

    def verify(self, data=None):
        self.path.write_text(json.dumps(data if data is not None else self.data))
        return verify_manifest(self.path, self.labels, self.pairs)

    def test_valid_local_manifest_binds_conditions_without_claiming_truth(self):
        result = self.verify()
        self.assertEqual('inventory_only', result['status'])
        self.assertFalse(result['metric_binding_verified'])
        self.assertEqual(2, result['observations'])
        self.assertEqual('synthetic', result['data_kind'])
        self.assertFalse(result['policy_changed'])
        self.assertIn('do not verify answer correctness', result['limitations'])

    def test_different_model_device_or_prompt_is_not_a_matched_pair(self):
        for field in ('provider', 'model', 'device', 'prompt_sha256', 'sampling_sha256', 'tools_sha256'):
            data = copy.deepcopy(self.data)
            data['observations'][1]['conditions'][field] = '2' * 64 if field.endswith('sha256') else 'different'
            with self.assertRaisesRegex(ValueError, 'conditions differ'):
                self.verify(data)

    def test_different_tasks_are_not_pairs(self):
        self.data['observations'][1]['task_sha256'] = '2' * 64
        with self.assertRaisesRegex(ValueError, 'task digest mismatch'):
            self.verify()

    def test_labels_and_raw_observations_must_match_their_digests(self):
        self.labels.write_text(self.labels.read_text() + '\n')
        with self.assertRaisesRegex(ValueError, 'label file digest'):
            self.verify()
        self.data['labels_sha256'] = sha(self.labels.read_bytes())
        (self.root / 'baseline.json').write_text('changed')
        with self.assertRaisesRegex(ValueError, 'raw evidence digest'):
            self.verify()

    def test_duplicate_missing_or_reused_observations_rejected(self):
        for mutation in ('duplicate', 'missing', 'reuse'):
            data = copy.deepcopy(self.data)
            if mutation == 'duplicate': data['observations'][1] = copy.deepcopy(data['observations'][0])
            elif mutation == 'missing': data['observations'].pop()
            else:
                for field in ('evidence_file', 'evidence_sha256'):
                    data['observations'][1][field] = data['observations'][0][field]
            with self.assertRaises(ValueError): self.verify(data)

    def test_path_traversal_absolute_and_symlink_escape_rejected(self):
        for path in ('../outside.json', '/tmp/outside.json', 'x/../../outside.json'):
            data = copy.deepcopy(self.data)
            data['observations'][0]['evidence_file'] = path
            with self.assertRaises(ValueError): self.verify(data)
        with tempfile.TemporaryDirectory() as other:
            target = Path(other) / 'outside.json'
            target.write_bytes(b'outside')
            (self.root / 'escape.json').symlink_to(target)
            self.data['observations'][0].update(evidence_file='escape.json', evidence_sha256=sha(b'outside'))
            with self.assertRaisesRegex(ValueError, 'escaped evidence'): self.verify()

    def test_registration_timestamps_are_declared_not_fabricated_as_attestation(self):
        self.data['registered_at'] = '2026-12-30T10:00:00Z'
        with self.assertRaisesRegex(ValueError, 'predates'): self.verify()
        self.data['registered_at'] = 'not a date'
        with self.assertRaises(ValueError): self.verify()

    def test_extra_keys_duplicate_json_and_oversize_fail_closed(self):
        self.path.write_text('{"schema":1,"schema":1}')
        with self.assertRaisesRegex(ValueError, 'duplicate'): verify_manifest(self.path, self.labels, self.pairs)
        self.data['extra'] = 'untrusted'
        with self.assertRaisesRegex(ValueError, 'fields'): self.verify()
        del self.data['extra']
        (self.root / 'baseline.json').write_bytes(b'x' * (2 * 1024 * 1024 + 1))
        with self.assertRaisesRegex(ValueError, 'exceeds bound'): self.verify()

    def test_no_manifest_or_synthetic_evidence_never_validates_real_improvement(self):
        result = review(self.pairs, self.verify())
        self.assertFalse(result['gates']['declared_conditions_and_raw_evidence'])
        self.assertFalse(result['changed_policy'])
        self.assertFalse(review(self.pairs)['gates']['declared_conditions_and_raw_evidence'])

    def test_eighty_empty_or_contradictory_raw_files_cannot_recommend_trial(self):
        rows = [','.join(FIELDS)]
        for pair in range(1, 41):
            for arm in ('baseline', 'feedback'):
                if pair > 30:
                    rows.append(f'{pair},{arm},1,1,0,0,0,0,')
                else:
                    corrected = int(pair <= 10 and arm == 'baseline')
                    rows.append(f'{pair},{arm},0,0,1,{corrected},1,1,210')
        self.labels.write_text('\n'.join(rows) + '\n')
        command = [sys.executable, str(Path(__file__).with_name('review_project_trials.py')),
                   str(self.labels), '--manifest', str(self.path)]
        for mode in ('empty', 'contradictory', 'wrong_ids', 'repeated_bytes'):
            with self.subTest(mode=mode):
                data = copy.deepcopy(self.data)
                data.update(data_kind='real', labels_sha256=sha(self.labels.read_bytes()), observations=[])
                for pair in range(1, 41):
                    for index, arm in enumerate(('baseline', 'feedback')):
                        item = copy.deepcopy(self.data['observations'][index])
                        filename = f'{pair}-{arm}.json'
                        if mode == 'empty':
                            raw = b''
                        elif mode == 'repeated_bytes':
                            raw = b'{"pair":1,"arm":"baseline","first_text_ms":999999}'
                        else:
                            raw = json.dumps(dict(pair=pair + 900 if mode == 'wrong_ids' else pair,
                                arm='other-arm' if mode == 'wrong_ids' else arm,
                                model='wrong-model-' + arm, device='wrong-device', prompt_sha256='0' * 64,
                                task_sha256='0' * 64, apk_sha256='0' * 64,
                                answered=0, hit=0, first_text_ms=None)).encode()
                        (self.root / filename).write_bytes(raw)
                        item.update(pair=pair, evidence_file=filename, evidence_sha256=sha(raw))
                        data['observations'].append(item)
                self.path.write_text(json.dumps(data))
                process = subprocess.run(command, capture_output=True, text=True)
                self.assertEqual(0, process.returncode, process.stderr)
                result = json.loads(process.stdout)
                self.assertEqual('inventory_only', result['evidence']['status'])
                self.assertFalse(result['evidence']['metric_binding_verified'])
                self.assertFalse(result['gates']['declared_conditions_and_raw_evidence'])
                self.assertEqual('collect_verified_conditions', result['recommendation'])
                self.assertFalse(result['changed_policy'])

    def test_cli_uses_manifest_validation_not_just_descriptive_metadata(self):
        self.verify()
        command = [sys.executable, str(Path(__file__).with_name('review_project_trials.py')),
                   str(self.labels), '--manifest', str(self.path)]
        process = subprocess.run(command, capture_output=True, text=True)
        self.assertEqual(0, process.returncode, process.stderr)
        result = json.loads(process.stdout)
        self.assertEqual('synthetic', result['evidence']['data_kind'])
        self.data['observations'][1]['conditions']['model'] = 'other-model'
        self.path.write_text(json.dumps(self.data))
        process = subprocess.run(command, capture_output=True, text=True)
        self.assertNotEqual(0, process.returncode)
        self.assertEqual('', process.stdout)


if __name__ == '__main__':
    unittest.main()
