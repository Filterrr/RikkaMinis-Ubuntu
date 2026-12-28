#!/usr/bin/env python3
"""Compare matched, manually labelled runs. Never reads chat text or changes policy."""
import argparse
import csv
import json
import math
import re
import sys
from pathlib import Path

FIELDS = 'pair,arm,ambiguous,asked,answered,corrected,has_target,hit,first_text_ms'.split(',')
ARMS = ('baseline', 'feedback')


def read_pairs(stream):
    reader = csv.DictReader(stream, strict=True)
    if reader.fieldnames != FIELDS:
        raise ValueError('expected columns: ' + ','.join(FIELDS))
    pairs = {}
    for row in reader:
        def require(condition, description):
            if not condition:
                raise ValueError(f'row {reader.line_num}: {description}')
        require(None not in row and None not in row.values(), 'missing/extra field')
        require(re.fullmatch('[1-9][0-9]{0,5}', row['pair']), 'use a small numeric pair label')
        arm = row['arm']
        require(arm in ARMS, 'unknown arm')
        pair = pairs.setdefault(int(row['pair']), {})
        require(arm not in pair, 'duplicate arm')
        for key in FIELDS[2:8]:
            require(row[key] in ('0', '1'), 'expected binary ' + key)
            row[key] = int(row[key])
        require(not (row['asked'] and row['answered']), 'clarified turns are not answers')
        require(row['corrected'] <= row['answered'], 'corrections require an answer')
        require(row['hit'] <= row['has_target'], 'a hit requires a labelled target')
        ms = row['first_text_ms']
        if row['answered']:
            require(re.fullmatch('[0-9]{1,8}', ms) and int(ms) <= 86400000, 'invalid first_text_ms')
            row['first_text_ms'] = int(ms)
        else:
            require(ms == '', 'unanswered turns must not report latency')
        pair[arm] = row
    if not pairs:
        raise ValueError('no pairs')
    for p in pairs.values():
        if len(p) != 2:
            raise ValueError('unpaired observations')
        for label in ('ambiguous', 'has_target'):
            if p['baseline'][label] != p['feedback'][label]:
                raise ValueError('inconsistent ground truth: ' + label)
    return list(pairs.values())


def rate(rows, eligible, field):
    targets = [row for row in rows if eligible(row)]
    k, n = sum(row[field] for row in targets), len(targets)
    return {'count': k, 'n': n, 'pct': round(100 * k / n, 3) if n else None}


def stats(pairs, arm):
    rows = [p[arm] for p in pairs]
    # First text is comparable only when both requests produced a real answer.
    times = sorted(p[arm]['first_text_ms'] for p in pairs if all(x['answered'] for x in p.values()))
    def quantile(q):
        return times[math.ceil(q * len(times)) - 1] if times else None
    return {
        'answer_coverage': rate(rows, lambda r: True, 'answered'),
        'correction': rate(rows, lambda r: r['answered'], 'corrected'),
        'false_clarification': rate(rows, lambda r: not r['ambiguous'], 'asked'),
        'ambiguity_caught': rate(rows, lambda r: r['ambiguous'], 'asked'),
        'recall_hit': rate(rows, lambda r: r['has_target'], 'hit'),
        'unanswered_without_question': sum(not (r['answered'] or r['asked']) for r in rows),
        'paired_first_text_ms': {'n': len(times), 'p50': quantile(.5), 'p95': quantile(.95)},
    }


def compare(pairs):
    result = {arm: stats(pairs, arm) for arm in ARMS}
    result['pairs'] = len(pairs)
    delta = {}
    for key, before in result['baseline'].items():
        after = result['feedback'][key]
        if isinstance(before, dict) and 'pct' in before:
            delta[key + '_pp'] = None if not min(before['n'], after['n']) else round(
                100 * (after['count'] / after['n'] - before['count'] / before['n']), 3)
        elif key == 'paired_first_text_ms':
            for q in ('p50', 'p95'):
                delta[q + '_ms'] = after[q] - before[q] if before['n'] else None
    result['feedback_minus_baseline'] = delta
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('labels', type=Path)
    args = parser.parse_args()
    try:
        with args.labels.open(encoding='utf-8-sig', newline='') as f:
            report = compare(read_pairs(f))
    except (OSError, csv.Error, UnicodeError):
        parser.error('cannot read labelled CSV')
    except ValueError as exc:
        parser.error(str(exc))
    print(json.dumps(report, indent=2, allow_nan=False))


if __name__ == '__main__':
    main()
