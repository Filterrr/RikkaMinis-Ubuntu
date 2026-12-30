#!/usr/bin/env python3
"""Validate a local, privacy-preserving trial evidence manifest; never enable a policy.

Hashes bind files/conditions, not their truth. Timestamps and rater identities are
operator declarations; this checker cannot certify preregistration or correctness.
"""
import hashlib
import json
import re
from datetime import datetime, timezone
from pathlib import Path

HASH = re.compile(r'[0-9a-f]{64}')
LABEL = re.compile(r'[A-Za-z0-9][A-Za-z0-9_.-]{0,79}')
COMMIT = re.compile(r'[0-9a-f]{40}|[0-9a-f]{64}')
CONDITIONS = {'provider', 'model', 'device', 'prompt_sha256', 'sampling_sha256', 'tools_sha256'}
MAX_BYTES = 2 * 1024 * 1024


def require(ok, message):
    if not ok:
        raise ValueError(message)


def exact(value, keys, name):
    require(isinstance(value, dict) and set(value) == keys, 'invalid ' + name + ' fields')


def digest(value):
    require(isinstance(value, str) and HASH.fullmatch(value), 'invalid evidence digest')


def utc(value):
    require(isinstance(value, str) and len(value) == 20 and value.endswith('Z'), 'expected UTC timestamp')
    try:
        result = datetime.strptime(value, '%Y-%m-%dT%H:%M:%SZ').replace(tzinfo=timezone.utc)
    except ValueError:
        raise ValueError('invalid UTC timestamp') from None
    return result


def unique_object(pairs):
    data = {}
    for key, value in pairs:
        require(key not in data, 'duplicate manifest field')
        data[key] = value
    return data


def file_hash(path):
    with path.open('rb') as stream:
        content = stream.read(MAX_BYTES + 1)
    require(len(content) <= MAX_BYTES, 'evidence file exceeds bound')
    return hashlib.sha256(content).hexdigest()


def verify_manifest(path, labels_path, pairs):
    path, labels_path = Path(path), Path(labels_path)
    # Dispatch must not read through an escaping symlink before schema2 checks it.
    # A no-follow reader is used even before the schema is known.
    from verify_project_trial_records import LocalReader
    reader = LocalReader(path.absolute().parent.resolve(strict=True))
    try:
        content = reader.read(path.name, MAX_BYTES)
    finally:
        reader.close()
    try:
        data = json.loads(content.decode('utf-8'), object_pairs_hook=unique_object)
    except RecursionError:
        raise ValueError('manifest nesting exceeds bound') from None
    if isinstance(data, dict) and type(data.get('schema')) is int and data['schema'] == 2:
        from verify_project_trial_records import verify_records
        return verify_records(path, labels_path, pairs)
    exact(data, {'schema', 'study_id', 'data_kind', 'registered_at', 'labels_sha256',
                 'outcome_definition_sha256', 'builds', 'observations'}, 'manifest')
    require(type(data['schema']) is int and data['schema'] == 1, 'unsupported manifest schema')
    require(isinstance(data['study_id'], str) and LABEL.fullmatch(data['study_id']), 'invalid study label')
    require(data['data_kind'] in ('synthetic', 'real'), 'invalid data kind')
    registered = utc(data['registered_at'])
    digest(data['labels_sha256']); digest(data['outcome_definition_sha256'])
    require(file_hash(labels_path) == data['labels_sha256'], 'label file digest mismatch')
    exact(data['builds'], {'baseline', 'feedback'}, 'build')
    for build in data['builds'].values():
        exact(build, {'source_commit', 'apk_sha256'}, 'build identity')
        require(isinstance(build['source_commit'], str) and COMMIT.fullmatch(build['source_commit']), 'invalid source revision')
        digest(build['apk_sha256'])
    expected = {(int(row['pair']), arm) for pair in pairs for arm, row in pair.items()}
    observations = data['observations']
    require(isinstance(observations, list) and len(observations) == len(expected), 'missing or extra observations')
    require(len(observations) <= 10000, 'too many observations')
    seen = {}; evidence = set(); root = path.parent.resolve()
    for item in observations:
        exact(item, {'pair', 'arm', 'task_sha256', 'started_at', 'conditions', 'rater',
                     'evidence_file', 'evidence_sha256'}, 'observation')
        require(type(item['pair']) is int and item['arm'] in ('baseline', 'feedback'), 'invalid observation key')
        key = (item['pair'], item['arm'])
        require(key in expected and key not in seen, 'unknown or repeated observation')
        digest(item['task_sha256']); digest(item['evidence_sha256'])
        require(registered <= utc(item['started_at']), 'observation predates declared registration')
        exact(item['conditions'], CONDITIONS, 'condition')
        for name, value in item['conditions'].items():
            if name.endswith('_sha256'):
                digest(value)
            else:
                require(isinstance(value, str) and LABEL.fullmatch(value), 'invalid condition label')
        require(isinstance(item['rater'], str) and LABEL.fullmatch(item['rater']), 'invalid rater label')
        raw = item['evidence_file']
        require(isinstance(raw, str) and len(raw) <= 160, 'invalid evidence path')
        rel = Path(raw)
        require(not rel.is_absolute() and rel.parts and all(LABEL.fullmatch(s) and s not in ('.', '..') for s in rel.parts), 'unsafe evidence path')
        target = (root / rel).resolve()
        require(target.is_relative_to(root) and target.is_file(), 'missing or escaped evidence file')
        require(target not in evidence, 'evidence file reused across observations')
        require(file_hash(target) == item['evidence_sha256'], 'raw evidence digest mismatch')
        evidence.add(target); seen[key] = item
    for pair_id, _ in expected:
        first, second = seen[(pair_id, 'baseline')], seen[(pair_id, 'feedback')]
        require(first['task_sha256'] == second['task_sha256'], 'paired task digest mismatch')
        require(first['conditions'] == second['conditions'], 'paired model/device/prompt/tool conditions differ')
    return {
        'status': 'inventory_only', 'data_kind': data['data_kind'],
        'observations': len(observations), 'policy_changed': False,
        'metric_binding_verified': False,
        'limitations': 'Hashes do not verify answer correctness or bind raw records to CSV metrics, run IDs, task/build identities or outcome definitions. Raw contents are not parsed. Data kind and timestamps are operator declarations, not authenticity or preregistration attestations. This inventory must not satisfy an improvement recommendation gate.',
    }
