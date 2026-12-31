"""Offline contract checks for the unified GitHub Actions workflow."""
import json
from pathlib import Path
import re
import unittest

try:
    import yaml
except ImportError:
    yaml = None

ROOT = Path(__file__).resolve().parents[1]
WORKFLOW = (ROOT / '.github/workflows/build-apk.yml').read_text(encoding='utf-8')
HEADER, BODY = WORKFLOW.split('\njobs:\n', 1)
JOBS = dict(re.findall(r'^  ([\w-]+):\n(.*?)(?=^  [\w-]+:|\Z)', BODY, re.M | re.S))
DESKTOP = JOBS['desktop']


class UnifiedBuild(unittest.TestCase):
    @unittest.skipUnless(yaml, 'optional PyYAML not installed')
    def test_yaml(self):
        doc = yaml.load(WORKFLOW, Loader=yaml.BaseLoader)  # Keep 'on' a string.
        self.assertEqual(set(doc['jobs']), set(JOBS))
        self.assertEqual(doc['on']['workflow_dispatch']['inputs']['target']['options'],
                         ['all', 'mobile', 'desktop'])
        self.assertEqual(len(doc['jobs']['desktop']['strategy']['matrix']['include']), 3)

    def test_triggers_and_concurrency(self):
        for path in ('src/android/**', 'src/desktop/**', 'src/shared/**', 'assets/launcher-p2/**',
                     'deps/**', '.github/workflows/build-apk.yml', 'scripts/test_unified_build_workflow.py'):
            self.assertIn(f"- '{path}'", HEADER)
        self.assertIn('branches: [ main ]', HEADER)
        self.assertIn('required: false\n        default: all\n        options: [all, mobile, desktop]', HEADER)
        self.assertIn("inputs.target == 'desktop' && 'build-desktop' || 'build-apk'", HEADER)
        self.assertIn('cancel-in-progress: true', HEADER)

    def test_routing(self):
        self.assertIn('python3 scripts/test_unified_build_workflow.py', JOBS['workflow-check'])
        self.assertNotRegex(JOBS['workflow-check'], r'(?m)^    (needs|if):')
        excluded = []
        for job in ('prepare', 'desktop'):
            self.assertEqual(re.findall(r'^    needs: (.*)$', JOBS[job], re.M), ['workflow-check'])
            conditions = re.findall(r'^    if: (.*)$', JOBS[job], re.M)
            self.assertEqual(len(conditions), 1)
            match = re.fullmatch(r"inputs.target != '(mobile|desktop)'", conditions[0])
            self.assertIsNotNone(match)
            excluded.append(match[1])
        for target, expected in [('', (True, True)), ('all', (True, True)),
                                 ('mobile', (True, False)), ('desktop', (False, True))]:
            self.assertEqual(tuple(target != skip for skip in excluded), expected, target)

    def test_parallel_mobile_and_release_gates(self):
        for job in ('checks', 'build'):
            self.assertEqual(re.findall(r'^    needs: (.*)$', JOBS[job], re.M), ['prepare'])
            self.assertNotRegex(JOBS[job], r'(?m)^    if:')
        self.assertIn('name: checks\n', JOBS['checks'])
        self.assertIn('sha256sum --check --strict', JOBS['checks'])
        build = JOBS['build']
        markers = ['*restore', 'secrets.DEBUG_KEYSTORE_B64', 'assembleRelease', 'Verify APK signature',
                   'Verify APK contents', 'Require successful tests before APK upload',
                   '.name == "checks" and .head_sha == $sha', 'Upload APK Artifact',
                   'Stage release asset', 'Publish to Releases', 'tag_name: android-latest']
        offsets = [build.index(marker) for marker in markers]
        self.assertEqual(offsets, sorted(offsets))
        for step in ('Stage release asset', 'Publish to Releases'):
            self.assertIn(f"- name: {step}\n        if: github.ref == 'refs/heads/main'", build)
        self.assertEqual(WORKFLOW.count('contents: write'), 1)
        self.assertIn('contents: write', build)

    def test_native_matrix(self):
        rows = re.findall(r'- runner: (\S+)\s+platform: (\w+)\s+arch: (\w+)\s+'
                          r'targets: ([^\n]+)\s+extensions: ([^\n]+)', DESKTOP)
        self.assertCountEqual(rows, [
            ('windows-2022', 'win', 'x64', 'nsis zip', 'exe zip'),
            ('ubuntu-24.04', 'linux', 'x64', 'AppImage deb zip', 'AppImage deb zip'),
            ('macos-15', 'mac', 'arm64', 'dmg zip', 'dmg zip'),
        ])
        for text in ('fail-fast: false', 'runs-on: ${{ matrix.runner }}', 'shell: bash',
                     'architecture: ${{ matrix.arch }}', "node-version: '22'", "java-version: '17'"):
            self.assertIn(text, DESKTOP)

    def test_artifact_only_after_tests(self):
        self.assertNotRegex(DESKTOP + JOBS['workflow-check'],
                            r'secrets\.|contents: write|setup-go|sdkmanager|setup-android|action-gh-release|continue-on-error')
        commands = ['bash ./gradlew', ':shared-core:test :service:test :service:installDist',
                    'npm ci', 'npm test', 'node tests/settings.test.cjs renderer/settings.js',
                    'npm run runtime', './runtime/bin/java -version',
                    'npm run dist -- --${{ matrix.platform }} ${{ matrix.targets }} --${{ matrix.arch }}',
                    'assert.equal(matches.length, 1', 'artifacts/SHA256SUMS',
                    'assert.equal(await digest(', 'actions/upload-artifact', 'path: src/desktop/artifacts/',
                    'if-no-files-found: error', 'if: failure()', 'src/desktop/*-test.log']
        offsets = [DESKTOP.index(command) for command in commands]
        self.assertEqual(offsets, sorted(offsets))
        self.assertIn("CSC_IDENTITY_AUTO_DISCOVERY: 'false'", DESKTOP)
        self.assertEqual(DESKTOP.count('/build/test-results/test/*.xml'), 2)

    def test_one_entry_and_shared_source_gates(self):
        self.assertFalse((ROOT / '.github/workflows/desktop.yml').exists(), 'Do not maintain a second Desktop build workflow')
        self.assertIn('python3 scripts/generate_desktop_tokens.py --check', JOBS['workflow-check'])
        self.assertIn('python3 scripts/check_shared_core.py', JOBS['workflow-check'])
        self.assertIn('./gradlew :shared-core:test testReleaseUnitTest --stacktrace', JOBS['checks'])

    def test_package_script_contract(self):
        package = ROOT / 'src/desktop/package.json'
        if not package.exists() and not (ROOT / 'src').exists():
            self.skipTest('workflow-only checkout')
        scripts = json.loads(package.read_text(encoding='utf-8'))['scripts']
        self.assertIn('electron-builder --publish never', scripts['dist'])
        self.assertIn('host.test.cjs', scripts['test'])
        self.assertIn('runtime.cjs', scripts['runtime'])


if __name__ == '__main__':
    unittest.main()
