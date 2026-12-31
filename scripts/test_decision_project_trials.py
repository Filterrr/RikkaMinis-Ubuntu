"""Offline first-decision receipts, denominator safety and strict nine-column isolation."""
import copy
import json
import subprocess
import sys
import tempfile
import unittest
from datetime import datetime, timedelta, timezone
from pathlib import Path
from unittest.mock import patch

import collect_project_trials as book
import decision_project_trials as decision
from test_collect_project_trials import example


class Decisions(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name) / 'book'
        self.clock = datetime(2026, 1, 1, tzinfo=timezone.utc)
        p = patch.object(book, 'now', side_effect=lambda: self.clock)
        p.start()
        self.addCleanup(p.stop)

    def register(self, truth=((0, 1),)):
        self.spec = example(len(truth))
        for t, (a, h) in zip(self.spec['tasks'], truth):
            t.update(ambiguous=a, has_target=h)
        self.pin = book.register(self.root, self.spec, decisions=True)['plan_sha256']

    def action(self, action, row=None):
        return book.step(self.root, self.pin, action, row, decisions=True)

    def fill(self, *rows):
        for row in rows:
            self.action('start')
            self.clock += timedelta(seconds=1)
            self.action('record', row)

    def report(self, **overrides):
        return decision.report(self.root, self.pin, **dict(self.spec['build'], **overrides))

    def test_local_only_no_exposure_no_clock_both_clear_and_ambiguous(self):
        self.register([(0, 1), (1, 0)])
        self.fill('1,baseline,0,1,0,0,1,,,local', '1,feedback,0,1,0,0,1,,,local',
                  '2,feedback,1,1,0,0,0,,,local', '2,baseline,1,1,0,0,0,,,local')
        report = self.report()
        self.assertFalse(report['approved'] or report['policy_changed'] or report['evidence_ok'])
        m = report['metrics']
        self.assertEqual(m['routes']['local_local'], 2)
        for arm in book.ARMS:
            self.assertEqual(m[arm]['false_clarification']['pct'], 100)
            self.assertEqual(m[arm]['ambiguity_caught']['pct'], 100)
            self.assertEqual(m[arm]['local_questions'], 2)
            for k in ('correction', 'recall_hit', 'exposed_recall', 'paired_correction'):
                self.assertEqual(m[arm][k], dict(count=0, n=0, pct=None))
            self.assertEqual(m[arm]['paired_first_text_ms'], dict(n=0, p50=None, p95=None))
        self.assertIsNone(m['feedback_minus_baseline']['recall_hit_pp'])

    def test_mixed_routes_coverage_corrections_and_matched_opportunities(self):
        self.register([(0, 1), (0, 1), (1, 1), (0, 0)])
        self.fill('1,baseline,0,1,0,0,1,,,local', '1,feedback,0,0,1,1,1,1,1000,request',
                  '2,feedback,0,0,1,0,1,1,30,request', '2,baseline,0,0,1,1,1,0,0,request',
                  '3,baseline,1,1,0,0,1,1,,request', '3,feedback,1,1,0,0,1,,,local',
                  '4,feedback,0,0,0,0,0,0,,request', '4,baseline,0,0,1,1,0,0,780,request')
        r = self.report()
        m = r['metrics']
        self.assertEqual(m['opportunities'], dict(targeted=3, paired_recall=1, target_pairs_excluded=2,
                                                  paired_latency=1, excluded_latency=3))
        self.assertEqual(m['baseline']['exposed_recall'], dict(count=1, n=2, pct=50))
        self.assertEqual(m['feedback']['recall_hit'], dict(count=1, n=1, pct=100))
        self.assertEqual(m['baseline']['recall_hit']['count'], 0)
        self.assertEqual(m['feedback']['paired_first_text_ms'], dict(n=1, p50=30, p95=30))
        self.assertEqual(m['baseline']['paired_first_text_ms']['p95'], 0)
        self.assertEqual(m['feedback']['correction']['pct'], 50)
        self.assertEqual(m['feedback']['paired_correction']['pct'], 0)
        self.assertEqual(m['baseline']['local_on_clear'], 1)
        self.assertEqual(m['feedback']['unanswered_without_question'], 1)
        self.assertEqual(m['matched_changes']['recall_hit']['gained'], 1)
        self.assertEqual(r['phases']['first']['pairs'], 2)
        self.assertEqual(r['order']['feedback_first']['opportunities']['paired_latency'], 1)
        self.assertEqual(r['order']['baseline_first']['opportunities']['paired_latency'], 0)

    def test_do_not_relax_old_receipts_or_mislabel_new_as_schema2(self):
        self.register()
        with self.assertRaises(ValueError): book.step(self.root, self.pin, 'start')
        self.action('start')
        with self.assertRaises(ValueError): self.action('record', '1,baseline,0,0,1,0,1,1,0')
        self.action('record', '1,baseline,0,1,0,0,1,,,local')
        self.fill('1,feedback,0,1,0,0,1,0,,request')
        with self.assertRaises(ValueError): book.export(self.root, self.pin)
        self.assertFalse(self.root.with_name('book-export').exists())
        old = self.root.with_name('old')
        old_pin = book.register(old, self.spec)['plan_sha256']
        with self.assertRaises(ValueError): book.step(old, old_pin, 'start', decisions=True)
        self.assertNotIn('metrics', decision.report(old, old_pin, **self.spec['build']))
        self.assertIsNone(self.report()['phases']['last'])

    def test_forbidden_rows_fail_before_any_write(self):
        self.register()
        self.action('start')
        for invalid in ('0,1,0,0,1,0,,local', '0,1,0,0,1,1,,local', '0,1,0,0,1,,1,local',
                        '0,0,0,0,1,,,local', '0,1,1,1,1,,,local', '0,1,0,0,1,,,request',
                        '0,1,0,0,1,,,device', '1,1,0,0,1,,,local', '0,1,0,0,0,,,local',
                        '0,0,1,0,1,0,0,request,secret', '0,1,0,0,1,,,local\n', '0,0,1,0,1,1,1,request'):
            with self.assertRaises(ValueError): self.action('record', '1,baseline,' + invalid)
        for other in ('1,feedback,0,1,0,0,1,,,local', '2,baseline,0,1,0,0,1,,,local'):
            with self.assertRaises(ValueError): self.action('record', other)
        self.assertEqual(len(list(self.root.iterdir())), 2)

    def test_pending_missing_extra_wrong_build_and_wrong_ticket_fail_closed(self):
        self.register()
        self.fill('1,baseline,0,1,0,0,1,,,local')
        self.assertNotIn('metrics', self.report())
        self.fill('1,feedback,0,0,1,0,1,1,15,request')
        for param in [dict(source_commit='b'*40), dict(apk_sha256='c'*64)]:
            self.assertNotIn('metrics', self.report(**param))
        self.assertNotIn('metrics', decision.report(self.root, 'c'*64, **self.spec['build']))
        stray = self.root / 'unexpected'
        stray.touch()
        self.assertNotIn('metrics', self.report())
        stray.unlink()
        receipt = self.root/'0001-row.json'
        raw = json.loads(receipt.read_text())
        raw['ticket_sha256'] = 'c'*64
        receipt.write_bytes(book.encode(raw))
        self.assertNotIn('metrics', self.report())

    def test_fake_real_needs_ack_and_never_implies_trust(self):
        spec = copy.deepcopy(example(1))
        spec['data_kind'] = 'real'
        with self.assertRaises(ValueError): book.register(self.root, spec, decisions=True)
        self.spec = spec
        self.pin = book.register(self.root, spec, True, decisions=True)['plan_sha256']
        self.fill('1,baseline,0,1,0,0,1,,,local', '1,feedback,0,1,0,0,1,,,local')
        result = self.report()
        self.assertEqual(result['declared_kind'], 'real')
        self.assertFalse(result['approved'] or result['evidence_ok'] or result['authenticity_verified'])
        self.assertEqual(result['recommendation'], 'collect_more_pairs')

    def test_cli_receipts_and_redacted_failures(self):
        script = Path(decision.__file__)
        spec = self.root.with_name('spec.json')
        spec.write_bytes(book.encode(example(1)))
        def call(action, *args, row=None):
            return subprocess.run([sys.executable, '-B', str(script), action, str(self.root), *args],
                                  text=True, capture_output=True, input=row)
        pin = json.loads(call('register', str(spec)).stdout)['plan_sha256']
        for arm in book.ARMS:
            self.assertEqual(json.loads(call('start', '--plan', pin).stdout)['arm'], arm)
            fail = call('record', '--plan', pin, row='PRIVATE\n')
            self.assertNotEqual(fail.returncode, 0)
            self.assertNotIn('PRIVATE', fail.stdout + fail.stderr)
            self.assertEqual(call('record', '--plan', pin, row=f'1,{arm},0,1,0,0,1,,,local\n').returncode, 0)
        result = call('report', '--plan', pin, '--source-commit', 'a'*40, '--apk-sha256', 'b'*64)
        self.assertEqual(json.loads(result.stdout)['metrics']['routes']['local_local'], 1)
        self.assertEqual(result.returncode, 0)


if __name__ == '__main__':
    unittest.main()
