#!/usr/bin/env python3
"""Score exact sets of full synthetic entries, never substrings, hints or model replies."""
import json,csv,sys,statistics,math,hashlib,collections
from pathlib import Path

def load(f):return [json.loads(s) for s in f.read_text().splitlines()]

def audit(d):
    data=d/'D.jsonl'
    assert hashlib.sha256(data.read_bytes()).hexdigest()=='3cd8e9a0690b23067cc8daea93225b9930c9dfb01b661923a74261c6c750b3db'
    q=load(data);tags=('explicit','scope','conflict','list','none')
    assert collections.Counter(x['type'] for x in q)==dict.fromkeys(tags,10)
    assert len(set(x['user'] for x in q))==50
    facts={f for x in q for f in x['facts']};assert len(facts)==200
    for x in q:
        assert len(x['facts'])==len(x['values'])==4
        for i,v in enumerate(x['values']):
            assert v and v not in x['user'] and [j for j,f in enumerate(x['facts']) if v in f]==[i]
    table=[];summary={};allsets={}
    for arm in ('v9','v10','hybrid'):
        cases=[]; times=[]; scores=0; timings=[]; allsets[arm]=[]
        for seed in (784, 1019):
            responses=load(d/f'{arm}-{seed}.jsonl');assert len(responses)==len(q)
            for i,(x,r) in enumerate(zip(q,responses),1):
                assert (r['pair'],r['user'])==(i,x['user']);raw=r['recall'];assert len(raw.encode())<=4096
                text=raw.partition('permission):\n')[2];assert text or not raw
                got={s for s in text.splitlines() if s and not s.startswith('[')};assert got<=facts
                if seed!=784:
                    cases[i-1]['stable']=int(got==allsets[arm][i-1]);continue
                allsets[arm].append(got);kind=x['type'];f=x['facts'];want=set(f[:{'explicit':1,'none':0}.get(kind,2)])
                pos=lambda s:str(f.index(s)) if s in f else 'x'
                row=dict(pair=i,arm=arm,kind=kind,question=x['user'],got=''.join(sorted(map(pos,got))),
                    required=int(bool(want) and want<=got),clean=int(bool(want) and want==got),extra=int(bool(want) and bool(got-want)),
                    outside=int(bool(got-set(f))),abstain=int(not want and not got),empty=int(not got),correct=int(got==want),
                    stable=0,missing_hint=int('缺少完整记录' in raw),scored=len(r['scores']))
                if r['scores']:
                    assert len(r['scores'])<=8 and arm=='hybrid';scores+=1;timings.append(r['ns']/1e6)
                times.append(r['ns']/1e6);cases.append(row);table.append(row)
        fields=('required','clean','extra','outside','abstain','empty','stable','correct','missing_hint')
        pct=lambda seq:{k:round(sorted(seq)[math.ceil(len(seq)*p)-1],3) for k,p in [('p50',.50),('p95',.95)]} if seq else None
        summary[arm]=dict(n=len(q),**{field:sum(r[field] for r in cases) for field in fields},model_calls=scores,
            ms=pct(times),inferred_ms=pct(timings),load_ms=round(load(d/f'{arm}-784.jsonl')[0]['loadNs']/1e6,2),
            exact_by_type={tag:sum(r['correct'] for r in cases if r['kind']==tag) for tag in tags})
    for left,right in [('v9','v10'),('v9','hybrid'),('v10','hybrid')]:
        x,y=([r['correct'] for r in table if r['arm']==arm] for arm in (left,right))
        summary[left+'-to-'+right]=dict(improved=[i+1 for i,(a,b) in enumerate(zip(x,y)) if b>a],lost=[i+1 for i,(a,b) in enumerate(zip(x,y)) if a>b],changed_set=sum(a!=b for a,b in zip(allsets[left],allsets[right])))
    with (d/'cases.csv').open('w',newline='') as f:
        w=csv.DictWriter(f,fieldnames=list(table[0]));w.writeheader();w.writerows(table)
    (d/'summary.json').write_text(json.dumps(summary,indent=2)+'\n')
    for k,v in summary.items():print(k,v)
if __name__=='__main__':audit(Path(sys.argv[1]))
