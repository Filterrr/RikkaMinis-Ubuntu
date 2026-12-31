#!/usr/bin/env python3
"""Local operator notebook for ProjectTrial CSV rows. No network, clipboard or app access.

Each start and manually submitted row is a distinct immutable-by-convention file.
The schema-2 export is DERIVED from those rows, never independent proof of a run.
Use only in a fresh, private, single-operator directory on Linux.
"""
import argparse
import csv
import fcntl
import io
import json
import os
import re
import sys
import uuid
from contextlib import contextmanager
from datetime import datetime, timezone
from pathlib import Path

from compare_project_trials import ARMS, FIELDS, read_pairs
from review_project_trials import review
from verify_project_trial_manifest import COMMIT, CONDITIONS, digest, exact, require, utc
from verify_project_trial_records import (LocalReader, MAX_RUN, MAX_WINDOW, metrics_for,
                                          sha, strict_json, verify_records)

MAX_PAIRS = 400
MAX_PLAN = 128 * 1024
MAX_EVENT = 2048
COLUMNS = ','.join(FIELDS) + '\n'
SPEC = {'data_kind', 'build', 'conditions', 'rater', 'outcome_definition_sha256', 'tasks'}


def now():
    return datetime.now(timezone.utc)


def stamp(t):
    return t.strftime('%Y-%m-%dT%H:%M:%SZ')


def encode(value):
    return (json.dumps(value, sort_keys=True, separators=(',', ':'), allow_nan=False) + '\n').encode('ascii')


def put(path, content):
    # Exclusive writes even on retry. A partial write fails closed; never silently replace a row.
    fd = os.open(path, os.O_CREAT | os.O_EXCL | os.O_WRONLY | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, 'wb') as f:
        f.write(content)
        f.flush()
        os.fsync(f.fileno())


def opaque(value, prefix):
    require(isinstance(value, str) and re.fullmatch(prefix + '[0-9]{1,6}', value), 'use anonymous codes')


def validate(spec):
    exact(spec, SPEC, 'study')
    require(spec['data_kind'] in ('synthetic', 'real'), 'data kind required')
    opaque(spec['rater'], 'r')
    digest(spec['outcome_definition_sha256'])
    b = spec['build']
    exact(b, {'source_commit', 'apk_sha256'}, 'build')
    require(isinstance(b['source_commit'], str) and COMMIT.fullmatch(b['source_commit']), 'bad commit')
    digest(b['apk_sha256'])
    exact(spec['conditions'], CONDITIONS, 'conditions')
    for key, val in spec['conditions'].items():
        if key.endswith('_sha256'):
            digest(val)
        else:
            opaque(val, key[0])
    tasks = spec['tasks']
    require(isinstance(tasks, list) and 1 <= len(tasks) <= MAX_PAIRS, 'task count')
    seen = set()
    for t in tasks:
        exact(t, {'task_sha256', 'ambiguous', 'has_target'}, 'task')
        digest(t['task_sha256'])
        require(t['task_sha256'] not in seen, 'duplicate task')
        seen.add(t['task_sha256'])
        for key in ('ambiguous', 'has_target'):
            require(type(t[key]) is int and t[key] in (0, 1), 'expected binary truth')


DECISIONS = 'first-decision-v1'


def register(root, spec, acknowledge_manual=False, *, decisions=False):
    validate(spec)
    require(acknowledge_manual == (spec['data_kind'] == 'real'), 'declaration mismatch')
    payload = dict(spec=spec, registered_at=stamp(now()), study_id=uuid.uuid4().hex)
    if decisions:
        payload['protocol'] = DECISIONS
    plan = encode(payload)
    require(len(plan) <= MAX_PLAN, 'plan too large')
    root.mkdir(mode=0o700, exist_ok=False)
    put(root / 'plan.json', plan)
    return {'plan_sha256': sha(plan), 'pairs': len(spec['tasks']), 'data_kind': spec['data_kind'],
            'authenticity_verified': False, 'policy_changed': False}


def read_file(root, name, limit):
    reader = LocalReader(root)
    try:
        return reader.read(name, limit)
    finally:
        reader.close()


@contextmanager
def locked(root):
    fd = os.open(root, os.O_DIRECTORY | os.O_RDONLY | os.O_NOFOLLOW)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        yield
    finally:
        os.close(fd)


def validate_row(text, pair, arm, task):
    # Parse only the row submitted by the operator. read_pairs independently
    # validates the full paired file during export, before any metrics are used.
    require(isinstance(text, str) and len(text) <= 96 and
            re.fullmatch(r'[1-9][0-9]{0,5},(?:baseline|feedback),(?:[01],){6}[0-9]{0,8}', text), 'invalid row')
    fields = text.split(',')
    require(fields[:2] == [str(pair), arm], 'out of order')
    require(fields[2] == str(task['ambiguous']) and fields[6] == str(task['has_target']), 'changed truth')
    row = dict(zip(FIELDS, fields))
    for name in FIELDS[2:8]:
        row[name] = int(row[name])
    require(row['asked'] + row['answered'] <= 1 and row['corrected'] <= row['answered'] and
            row['hit'] <= row['has_target'], 'invalid outcomes')
    ms = row['first_text_ms']
    require(bool(ms) == bool(row['answered']), 'invalid latency presence')
    if ms:
        row['first_text_ms'] = int(ms)
        require(row['first_text_ms'] <= 86400000, 'latency out of range')
    return row


def schedule(tasks):
    for pair, task in enumerate(tasks, 1):
        for arm in (ARMS if pair % 2 else ARMS[::-1]):
            yield pair, arm, task


def validate_decision(text, pair, arm, task):
    """First attempt only. Local questions have no exposure or clock, even with a target."""
    require(isinstance(text, str) and len(text) <= 96, 'decision row')
    prefix, _, route = text.rpartition(',')
    if route == 'request':
        row = validate_row(prefix, pair, arm, task)
    else:
        require(route == 'local' and prefix ==
                f"{pair},{arm},{task['ambiguous']},1,0,0,{task['has_target']},,", 'invalid local question')
        row = dict(pair=str(pair), arm=arm, ambiguous=task['ambiguous'], asked=1, answered=0,
                   corrected=0, has_target=task['has_target'], hit=None, first_text_ms='')
    return dict(row, route=route)


def walk(root, expected, *, decisions=False):
    raw = read_file(root, 'plan.json', MAX_PLAN)
    digest(expected)
    require(sha(raw) == expected, 'plan changed')
    plan = strict_json(raw)
    keys = {'study_id', 'registered_at', 'spec'}
    if decisions:
        keys.add('protocol')
    exact(plan, keys, 'plan')
    if decisions:
        require(plan['protocol'] == DECISIONS, 'wrong protocol')
    parse = validate_decision if decisions else validate_row
    spec = plan['spec']
    validate(spec)
    require(isinstance(plan['study_id'], str) and re.fullmatch('[0-9a-f]{32}', plan['study_id']), 'study')
    registered = utc(plan['registered_at'])
    with os.scandir(root) as entries:
        files = {entry.name for _, entry in zip(range(MAX_PAIRS * 4 + 2), entries)} - {'plan.json'}
    completed = []
    used = set()
    after = registered
    for i, (pair, arm, task) in enumerate(schedule(spec['tasks'])):
        meta = dict(pair=pair, arm=arm, plan_sha256=expected)
        start = f'{i:04d}-start.json'
        end = f'{i:04d}-row.json'
        if start not in files:
            require(not files, 'unexpected local files')
            return plan, completed, (meta, task, start, end, None, after)
        files.remove(start)
        ticket = read_file(root, start, MAX_EVENT)
        obj = strict_json(ticket)
        exact(obj, set(meta) | {'run_id','started_at'}, 'ticket')
        run = obj['run_id']
        require(isinstance(run, str) and re.fullmatch('[a-f0-9]{32}', run) and run not in used, 'run id')
        used.add(run)
        require(type(obj['pair']) is int and all(obj[k] == v for k, v in meta.items()), 'ticket mismatch')
        since = utc(obj['started_at'])
        require(after <= since <= registered + MAX_WINDOW, 'out of window')
        if end not in files:
            require(not files, 'out of order files')
            return plan, completed, (meta, task, start, end, ticket, since)
        files.remove(end)
        saved = strict_json(read_file(root, end, MAX_EVENT))
        exact(saved, {'ticket_sha256', 'finished_at', 'row'}, 'receipt')
        require(saved['ticket_sha256'] == sha(ticket), 'changed ticket')
        after = utc(saved['finished_at'])
        require(since <= after <= min(since + MAX_RUN, registered + MAX_WINDOW), 'duration')
        row = parse(saved['row'], pair, arm, task)
        require(not row['answered'] or row['first_text_ms'] <= (after-since).total_seconds()*1000, 'latency')
        item = dict(pair=pair, arm=arm, run_id=run, task_sha256=task['task_sha256'],
                    started_at=obj['started_at'], finished_at=saved['finished_at'],
                    conditions=spec['conditions'], rater=spec['rater'])
        metrics = metrics_for(row)
        if decisions:
            metrics['route'] = row['route']
        completed.append((item, saved['row'], metrics))
    require(not files, 'unexpected local files')
    return plan, completed, None


def step(root, expected, action, row=None, *, decisions=False):
    parse = validate_decision if decisions else validate_row
    with locked(root):
        plan, done, pending = walk(root, expected, decisions=decisions)
        if pending is None:
            require(action == 'status', 'collection complete')
            return {'complete': True, 'rows': len(done)}
        meta, task, start, end, ticket, after = pending
        if action != 'status':
            t = now()
            deadline = utc(plan['registered_at']) + MAX_WINDOW
            require(after <= t <= deadline, 'clock or window')
            if action == 'start':
                require(ticket is None, 'already started')
                put(root/start, encode(dict(meta, started_at=stamp(t), run_id=uuid.uuid4().hex)))
            else:
                require(action == 'record' and ticket is not None, 'not started')
                parsed = parse(row, meta['pair'], meta['arm'], task)
                # Never invent a duration to accommodate an impossible reported latency.
                finish = t.replace(microsecond=0)
                require(finish-after <= MAX_RUN and (not parsed['answered'] or
                        parsed['first_text_ms'] <= (finish-after).total_seconds()*1000), 'invalid duration')
                put(root/end, encode(dict(ticket_sha256=sha(ticket), finished_at=stamp(finish), row=row)))
            _, done, pending = walk(root, expected, decisions=decisions)
        if not pending:
            return {'complete': True, 'rows': len(done)}
        meta, task, _, _, ticket, _ = pending
        return dict(complete=False, rows=len(done), pair=meta['pair'], arm=meta['arm'],
                    ambiguous=task['ambiguous'], has_target=task['has_target'],
                    next='record' if ticket is not None else 'start')


def export(root, expected):
    # Export to a fixed new sibling. The notebook and its original receipts stay untouched.
    with locked(root):
        plan, done, pending = walk(root, expected)
        require(pending is None, 'missing observations')
        spec = plan['spec']
        labels = (COLUMNS + ''.join(line + '\n' for _, line, _ in done)).encode('ascii')
        pairs = read_pairs(io.StringIO(labels.decode('ascii')))
        header = dict(schema=2, study_id=plan['study_id'], registered_at=plan['registered_at'],
                      data_kind=spec['data_kind'], labels_sha256=sha(labels),
                      outcome_definition_sha256=spec['outcome_definition_sha256'])
        items = []
        payloads = {}
        for i, (item, _, metrics) in enumerate(done):
            raw = encode(dict(header, **item, build=spec['build'], metrics=metrics))
            name = f'raw/{i:04d}.json'
            payloads[name] = raw
            items.append(dict(item, evidence_file=name, evidence_sha256=sha(raw)))
        manifest = dict(header, builds={arm: spec['build'] for arm in ARMS}, observations=items)
        dest = root.with_name(root.name + '-export')
        dest.mkdir(mode=0o700, exist_ok=False)
        (dest/'raw').mkdir(mode=0o700)
        for name, content in payloads.items():
            put(dest/name, content)
        put(dest/'labels.csv', labels)
        put(dest/'manifest.json', encode(manifest))
        verified = verify_records(dest/'manifest.json', dest/'labels.csv', pairs)
        report = review(pairs, verified)
        report['collection'] = dict(plan_sha256=expected, source='operator_entered_csv',
                                    raw_derived_from_rows=True, authenticity_verified=False)
        require(not report['changed_policy'] and not report['gates']['declared_conditions_and_raw_evidence'],
                'expected closed policy gate')
        put(dest/'report.json', encode(report))
        return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='action', required=True)
    for action in ('register','status','start','record','export'):
        cmd = commands.add_parser(action)
        cmd.add_argument('directory', type=Path)
        if action == 'register':
            cmd.add_argument('spec', type=Path)
            cmd.add_argument('--ack-manual-real', action='store_true')
        else:
            cmd.add_argument('--plan', required=True, help='digest retained separately at registration')
    args = parser.parse_args()
    try:
        root = args.directory.absolute()
        if args.action == 'register':
            spec = strict_json(read_file(args.spec.absolute().parent, args.spec.name, MAX_PLAN))
            result = register(root, spec, args.ack_manual_real)
        elif args.action == 'export':
            result = export(root, args.plan)
        else:
            row = None
            if args.action == 'record':
                data = sys.stdin.buffer
                incoming = data.readline(100) if data.isatty() else data.read(100)
                row = incoming.decode('ascii').removesuffix('\n').removesuffix('\r')
            result = step(root, args.plan, args.action, row)
    except (OSError, ValueError, csv.Error, TypeError, OverflowError, RecursionError):
        parser.error('Invalid or incomplete study, wrong order, timing, file or plan. No policy changes.')
    print(json.dumps(result, indent=2, allow_nan=False))


if __name__ == '__main__':
    main()
