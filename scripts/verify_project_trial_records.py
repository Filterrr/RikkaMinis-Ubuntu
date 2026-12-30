#!/usr/bin/env python3
"""Bounded local schema-2 record linkage. No provenance or correctness attestation."""
import argparse
import csv
import hashlib
import io
import json
import os
import stat
from datetime import timedelta
from pathlib import Path

from compare_project_trials import FIELDS, read_pairs
from verify_project_trial_manifest import (COMMIT, CONDITIONS, LABEL, digest,
                                           exact, require, unique_object, utc)

MAX_MANIFEST_BYTES = 2 * 1024 * 1024
MAX_LABEL_BYTES = 2 * 1024 * 1024
MAX_RAW_BYTES = 16 * 1024
MAX_TOTAL_BYTES = 32 * 1024 * 1024
MAX_OBSERVATIONS = 10000
MAX_DEPTH = 12
MAX_PATH_PARTS = 8
MAX_WINDOW = timedelta(days=90)
MAX_RUN = timedelta(days=1)
MANIFEST_FIELDS = {'schema', 'study_id', 'data_kind', 'registered_at', 'labels_sha256',
                   'outcome_definition_sha256', 'builds', 'observations'}
OBSERVATION_FIELDS = {'pair', 'arm', 'run_id', 'task_sha256', 'started_at', 'finished_at',
                      'conditions', 'rater', 'evidence_file', 'evidence_sha256'}
HEADER_FIELDS = {'study_id', 'data_kind', 'registered_at', 'labels_sha256',
                 'outcome_definition_sha256'}
LINK_FIELDS = {'pair', 'arm', 'run_id', 'task_sha256', 'started_at', 'finished_at',
               'conditions', 'rater'}
RAW_FIELDS = {'schema', 'build', 'metrics'} | HEADER_FIELDS | LINK_FIELDS


def strict_json(content):
    """Reject deep input before the recursive JSON decoder, even inside unknown fields."""
    text = content.decode('utf-8')
    depth = 0
    quoted = escaped = False
    for char in text:
        if quoted:
            if escaped:
                escaped = False
            elif char == '\\':
                escaped = True
            elif char == '"':
                quoted = False
        elif char == '"':
            quoted = True
        elif char in '[{':
            depth += 1
            require(depth <= MAX_DEPTH, 'JSON nesting exceeds bound')
        elif char in ']}':
            depth -= 1
    def invalid_constant(_):
        raise ValueError('non-finite JSON number')
    return json.loads(text, object_pairs_hook=unique_object, parse_constant=invalid_constant)


def relative_path(value):
    require(isinstance(value, str) and 0 < len(value) <= 160, 'invalid local path')
    # Reject spelling aliases too, rather than normalising traversal or empty components.
    parts = value.split('/')
    require(len(parts) <= MAX_PATH_PARTS and all(
        LABEL.fullmatch(part) and part not in ('.', '..') for part in parts), 'unsafe local path')
    return parts


class LocalReader:
    """Pin the scope directory; open every component without following symlinks.

    Check device/inode as well as content: hardlinks and copied records cannot
    masquerade as different files. One invocation has a bounded total I/O budget.
    """
    def __init__(self, root):
        self.fd = os.open(root, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        self.total = 0
        self.files = set()

    def close(self):
        os.close(self.fd)

    def read(self, name, limit):
        parts = relative_path(name)
        directory = os.dup(self.fd)
        fd = None
        try:
            for part in parts[:-1]:
                next_fd = os.open(part, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW,
                                  dir_fd=directory)
                os.close(directory)
                directory = next_fd
            fd = os.open(parts[-1], os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK,
                         dir_fd=directory)
            before = os.fstat(fd)
            require(stat.S_ISREG(before.st_mode), 'expected regular local file')
            require(before.st_size <= limit, 'local file exceeds bound')
            identity = (before.st_dev, before.st_ino)
            require(identity not in self.files, 'local file reused')
            # read() may return short chunks; never trust a single read for full content.
            chunks = []
            count = 0
            while count <= limit:
                block = os.read(fd, min(65536, limit + 1 - count))
                if not block:
                    break
                chunks.append(block)
                count += len(block)
            require(count <= limit, 'local file exceeds bound')
            self.total += count
            require(self.total <= MAX_TOTAL_BYTES, 'total local bytes exceed bound')
            after = os.fstat(fd)
            require((before.st_size, before.st_mtime_ns, before.st_ctime_ns) ==
                    (after.st_size, after.st_mtime_ns, after.st_ctime_ns), 'local file changed during read')
            self.files.add(identity)
            return b''.join(chunks)
        finally:
            if fd is not None:
                os.close(fd)
            os.close(directory)


def label(value, name):
    require(isinstance(value, str) and LABEL.fullmatch(value), 'invalid ' + name + ' label')


def sha(content):
    return hashlib.sha256(content).hexdigest()


def metrics_for(row):
    return {name: (None if row[name] == '' else row[name]) for name in FIELDS[2:]}


def verify_metrics(metrics):
    exact(metrics, set(FIELDS[2:]), 'raw metrics')
    for name in FIELDS[2:8]:
        require(type(metrics[name]) is int and metrics[name] in (0, 1), 'invalid binary raw metric')
    ms = metrics['first_text_ms']
    if metrics['answered']:
        require(type(ms) is int and 0 <= ms <= 86400000, 'invalid raw latency')
    else:
        require(ms is None, 'unanswered raw latency must be null')


def verify_records(path, labels_path, pairs=None):
    """Verify only local raw-to-CSV linkage; self-declared `real` has no authority.

    All schema-2 inputs must be regular files within the manifest's directory.
    `pairs` is checked against the independently parsed, bounded CSV, not trusted.
    """
    path = Path(path).absolute()
    root = path.parent.resolve(strict=True)
    labels_path = Path(os.path.abspath(labels_path))
    require(labels_path.is_relative_to(root), 'labels outside local scope')
    reader = LocalReader(root)
    try:
        data = strict_json(reader.read(path.name, MAX_MANIFEST_BYTES))
        exact(data, MANIFEST_FIELDS, 'schema2 manifest')
        require(type(data['schema']) is int and data['schema'] == 2, 'unsupported record schema')
        label(data['study_id'], 'study')
        require(isinstance(data['data_kind'], str) and data['data_kind'] in ('synthetic', 'real'), 'invalid data kind')
        registered = utc(data['registered_at'])
        digest(data['labels_sha256']); digest(data['outcome_definition_sha256'])
        labels = reader.read(labels_path.relative_to(root).as_posix(), MAX_LABEL_BYTES)
        require(sha(labels) == data['labels_sha256'], 'label file digest mismatch')
        parsed = read_pairs(io.StringIO(labels.decode('utf-8-sig'), newline=''))
        require(pairs is None or pairs == parsed, 'caller pairs differ from local labels')
        require(len(parsed) * 2 <= MAX_OBSERVATIONS, 'too many observations')
        expected = {(int(row['pair']), arm): row for pair in parsed for arm, row in pair.items()}
        exact(data['builds'], {'baseline', 'feedback'}, 'build')
        for build in data['builds'].values():
            exact(build, {'source_commit', 'apk_sha256'}, 'build identity')
            require(isinstance(build['source_commit'], str) and COMMIT.fullmatch(build['source_commit']), 'invalid source revision')
            digest(build['apk_sha256'])
        observations = data['observations']
        require(isinstance(observations, list) and len(observations) == len(expected), 'missing or extra observations')
        seen, runs, hashes = {}, set(), set()
        for item in observations:
            exact(item, OBSERVATION_FIELDS, 'schema2 observation')
            require(type(item['pair']) is int and 1 <= item['pair'] <= 999999 and
                    isinstance(item['arm'], str) and item['arm'] in ('baseline', 'feedback'), 'invalid observation key')
            key = item['pair'], item['arm']
            require(key in expected and key not in seen, 'unknown or repeated observation')
            label(item['run_id'], 'run'); label(item['rater'], 'rater')
            require(item['run_id'] not in runs, 'run ID reused')
            digest(item['task_sha256']); digest(item['evidence_sha256'])
            start, finish = utc(item['started_at']), utc(item['finished_at'])
            require(registered <= start <= finish and finish - registered <= MAX_WINDOW,
                    'invalid declared observation window')
            require(finish - start <= MAX_RUN, 'declared run duration exceeds bound')
            exact(item['conditions'], CONDITIONS, 'condition')
            for name, value in item['conditions'].items():
                if name.endswith('_sha256'):
                    digest(value)
                else:
                    label(value, 'condition')
            content = reader.read(item['evidence_file'], MAX_RAW_BYTES)
            content_hash = sha(content)
            require(content_hash == item['evidence_sha256'], 'raw evidence digest mismatch')
            require(content_hash not in hashes, 'raw bytes reused')
            raw = strict_json(content)
            exact(raw, RAW_FIELDS, 'raw record')
            require(type(raw['schema']) is int and raw['schema'] == 2, 'unsupported raw schema')
            require(type(raw['pair']) is int, 'invalid raw pair type')
            for name in HEADER_FIELDS:
                require(raw[name] == data[name], 'raw header linkage mismatch')
            for name in LINK_FIELDS:
                require(raw[name] == item[name], 'raw observation linkage mismatch')
            require(raw['build'] == data['builds'][item['arm']], 'raw build linkage mismatch')
            verify_metrics(raw['metrics'])
            require(raw['metrics'] == metrics_for(expected[key]), 'raw CSV metric linkage mismatch')
            ms = raw['metrics']['first_text_ms']
            require(ms is None or ms <= (finish - start).total_seconds() * 1000,
                    'raw latency exceeds declared run duration')
            runs.add(item['run_id']); hashes.add(content_hash); seen[key] = item
        for pair in parsed:
            pair_id = int(pair['baseline']['pair'])
            first, second = seen[(pair_id, 'baseline')], seen[(pair_id, 'feedback')]
            require(first['task_sha256'] == second['task_sha256'], 'paired task digest mismatch')
            require(first['conditions'] == second['conditions'], 'paired model/device/prompt/tool conditions differ')
        return {
            'status': 'raw_metric_linkage_verified', 'data_kind': data['data_kind'],
            'observations': len(observations), 'policy_changed': False,
            'limitations': 'Only bounded local raw-to-CSV metric linkage was checked. '
                           'Hashes, run IDs, data kind, builds, conditions, raters and times are operator declarations, '
                           'not source authentication, answer correctness or preregistration attestations. '
                           'Replay detection is limited to this input set and its declared study/labels identities; '
                           'rewritten or fabricated records and repeated validation cannot be authenticated. '
                           'This result must not satisfy an improvement recommendation gate.',
        }
    finally:
        reader.close()


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('labels', type=Path, help='anonymous paired CSV inside manifest directory')
    cli.add_argument('--manifest', type=Path, required=True, help='schema-2 local JSON manifest')
    args = cli.parse_args()
    try:
        result = verify_records(args.manifest, args.labels)
    except (OSError, ValueError, UnicodeError, csv.Error, OverflowError, RecursionError):
        # Do not echo paths, record values, text, or parser snippets to logs.
        cli.error('Invalid, missing, out-of-scope or incomplete local trial records')
    print(json.dumps(result, allow_nan=False, indent=2))


if __name__ == '__main__':
    main()
