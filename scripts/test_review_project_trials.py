import io
import unittest
from compare_project_trials import read_pairs, FIELDS
from review_project_trials import review

class ReviewTest(unittest.TestCase):
    @staticmethod
    def run_fixture(mode='gain', count=40, verified=True):
        rows = [','.join(FIELDS)]
        for i in range(1, count + 1):
            for arm in ('baseline','feedback'):
                trial = arm == 'feedback'
                if i > 30:
                    ask = int(not (trial and mode == 'unsafe'))
                    rows.append(f'{i},{arm},1,{ask},0,0,0,0,')
                else:
                    corrected = int(i <= 10 and (not trial or mode == 'tie'))
                    time = 999 if mode == 'slow' and trial else 210
                    hit = int(not (trial and mode == 'miss'))
                    rows.append(f'{i},{arm},0,0,1,{corrected},1,{hit},{time}')
        evidence = {'status': 'matched_files_and_declared_conditions', 'data_kind': 'real'} if verified else None
        return review(read_pairs(io.StringIO('\n'.join(rows))), evidence)

    def test_small_sample_is_not_evidence(self):
        self.assertEqual('collect_more_pairs', self.run_fixture(count=12)['recommendation'])

    def test_inconclusive_or_regression(self):
        for mode, gate in (('tie', 'clear_answer_gain'), ('slow', 'paired_p95_within_budget'),
                           ('miss', 'no_fewer_hits'), ('unsafe', 'no_fewer_needed_questions')):
            result = self.run_fixture(mode)
            self.assertFalse(result['gates'][gate], mode)
            self.assertEqual('collect_verified_conditions', result['recommendation'], mode)
            self.assertFalse(result['changed_policy'])

    def test_good_numbers_without_evidence_do_not_recommend_enablement(self):
        result = self.run_fixture(verified=False)
        self.assertEqual('collect_verified_conditions', result['recommendation'])
        self.assertFalse(result['gates']['declared_conditions_and_raw_evidence'])
        self.assertFalse(result['changed_policy'])

    def test_inventory_or_old_claimed_status_cannot_open_evidence_gate(self):
        result = self.run_fixture()
        self.assertFalse(result['gates']['declared_conditions_and_raw_evidence'])
        self.assertEqual(10, result['clear_uncorrected_answer']['improved'])
        self.assertEqual(2/1024, result['clear_uncorrected_answer']['two_sided_exact_p'])
        self.assertEqual('collect_verified_conditions', result['recommendation'])
        self.assertFalse(result['changed_policy'])

    def test_forged_future_verified_flags_cannot_enable_recommendation(self):
        rows = [','.join(FIELDS)]
        for i in range(1, 41):
            for arm in ('baseline', 'feedback'):
                if i > 30:
                    rows.append(f'{i},{arm},1,1,0,0,0,0,')
                else:
                    corrected = int(i <= 10 and arm == 'baseline')
                    rows.append(f'{i},{arm},0,0,1,{corrected},1,1,210')
        pairs = read_pairs(io.StringIO('\n'.join(rows)))
        for status in ('inventory_only', 'matched_files_and_declared_conditions', 'raw_metrics_verified'):
            result = review(pairs, {'status': status, 'data_kind': 'real', 'metric_binding_verified': True})
            self.assertFalse(result['gates']['declared_conditions_and_raw_evidence'])
            self.assertEqual('collect_verified_conditions', result['recommendation'])
            self.assertFalse(result['changed_policy'])

if __name__ == '__main__':
    unittest.main()
