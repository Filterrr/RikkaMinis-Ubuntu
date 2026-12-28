#!/usr/bin/env python3
"""Score selected daily records, never the question, guide, or generated answer."""
import csv
import json
from pathlib import Path
import sys


def evaluate(path, dataset, arm, size):
    cases = list(map(json.loads, path.read_text(encoding='utf-8').splitlines()))
    if len(cases) != size:
        raise ValueError(f'expected {size} cases in {path}')
    for i, case in enumerate(cases, 1):
        if case['pair'] != i or case['type'] not in ('scope', 'explicit', 'list', 'conflict'):
            raise ValueError(f'invalid sample {i} in {path}')
        records = case['recall'].partition('permission):\n')[2]
        if case['recall'] and not records:
            raise ValueError('unexpected header')
        a, b = (case[k] in records for k in ('a', 'b'))
        explicit = case['type'] == 'explicit'
        need = a and (explicit or b)
        noise = any(v in records for v in case['noise'])
        yield dict(dataset=dataset, arm=arm, pair=i, kind=case['type'], a=int(a), b=int(b),
                   required=int(need), noise=int(noise), clean=int(need and not noise and not (explicit and b)),
                   empty=int(not records), order_stable=int(case['orderStable']) if dataset in ('blind', 'holdout') else None)


def score(folder):
    summary, rows = {}, []
    for name, n in [('dev', 16), ('former', 16), ('blind', 24), ('holdout', 32)]:
        summary[name] = {}
        for arm in ('v8', 'v9'):
            results = list(evaluate(folder / f'{name}-{arm}.jsonl', name, arm, n))
            fields = ['required', 'noise', 'clean', 'empty'] + (['order_stable'] if name in ('blind', 'holdout') else [])
            counts = {key: sum(r[key] for r in results) for key in fields}
            summary[name][arm] = dict(n=n, **counts)
            rows.extend(results)
    with (folder / 'retrieval.csv').open('w', newline='', encoding='utf-8') as f:
        writer = csv.DictWriter(f, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)
    (folder / 'retrieval.json').write_text(json.dumps(summary, indent=2) + '\n', encoding='utf-8')
    for name, group in summary.items():
        print(name, group)


if __name__ == '__main__':
    score(Path(sys.argv[1]))
