#!/usr/bin/env python3
"""F: paired strict set comparison, with one independent order check per question."""
import csv
import hashlib
import json
import math
import sys
from collections import Counter
from pathlib import Path

TYPES = ('explicit', 'scope', 'conflict', 'list', 'none')
ARMS = ('v10', 'v102', 'v10_bge', 'v102_bge')
SEEDS = (784, 1019)
F_SHA = '7d5b9d38f7c505f709fcba34d04394e64629d82d46e6600f9afc0efa07153501'


def load(path):
    return [json.loads(line) for line in path.read_text(encoding='utf8').splitlines()]


def evaluate(folder, questions, arm):
    pool = {fact for q in questions for fact in q['facts']}
    assert len(pool) == 300
    rows, timings, inferred, results = [], [], [], []
    for seed in SEEDS:
        output = load(folder / f'{arm}-{seed}.jsonl')
        assert len(output) == len(questions)
        for i, (q, r) in enumerate(zip(questions, output)):
            assert (i + 1, q['user']) == (r['pair'], r['user'])
            raw = r['recall']
            assert len(raw.encode()) <= 4096
            body = raw.partition('permission):\n')[2]
            assert body or not raw
            lines = [s for s in body.splitlines() if s and not s.startswith('[')]
            got = set(lines)
            assert got <= pool and len(lines) == len(got) and (not raw or got)
            assert len(r['scores']) <= 8 and (not r['scores'] or arm.endswith('_bge'))
            if seed != SEEDS[0]:
                rows[i]['stable'] = int(got == results[i])
                continue
            results.append(got)
            facts = q['facts']
            kind = q['type']
            want = set(facts[:{'explicit': 1, 'none': 0}.get(kind, 2)])
            elapsed = r['ns'] / 1e6
            timings.append(elapsed)
            if r['scores']:
                inferred.append(elapsed)
            rows.append(dict(arm=arm, pair=i+1, kind=kind, question=q['user'],
                got=''.join(sorted(str(facts.index(s)) if s in facts else 'x' for s in got)),
                correct=int(got == want), required=int(bool(want) and want <= got),
                clean=int(bool(want) and want == got), extra=int(bool(want) and bool(got - want)),
                outside=int(bool(got - set(facts))), abstain=int(not want and not got), empty=int(not got),
                missing_hint=int('缺少完整记录' in raw), scope_hint=int('记录可能对应不同范围' in raw),
                conflict_hint=int('记录的值可能冲突' in raw), scored=len(r['scores']), stable=0))
        if seed == SEEDS[0]:
            load_time = output[0]['loadNs'] / 1e6
    def pct(items):
        return {str(k): round(sorted(items)[math.ceil(k * len(items) / 100)-1], 3)
                for k in (50, 95)} if items else None
    keys = ('correct','required','clean','extra','outside','abstain','empty','stable',
            'missing_hint','scope_hint','conflict_hint')
    summary = dict(n=len(rows), **{k:sum(x[k] for x in rows) for k in keys},
                   exact_by_type={t:sum(x['correct'] for x in rows if x['kind']==t) for t in TYPES},
                   model_calls=len(inferred), load_ms=round(load_time,3), ms=pct(timings), inferred_ms=pct(inferred))
    return rows, summary


def compare(left,right):
    changes = [(x['pair'], y['correct'] - x['correct']) for x,y in zip(left,right)]
    up = [i for i,d in changes if d>0]
    down = [i for i,d in changes if d<0]
    n = len(up)+len(down)
    p = min(1, 2 * sum(math.comb(n,k) for k in range(min(len(up),len(down))+1)) / (2**n))
    return dict(improved=up, lost=down, p_exact_two_sided=p)


def audit(folder):
    data = folder/'F.jsonl'
    assert hashlib.sha256(data.read_bytes()).hexdigest() == F_SHA
    qs = load(data)
    assert Counter(q['type'] for q in qs) == dict.fromkeys(TYPES,15)
    assert len({q['user'] for q in qs}) == 75 and all(len(q['facts'])==4 for q in qs)
    rows, summary = {}, {}
    for arm in ARMS:
        rows[arm],summary[arm] = evaluate(folder, qs, arm)
    for left,right in [('v10','v102'),('v10_bge','v102_bge'),('v102','v102_bge')]:
        summary[left+'_to_'+right] = compare(rows[left],rows[right])
    a, b = summary['v10'], summary['v102']
    gates = dict(strict_gain=b['correct']>a['correct'], strict_minimum=b['correct']>=45,
                 negatives=b['abstain']>=12, clean=b['clean']>=a['clean'],
                 coverage=b['required']>=a['required'], stable=b['stable']==75)
    summary['gate'] = gates
    summary['accepted'] = all(gates.values())
    with (folder/'cases.csv').open('w',encoding='utf8',newline='') as f:
        writer = csv.DictWriter(f, fieldnames=list(rows['v10'][0]))
        writer.writeheader()
        for arm in ARMS:
            writer.writerows(rows[arm])
    (folder/'summary.json').write_text(json.dumps(summary, indent=2)+'\n')
    for key,val in summary.items():
        print(key,val)


if __name__ == '__main__':
    if not __debug__:
        raise RuntimeError('do not disable validation')
    audit(Path(sys.argv[1]))
