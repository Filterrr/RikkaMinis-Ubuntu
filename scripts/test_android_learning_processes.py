"""Synthetic host-only process-witness checks, never device execution evidence."""
import importlib.util,json,sys,tempfile,unittest,uuid
from pathlib import Path
S=Path(__file__).parent/'android-learning'
sys.path.insert(0,str(S))
import verification as v

class ProcessWitnessTests(unittest.TestCase):
    def fixture(self,root):
        (root/'processes').mkdir()
        base={k:str(uuid.uuid4()) for k in ('recordId','confirmationId','version')}
        base['fingerprint']='a'*64
        self.run_id=str(uuid.uuid4())
        self.nonces={phase:str(uuid.uuid4()) for phase in v.PROCESS_PHASES}
        base['runId']=self.run_id
        values=[]
        for i,(stage,phase) in enumerate(v.PROCESS_PHASES.items()):
            value={**base,'pid':123+i,'processToken':str(uuid.uuid4()),'phase':phase,'nonce':self.nonces[stage]}
            (root/'processes'/(phase+'.json')).write_text(json.dumps(value));values.append(value)
        return values
    def test_exact_three_independent_processes(self):
        with tempfile.TemporaryDirectory() as t:
            root=Path(t);self.fixture(root)
            self.assertEqual(v.validate_process_witnesses(root,self.run_id,self.nonces)['pids'],[123,124,125])
            self.assertEqual(set(v.report_files(root,v.RUN_FILES)),{'processes/seeded.json','processes/revoked.json','processes/complete.json'})
    def test_pid_token_record_fingerprint_phase_and_shape(self):
        for field,change in (('pid',123),('processToken','same'),('recordId','different'),('fingerprint','x'),('phase','seeded'),('extra',True),('pid',True),('version',None)):
            with self.subTest(field=field,change=change),tempfile.TemporaryDirectory() as t:
                root=Path(t);values=self.fixture(root);value=values[1]
                if change=='same':value[field]=values[0][field]
                elif change=='different':value[field]=str(uuid.uuid4())
                else:value[field]=change
                (root/'processes/revoked.json').write_text(json.dumps(value))
                with self.assertRaises((v.VerificationError,ValueError,TypeError,AttributeError)):v.validate_process_witnesses(root,self.run_id,self.nonces)
    def test_missing_oversize_duplicate_and_symlink(self):
        for kind in ('missing','oversize','duplicate','symlink'):
            with self.subTest(kind=kind),tempfile.TemporaryDirectory() as t:
                root=Path(t);self.fixture(root);path=root/'processes/complete.json'
                if kind=='missing':path.unlink()
                elif kind=='oversize':path.write_text(' '*8193)
                elif kind=='duplicate':path.write_text(path.read_text()[:-1]+',"pid":999}')
                else:path.unlink();path.symlink_to(root/'processes/seeded.json')
                with self.assertRaises((v.VerificationError,ValueError)):v.validate_process_witnesses(root,self.run_id,self.nonces)
    def test_extra_or_wrong_stage_file_rejected(self):
        for name in ('old.json','nested/seeded.json'):
            with self.subTest(name=name),tempfile.TemporaryDirectory() as t:
                root=Path(t);self.fixture(root);path=root/'processes'/name;path.parent.mkdir(exist_ok=True);path.write_text('{}')
                with self.assertRaises(v.VerificationError):v.report_files(root,v.RUN_FILES)

    def test_run_replay_wrong_challenge_and_noncanonical_uuid_rejected(self):
        for kind in ('run','nonce','reused','missing','uppercase','swapped','old-triple'):
            with self.subTest(kind=kind),tempfile.TemporaryDirectory() as t:
                root=Path(t);values=self.fixture(root)
                if kind=='run':self.run_id=str(uuid.uuid4())
                elif kind=='nonce':self.nonces['restart']=str(uuid.uuid4())
                elif kind=='reused':self.nonces['restart']=self.nonces['seed']
                elif kind=='missing':del self.nonces['restart']
                elif kind=='swapped':self.nonces['seed'],self.nonces['restart']=self.nonces['restart'],self.nonces['seed']
                elif kind=='old-triple':
                    self.run_id=str(uuid.uuid4());self.nonces={k:str(uuid.uuid4()) for k in v.PROCESS_PHASES}
                else:
                    values[0]['runId']=values[0]['runId'].upper()
                    (root/'processes/seeded.json').write_text(json.dumps(values[0]))
                with self.assertRaises((v.VerificationError,ValueError)):
                    v.validate_process_witnesses(root,self.run_id,self.nonces)

    def test_exact_file_set_checked_by_witness_validator(self):
        with tempfile.TemporaryDirectory() as t:
            root=Path(t);self.fixture(root);(root/'processes/old.json').write_text('{}')
            with self.assertRaises(v.VerificationError):
                v.validate_process_witnesses(root,self.run_id,self.nonces)

if __name__=='__main__':unittest.main()
