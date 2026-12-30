"""Local synthetic notebook trials only; no project, provider or device access."""
import copy
import json
import stat
import subprocess
import sys
import tempfile
import unittest
from datetime import datetime, timedelta, timezone
from pathlib import Path
from unittest.mock import patch

import collect_project_trials as c


def example(count=2):
    return dict(data_kind='synthetic', rater='r1',
                build=dict(source_commit='a'*40, apk_sha256='b'*64),
                conditions=dict(provider='p1', device='d1', model='m1', prompt_sha256='1'*64,
                                sampling_sha256='2'*64, tools_sha256='3'*64),
                outcome_definition_sha256='4'*64,
                tasks=[dict(task_sha256=c.sha(f'fictional-{i}'.encode()), ambiguous=int(i >= 30),
                            has_target=int(i < 30)) for i in range(count)])


class Notebook(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)/'study'
        self.dest = Path(tmp.name)/'study-export'
        self.t = datetime(2026, 8, 1, tzinfo=timezone.utc)
        self.timer = patch.object(c, 'now', side_effect=lambda: self.t)
        self.timer.start()
        self.addCleanup(self.timer.stop)

    def reg(self, n=2):
        self.h = c.register(self.root, example(n))['plan_sha256']

    def action(self, cmd, row=None):
        return c.step(self.root, self.h, cmd, row)

    def finish(self, n):
        for i in range(1, n+1):
            for arm in (('baseline','feedback') if i % 2 else ('feedback','baseline')):
                status = self.action('start')
                self.assertEqual((i, arm, 'record'), (status['pair'], status['arm'], status['next']))
                self.t += timedelta(seconds=2)
                data = '1,1,0,0,0,0,' if i > 30 else f'0,0,1,{int(arm=="baseline")},1,1,240'
                self.action('record', f'{i},{arm},{data}')
        self.assertEqual(self.action('status'), {'complete':True, 'rows':2*n})

    def test_valid_export_uses_exact_rows_and_alternates(self):
        self.reg(); self.finish(2)
        report=c.export(self.root,self.h)
        lines=(self.dest/'labels.csv').read_text().splitlines()
        self.assertEqual(lines, [c.COLUMNS.strip(),'1,baseline,0,0,1,1,1,1,240','1,feedback,0,0,1,0,1,1,240',
                                 '2,feedback,0,0,1,0,1,1,240','2,baseline,0,0,1,1,1,1,240'])
        self.assertEqual(report['evidence']['observations'],4)
        self.assertEqual(report['metrics']['baseline']['paired_first_text_ms']['p95'],240)
        self.assertEqual(report['metrics']['feedback']['correction']['count'],0)
        self.assertEqual(report['recommendation'],'collect_more_pairs')
        self.assertTrue(report['collection']['raw_derived_from_rows'])
        self.assertFalse(report['collection']['authenticity_verified'])
        for p in (self.root,self.dest):
            self.assertFalse(stat.S_IMODE(p.stat().st_mode) & 0o077)
            for f in p.rglob('*'):
                self.assertFalse(stat.S_IMODE(f.stat().st_mode) & 0o077)

    def test_even_40_ideal_synthetic_pairs_do_not_open_gate(self):
        self.reg(40);self.finish(40)
        report=c.export(self.root,self.h)
        self.assertEqual(report['recommendation'],'collect_verified_conditions')
        self.assertTrue(report['gates']['paired_coverage'])
        self.assertFalse(report['changed_policy'])
        self.assertFalse(report['gates']['declared_conditions_and_raw_evidence'])
        self.assertIsNone(json.loads((self.dest/'raw/0060.json').read_text())['metrics']['first_text_ms'])

    def test_identical_run_or_duplicate_export_never_replaces(self):
        self.reg(1)
        with self.assertRaises(FileExistsError): c.register(self.root,example(1))
        self.finish(1)
        with self.assertRaises(ValueError): self.action('start')
        c.export(self.root,self.h)
        with self.assertRaises(FileExistsError): c.export(self.root,self.h)

    def test_real_needs_explicit_manual_declaration_and_never_attests(self):
        plan=example(1);plan['data_kind']='real'
        with self.assertRaises(ValueError): c.register(self.root,plan)
        result=c.register(self.root,plan,True)
        self.assertFalse(result['authenticity_verified'])
        self.h=result['plan_sha256'];self.finish(1)
        self.assertFalse(c.export(self.root,self.h)['gates']['declared_conditions_and_raw_evidence'])

    def test_no_free_text_in_spec(self):
        for f in ('project','prompt','assistant','device_name'):
            spec=example();spec[f]='forbidden'
            with self.assertRaises(ValueError): c.register(self.root,spec)
        for key in ['device','provider','model']:
            spec=example();spec['conditions'][key]='not-a-code'
            with self.assertRaises(ValueError): c.register(self.root,spec)
        self.assertFalse(self.root.exists())

    def test_registration_limits_unique_tasks_and_binary_truth(self):
        for bad in ([],example(c.MAX_PAIRS+1)['tasks'],example(1)['tasks']*2):
            spec=example();spec['tasks']=bad
            with self.assertRaises(ValueError): c.validate(spec)
        for value in (2,False,1.0,'0'):
            spec=example();spec['tasks'][1]['ambiguous']=value
            with self.assertRaises(ValueError): c.validate(spec)
        c.validate(example(c.MAX_PAIRS))

    def test_ignored_extra_files_and_unpaired_observations_are_refused(self):
        self.reg()
        with self.assertRaises(ValueError): c.export(self.root,self.h)
        self.assertFalse(self.dest.exists())
        (self.root/'stray').touch()
        with self.assertRaises(ValueError): self.action('status')

    def test_symlink_events_refused(self):
        self.reg()
        (self.root/'0000-start.json').symlink_to(self.root/'plan.json')
        with self.assertRaises(OSError): self.action('status')

    def test_duplicate_start_or_end_without_start(self):
        self.reg()
        with self.assertRaises(ValueError): self.action('record','1,baseline,0,0,1,0,1,1,0')
        self.action('start')
        with self.assertRaises(ValueError): self.action('start')
        with self.assertRaises(BlockingIOError):
            with c.locked(self.root): self.action('start')

    def test_incorrect_rows_are_not_saved(self):
        self.reg(); self.action('start'); self.t+=timedelta(seconds=2)
        for row in ['1,feedback,0,0,1,0,1,1,1','2,baseline,0,0,1,0,1,1,1',
                    '1,baseline,1,0,1,0,1,1,1','1,baseline,0,0,1,0,0,0,1',
                    '1,baseline,0,1,1,0,1,1,1','1,baseline,0,0,0,1,1,1,',
                    '1,baseline,0,1,0,0,1,1,1','1,baseline,0,0,1,0,1,1,',
                    '1,baseline,0,0,1,0,1,1,2001','1,baseline,0,0,1,0,1,1,0,leak',
                    '1,baseline,0,0,1,0,1,1,0\nleak','', 'x'*3000]:
            with self.assertRaises(ValueError): self.action('record',row)
        self.assertEqual(len(list(self.root.iterdir())),2)
        self.action('record','1,baseline,0,0,1,0,1,1,1234')
        self.assertEqual(self.action('status')['next'],'start')

    def test_wrong_or_edited_plan(self):
        self.reg()
        with self.assertRaises(ValueError): c.step(self.root,'f'*64,'status')
        f=self.root/'plan.json';f.write_bytes(f.read_bytes()+b' ')
        with self.assertRaises(ValueError): self.action('start')

    def test_changed_ticket_and_duplicate_runs(self):
        self.reg(1);self.finish(1)
        t0=self.root/'0000-start.json';t1=self.root/'0001-start.json'
        altered=json.loads(t1.read_text());altered['run_id']=json.loads(t0.read_text())['run_id']
        t1.write_bytes(c.encode(altered))
        with self.assertRaises(ValueError): c.export(self.root,self.h)
        self.assertFalse(self.dest.exists())

    def test_clock_limits(self):
        self.reg();self.t-=timedelta(seconds=1)
        with self.assertRaises(ValueError): self.action('start')
        self.t+=timedelta(seconds=1);self.action('start');self.t+=timedelta(days=2)
        with self.assertRaises(ValueError): self.action('record','1,baseline,0,1,0,0,1,1,')

    def test_cli_end_to_end_and_no_input_echo(self):
        file=self.root.parent/'input.json';file.write_bytes(c.encode(example(1)))
        def run(*args, text=''):
            return subprocess.run([sys.executable,'-B',c.__file__,args[0],self.root,*args[1:]],
                                  input=text, text=True, capture_output=True, timeout=10)
        pin=['--plan',json.loads(run('register',file).stdout)['plan_sha256']]
        for arm in ('baseline','feedback'):
            self.assertEqual(run('start',*pin).returncode,0)
            wrong=run('record',*pin,text=f'1,{arm},0,0,1,0,1,0,0\nDUMMY_PRIVATE_HINT')
            self.assertNotEqual(wrong.returncode,0)
            self.assertNotIn('DUMMY_PRIVATE_HINT',wrong.stdout+wrong.stderr)
            self.assertEqual(run('record',*pin,text=f'1,{arm},0,0,1,0,1,0,0\n').returncode,0)
        self.assertEqual(json.loads(run('export',*pin).stdout)['metrics']['pairs'],1)


if __name__=='__main__':
    unittest.main()
