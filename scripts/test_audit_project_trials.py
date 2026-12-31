"""Synthetic-only tests, including a deliberately untrusted 'real' declaration."""
import json
import shutil
import subprocess
import sys
import tempfile
import unittest
from datetime import datetime, timezone, timedelta
from pathlib import Path
from unittest.mock import patch

import audit_project_trials as a
import collect_project_trials as c
from test_collect_project_trials import example


class Audit(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.base = Path(temp.name)
        self.book = self.base / 'study'
        self.out = self.base / 'study-export'
        self.apk = self.base / 'fixture.bin'
        self.apk.write_bytes(b'not an APK; synthetic fixture only')
        self.digest = c.sha(self.apk.read_bytes())
        self.commit = 'a' * 40

    def make(self, kind='synthetic', n=3):
        spec = example(n)
        spec['data_kind'] = kind
        spec['build']['apk_sha256'] = self.digest
        t = datetime(2025, 1, 1, tzinfo=timezone.utc)
        with patch.object(c, 'now', side_effect=lambda: t):
            self.pin = c.register(self.book, spec, kind == 'real')['plan_sha256']
            for pair, arm, task in c.schedule(spec['tasks']):
                c.step(self.book, self.pin, 'start')
                t += timedelta(seconds=1)
                data = f'0,0,1,{int(arm == "baseline")},1,1,200'
                if pair == 3 and arm == 'feedback' and n == 3:
                    data = '0,0,0,0,1,0,'
                if task['ambiguous']:
                    data = '1,1,0,0,0,0,'
                c.step(self.book, self.pin, 'record', f'{pair},{arm},{data}')
        return c.export(self.book, self.pin)

    def audit(self, **args):
        params = dict(root=self.book, dest=self.out, pin=self.pin, commit=self.commit,
                      apk_sha256=self.digest)
        params.update(args)
        result = a.audit(**params)
        for key in ('approved', 'evidence_ok', 'authenticity_verified', 'policy_changed'):
            self.assertIs(result[key], False)
        return result

    def reject(self, stage, **args):
        result = self.audit(**args)
        self.assertEqual(result['status'], 'inconsistent_or_incomplete')
        self.assertEqual(result['stage'], stage)
        self.assertNotIn('metrics', result)
        return result

    def test_phase_counts_retain_unanswered(self):
        report = self.make()
        result = self.audit(apk_sha256=None, apk=self.apk)
        self.assertEqual(result['status'], 'locally_consistent_only')
        self.assertEqual(result['metrics'], report['metrics'])
        self.assertEqual(result['first']['pairs'], 2)
        last = result['last']['feedback']
        self.assertEqual(last['unanswered_without_question'], 1)
        self.assertEqual(last['recall_hit']['n'], 1)
        self.assertIsNone(last['correction']['pct'])
        self.assertIsNone(last['paired_first_text_ms']['p95'])

    def test_declared_real_with_ideal_metrics_stays_closed(self):
        report = self.make('real', 40)
        self.assertTrue(report['gates']['paired_coverage'])
        self.assertTrue(report['gates']['clear_answer_gain'])
        self.assertEqual(report['recommendation'], 'collect_verified_conditions')
        self.assertEqual(self.audit()['status'], 'locally_consistent_only')

    def test_external_references_required_and_matched(self):
        self.make(n=1)
        self.assertIsNone(self.audit()['last'])
        self.reject('pinned_plan', pin='0'*64)
        self.reject('build', commit='e'*40)
        self.reject('build', apk_sha256='e'*64)
        self.reject('external_inputs', apk_sha256=None)
        self.reject('external_inputs', apk=self.apk)
        self.apk.write_bytes(b'other build')
        self.reject('build', apk=self.apk, apk_sha256=None)
        path = self.book / 'plan.json'
        path.write_bytes(path.read_bytes() + b' ')
        self.reject('pinned_plan')

    def test_incomplete_and_extra_are_counted_not_dropped(self):
        self.make()
        (self.book/'0002-start.json').unlink()
        (self.book/'0005-row.json').unlink()
        (self.book/'private-name').touch()
        counts = self.reject('notebook_inventory')['notebook_slots']
        self.assertEqual(counts, dict(expected_runs=6, missing_starts=1, missing_rows=1, unexpected=1))

    def test_rehashed_ticket_overlap_reuse_wrong_arm_and_wrong_pin(self):
        self.make()
        first = json.loads((self.book/'0000-start.json').read_bytes())
        start = self.book/'0001-start.json'
        row = self.book/'0001-row.json'
        ticket = json.loads(start.read_bytes())
        receipt = json.loads(row.read_bytes())
        for k in ('started_at', 'run_id', 'arm', 'plan_sha256'):
            with self.subTest(k=k):
                bad = first[k] if k != 'plan_sha256' else '9'*64
                start.write_bytes(c.encode({**ticket, k: bad}))
                row.write_bytes(c.encode(dict(receipt, ticket_sha256=c.sha(start.read_bytes()))))
                self.reject('ticket_row_chain')

    def test_invalid_receipt_and_impossible_latency(self):
        self.make()
        row = self.book/'0000-row.json'
        receipt = json.loads(row.read_bytes())
        for change in [dict(ticket_sha256='9'*64), dict(row='1,baseline,1,0,1,1,1,1,200'),
                       dict(row='1,baseline,0,0,1,1,1,1,1001')]:
            row.write_bytes(c.encode(dict(receipt, **change)))
            self.reject('ticket_row_chain')

    def test_self_consistent_alternate_export_is_not_the_original(self):
        self.make()
        other = self.base/'other'
        shutil.copytree(self.book, other)
        receipt = other/'0000-row.json'
        receipt.write_bytes(receipt.read_bytes().replace(b',200"', b',201"'))
        c.export(other, self.pin)  # including valid schema-2 labels, raw hashes and report
        self.reject('labels', dest=self.base/'other-export')
        shutil.copyfile(self.book/'0000-row.json', receipt)
        ticket = other/'0000-start.json'
        ticket.write_bytes(c.encode(dict(json.loads(ticket.read_bytes()), run_id='0'*32)))
        receipt.write_bytes(c.encode(dict(json.loads(receipt.read_bytes()), ticket_sha256=c.sha(ticket.read_bytes()))))
        self.reject('raw', root=other)  # same CSV but wrong run identity

    def test_manifest_order_report_gate_and_raw_inventory(self):
        self.make()
        for name, stage in [('manifest.json','manifest'), ('report.json','report')]:
            path = self.out/name
            original = path.read_bytes()
            obj = json.loads(original)
            if stage == 'manifest':
                obj['observations'].reverse()
            else:
                obj['changed_policy'] = True
            path.write_bytes(c.encode(obj))
            self.reject(stage)
            path.write_bytes(original)
        (self.out/'raw/0000.json').rename(self.out/'raw/unknown')
        self.assertEqual(self.reject('export_inventory')['raw_slots'], dict(missing=1, unexpected=1))

    def test_symlink_export_and_duplicate_key(self):
        self.make()
        path = self.out/'labels.csv'
        copy = self.base/'copy'
        path.rename(copy)
        path.symlink_to(copy)
        self.reject('labels')
        row = self.book/'0000-row.json'
        row.write_bytes(b'{"row":"private",' + row.read_bytes()[1:])
        self.reject('ticket_row_chain')

    def test_cli_does_not_echo_paths_hashes_rows_or_error_details(self):
        self.make(n=1)
        cmd = [sys.executable, '-B', a.__file__, self.book, self.out, '--plan', self.pin,
               '--apk', self.apk, '--source-commit', self.commit]
        for code in (0, 1, 2):
            if code == 1:
                (self.book/'0000-row.json').write_text('private-example')
            if code == 2:
                cmd.append('--private-example')
            proc = subprocess.run(cmd, capture_output=True, text=True)
            self.assertEqual(proc.returncode, code, proc.stderr)
            for value in (str(self.base), 'private-example', self.pin, self.digest, '1,baseline,'):
                self.assertNotIn(value, proc.stdout + proc.stderr)
            if code != 2:
                self.assertFalse(json.loads(proc.stdout)['approved'])


if __name__ == '__main__':
    unittest.main()
