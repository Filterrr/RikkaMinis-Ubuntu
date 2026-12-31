#!/usr/bin/env python3
"""Reproduce two synthetic ProjectTrial contracts through the real notebook and audit.

No real input option. Accept only the output of the bundled Kotlin fixtures, never operator data.
"""
import argparse
import csv
import json
import re
import subprocess
from datetime import datetime, timedelta, timezone
from pathlib import Path
from unittest.mock import patch

import audit_project_trials as audit
import collect_project_trials as book
import decision_project_trials as decision
from verify_project_trial_manifest import require
from verify_project_trial_records import sha

HERE = Path(__file__).resolve().parent / 'trial-replay'
# independent of the JVM emitter. Number, expected ambiguity, planted marker, both arm events.
DECISIONS = [(1, 1, 'L', 'L'), (0, 1, 'L', 'C'), (1, 1, 'Q', 'L'), (0, 1, 'A', 'A'),
             (0, 1, 'C', 'A'), (1, 0, 'F', 'Q'), (0, 1, 'A', 'F'), (0, 0, 'L', 'L')]


def contract(first):
    expected = json.loads((HERE / 'expected.json').read_bytes())
    if first:
        tasks = [dict(pair=str(i), ambiguous=str(a), target='RX91' if t else '-', baseline=b, feedback=f)
                 for i, (a, t, b, f) in enumerate(DECISIONS, 1)]
    else:
        table = HERE / 'tasks.tsv'
        require(sha(table.read_bytes()) == expected['tasks_sha256'], 'fixture plan changed')
        with table.open(encoding='utf8', newline='') as source:
            tasks = list(csv.DictReader(source, delimiter='\t'))
        require(len(tasks) == 40 and [int(t['pair']) for t in tasks] == list(range(1, 41)), 'task list')
    # Synthetic placeholder codes are not a local APK, source commit, device or real provider.
    spec = dict(data_kind='synthetic', rater='r0', build=dict(source_commit='0'*40, apk_sha256='0'*64),
                conditions=dict(provider='p0', model='m0', device='d0', prompt_sha256='0'*64,
                                sampling_sha256='0'*64, tools_sha256='0'*64),
                outcome_definition_sha256=sha(book.encode(DECISIONS if first else expected)),
                tasks=[dict(task_sha256=sha(book.encode(t)), ambiguous=int(t['ambiguous']),
                            has_target=int(t['target'] != '-')) for t in tasks])
    return spec, tasks, expected


def verify_line(text, task, arm, expected, first):
    cells = text.split(',')
    i, event = int(task['pair']), task[arm]
    local = event == 'L'
    targeted = task['target'] != '-'
    if first:
        require(cells[-1] == ('local' if local else 'request'), 'route')
        cells = cells[:-1]
        ms = 0 if i == 4 and arm == 'baseline' else 115 if arm == 'feedback' else 105
        hit = targeted and (i, arm) not in ((5, 'baseline'), (7, 'feedback'))
        code = event
    else:
        require(re.fullmatch(r'(R\d+\+)*[ACQTF]\d+', event), 'script')
        ms = sum(int(s[1:]) for s in event.split('+'))
        hit = i in expected[arm]['hit_pairs']
        code = event.split('+')[-1][0]
    answered = code in ('A', 'C')
    require(cells == [str(i), arm, task['ambiguous'], str(int(code in ('Q', 'L'))), str(int(answered)),
                      str(int(code == 'C')), str(int(targeted)), '' if local else str(int(hit)),
                      str(ms) if answered else ''], 'row differs from scripted contract')


def verify_stats(metrics, expected, first):
    if first:
        require(metrics['routes'] == dict(local_local=2, local_request=1, request_local=1, request_request=4), 'routes')
        require(metrics['opportunities'] == dict(targeted=6, paired_recall=3, target_pairs_excluded=3,
                                                 paired_latency=2, excluded_latency=6), 'opportunities')
        for arm, asked, corrected in [('baseline', 2, 1), ('feedback', 1, 1)]:
            m = metrics[arm]
            require(m['local_questions'] == 3 and m['false_clarification']['count'] == asked and
                    m['false_clarification']['n'] == 5 and m['correction']['count'] == corrected and
                    m['correction']['n'] == 3 and m['recall_hit']['count'] == 2 and m['recall_hit']['n'] == 3,
                    'mixed denominators')
        require(metrics['baseline']['paired_first_text_ms']['p50'] == 0, 'zero boundary')
        require(metrics['matched_changes']['recall_hit'] == dict(n=3, gained=1, lost=1, tied=1), 'movement')
    else:
        for arm in book.ARMS:
            for k, v in expected[arm].items():
                if k == 'hit_pairs':
                    continue
                got = metrics[arm][k]
                require(({x: got[x] for x in v} if isinstance(v, dict) else got) == v, 'summary metric')


def replay(folder, jar, first):
    spec, tasks, expected = contract(first)
    folder.mkdir(mode=0o700, exist_ok=False)
    store = folder / 'book'
    book.put(folder / 'synthetic-spec.json', book.encode(spec))
    source = HERE / ('DecisionReplay.kt' if first else 'TrialReplay.kt')
    freeze = dict(host_jar_sha256=sha(jar.read_bytes()), fixture_sha256=sha(source.read_bytes()),
                  spec_sha256=sha(book.encode(spec)), kind='synthetic', virtual_clock=True,
                  apk_used=False, device=False, provider_requests=False)
    book.put(folder / 'inputs.json', book.encode(freeze))
    clock = datetime(2026, 1, 1, tzinfo=timezone.utc)
    with patch.object(book, 'now', side_effect=lambda: clock):
        pin = book.register(store, spec, decisions=first)['plan_sha256']
        book.put(folder / 'registration.json', book.encode(dict(plan_sha256=pin, synthetic=True)))
        data = subprocess.check_output(['sh', HERE / 'run.sh', jar, 'decisions' if first else 'legacy'])
        book.put(folder / 'synthetic.csv', data)
        require(freeze['host_jar_sha256'] == sha(jar.read_bytes()) and freeze['fixture_sha256'] == sha(source.read_bytes()), 'changed JVM inputs')
        lines = data.decode('ascii').split('\n')
        require(lines[0] == book.COLUMNS.strip() + (',route' if first else '') and lines[-1] == '' and
                len(lines) == 2*len(tasks)+2, 'table shape')
        seen = {}
        for line, (pair, arm, _) in zip(lines[1:-1], book.schedule(spec['tasks'])):
            verify_line(line, tasks[pair-1], arm, expected, first)
            seen.setdefault(pair, []).append(line.split(','))
            receipt = book.step(store, pin, 'start', decisions=first)
            require((receipt['pair'], receipt['arm']) == (pair, arm), 'schedule')
            clock += timedelta(seconds=2)  # virtual collection window, unrelated to first text counters
            book.step(store, pin, 'record', line, decisions=first)
    if first:
        report = decision.report(store, pin, **spec['build'])
        require(not report['minimum_coverage'], 'not enough')
    else:
        for idx, key in [(3, 'both_asked'), (4, 'both_answered')]:
            require([i for i, rows in seen.items() if all(c[idx] == '1' for c in rows)] == expected[key], key)
        require(sha(data) == expected['v31_csv_sha256'], 'legacy incompatibility')
        export = book.export(store, pin)
        require((folder / 'book-export/labels.csv').read_bytes() == data and
                not export['changed_policy'] and not export['gates']['declared_conditions_and_raw_evidence'] and
                export['recommendation'] == 'collect_verified_conditions', 'legacy round trip')
        report = audit.audit(store, folder / 'book-export', pin, '0'*40, apk_sha256='0'*64)
        require(report.get('metrics') == export['metrics'], 'audit mismatch')
    require(report['status'] == 'locally_consistent_only' and report['declared_kind'] == 'synthetic' and
            not any(report[k] for k in ('policy_changed', 'approved', 'evidence_ok', 'authenticity_verified')), 'closed gate')
    verify_stats(report['metrics'], expected, first)
    book.put(folder / 'audit.json', book.encode(report))
    return dict(freeze, rows=len(lines)-2, csv_sha256=sha(data), approved=False,
                verified_contract=True, metrics=report['metrics'])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('v31_jar', type=Path)
    parser.add_argument('candidate_jar', type=Path)
    parser.add_argument('destination', type=Path)
    args = parser.parse_args()
    dest = args.destination.absolute()
    dest.mkdir(mode=0o700, exist_ok=False)
    runs = {}
    for name, jar, first in [('v31', args.v31_jar, False), ('candidate', args.candidate_jar, False),
                             ('decisions', args.candidate_jar, True)]:
        runs[name] = replay(dest/name, jar.resolve(strict=True), first)
        print('SYNTHETIC', name, 'PASS', runs[name]['rows'], runs[name]['csv_sha256'], flush=True)
    require((dest/'v31/synthetic.csv').read_bytes() == (dest/'candidate/synthetic.csv').read_bytes(), 'legacy changed')
    book.put(dest/'summary.json', book.encode(dict(synthetic_only=True, legacy_byte_equal=True,
                                                   approved=False, policy_changed=False, runs=runs)))
    print('CONTRACT PASS; synthetic only, no device or provider, no rollout')


if __name__ == '__main__':
    main()
