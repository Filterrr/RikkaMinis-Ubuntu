import io
import unittest
from compare_project_trials import read_pairs, FIELDS
from review_project_trials import review

class ReviewTest(unittest.TestCase):
    @staticmethod
    def run_fixture(mode='gain', count=40):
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
        return review(read_pairs(io.StringIO('\n'.join(rows))))

    def test_small_sample_is_not_evidence(self):
        self.assertEqual('collect_more_pairs', self.run_fixture(count=12)['recommendation'])

    def test_inconclusive_or_regression(self):
        for mode in ('tie', 'slow', 'miss', 'unsafe'):
            result = self.run_fixture(mode)
            self.assertEqual('retain_or_restore_baseline', result['recommendation'], mode)
            self.assertFalse(result['changed_policy'])

    def test_only_recommend_a_trial_never_activate_one(self):
        result = self.run_fixture()
        self.assertTrue(all(result['gates'].values()))
        self.assertEqual(10, result['clear_uncorrected_answer']['improved'])
        self.assertEqual(2/1024, result['clear_uncorrected_answer']['two_sided_exact_p'])
        self.assertEqual('review_for_limited_trial', result['recommendation'])
        self.assertFalse(result['changed_policy'])

if __name__ == '__main__':
    unittest.main()
