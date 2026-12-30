#!/usr/bin/env python3
"""Read-only V22 notebook/export audit. Local consistency never approves rollout."""
import argparse
import csv
import hashlib
import io
import json
import os
import stat
from contextlib import closing
from pathlib import Path

import collect_project_trials as book
from compare_project_trials import ARMS, compare, read_pairs
from review_project_trials import review
from verify_project_trial_manifest import COMMIT, digest, require
from verify_project_trial_records import (LocalReader, MAX_LABEL_BYTES, MAX_MANIFEST_BYTES,
                                          MAX_RAW_BYTES, sha, strict_json, verify_records)

MAX_APK = 1024 ** 3
ERRORS = (OSError, ValueError, TypeError, OverflowError, RecursionError, csv.Error)


def measure_apk(path):
    """Hash a local file only. Do not parse, install or execute it."""
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, 'rb') as stream:
        before = os.fstat(fd)
        require(stat.S_ISREG(before.st_mode) and 0 < before.st_size <= MAX_APK, 'apk file')
        h = hashlib.sha256()
        remaining = before.st_size
        while remaining:
            block = stream.read(min(remaining, 1024 ** 2))
            require(block, 'short read')
            remaining -= len(block)
            h.update(block)
        after = os.fstat(fd)
        require(not stream.read(1) and before.st_size == after.st_size and
                before.st_ctime_ns == after.st_ctime_ns, 'apk changed')
        return h.hexdigest()


def inventory(path, expected):
    """Count slots, not trusted events. Do not report filenames or follow links."""
    found = set()
    extra = 0
    with closing(LocalReader(path)) as reader, os.scandir(reader.fd) as entries:
        for i, entry in enumerate(entries):
            require(i < 4 * book.MAX_PAIRS + 2, 'directory too large')
            if entry.name in expected:
                found.add(entry.name)
            else:
                extra += 1
    return expected - found, extra


def check_slots(root, n, result):
    starts = {f'{i:04d}-start.json' for i in range(n)}
    rows = {f'{i:04d}-row.json' for i in range(n)}
    absent, extra = inventory(root, starts | rows | {'plan.json'})
    result['notebook_slots'] = dict(expected_runs=n, missing_starts=len(absent & starts),
                                    missing_rows=len(absent & rows), unexpected=extra)
    require(not absent and not extra, 'incomplete notebook')


def check_export(dest, pin, plan, done, result):
    n = len(done)
    missing, extra = inventory(dest, {'manifest.json', 'labels.csv', 'report.json', 'raw'})
    result['export_slots'] = dict(missing=len(missing), unexpected=extra)
    require(not missing and not extra, 'incomplete export')
    missing, extra = inventory(dest / 'raw', {f'{i:04d}.json' for i in range(n)})
    result['raw_slots'] = dict(missing=len(missing), unexpected=extra)
    require(not missing and not extra, 'incomplete raw')

    # The only source for outcomes and comparisons is the original receipt chain.
    spec = plan['spec']
    text = book.COLUMNS + ''.join(row + '\n' for _, row, _ in done)
    pairs = read_pairs(io.StringIO(text))
    labels = text.encode('ascii')
    header = dict(schema=2, study_id=plan['study_id'], registered_at=plan['registered_at'],
                  data_kind=spec['data_kind'], labels_sha256=sha(labels),
                  outcome_definition_sha256=spec['outcome_definition_sha256'])
    with closing(LocalReader(dest)) as reader:
        result['stage'] = 'labels'
        require(reader.read('labels.csv', MAX_LABEL_BYTES) == labels, 'labels')
        result['stage'] = 'raw'
        items = []
        for i, (item, _, metrics) in enumerate(done):
            name = f'raw/{i:04d}.json'
            expected = book.encode(dict(header, **item, build=spec['build'], metrics=metrics))
            require(reader.read(name, MAX_RAW_BYTES) == expected, 'raw')
            items.append(dict(item, evidence_file=name, evidence_sha256=sha(expected)))
        result['stage'] = 'manifest'
        manifest = dict(header, observations=items, builds={arm: spec['build'] for arm in ARMS})
        require(reader.read('manifest.json', MAX_MANIFEST_BYTES) == book.encode(manifest), 'manifest')
        result['stage'] = 'schema2'
        evidence = verify_records(dest/'manifest.json', dest/'labels.csv', pairs)
        result['stage'] = 'report'
        report = review(pairs, evidence)
        report['collection'] = dict(plan_sha256=pin, source='operator_entered_csv',
                                    raw_derived_from_rows=True, authenticity_verified=False)
        require(not report['changed_policy'] and not report['gates']['declared_conditions_and_raw_evidence']
                and reader.read('report.json', MAX_MANIFEST_BYTES) == book.encode(report), 'report')
    return pairs


def audit(root, dest, pin, commit, apk_sha256=None, apk=None):
    result = dict(status='inconsistent_or_incomplete', stage='external_inputs', evidence_ok=False,
                  approved=False, authenticity_verified=False, policy_changed=False)
    try:
        digest(pin)
        require(isinstance(commit, str) and COMMIT.fullmatch(commit), 'commit')
        require((apk_sha256 is None) != (apk is None), 'one APK reference required')
        if apk is not None:
            apk_sha256 = measure_apk(apk)
        digest(apk_sha256)
        result['apk_reference'] = 'file_digest' if apk is not None else 'supplied_digest'
        with book.locked(root):
            result['stage'] = 'pinned_plan'
            content = book.read_file(root, 'plan.json', book.MAX_PLAN)
            require(sha(content) == pin, 'pin')
            plan = strict_json(content)
            book.exact(plan, {'study_id', 'registered_at', 'spec'}, 'plan')
            spec = plan['spec']
            book.validate(spec)
            result['declared_kind'] = spec['data_kind']
            result['stage'] = 'build'
            require(spec['build'] == dict(source_commit=commit, apk_sha256=apk_sha256), 'build')
            result['stage'] = 'notebook_inventory'
            check_slots(root, 2 * len(spec['tasks']), result)
            result['stage'] = 'ticket_row_chain'
            # walk checks chronological alternation, unique run IDs, ticket hashes,
            # truth, outcomes, windows, and latency before any export is consulted.
            plan, done, pending = book.walk(root, pin)
            require(pending is None, 'pending run')
            result['stage'] = 'export_inventory'
            pairs = check_export(dest, pin, plan, done, result)
        cut = (len(pairs) + 1) // 2
        result.update(metrics=compare(pairs), first=compare(pairs[:cut]),
                      last=compare(pairs[cut:]) if cut < len(pairs) else None,
                      status='locally_consistent_only', stage='complete')
    except ERRORS:
        # Keep failure counts but never echo file paths, hashes, rows or parser errors.
        pass
    return result


class Parser(argparse.ArgumentParser):
    def error(self, message):
        super().error('invalid audit arguments')


def main():
    parser = Parser(description=__doc__, allow_abbrev=False)
    parser.add_argument('notebook', type=Path)
    parser.add_argument('export', type=Path)
    parser.add_argument('--plan', required=True, help='separately retained registration pin')
    parser.add_argument('--source-commit', required=True, help='independent full revision')
    ref = parser.add_mutually_exclusive_group(required=True)
    ref.add_argument('--apk', type=Path, help='local artifact for streaming SHA-256')
    ref.add_argument('--apk-sha256', help='independently measured artifact SHA-256')
    args = parser.parse_args()
    result = audit(args.notebook, args.export, args.plan, args.source_commit, args.apk_sha256, args.apk)
    print(json.dumps(result, indent=2, allow_nan=False))
    return 0 if result['status'] == 'locally_consistent_only' else 1


if __name__ == '__main__':
    raise SystemExit(main())
