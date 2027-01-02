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
WORKFLOW_PATH = ROOT / '.github/workflows/build-apk.yml'
WORKFLOW = WORKFLOW_PATH.read_text(encoding='utf-8')
HEADER, BODY = WORKFLOW.split('\njobs:\n', 1)
JOBS = dict(re.findall(r'^  ([\w-]+):\n(.*?)(?=^  [\w-]+:|\Z)', BODY, re.M | re.S))
DESKTOP = JOBS['desktop']
RELEASE = JOBS['release']


class UnifiedBuild(unittest.TestCase):
    def test_canonical_workflow_is_the_only_unified_build_entry(self):
        directory = ROOT / '.github/workflows'
        for filename in ('build.yml', 'desktop.yml'):
            self.assertFalse((directory / filename).exists(), 'Do not restore an obsolete parallel build workflow')
        entries = [path.name for path in directory.iterdir()
                   if path.suffix in ('.yml', '.yaml') and path.is_file()
                   and 'run-name: Build ${{ inputs.target' in path.read_text(encoding='utf-8')]
        self.assertEqual(entries, [WORKFLOW_PATH.name])

    def test_acceptance_manifest_binds_the_existing_workflow(self):
        from desktop_acceptance import acceptance_inputs
        records = acceptance_inputs(ROOT)
        workflows = [row['path'] for row in records if row['path'].startswith('.github/workflows/')]
        self.assertEqual(workflows, [WORKFLOW_PATH.relative_to(ROOT).as_posix()])
        paths = {row['path'] for row in records}
        self.assertTrue({'scripts/release_bundle.py', 'scripts/test_release_bundle.py'} <= paths)

    def test_joint_release_documentation_and_local_links_stay_current(self):
        files = ('README.md', 'README_EN.md', 'BUILDING.md', 'CONTRIBUTING.md',
                 'docs/desktop/BUILD-CI.md', 'src/desktop/README.md', 'src/desktop/resources/BUILD.md',
                 'docs/SYNCING_UPSTREAM.md', '.github/pull_request_template.md')
        for relative in files:
            with self.subTest(path=relative):
                path = ROOT / relative
                text = path.read_text(encoding='utf-8')
                self.assertNotIn('Android-only fork', text)
                self.assertNotIn('Desktop 只发 Actions artifacts', text)
                self.assertNotIn('Desktop **仅上传 Actions artifact**', text)
                self.assertNotIn('Desktop artifact-only boundary', text)
                self.assertNotIn('uploads artifacts only', text)
                self.assertIn('android-latest', text)
                for url in re.findall(r'(?<!!)\[[^\]]*\]\(([^)]+)\)', text):
                    destination = url.split('#', 1)[0]
                    if not destination or re.match(r'[A-Za-z][A-Za-z0-9+.-]*:', destination):
                        continue
                    self.assertTrue((path.parent / destination).exists(), f'{relative}: {url}')
        for relative in ('README.md', 'README_EN.md'):
            text = (ROOT / relative).read_text(encoding='utf-8')
            for value in ('src/shared/core', 'BUILD-INFO.json', 'SHA256SUMS',
                          'Windows x64', 'Linux x64', 'macOS arm64', 'target=all'):
                self.assertIn(value, text)

    def test_active_build_links_use_the_canonical_entry(self):
        for relative in ('.github/pull_request_template.md', '.github/workflows/scan-gate.yml',
                         'BUILDING.md', 'README.md', 'README_EN.md', 'docs/SYNCING_UPSTREAM.md',
                         'docs/desktop/BUILD-CI.md', 'src/desktop/README.md', 'src/desktop/resources/BUILD.md'):
            with self.subTest(path=relative):
                text = (ROOT / relative).read_text(encoding='utf-8')
                self.assertNotIn('build.yml', text)
                self.assertIn(WORKFLOW_PATH.name, text)
        for path in (ROOT / '.github').rglob('*'):
            if path.is_file() and path.suffix in ('.md', '.yml', '.yaml'):
                with self.subTest(path=path.relative_to(ROOT).as_posix()):
                    self.assertNotIn('build.yml', path.read_text(encoding='utf-8'))

    @unittest.skipUnless(yaml, 'optional PyYAML not installed')
    def test_yaml(self):
        doc = yaml.load(WORKFLOW, Loader=yaml.BaseLoader)  # Keep 'on' a string.
        self.assertEqual(set(doc['jobs']), set(JOBS))
        self.assertEqual(doc['on']['workflow_dispatch']['inputs']['target']['options'],
                         ['all', 'mobile', 'desktop'])
        self.assertEqual(len(doc['jobs']['desktop']['strategy']['matrix']['include']), 3)

    def test_triggers_and_concurrency(self):
        for path in ('src/android/**', 'src/desktop/**', 'src/shared/**', 'assets/launcher-p2/**',
                     'deps/**', WORKFLOW_PATH.relative_to(ROOT).as_posix(), 'scripts/test_unified_build_workflow.py'):
            self.assertIn(f"- '{path}'", HEADER)
        self.assertIn('branches: [ main ]', HEADER)
        self.assertIn('required: false\n        default: all\n        options: [all, mobile, desktop]', HEADER)
        self.assertIn("group: ${{ github.workflow }}-${{ github.ref }}-${{ inputs.target || 'all' }}", HEADER)
        self.assertIn('cancel-in-progress: true', HEADER)
        self.assertIn("run-name: Build ${{ inputs.target || 'all' }}", HEADER)

    def test_upstream_learning_guards_share_the_same_entry(self):
        for path in ('scripts/test_android_learning_verification.py', 'scripts/test_android_learning_processes.py',
                     'scripts/android-learning/**', 'verification/android-learning/**', 'verification/fullchat/**'):
            self.assertIn(f"- '{path}'", HEADER)
        commands = ("python3 -m unittest discover -s scripts -p 'test_android_learning_verification.py'",
                    "python3 -m unittest discover -s scripts -p 'test_android_learning_processes.py'",
                    'python3 verification/fullchat/test_check_apks.py',
                    'python3 verification/fullchat/test_guards.py')
        steps = re.findall(r'^      - (.*?)(?=^      - |\Z)', JOBS['workflow-check'], re.M | re.S)
        for command in commands:
            gates = [step for step in steps if re.search(r'^          ' + re.escape(command) + r'$', step, re.M)]
            self.assertEqual(len(gates), 1, command)
            self.assertIn('run: |', gates[0])
            self.assertNotRegex(gates[0], r'(?m)^        (?:if|continue-on-error|working-directory):')
        self.assertNotRegex(JOBS['workflow-check'], r'(?m)^    (?:if|continue-on-error|defaults|env):')
        self.assertNotRegex(JOBS['workflow-check'], r'(?m)^        env:')
        self.assertNotIn('FULLCHAT_GRAPHICS_AAR', JOBS['workflow-check'])
        self.assertNotIn('curl ', JOBS['workflow-check'])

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
                   '.name == "checks" and .head_sha == $sha',
                   'release_bundle.py stage --target mobile', 'Upload APK Artifact']
        offsets = [build.index(marker) for marker in markers]
        self.assertEqual(offsets, sorted(offsets))
        self.assertEqual(WORKFLOW.count('contents: write'), 1)
        self.assertIn('contents: write', RELEASE)
        self.assertIn('contents: read', build)
        self.assertIn('actions: read', build)
        self.assertNotRegex(build, r'contents: write|action-gh-release|release_bundle.py publish|gh release')
        self.assertIn('path: mobile-artifacts/', build)
        for job in (build, DESKTOP):
            self.assertIn('overwrite: true', job)

    def test_release_requires_main_all_and_every_platform_to_succeed(self):
        self.assertIn('needs: [workflow-check, checks, build, desktop]', RELEASE)
        condition = re.search(r'^    if: >-\n(.*?)^    runs-on:', RELEASE, re.M | re.S).group(1)
        self.assertEqual(' '.join(condition.split()),
                         "${{ success() && github.ref == 'refs/heads/main' && (inputs.target == '' || inputs.target == 'all') }}")
        self.assertNotRegex(RELEASE, r'always\(\)|!cancelled\(\)|continue-on-error|secrets\.')
        self.assertIn('GH_TOKEN: ${{ github.token }}', RELEASE)
        self.assertIn("RIKKA_BUILD_TARGET: ${{ inputs.target || 'all' }}", RELEASE)
        # Model the exact success()/main/target expression, including skipped needs.
        dependencies = ('workflow-check', 'checks', 'build', 'desktop')
        for ref in ('refs/heads/main', 'refs/heads/feature', 'refs/tags/v1'):
            for target in ('', 'all', 'mobile', 'desktop'):
                results = {name: 'success' for name in dependencies}
                allowed = (all(value == 'success' for value in results.values())
                           and ref == 'refs/heads/main' and target in ('', 'all'))
                self.assertEqual(allowed, ref == 'refs/heads/main' and target in ('', 'all'))
                for failed in dependencies:
                    for status in ('failure', 'cancelled', 'skipped'):
                        results = {name: 'success' for name in dependencies}
                        results[failed] = status
                        self.assertFalse(all(value == 'success' for value in results.values())
                                         and ref == 'refs/heads/main' and target in ('', 'all'))

    def test_release_downloads_exact_artifacts_without_merging_then_verifies_before_publish(self):
        import release_bundle
        names = re.findall(r'^          name: (.+)$', RELEASE, re.M)
        self.assertEqual(names, list(release_bundle.ARTIFACTS.values()))
        paths = re.findall(r'^          path: (.+)$', RELEASE, re.M)
        self.assertEqual(paths, ['release-input/' + name for name in names])
        self.assertEqual(RELEASE.count('uses: actions/download-artifact@'), 4)
        self.assertNotRegex(RELEASE, r'(?m)^          (run-id|pattern|merge-multiple|github-token):')
        ordered = ['Download verified Mobile artifact', 'Download verified Windows artifact',
                   'Download verified Linux artifact', 'Download verified macOS artifact',
                   'release_bundle.py assemble --input release-input --output release-bundle',
                   'release_bundle.py publish --bundle release-bundle', 'GITHUB_STEP_SUMMARY']
        self.assertEqual([RELEASE.index(text) for text in ordered], sorted(RELEASE.index(text) for text in ordered))
        self.assertEqual(WORKFLOW.count('release_bundle.py publish'), 1)
        self.assertIn('persist-credentials: false', RELEASE)

    def test_release_tools_are_executed_and_trigger_the_same_workflow(self):
        for filename in ('scripts/release_bundle.py', 'scripts/test_release_bundle.py'):
            self.assertIn("- '" + filename + "'", HEADER)
        self.assertIn('python3 scripts/test_release_bundle.py', JOBS['workflow-check'])
        from desktop_delivery import RECHECK_SPECS
        self.assertIn(('release-bundle', ('scripts/test_release_bundle.py', '-v'), '.'), RECHECK_SPECS)
        self.assertIn('DESKTOP_VERSION=$(python ../../scripts/release_bundle.py desktop-version)', DESKTOP)
        self.assertIn('--config.extraMetadata.version="$DESKTOP_VERSION"', DESKTOP)
        self.assertNotRegex(DESKTOP, r'npm version|npm pkg set')
        self.assertIn("release_bundle.py stage --target '${{ matrix.platform }}-${{ matrix.arch }}'", DESKTOP)
        self.assertIn('--source dist --output artifacts', DESKTOP)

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
                    'release_bundle.py stage --target', 'actions/upload-artifact', 'path: src/desktop/artifacts/',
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
                     'McpResourcePolicy', 'McpResourcePolicyTest', 'HostToolPolicy', 'HostToolPolicyTest', 'HostToolProtocolTest'):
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
                    'ProviderProtocol', 'ToolProtocol', 'WorkspaceToolPolicy', 'McpResourcePolicy', 'HostToolPolicy')],
                *[core + 'test/kotlin/com/openminis/core/' + name + '.kt' for name in (
                    'ToolProtocolTest', 'WorkspaceToolPolicyTest', 'StreamCompletionTest', 'McpResourcePolicyTest', 'HostToolPolicyTest', 'HostToolProtocolTest')],
            ])
            self.assertEqual(junit[junit.index('org.junit.runner.JUnitCore') + 1:], [
                'com.openminis.core.' + name for name in (
                    'ToolProtocolTest', 'WorkspaceToolPolicyTest', 'StreamCompletionTest', 'McpResourcePolicyTest', 'HostToolPolicyTest', 'HostToolProtocolTest')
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

    def test_shared_automation_is_an_executed_gate_and_npm_contract(self):
        self.assertIn("- 'scripts/test_shared_automation.py'", HEADER)
        command = 'python ../../scripts/test_shared_automation.py'
        steps = re.findall(r'^      - (.*?)(?=^      - |\Z)', DESKTOP, re.M | re.S)
        gates = [step for step in steps if re.search(r'^        run: ' + re.escape(command) + r'$', step, re.M)]
        self.assertEqual(len(gates), 1, 'Require an executed gate, not a comment')
        self.assertNotRegex(gates[0], r'(?m)^        (?:if|continue-on-error|working-directory):')
        ordered = ['actions/setup-java@', "java-version: '17'", 'actions/setup-python@',
                   ':shared-core:test :service:test :service:installDist', command, 'npm ci']
        self.assertEqual([DESKTOP.index(item) for item in ordered], sorted(DESKTOP.index(item) for item in ordered))
        scripts = json.loads((ROOT / 'src/desktop/package.json').read_text())['scripts']
        for name in ('automation-ui.test.cjs', 'automation-controller.test.cjs', 'automation-state.test.cjs'):
            self.assertIn('node tests/' + name, scripts['test'])

    def test_automation_harness_relocates_and_compiles_the_real_android_consumer(self):
        with tempfile.TemporaryDirectory(prefix='automation-harness-contract-') as temporary:
            root = Path(temporary) / 'standalone-source'
            script = root / 'scripts/test_shared_automation.py'
            script.parent.mkdir(parents=True)
            script.write_bytes((ROOT / 'scripts/test_shared_automation.py').read_bytes())
            android = root / 'src/android/app/src/main/java/com/openminis/app/data/ScheduledTaskStore.kt'
            android.parent.mkdir(parents=True)
            # The sentinel must reach the compiler input; a hand-written substitute DTO would lose it.
            android.write_text('unused prefix\ndata class ScheduledTask(val sentinel: String = "ACTUAL_ANDROID_SENTINEL")\n/**\n * 读写 suffix')
            cache = root / 'cached-gradle'
            lib = cache / 'wrapper/lib'
            lib.mkdir(parents=True)
            deps = cache / 'caches/modules-2/files-2.1'
            deps.mkdir(parents=True)
            for name in ('kotlin-stdlib-2.1.0.jar', 'kotlin-test-2.1.0.jar', 'kotlin-test-junit-2.1.0.jar',
                         'kotlinx-serialization-core-jvm-1.7.3.jar', 'kotlinx-serialization-json-jvm-1.7.3.jar',
                         'junit-4.13.2.jar', 'hamcrest-core-1.3.jar', 'annotations-13.0.jar'):
                (deps / name).touch()
            helper = mock.Mock()
            helper.gradle_lib.return_value = lib
            captured = []
            def inspect_call(command, **kwargs):
                self.assertEqual(kwargs, {'check': True, 'cwd': root})
                captured.append(list(command))
                if 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler' in command:
                    sources = [Path(value) for value in command if str(value).endswith('.kt')]
                    relative = [p.relative_to(root).as_posix() for p in sources if p.is_relative_to(root)]
                    self.assertEqual(relative, ['src/shared/core/src/main/kotlin/com/openminis/core/AutomationPolicy.kt',
                                                'src/shared/core/src/test/kotlin/com/openminis/core/AutomationPolicyTest.kt'])
                    actual = next(p for p in sources if p.name == 'ScheduledTask.kt')
                    self.assertIn('ACTUAL_ANDROID_SENTINEL', actual.read_text())
                    self.assertNotIn('unused prefix', actual.read_text())
                    self.assertEqual(command[command.index('-jvm-target') + 1], '17')
            with mock.patch.dict('sys.modules', {'test_shared_group_routing': helper}), \
                    mock.patch.dict('os.environ', {'GRADLE_USER_HOME': str(cache)}), \
                    mock.patch('subprocess.run', side_effect=inspect_call), mock.patch('builtins.print'):
                module = runpy.run_path(str(script))
                self.assertEqual(module['ROOT'], root)
                self.assertEqual(module['ANDROID'], android)
                module['main']()
            self.assertEqual(len(captured), 3)
            self.assertIn('org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', captured[0])
            self.assertEqual(captured[1][captured[1].index('org.junit.runner.JUnitCore') + 1:],
                             ['com.openminis.core.AutomationPolicyTest'])
            self.assertEqual(captured[2][-1], 'com.openminis.app.data.AndroidAutomationCheck')

    def test_automation_native_fixture_is_required_by_ci_frozen_and_extracted_entries(self):
        self.assertIn("python3 -m unittest discover -s src/desktop/tests -p 'test_native_automation_fixture.py'", JOBS['workflow-check'])
        import desktop_delivery
        self.assertIn(('automation-fixture', ('-m', 'unittest', 'discover', '-s', 'src/desktop/tests', '-p', 'test_native_automation_fixture.py', '-v'), '.'), desktop_delivery.RECHECK_SPECS)
        acceptance = (ROOT / 'scripts/desktop_acceptance.py').read_text()
        self.assertEqual(acceptance.count("'--host-tools', '--automation',"), 2)
        extracted = (ROOT / 'scripts/desktop_extracted.py').read_text()
        self.assertIn("'--host-tools', '--automation', '--no-sandbox'", extracted)
        self.assertIn("('relocated-shared-automation',", extracted)
        self.assertIn("('extracted-automation-fixture',", extracted)

    def test_child_tool_harness_compiles_canonical_gate_and_original_android_tests(self):
        command = 'python ../../scripts/test_shared_subagent_tools.py'
        self.assertIn("- 'scripts/test_shared_subagent_tools.py'", HEADER)
        steps = re.findall(r'^      - (.*?)(?=^      - |\Z)', DESKTOP, re.M | re.S)
        gates = [step for step in steps if re.search(r'^        run: ' + re.escape(command) + r'$', step, re.M)]
        self.assertEqual(len(gates), 1)
        self.assertNotRegex(gates[0], r'(?m)^        (?:if|continue-on-error|working-directory):')
        self.assertLess(DESKTOP.index(':shared-core:test :service:test :service:installDist'), DESKTOP.index(command))
        self.assertLess(DESKTOP.index(command), DESKTOP.index('npm ci'))
        self.assertIn('node tests/subagent-tools-ui.test.cjs', json.loads((ROOT / 'src/desktop/package.json').read_text())['scripts']['test'])
        with tempfile.TemporaryDirectory(prefix='child-tools-harness-contract-') as temporary:
            root = Path(temporary) / 'standalone-source'
            script = root / 'scripts/test_shared_subagent_tools.py'
            script.parent.mkdir(parents=True)
            script.write_bytes((ROOT / 'scripts/test_shared_subagent_tools.py').read_bytes())
            cache = root / 'cached-gradle'
            lib = cache / 'wrapper/lib'
            lib.mkdir(parents=True)
            deps = cache / 'caches/modules-2/files-2.1'
            deps.mkdir(parents=True)
            for name in ('kotlin-stdlib-2.1.0.jar', 'kotlin-test-2.1.0.jar', 'kotlin-test-junit-2.1.0.jar',
                         'kotlinx-serialization-core-jvm-1.7.3.jar', 'kotlinx-serialization-json-jvm-1.7.3.jar',
                         'junit-4.13.2.jar', 'hamcrest-core-1.3.jar', 'annotations-13.0.jar'):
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
            sources = [Path(path).relative_to(root).as_posix() for path in compiler if str(path).endswith('.kt')]
            self.assertCountEqual(sources, [
                'src/shared/core/src/main/kotlin/com/openminis/app/tools/SubagentAllowedTools.kt',
                'src/shared/core/src/main/kotlin/com/openminis/core/ExplicitSubagentToolPolicy.kt',
                'src/shared/core/src/test/kotlin/com/openminis/core/ExplicitSubagentToolPolicyTest.kt',
                'src/android/app/src/test/java/com/openminis/app/ProductionSources.kt',
                *['src/android/app/src/test/java/com/openminis/app/tools/' + name + '.kt' for name in (
                    'SubagentAllowedToolsTest', 'SubagentAllowedToolsTypoTest', 'SubagentAllowedToolsWiringTest')],
            ])
            self.assertEqual(junit[junit.index('org.junit.runner.JUnitCore') + 1:], [
                'com.openminis.core.ExplicitSubagentToolPolicyTest',
                *['com.openminis.app.tools.' + name for name in (
                    'SubagentAllowedToolsTest', 'SubagentAllowedToolsTypoTest', 'SubagentAllowedToolsWiringTest')],
            ])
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
        self.assertIn('host-tools-ui.test.cjs', scripts['test'])
        self.assertIn('python ../../scripts/test_shared_group_routing.py', DESKTOP)
        self.assertIn('python ../../scripts/test_shared_execution.py', DESKTOP)
        self.assertIn('runtime.cjs', scripts['runtime'])


if __name__ == '__main__':
    unittest.main()
