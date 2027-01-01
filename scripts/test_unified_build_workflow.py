"""Offline contract checks for the unified GitHub Actions workflow."""
import json
from pathlib import Path
import re
import runpy
import tempfile
import unittest
from unittest import mock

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
        self.assertIn("run-name: Build ${{ inputs.target || 'all' }}", HEADER)

    def test_upstream_learning_guards_share_the_same_entry(self):
        for path in ('scripts/test_android_learning_verification.py', 'scripts/android-learning/**',
                     'verification/android-learning/**'):
            self.assertIn(f"- '{path}'", HEADER)
        self.assertIn("python3 -m unittest discover -s scripts -p 'test_android_learning_verification.py'",
                      JOBS['workflow-check'])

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
                    'python tests/package_smoke.py', '--static-only',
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
        self.assertIn('python3 scripts/test_shared_regression_inputs.py', JOBS['workflow-check'])
        for path in ('scripts/test_shared_regression_inputs.py', 'scripts/test_shared_group_routing.py', 'scripts/test_shared_execution.py', 'scripts/p1-regression/**',
                     'scripts/run_subagent_tests.sh', 'scripts/test-turn-intent-jvm.sh',
                     'scripts/subagent-no-token-regression/**'):
            self.assertIn(f"- '{path}'", HEADER)
        self.assertIn('./gradlew :shared-core:test testReleaseUnitTest --stacktrace', JOBS['checks'])

    def test_unpacked_validation_stays_static_and_platform_local(self):
        self.assertIn("python3 -m unittest discover -s src/desktop/tests -p 'test_package_smoke.py'", JOBS['workflow-check'])
        self.assertIn('actions/setup-python@', DESKTOP)
        self.assertEqual(re.findall(r'(?m)^            unpacked: (.+)$', DESKTOP),
                         ['dist/win-unpacked', 'dist/linux-unpacked', 'dist/mac-arm64/RikkaMinis.app'])
        self.assertIn("python tests/package_smoke.py --unpacked '${{ matrix.unpacked }}' --output package-check --static-only", DESKTOP)
        self.assertIn('src/desktop/package-check/', DESKTOP)
        self.assertNotIn('--no-sandbox', DESKTOP)

    def test_delivery_tool_changes_trigger_the_same_workflow_and_negative_tests(self):
        for filename in ('scripts/desktop_delivery.py', 'scripts/desktop_acceptance.py', 'scripts/desktop_extracted.py',
                         'scripts/acceptance_process.py', 'tests/test_desktop_delivery.py', 'tests/test_acceptance_process.py'):
            self.assertIn("- '" + filename + "'", HEADER)
        self.assertIn("python3 -m unittest discover -s tests -p 'test_desktop_delivery.py'", JOBS['workflow-check'])
        self.assertIn("python3 -m unittest discover -s tests -p 'test_acceptance_process.py'", JOBS['workflow-check'])

    def test_prompt_context_is_an_executed_desktop_gate(self):
        self.assertIn("- 'scripts/test_shared_prompt_context.py'", HEADER)
        command = 'python ../../scripts/test_shared_prompt_context.py'
        steps = re.findall(r'^      - (.*?)(?=^      - |\Z)', DESKTOP, re.M | re.S)
        gates = [step for step in steps if re.search(r'^        run: ' + re.escape(command) + r'$', step, re.M)]
        self.assertEqual(len(gates), 1, 'Require a real run step, not a comment or documentation')
        self.assertNotRegex(gates[0], r'(?m)^        (?:if|continue-on-error|working-directory):')
        ordered = ['actions/setup-java@', "java-version: '17'", 'actions/setup-python@',
                   ':shared-core:test :service:test :service:installDist', command, 'npm ci']
        offsets = [DESKTOP.index(marker) for marker in ordered]
        self.assertEqual(offsets, sorted(offsets))
        self.assertIn('working-directory: src/desktop', DESKTOP)

    def test_prompt_context_harness_relocates_and_compiles_canonical_sources(self):
        # Execute the entry point after moving it, without starting Java in this Python contract.
        with tempfile.TemporaryDirectory(prefix='prompt-harness-contract-') as temporary:
            root = Path(temporary) / 'standalone-source'
            script = root / 'scripts/test_shared_prompt_context.py'
            script.parent.mkdir(parents=True)
            script.write_bytes((ROOT / 'scripts/test_shared_prompt_context.py').read_bytes())
            lib = root / 'cached-gradle/lib'
            lib.mkdir(parents=True)
            for name in ('kotlin-stdlib', 'junit', 'hamcrest-core'):
                (lib / (name + '-1.0.jar')).touch()
            helper = mock.Mock()
            helper.gradle_lib.return_value = lib
            with mock.patch.dict('sys.modules', {'test_shared_group_routing': helper}), \
                    mock.patch('subprocess.run') as run, mock.patch('builtins.print'):
                module = runpy.run_path(str(script))
                self.assertEqual(module['ROOT'], root)
                module['main']()
            self.assertEqual(run.call_count, 2)
            compile_call, junit_call = run.call_args_list
            compiler = compile_call.args[0]
            self.assertIn('org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', compiler)
            self.assertEqual(compiler[compiler.index('-jvm-target') + 1], '17')
            sources = [Path(path).relative_to(root).as_posix() for path in compiler if str(path).endswith('.kt')]
            app = 'src/android/app/src/'
            self.assertCountEqual(sources, [
                'src/shared/core/src/main/kotlin/com/openminis/core/PromptContext.kt',
                'src/shared/core/src/test/kotlin/com/openminis/core/PromptContextTest.kt',
                app + 'main/java/com/openminis/app/agent/' + 'SystemPromptAssembler' + '.kt',
                app + 'test/java/com/openminis/app/ProductionSources.kt',
                *[app + 'test/java/com/openminis/app/agent/' + name + '.kt' for name in (
                    'SystemPromptAssemblerTest', 'SystemPromptAssemblerWiringTest', 'PromptContextCompatibilityTest')],
            ])
            junit = junit_call.args[0]
            self.assertEqual(junit[junit.index('org.junit.runner.JUnitCore') + 1:], [
                'com.openminis.core.PromptContextTest',
                'com.openminis.app.agent.SystemPromptAssemblerTest',
                'com.openminis.app.agent.SystemPromptAssemblerWiringTest',
                'com.openminis.app.agent.PromptContextCompatibilityTest',
            ])
            for call in (compile_call, junit_call):
                self.assertEqual(call.kwargs, {'check': True, 'cwd': root})

    def test_shared_tools_is_an_executed_portable_gate(self):
        self.assertIn("- 'scripts/test_shared_tools.py'", HEADER)
        command = 'python ../../scripts/test_shared_tools.py'
        steps = re.findall(r'^      - (.*?)(?=^      - |\Z)', DESKTOP, re.M | re.S)
        gates = [step for step in steps if re.search(r'^        run: ' + re.escape(command) + r'$', step, re.M)]
        self.assertEqual(len(gates), 1)
        self.assertNotRegex(gates[0], r'(?m)^        (?:if|continue-on-error|working-directory):')
        ordered = [':shared-core:test :service:test :service:installDist', command, 'npm ci']
        offsets = [DESKTOP.index(marker) for marker in ordered]
        self.assertEqual(offsets, sorted(offsets))
        harness = (ROOT / 'scripts/test_shared_tools.py').read_text(encoding='utf-8')
        for name in ('ToolProtocol', 'WorkspaceToolPolicy', 'StreamCompletionTest',
                     'McpResourcePolicy', 'McpResourcePolicyTest'):
            self.assertIn(name, harness)
        self.assertIn("'-jvm-target', '17'", harness)
        self.assertIn('org.junit.runner.JUnitCore', harness)

    def test_shared_mcp_gate_relocates_compiles_and_executes_canonical_tests(self):
        with tempfile.TemporaryDirectory(prefix='mcp-harness-contract-') as temporary:
            root = Path(temporary) / 'standalone-source'
            script = root / 'scripts/test_shared_tools.py'
            script.parent.mkdir(parents=True)
            script.write_bytes((ROOT / 'scripts/test_shared_tools.py').read_bytes())
            cache = root / 'cached-gradle'
            lib = cache / 'wrapper/lib'
            lib.mkdir(parents=True)
            deps = cache / 'caches/modules-2/files-2.1'
            deps.mkdir(parents=True)
            for name in ('kotlin-stdlib-2.1.0.jar', 'kotlin-test-2.1.0.jar',
                         'kotlin-test-junit-2.1.0.jar', 'kotlinx-serialization-core-jvm-1.7.3.jar',
                         'kotlinx-serialization-json-jvm-1.7.3.jar', 'junit-4.13.2.jar',
                         'hamcrest-core-1.3.jar', 'annotations-13.0.jar'):
                (deps / name).touch()
            helper = mock.Mock()
            helper.gradle_lib.return_value = lib
            with mock.patch.dict('sys.modules', {'test_shared_group_routing': helper}), \
                    mock.patch.dict('os.environ', {'GRADLE_USER_HOME': str(cache)}), \
                    mock.patch('subprocess.run') as run, mock.patch('builtins.print'):
                module = runpy.run_path(str(script))
                self.assertEqual(module['ROOT'], root)
                module['main']()
            self.assertEqual(run.call_count, 2)
            compiler, junit = (call.args[0] for call in run.call_args_list)
            core = 'src/shared/core/src/'
            sources = [Path(path).relative_to(root).as_posix() for path in compiler
                       if str(path).endswith('.kt')]
            self.assertCountEqual(sources, [
                core + 'main/kotlin/com/openminis/app/data/model/ThinkingLevel.kt',
                *[core + 'main/kotlin/com/openminis/core/' + name + '.kt' for name in (
                    'ProviderProtocol', 'ToolProtocol', 'WorkspaceToolPolicy', 'McpResourcePolicy')],
                *[core + 'test/kotlin/com/openminis/core/' + name + '.kt' for name in (
                    'ToolProtocolTest', 'WorkspaceToolPolicyTest', 'StreamCompletionTest', 'McpResourcePolicyTest')],
            ])
            self.assertEqual(junit[junit.index('org.junit.runner.JUnitCore') + 1:], [
                'com.openminis.core.' + name for name in (
                    'ToolProtocolTest', 'WorkspaceToolPolicyTest', 'StreamCompletionTest', 'McpResourcePolicyTest')
            ])
            self.assertEqual(compiler[compiler.index('-jvm-target') + 1], '17')
            for call in run.call_args_list:
                self.assertEqual(call.kwargs, {'check': True, 'cwd': root})

    def test_shared_palette_is_an_executed_portable_gate(self):
        self.assertIn("- 'scripts/test_shared_palette.py'", HEADER)
        command = 'python ../../scripts/test_shared_palette.py'
        steps = re.findall(r'^      - (.*?)(?=^      - |\Z)', DESKTOP, re.M | re.S)
        gates = [step for step in steps if re.search(r'^        run: ' + re.escape(command) + r'$', step, re.M)]
        self.assertEqual(len(gates), 1)
        self.assertNotRegex(gates[0], r'(?m)^        (?:if|continue-on-error|working-directory):')
        ordered = [':shared-core:test :service:test :service:installDist', command, 'npm ci']
        offsets = [DESKTOP.index(marker) for marker in ordered]
        self.assertEqual(offsets, sorted(offsets))
        with tempfile.TemporaryDirectory(prefix='palette-harness-contract-') as temporary:
            root = Path(temporary) / 'standalone-source'
            script = root / 'scripts/test_shared_palette.py'
            script.parent.mkdir(parents=True)
            script.write_bytes((ROOT / 'scripts/test_shared_palette.py').read_bytes())
            lib = root / 'cached-gradle/lib'
            lib.mkdir(parents=True)
            for name in ('kotlin-stdlib', 'junit', 'hamcrest-core'):
                (lib / (name + '-1.0.jar')).touch()
            helper = mock.Mock()
            helper.gradle_lib.return_value = lib
            with mock.patch.dict('sys.modules', {'test_shared_group_routing': helper}), \
                    mock.patch('subprocess.run') as run, mock.patch('builtins.print'):
                module = runpy.run_path(str(script))
                self.assertEqual(module['ROOT'], root)
                module['main']()
            self.assertEqual(run.call_count, 2)
            compiler, junit = (call.args[0] for call in run.call_args_list)
            self.assertCountEqual([Path(path).relative_to(root).as_posix() for path in compiler
                                   if str(path).endswith('.kt')], [
                'src/shared/core/src/main/kotlin/com/openminis/core/design/PorcelainTokens.kt',
                'src/android/app/src/test/java/com/openminis/app/ProductionSources.kt',
                'src/android/app/src/test/java/com/openminis/app/ui/PorcelainStackPresentationTest.kt',
            ])
            self.assertEqual(junit[junit.index('org.junit.runner.JUnitCore') + 1:], [
                'com.openminis.app.ui.PorcelainStackPresentationTest'])
            self.assertEqual(compiler[compiler.index('-jvm-target') + 1], '17')
            for call in run.call_args_list:
                self.assertEqual(call.kwargs, {'check': True, 'cwd': root})

    def test_package_script_contract(self):
        package = ROOT / 'src/desktop/package.json'
        if not package.exists() and not (ROOT / 'src').exists():
            self.skipTest('workflow-only checkout')
        scripts = json.loads(package.read_text(encoding='utf-8'))['scripts']
        self.assertIn('electron-builder --publish never', scripts['dist'])
        self.assertIn('host.test.cjs', scripts['test'])
        self.assertIn('group-picker.test.cjs', scripts['test'])
        self.assertIn('subagent-ui.test.cjs', scripts['test'])
        self.assertIn('form-focus.test.cjs', scripts['test'])
        self.assertIn('tools-ui.test.cjs', scripts['test'])
        self.assertIn('mcp-resources-ui.test.cjs', scripts['test'])
        self.assertIn('python ../../scripts/test_shared_group_routing.py', DESKTOP)
        self.assertIn('python ../../scripts/test_shared_execution.py', DESKTOP)
        self.assertIn('runtime.cjs', scripts['runtime'])


if __name__ == '__main__':
    unittest.main()
