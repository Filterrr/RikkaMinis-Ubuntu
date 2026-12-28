import io
import unittest

from compare_project_trials import FIELDS, compare, read_pairs


def evaluate(*rows):
    return compare(read_pairs(io.StringIO('\n'.join([','.join(FIELDS), *rows]))))


class TrialTest(unittest.TestCase):
    before = '1,baseline,0,0,1,1,1,0,240'
    after = '1,feedback,0,0,1,0,1,1,260'

    def test_denominators_and_paired_time(self):
        report = evaluate(self.before, self.after, '2,baseline,1,1,0,0,0,0,',
                          '2,feedback,1,0,1,0,0,0,1', '3,baseline,0,0,0,0,1,0,',
                          '3,feedback,0,1,0,0,1,0,')
        self.assertEqual(3, report['pairs'])
        self.assertEqual(1, report['baseline']['unanswered_without_question'])
        self.assertEqual(1, report['baseline']['correction']['n'])
        self.assertEqual(2, report['feedback']['correction']['n'])
        delta = report['feedback_minus_baseline']
        self.assertEqual(50, delta['false_clarification_pp'])
        self.assertEqual(-100, delta['ambiguity_caught_pp'])
        self.assertEqual(50, delta['recall_hit_pp'])
        self.assertEqual(20, delta['p50_ms'])
        self.assertEqual(20, delta['p95_ms'])

    def test_missing_denominators_do_not_look_like_zero(self):
        report = evaluate('1,baseline,1,1,0,0,0,0,', '1,feedback,1,1,0,0,0,0,')
        for key in ('correction_pp', 'false_clarification_pp', 'recall_hit_pp', 'p95_ms'):
            self.assertIsNone(report['feedback_minus_baseline'][key])

    def test_reject_unmatched_or_repeated_rows(self):
        for rows in ((), (self.before,), (self.before, self.after, self.after),
                     (self.before, '1,feedback,1,0,1,0,1,1,1'),
                     (self.before, '1,feedback,0,0,1,0,0,0,1')):
            with self.assertRaises(ValueError):
                evaluate(*rows)

    def test_reject_invalid_or_identifying_fields(self):
        for invalid in ('0,1,1,0,1,0,1', '0,0,0,1,1,0,', '0,0,0,0,1,0,99', '0,0,1,0,0,1,10',
                        '0,0,1,0,1,1,-1', '0,0,1,0,1,1,', '0,0,1,0,1,1,1,private', '0,0,1'):
            with self.assertRaises(ValueError):
                evaluate(self.before, '1,feedback,' + invalid)
        with self.assertRaisesRegex(ValueError, 'numeric pair'):
            evaluate(self.before, self.after.replace('1,feedback', 'user@example.com,feedback'))

    def test_nearest_rank_not_interpolated(self):
        rows = [f'{i},{arm},0,0,1,0,0,0,{i}' for i in range(1, 21) for arm in ('baseline', 'feedback')]
        self.assertEqual({'n': 20, 'p50': 10, 'p95': 19}, evaluate(*rows)['baseline']['paired_first_text_ms'])


if __name__ == '__main__':
    unittest.main()
