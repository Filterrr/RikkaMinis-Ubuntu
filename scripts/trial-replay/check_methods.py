"""Audit V32 and candidate synthetic method-note CSVs. Not user measurements."""
import csv
import itertools
import json
import sys

FIELDS = 'task case weight expected score base_hit trial_hit base_first trial_first shadow_same reset_same anchor_retained'.split()
USE = 'plain use zh width success'.split()
OTHER = 'ban revise failed revert pending ask quote if en avoid broken negative version sibling prefix other multi switch fence'.split()


def read(path):
    with open(path, encoding='utf-8', newline='') as stream:
        rows = list(csv.reader(stream))
    if not rows or rows[0] != FIELDS or len(rows) != 97:
        raise ValueError('wrong schema or row count')
    data = {}
    for cells, key in zip(rows[1:], itertools.product(['构建', 'release'], USE + OTHER, ['3', '-3'])):
        r = dict(zip(FIELDS, cells, strict=True))
        if tuple(cells[:3]) != key or r['expected'] != (key[2] if key[1] in USE else '0'):
            raise ValueError(f'invalid case {key}')
        if cells[4] not in ('0', key[2]) or cells[5] not in ('true', 'false') or cells[6] not in ('true', 'false'):
            raise ValueError(f'invalid observation {key}')
        if cells[7] != 'ITEM113' or cells[8] not in ('ITEM101', 'ITEM113') or cells[9:] != ['true'] * 3:
            raise ValueError(f'baseline/shadow/reset/anchor violation {key}')
        data[key] = r
    return data


def check(old, new):
    for key, a in old.items():
        b = new[key]
        if a['base_hit'] != b['base_hit'] or b['score'] != b['expected']:
            raise ValueError(f'drift or score mismatch {key}')
        if key[1] in USE:
            hits = ('false', 'true', 'ITEM101') if key[2] == '3' else ('true', 'false', 'ITEM113')
            if a != b or (b['base_hit'], b['trial_hit'], b['trial_first']) != hits:
                raise ValueError(f'positive control failed {key}')
        elif b['base_hit'] != b['trial_hit'] or b['base_first'] != b['trial_first']:
            raise ValueError(f'unexpected tie break {key}')
    result = {'synthetic_only': True, 'rows_per_version': len(new), 'supported_controls': 4 * len(USE)}
    for name, data in [('v32', old), ('candidate', new)]:
        errors = [r for r in data.values() if r['expected'] != r['score']]
        result[name] = {'score_errors': len(errors), 'errors_with_hit_change': sum(r['trial_hit'] != r['base_hit'] for r in errors),
                        'unexpected_hit_changes': sum(r['trial_hit'] != r['base_hit'] and r['expected'] == '0' for r in data.values())}
    if result['v32']['score_errors'] != 72 or result['v32']['errors_with_hit_change'] != 70:
        raise ValueError('V32 counterexamples not reproduced')
    return result


if __name__ == '__main__':
    a, b = sys.argv[1:]
    print(json.dumps(check(read(a), read(b)), indent=2))
