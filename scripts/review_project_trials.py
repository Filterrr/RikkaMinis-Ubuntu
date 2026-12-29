#!/usr/bin/env python3
"""Conservative review of matched trials. No network access or automatic policy changes."""
from compare_project_trials import compare, read_pairs
import argparse
import csv
import json
from math import comb
from pathlib import Path


def review(pairs):
    stats = compare(pairs)
    # Primary outcome: on a clear request, the operator labelled the response
    # as an answer that needed no correction. Not a measure of objective truth.
    clear = [p for p in pairs if not p['baseline']['ambiguous']]
    ambiguous = [p for p in pairs if p['baseline']['ambiguous']]
    def good(r):
        return bool(r['answered'] and not r['corrected'])
    def discordant(rows, metric):
        changes = [int(metric(p['feedback'])) - int(metric(p['baseline'])) for p in rows]
        up = changes.count(1)
        down = changes.count(-1)
        n = up + down
        prob = min(1.0, 2 * sum(comb(n, i) for i in range(min(up, down) + 1)) / 2**n)
        return dict(n=len(rows), improved=up, lost=down, two_sided_exact_p=prob)
    main = discordant(clear, good)
    questions = discordant(ambiguous, lambda r: r['asked'])
    hits = discordant([p for p in pairs if p['baseline']['has_target']], lambda r: r['hit'])
    time = stats['baseline']['paired_first_text_ms']
    guards = {
        'paired_coverage': len(clear) >= 30 and len(ambiguous) >= 10 and hits['n'] >= 10 and time['n'] >= 20,
        'clear_answer_gain': main['improved'] > main['lost'] and main['two_sided_exact_p'] < .05,
        'no_more_false_questions': stats['feedback']['false_clarification']['count'] <= stats['baseline']['false_clarification']['count'],
        'no_more_unanswered': stats['feedback']['unanswered_without_question'] <= stats['baseline']['unanswered_without_question'],
        'no_fewer_needed_questions': questions['improved'] >= questions['lost'],
        'no_fewer_hits': hits['improved'] >= hits['lost'],
        'paired_p95_within_budget': time['n'] > 0 and stats['feedback']['paired_first_text_ms']['p95'] <= time['p95'] * 1.1 + 100,
    }
    decision = ('collect_more_pairs' if not guards['paired_coverage'] else
                'review_for_limited_trial' if all(guards.values()) else 'retain_or_restore_baseline')
    return dict(recommendation=decision, changed_policy=False, gates=guards,
                clear_uncorrected_answer=main, appropriate_questions=questions, target_hits=hits, metrics=stats)


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('labels', type=Path, help='same anonymous, manually labelled CSV as compare_project_trials.py')
    args = cli.parse_args()
    try:
        with args.labels.open(encoding='utf-8-sig', newline='') as f:
            result = review(read_pairs(f))
    except (OSError, csv.Error, UnicodeError, ValueError):
        cli.error('Invalid, missing or incomplete paired observations')
    print(json.dumps(result, allow_nan=False, indent=2))


if __name__ == '__main__':
    main()
