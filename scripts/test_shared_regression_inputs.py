"""Guard the non-Gradle Kotlin harnesses without downloads or compilation."""
import ast
import importlib.util
from pathlib import Path
import os
import re
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location('shared_guard', ROOT / 'scripts/check_shared_core.py')
guard = importlib.util.module_from_spec(spec)
spec.loader.exec_module(guard)


class SharedRegressionInputs(unittest.TestCase):
    def fixture(self, directory):
        root = Path(directory)
        for relative in guard.REGRESSION_MODELS:
            target = root / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / relative, target)
        for name in ('LLMModel.kt', 'ThinkingLevel.kt', 'PromptContext.kt', guard.PERMISSION_HELPER, *guard.EXECUTION_HELPERS):
            relative = Path(guard.canonical_input(name))
            target = root / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / relative, target)
        return root

    def test_current_harnesses_use_canonical_models(self):
        guard.check_regression_inputs()

    def test_each_harness_rejects_old_model_path(self):
        for relative, models in guard.REGRESSION_MODELS.items():
            with self.subTest(relative=relative), tempfile.TemporaryDirectory() as directory:
                root = self.fixture(directory)
                target = root / relative
                text = target.read_text()
                canonical = 'src/shared/core/src/main/kotlin/com/openminis/app/data/model/' + models[0]
                target.write_text(text.replace(canonical, 'data/model/' + models[0]))
                with self.assertRaisesRegex(AssertionError, 'canonical shared'):
                    guard.check_regression_inputs(root)

    def test_guard_rejects_a_residual_old_input_even_with_new_one_present(self):
        with tempfile.TemporaryDirectory() as directory:
            root = self.fixture(directory)
            target = root / 'scripts/run_subagent_tests.sh'
            target.write_text(target.read_text() + '\n# stale data/model/ThinkingLevel.kt\n')
            with self.assertRaisesRegex(AssertionError, 'stale mobile'):
                guard.check_regression_inputs(root)

    def test_missing_shared_input_fails(self):
        with tempfile.TemporaryDirectory() as directory:
            root = self.fixture(directory)
            (root / 'src/shared/core/src/main/kotlin/com/openminis/app/data/model/ThinkingLevel.kt').unlink()
            with self.assertRaisesRegex(AssertionError, 'Missing shared input'):
                guard.check_regression_inputs(root)

    def test_every_execution_input_is_required_and_old_paths_rejected(self):
        for relative, names in guard.REGRESSION_HELPERS.items():
            for name in names:
                for replacement in ('', 'tools/' + name):
                    with self.subTest(script=relative, helper=name, replacement=replacement), tempfile.TemporaryDirectory() as directory:
                        root = self.fixture(directory)
                        target = root / relative
                        target.write_text(target.read_text().replace(guard.canonical_input(name), replacement))
                        with self.assertRaisesRegex(AssertionError, 'canonical shared'):
                            guard.check_regression_inputs(root)
                with tempfile.TemporaryDirectory() as directory:
                    root = self.fixture(directory)
                    target = root / relative
                    target.write_text(target.read_text() + '\n# stale tools/' + name + '\n')
                    with self.assertRaisesRegex(AssertionError, 'stale mobile helper'):
                        guard.check_regression_inputs(root)

    def test_each_missing_shared_helper_fails(self):
        for name in guard.EXECUTION_HELPERS:
            with self.subTest(helper=name), tempfile.TemporaryDirectory() as directory:
                root = self.fixture(directory)
                (root / guard.canonical_input(name)).unlink()
                with self.assertRaisesRegex(AssertionError, 'Missing shared input'):
                    guard.check_regression_inputs(root)

    def child_tools_fixture(self, directory):
        root = Path(directory)
        for relative in (
            guard.canonical_input(guard.PERMISSION_HELPER),
            'src/shared/core/src/main/kotlin/com/openminis/core/ExplicitSubagentToolPolicy.kt',
            'src/android/app/src/main/java/com/openminis/app/tools/SubagentRunner.kt',
            'src/desktop/service/src/main/kotlin/com/rikkaminis/desktop/DesktopSubagents.kt',
            'src/desktop/service/src/main/kotlin/com/rikkaminis/desktop/DesktopTools.kt',
            'src/desktop/service/src/main/kotlin/com/rikkaminis/desktop/Upstream.kt',
            'scripts/test_shared_subagent_tools.py', 'scripts/run_subagent_tests.sh',
        ):
            path = root / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / relative, path)
        return root

    def test_subagent_permission_guard_accepts_live_dual_consumers(self):
        guard.check_subagent_tools()

    def test_subagent_permission_guard_rejects_disconnected_gates_and_sources(self):
        mutations = [
            (guard.canonical_input(guard.PERMISSION_HELPER), None),
            ('src/shared/core/src/main/kotlin/com/openminis/core/ExplicitSubagentToolPolicy.kt', None),
            ('src/android/app/src/main/java/com/openminis/app/tools/SubagentRunner.kt', 'if (!SubagentAllowedTools.isAllowed(name, allowedTools, disallowedTools))'),
            ('src/desktop/service/src/main/kotlin/com/rikkaminis/desktop/DesktopTools.kt', 'requireApi(SubagentAllowedTools.isAllowed(call.name, binding.allowedNames)'),
            ('src/desktop/service/src/main/kotlin/com/rikkaminis/desktop/DesktopTools.kt', 'SubagentAllowedTools.isAllowed(definition.'),
            ('src/desktop/service/src/main/kotlin/com/rikkaminis/desktop/DesktopSubagents.kt', 'ExplicitSubagentToolPolicy.normalize('),
            ('src/desktop/service/src/main/kotlin/com/rikkaminis/desktop/Upstream.kt', 'ExplicitSubagentToolPolicy.normalize('),
            ('scripts/test_shared_subagent_tools.py', 'main/kotlin/com/openminis/app/tools/SubagentAllowedTools.kt'),
            ('scripts/run_subagent_tests.sh', guard.canonical_input(guard.PERMISSION_HELPER)),
        ]
        for relative, marker in mutations:
            with self.subTest(path=relative, marker=marker), tempfile.TemporaryDirectory() as directory:
                root = self.child_tools_fixture(directory)
                path = root / relative
                if marker is None:
                    path.unlink()
                else:
                    self.assertIn(marker, path.read_text())
                    path.write_text(path.read_text().replace(marker, 'DISCONNECTED'))
                with self.assertRaises(AssertionError):
                    guard.check_subagent_tools(root)

    def test_subagent_permission_guard_rejects_renamed_platform_copies(self):
        for platform in ('android/app/src/main/java', 'desktop/service/src/main/kotlin'):
            for name in ('SubagentAllowedTools', 'ExplicitSubagentToolPolicy'):
                with self.subTest(platform=platform, name=name), tempfile.TemporaryDirectory() as directory:
                    root = self.child_tools_fixture(directory)
                    path = root / 'src' / platform / 'copies/Renamed.kt'
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_text('object ' + name + ' {}')
                    with self.assertRaisesRegex(AssertionError, 'Platform subagent policy copy'):
                        guard.check_subagent_tools(root)

    def automation_fixture(self, directory):
        root = Path(directory)
        for relative in (
            'src/shared/core/src/main/kotlin/com/openminis/core/AutomationPolicy.kt',
            'src/android/app/src/main/java/com/openminis/app/data/ScheduledTaskStore.kt',
            'src/desktop/service/src/main/kotlin/com/rikkaminis/desktop/DesktopAutomation.kt',
            'src/desktop/service/src/main/kotlin/com/rikkaminis/desktop/Upstream.kt',
            'scripts/run_subagent_tests.sh',
        ):
            path = root / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / relative, path)
        return root

    def test_automation_guard_accepts_current_tree(self):
        guard.check_automation()

    def test_automation_guard_rejects_renamed_or_same_name_platform_copies(self):
        for platform in ('android/app/src/main/java', 'desktop/service/src/main/kotlin'):
            for filename in ('AutomationPolicy.kt', 'RenamedPolicy.kt'):
                with self.subTest(platform=platform, filename=filename), tempfile.TemporaryDirectory() as directory:
                    root = self.automation_fixture(directory)
                    path = root / 'src' / platform / 'copies' / filename
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_text('object AutomationPolicy {}')
                    with self.assertRaisesRegex(AssertionError, 'Platform automation copy'):
                        guard.check_automation(root)

    def test_automation_guard_requires_canonical_source_and_each_platform_consumer(self):
        mutations = [
            ('src/shared/core/src/main/kotlin/com/openminis/core/AutomationPolicy.kt', None),
            ('src/android/app/src/main/java/com/openminis/app/data/ScheduledTaskStore.kt', 'com.openminis.core.AutomationPolicy.clampMinutes(raw)'),
            ('src/android/app/src/main/java/com/openminis/app/data/ScheduledTaskStore.kt', 'com.openminis.core.AutomationPolicy.MAX_MINUTES'),
            ('src/desktop/service/src/main/kotlin/com/rikkaminis/desktop/DesktopAutomation.kt', 'AutomationPolicy.nextCron('),
            ('src/desktop/service/src/main/kotlin/com/rikkaminis/desktop/DesktopAutomation.kt', 'AutomationPolicy.validatedSteps('),
            ('src/desktop/service/src/main/kotlin/com/rikkaminis/desktop/DesktopAutomation.kt', 'AutomationPolicy.stepPrompt('),
            ('src/desktop/service/src/main/kotlin/com/rikkaminis/desktop/DesktopAutomation.kt', 'AutomationPolicy.outputLimit('),
            ('src/desktop/service/src/main/kotlin/com/rikkaminis/desktop/Upstream.kt', 'AutomationPolicy.validateOutputDelta('),
            ('scripts/run_subagent_tests.sh', 'src/shared/core/src/main/kotlin/com/openminis/core/AutomationPolicy.kt'),
        ]
        for relative, text in mutations:
            with self.subTest(relative=relative, text=text), tempfile.TemporaryDirectory() as directory:
                root = self.automation_fixture(directory); path = root / relative
                if text is None:
                    path.unlink()
                else:
                    self.assertIn(text, path.read_text())
                    path.write_text(path.read_text().replace(text, 'DISCONNECTED'))
                with self.assertRaisesRegex(AssertionError, 'Missing canonical automation|must consume|missing canonical automation'):
                    guard.check_automation(root)

    def prompt_fixture(self, directory):
        root = self.fixture(directory)
        relative = 'src/android/app/src/main/java/com/openminis/app/agent/SystemPromptAssembler.kt'
        target = root / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(ROOT / relative, target)
        desktop = root / 'src/desktop/service/src/main/kotlin/com/rikkaminis/desktop/ExplicitContext.kt'
        desktop.parent.mkdir(parents=True, exist_ok=True)
        # Minimal independent consumer fixture; desktop production belongs to another patch.
        desktop.write_text('import com.openminis.core.PromptContext\nfun render() = PromptContext.append("", true, emptyList())\n')
        return root

    def test_prompt_guard_accepts_current_tree(self):
        # The isolated snapshot predates the parallel desktop ExplicitContext patch.
        with tempfile.TemporaryDirectory() as directory:
            guard.check_prompt_context(self.prompt_fixture(directory))

    def test_prompt_guard_requires_desktop_consumer(self):
        for replacement in (None, '', 'fun localAppend() = ""'):
            with self.subTest(replacement=replacement), tempfile.TemporaryDirectory() as directory:
                root = self.prompt_fixture(directory)
                path = root / 'src/desktop/service/src/main/kotlin/com/rikkaminis/desktop/ExplicitContext.kt'
                if replacement is None:
                    path.unlink()
                else:
                    path.write_text(replacement)
                with self.assertRaisesRegex(AssertionError, 'Missing desktop prompt consumer|Desktop ExplicitContext no longer consumes'):
                    guard.check_prompt_context(root)

    def test_prompt_harnesses_require_canonical_source_and_reject_stale_paths(self):
        canonical = guard.canonical_input('PromptContext.kt')
        for relative in guard.REGRESSION_PROMPTS:
            for replacement in ('', 'agent/PromptContext.kt', 'core/PromptContext.kt'):
                with self.subTest(script=relative, replacement=replacement), tempfile.TemporaryDirectory() as directory:
                    root = self.fixture(directory)
                    target = root / relative
                    target.write_text(target.read_text().replace(canonical, replacement))
                    with self.assertRaisesRegex(AssertionError, 'canonical shared'):
                        guard.check_regression_inputs(root)
            with tempfile.TemporaryDirectory() as directory:
                root = self.fixture(directory)
                target = root / relative
                target.write_text(target.read_text() + '\n# stale agent/PromptContext.kt\n')
                with self.assertRaisesRegex(AssertionError, 'stale platform prompt'):
                    guard.check_regression_inputs(root)

    def test_prompt_source_is_required(self):
        with tempfile.TemporaryDirectory() as directory:
            root = self.prompt_fixture(directory)
            (root / guard.canonical_input('PromptContext.kt')).unlink()
            with self.assertRaisesRegex(AssertionError, 'Missing shared input'):
                guard.check_regression_inputs(root)
            with self.assertRaisesRegex(AssertionError, 'Missing shared prompt core'):
                guard.check_prompt_context(root)

    def test_unregistered_assembler_harness_is_rejected(self):
        for filename in ('forgotten.sh', 'forgotten.py'):
            with tempfile.TemporaryDirectory() as directory:
                root = self.fixture(directory)
                (root / 'scripts' / filename).write_text('# SystemPromptAssembler.kt\n')
                with self.assertRaisesRegex(AssertionError, 'unregistered assembler harness'):
                    guard.check_regression_inputs(root)

    def test_prompt_guard_rejects_platform_copies_even_when_renamed(self):
        for platform in ('android/app/src/main/java', 'desktop/service/src/main/kotlin'):
            for filename in ('PromptContext.kt', 'Renamed.kt'):
                with self.subTest(platform=platform, filename=filename), tempfile.TemporaryDirectory() as directory:
                    root = self.prompt_fixture(directory)
                    target = root / 'src' / platform / 'copies' / filename
                    target.parent.mkdir(parents=True, exist_ok=True)
                    shutil.copyfile(root / guard.canonical_input('PromptContext.kt'), target)
                    with self.assertRaisesRegex(AssertionError, 'Platform prompt copy'):
                        guard.check_prompt_context(root)

    def test_prompt_guard_rejects_disconnected_or_ungated_android(self):
        for old, new in (('PromptContext.append(', 'localAppend('),
                         ('Fragment(fragments.dailyMemory, memory = true)', 'Fragment(fragments.dailyMemory)'),
                         ('Fragment(fragments.project)', 'Fragment(fragments.mcp)')):
            with self.subTest(old=old), tempfile.TemporaryDirectory() as directory:
                root = self.prompt_fixture(directory)
                path = root / 'src/android/app/src/main/java/com/openminis/app/agent/SystemPromptAssembler.kt'
                path.write_text(path.read_text().replace(old, new))
                with self.assertRaisesRegex(AssertionError, 'no longer consumes shared|lost ordering or memory gate'):
                    guard.check_prompt_context(root)

    def execution_fixture(self, directory):
        root = self.fixture(directory)
        relative = 'src/android/app/src/main/java/com/openminis/app/tools/SubagentRunner.kt'
        target = root / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(ROOT / relative, target)
        for name in ('Upstream.kt', 'DesktopSubagents.kt'):
            relative = Path('src/desktop/service/src/main/kotlin/com/rikkaminis/desktop') / name
            target = root / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / relative, target)
        return root

    def test_execution_guard_accepts_current_tree(self):
        guard.check_execution_helpers()

    def test_execution_guard_rejects_platform_copies_even_when_renamed(self):
        for platform in ('android/app/src/main/java', 'desktop/service/src/main/kotlin'):
            for name in guard.EXECUTION_HELPERS:
                for filename in (name, 'Renamed.kt'):
                    with self.subTest(platform=platform, helper=name, filename=filename), tempfile.TemporaryDirectory() as directory:
                        root = self.execution_fixture(directory)
                        target = root / 'src' / platform / 'copies' / filename
                        target.parent.mkdir(parents=True, exist_ok=True)
                        shutil.copyfile(root / guard.canonical_input(name), target)
                        with self.assertRaisesRegex(AssertionError, 'Platform helper copy'):
                            guard.check_execution_helpers(root)

    def test_execution_guard_requires_canonical_helper_and_android_consumer(self):
        for name in guard.EXECUTION_HELPERS:
            with self.subTest(helper=name), tempfile.TemporaryDirectory() as directory:
                root = self.execution_fixture(directory)
                (root / guard.canonical_input(name)).unlink()
                with self.assertRaisesRegex(AssertionError, 'Missing shared helper'):
                    guard.check_execution_helpers(root)
        with tempfile.TemporaryDirectory() as directory:
            root = self.execution_fixture(directory)
            runner = root / 'src/android/app/src/main/java/com/openminis/app/tools/SubagentRunner.kt'
            runner.write_text('')
            with self.assertRaisesRegex(AssertionError, 'no longer consumes shared'):
                guard.check_execution_helpers(root)

    def test_execution_guard_requires_both_desktop_consumers(self):
        for name in ('Upstream.kt', 'DesktopSubagents.kt'):
            with self.subTest(consumer=name), tempfile.TemporaryDirectory() as directory:
                root = self.execution_fixture(directory)
                path = root / 'src/desktop/service/src/main/kotlin/com/rikkaminis/desktop' / name
                path.write_text('')
                with self.assertRaisesRegex(AssertionError, 'Desktop .*no longer consumes shared'):
                    guard.check_execution_helpers(root)

    def test_p1_offline_mode_exits_before_creating_toolchain(self):
        with tempfile.TemporaryDirectory() as directory:
            tools = Path(directory) / 'must-not-exist'
            import os
            env = dict(os.environ, P1_TOOLCHAIN=str(tools))
            result = subprocess.run([sys.executable, str(ROOT / 'scripts/p1-regression/run.py'), '--check-sources'],
                                    env=env, capture_output=True, text=True, timeout=10)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn('including shared ThinkingLevel.kt', result.stdout)
            self.assertFalse(tools.exists(), 'Offline check created build/download outputs')

    def test_p1_inputs_include_every_explicit_production_append(self):
        tree = ast.parse((ROOT / 'scripts/p1-regression/run.py').read_text())
        check_line = next(node.lineno for node in ast.walk(tree)
                          if isinstance(node, ast.If) and isinstance(node.test, ast.Attribute)
                          and node.test.attr == 'check_sources')
        late_appends = [node.lineno for node in ast.walk(tree)
                        if isinstance(node, ast.Call) and isinstance(node.func, ast.Attribute)
                        and isinstance(node.func.value, ast.Name) and node.func.value.id == 'production'
                        and node.func.attr == 'append' and node.lineno > check_line]
        self.assertEqual(late_appends, [], 'Production files bypass offline preflight')


class GradleHarnessDistribution(unittest.TestCase):
    """Runner globals cannot silently select a different Kotlin/JUnit harness."""
    def setUp(self):
        from unittest.mock import patch
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.base = Path(self.temporary.name)
        self.cache = self.base / 'user home with spaces'
        self.global_home = self.base / 'preinstalled-gradle'
        self.environment = patch.dict(os.environ, {'GRADLE_USER_HOME': str(self.cache),
                                                   'GRADLE_HOME': str(self.global_home)})
        self.environment.start()
        self.addCleanup(self.environment.stop)
        spec = importlib.util.spec_from_file_location('routing_harness_under_test', ROOT / 'scripts/test_shared_group_routing.py')
        self.harness = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(self.harness)
        props = (ROOT / 'src/android/gradle/wrapper/gradle-wrapper.properties').read_text()
        dist = re.search(r'/(gradle-[\d.]+)-(bin|all)\.zip', props)
        self.distribution, self.kind = dist[1], dist[2]

    def fill(self, home, *, wrong_version=False, incomplete=False):
        lib = home / 'lib'
        lib.mkdir(parents=True, exist_ok=True)
        version = '9.9.3' if wrong_version else self.distribution.removeprefix('gradle-')
        names = [f'gradle-launcher-{version}.jar', 'kotlin-compiler-embeddable-2.0.20.jar',
                 'kotlin-stdlib-2.0.20.jar', 'kotlinx-serialization-core-jvm-1.6.2.jar',
                 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar']
        for name in names:
            if not (incomplete and name.startswith('junit-')):
                (lib / name).touch()
        return lib

    def cached(self, key='wrapper-hash', **kwargs):
        home = self.cache / 'wrapper/dists' / f'{self.distribution}-{self.kind}' / key / self.distribution
        return self.fill(home, **kwargs)

    def test_wrapper_cache_wins_over_preinstalled_runner_gradle(self):
        self.fill(self.global_home, wrong_version=True)
        expected = self.cached()
        self.assertEqual(self.harness.gradle_lib(), expected)

    def test_complete_same_version_gradle_home_remains_supported(self):
        expected = self.fill(self.global_home)
        self.assertEqual(self.harness.gradle_lib(), expected)

    def test_other_gradle_version_without_wrapper_cache_is_rejected(self):
        self.fill(self.global_home, wrong_version=True)
        with self.assertRaisesRegex(SystemExit, 'Cache the project wrapper'):
            self.harness.gradle_lib()

    def test_missing_junit_is_not_accepted_as_a_complete_cache(self):
        self.cached(incomplete=True)
        with self.assertRaisesRegex(SystemExit, 'Cache the project wrapper'):
            self.harness.gradle_lib()

    def test_incomplete_candidate_does_not_hide_later_complete_cache(self):
        self.cached('a-incomplete', incomplete=True)
        expected = self.cached('z-complete')
        self.assertEqual(self.harness.gradle_lib(), expected)

    def test_wrapper_cache_wins_even_over_valid_gradle_home(self):
        self.fill(self.global_home)
        expected = self.cached()
        self.assertEqual(self.harness.gradle_lib(), expected)


if __name__ == '__main__':
    unittest.main()
