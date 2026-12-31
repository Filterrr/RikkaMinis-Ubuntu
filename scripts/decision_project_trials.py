#!/usr/bin/env python3
"""Local first-decision notebook. No app access, uploads, provenance claims or rollout decision."""
import argparse
import json
import sys
from pathlib import Path

import collect_project_trials as book
from audit_project_trials import ERRORS, check_slots, measure_apk
from compare_project_trials import ARMS, compare, rate
from verify_project_trial_manifest import COMMIT, digest, require
from verify_project_trial_records import sha, strict_json


def summarize(pairs):
    """All questions count; compare retrieval only where both arms had an opportunity."""
    require(bool(pairs), 'empty')
    matched = []
    for p in pairs:
        both = all(r['route'] == 'request' for r in p.values())
        # This is a projection for the existing paired comparator, not a new raw observation.
        # Ineligible pairs stay in all other denominators, including both sorts of questions.
        matched.append({a: dict(r, has_target=int(both and r['has_target'])) for a, r in p.items()})
    stats = compare(matched)
    n = len(pairs)
    targeted = [p for p in pairs if p['baseline']['has_target']]
    eligible = [p for p in targeted if all(r['route'] == 'request' for r in p.values())]
    answered = [p for p in pairs if all(r['answered'] for r in p.values())]
    clear = [p for p in pairs if not p['baseline']['ambiguous']]
    stats['opportunities'] = dict(targeted=len(targeted), paired_recall=len(eligible),
                                  target_pairs_excluded=len(targeted) - len(eligible),
                                  paired_latency=len(answered), excluded_latency=n - len(answered))
    stats['routes'] = {b + '_' + f: sum(p['baseline']['route'] == b and p['feedback']['route'] == f
                                       for p in pairs) for b in ('local', 'request') for f in ('local', 'request')}
    for arm in ARMS:
        rows = [p[arm] for p in pairs]
        local = [r for r in rows if r['route'] == 'local']
        stats[arm].update(local_questions=len(local), local_on_clear=sum(not r['ambiguous'] for r in local),
                          local_with_target=sum(r['has_target'] for r in local),
                          request_questions=sum(r['asked'] for r in rows) - len(local),
                          exposed_recall=rate(rows, lambda r: r['has_target'] and r['route'] == 'request', 'hit'),
                          paired_correction=rate([p[arm] for p in answered], lambda _: True, 'corrected'))
    # Do not infer improvement from a shrinking answer denominator (or more local blocks).
    def changes(subset, objective):
        d = [int(objective(p['feedback'])) - int(objective(p['baseline'])) for p in subset]
        return dict(n=len(d), gained=d.count(1), lost=d.count(-1), tied=d.count(0))
    stats['matched_changes'] = dict(
        clear_answer_without_correction=changes(clear, lambda r: r['answered'] and not r['corrected']),
        clear_no_question=changes(clear, lambda r: not r['asked']),
        necessary_question=changes([p for p in pairs if p['baseline']['ambiguous']], lambda r: r['asked']),
        recall_hit=changes(eligible, lambda r: r['hit']),
        answers_without_correction=changes(answered, lambda r: not r['corrected']))
    return stats


def report(root, pin, source_commit, apk_sha256=None, apk=None):
    """Rebuild from the complete local receipt chain, never from supplied aggregates."""
    result = dict(protocol=book.DECISIONS, status='incomplete_or_inconsistent', approved=False,
                  evidence_ok=False, authenticity_verified=False, policy_changed=False, stage='inputs')
    try:
        digest(pin)
        require(isinstance(source_commit, str) and COMMIT.fullmatch(source_commit), 'source')
        require((apk is None) != (apk_sha256 is None), 'one independent APK reference')
        if apk is not None:
            apk_sha256 = measure_apk(apk)
        digest(apk_sha256)
        with book.locked(root):
            result['stage'] = 'registration'
            raw = book.read_file(root, 'plan.json', book.MAX_PLAN)
            require(sha(raw) == pin, 'pin')
            plan = strict_json(raw)
            book.exact(plan, {'study_id', 'registered_at', 'spec', 'protocol'}, 'plan')
            require(plan['protocol'] == book.DECISIONS, 'protocol')
            spec = plan['spec']
            book.validate(spec)
            result['declared_kind'] = spec['data_kind']
            result['stage'] = 'build'
            require(spec['build'] == dict(source_commit=source_commit, apk_sha256=apk_sha256), 'build')
            result['stage'] = 'inventory'
            check_slots(root, len(spec['tasks']) * 2, result)
            result['stage'] = 'receipts'
            _, done, pending = book.walk(root, pin, decisions=True)
            require(pending is None, 'pending')
            pairs = []
            for i in range(0, len(done), 2):
                pair = {item['arm']: metrics for item, _, metrics in done[i:i+2]}
                require(set(pair) == set(ARMS), 'pair')
                pairs.append(pair)
        stats = summarize(pairs)
        cut = (len(pairs) + 1) // 2
        phases = {'first': summarize(pairs[:cut]), 'last': summarize(pairs[cut:]) if cut < len(pairs) else None}
        order = {'baseline_first': summarize(pairs[::2]),
                 'feedback_first': summarize(pairs[1::2]) if len(pairs) > 1 else None}
        clear = stats['matched_changes']['clear_answer_without_correction']['n']
        enough = clear >= 30 and len(pairs)-clear >= 10 and stats['opportunities']['paired_recall'] >= 10 and \
            stats['opportunities']['paired_latency'] >= 20
        result.update(status='locally_consistent_only', stage='complete', metrics=stats, phases=phases,
                      order=order, minimum_coverage=enough, source='operator_entered_decisions',
                      recommendation='collect_verified_conditions' if enough else 'collect_more_pairs')
    except ERRORS:
        pass  # No partial statistics, paths, task labels or parser errors in CLI output.
    return result


class Parser(argparse.ArgumentParser):
    def error(self, message):
        super().error('invalid first-decision arguments or notebook; no policy change')


def main():
    parser = Parser(description=__doc__, allow_abbrev=False)
    commands = parser.add_subparsers(dest='action', required=True)
    for action in ('register', 'status', 'start', 'record', 'report'):
        cmd = commands.add_parser(action, allow_abbrev=False)
        cmd.add_argument('directory', type=Path)
        if action == 'register':
            cmd.add_argument('spec', type=Path)
            cmd.add_argument('--ack-manual-real', action='store_true')
        else:
            cmd.add_argument('--plan', required=True)
        if action == 'report':
            cmd.add_argument('--source-commit', required=True)
            ref = cmd.add_mutually_exclusive_group(required=True)
            ref.add_argument('--apk', type=Path)
            ref.add_argument('--apk-sha256')
    args = parser.parse_args()
    try:
        root = args.directory.absolute()
        if args.action == 'register':
            f = args.spec.absolute()
            spec = strict_json(book.read_file(f.parent, f.name, book.MAX_PLAN))
            result = book.register(root, spec, args.ack_manual_real, decisions=True)
        elif args.action == 'report':
            result = report(root, args.plan, args.source_commit, args.apk_sha256, args.apk)
        else:
            row = None
            if args.action == 'record':
                buf = sys.stdin.buffer
                raw = buf.readline(100) if buf.isatty() else buf.read(100)
                row = raw.decode('ascii').removesuffix('\n').removesuffix('\r')
            result = book.step(root, args.plan, args.action, row, decisions=True)
    except ERRORS:
        parser.error('invalid')
    print(json.dumps(dict(result, protocol=book.DECISIONS), allow_nan=False, indent=2))
    return int(args.action == 'report' and result['status'] != 'locally_consistent_only')


if __name__ == '__main__':
    raise SystemExit(main())
