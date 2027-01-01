"""Fail CI if either platform starts maintaining copied models, helpers, wrappers or colors."""
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
SHARED = ROOT / 'src/shared/core/src/main/kotlin'
ANDROID = ROOT / 'src/android'
DESKTOP = ROOT / 'src/desktop'
EXECUTION_HELPERS = ('SubagentBudgetClock.kt', 'SubagentRoleLimits.kt')
REGRESSION_MODELS = {
    'scripts/p1-regression/run.py': ('ThinkingLevel.kt',),
    'scripts/run_subagent_tests.sh': ('ThinkingLevel.kt',),
    'scripts/test-turn-intent-jvm.sh': ('LLMModel.kt', 'ThinkingLevel.kt'),
    'scripts/subagent-no-token-regression/run.sh': ('LLMModel.kt', 'ThinkingLevel.kt'),
}
REGRESSION_HELPERS = {
    'scripts/run_subagent_tests.sh': EXECUTION_HELPERS,
    'scripts/subagent-no-token-regression/run.sh': EXECUTION_HELPERS,
}
REGRESSION_PROMPTS = {
    'scripts/run_subagent_tests.sh': ('PromptContext.kt',),
    'scripts/test-turn-intent-jvm.sh': ('PromptContext.kt',),
}
REGRESSION_INPUTS = {
    relative: models + REGRESSION_HELPERS.get(relative, ()) + REGRESSION_PROMPTS.get(relative, ())
    for relative, models in REGRESSION_MODELS.items()
}

def canonical_input(name):
    if name == 'PromptContext.kt':
        return 'src/shared/core/src/main/kotlin/com/openminis/core/PromptContext.kt'
    package = 'tools' if name in EXECUTION_HELPERS else 'data/model'
    return f'src/shared/core/src/main/kotlin/com/openminis/app/{package}/{name}'

def check_regression_inputs(root=ROOT):
    """Independent kotlinc harnesses do not inherit Gradle dependencies."""
    for relative, inputs in REGRESSION_INPUTS.items():
        text = (root / relative).read_text(encoding='utf-8')
        for name in inputs:
            canonical = canonical_input(name)
            assert (root / canonical).is_file(), f'Missing shared input for {relative}: {name}'
            assert canonical in text, f'{relative}: compile the canonical shared {name}'
            text = text.replace(canonical, '<shared-input>')
        assert not re.search(r'data/model/(?:LLMModel|ThinkingLevel)\.kt', text), f'{relative}: stale mobile model input'
        assert not re.search(r'tools/Subagent(?:BudgetClock|RoleLimits)\.kt', text), f'{relative}: stale mobile helper input'
        assert not re.search(r'(?:agent|core)/PromptContext\.kt', text), f'{relative}: stale platform prompt input'
    for script in (root / 'scripts').rglob('*'):
        if script.suffix not in ('.sh', '.py') or script.name.startswith(('check_shared', 'test_shared')):
            continue
        if 'SystemPromptAssembler.kt' in script.read_text(encoding='utf-8'):
            relative = script.relative_to(root).as_posix()
            assert relative in REGRESSION_PROMPTS, f'{relative}: unregistered assembler harness'

def check_prompt_context(root=ROOT):
    """Keep a single engine while retaining the Android assembler's public path."""
    canonical = root / canonical_input('PromptContext.kt')
    assert canonical.is_file(), 'Missing shared prompt core: PromptContext.kt'
    declaration = re.compile(r'\b(?:class|object)\s+PromptContext\b')
    for directory in (root / 'src/android/app/src', root / 'src/desktop/service/src'):
        for path in directory.rglob('*.kt'):
            assert path.name != 'PromptContext.kt' and not declaration.search(path.read_text()), f'Platform prompt copy found: {path}'
    path = root / 'src/android/app/src/main/java/com/openminis/app/agent/SystemPromptAssembler.kt'
    text = path.read_text()
    assert 'import com.openminis.core.PromptContext' in text and 'PromptContext.append(base, memoryOn, listOf(' in text, 'Android assembler no longer consumes shared PromptContext'
    desktop = root / 'src/desktop/service/src/main/kotlin/com/rikkaminis/desktop/ExplicitContext.kt'
    assert desktop.is_file(), 'Missing desktop prompt consumer: ExplicitContext.kt'
    consumer = desktop.read_text()
    assert 'import com.openminis.core.PromptContext' in consumer and 'PromptContext.append(' in consumer, 'Desktop ExplicitContext no longer consumes shared PromptContext'
    compact = re.sub(r'\s+', '', text)
    calls = [f'Fragment(fragments.{name}),' for name in ('project', 'skill', 'integration', 'mcp')]
    calls += [f'Fragment(fragments.{name},memory=true),' for name in ('globalMemory', 'dailyMemory')]
    calls += ['Fragment(fragments.rollup,memory=true,prefix=']
    positions = [compact.find(call) for call in calls]
    assert all(position >= 0 for position in positions) and positions == sorted(positions), 'Android shared prompt fragments lost ordering or memory gate'

def check_execution_helpers(root=ROOT):
    """Reject renamed copies as well as copies retaining the canonical filename."""
    for name in EXECUTION_HELPERS:
        canonical = root / canonical_input(name)
        assert canonical.is_file(), f'Missing shared helper: {name}'
        declaration = re.compile(r'\b(?:class|object)\s+' + name.removesuffix('.kt') + r'\b')
        for directory in (root / 'src/android/app/src', root / 'src/desktop/service/src'):
            for path in directory.rglob('*.kt'):
                assert path.name != name and not declaration.search(path.read_text()), f'Platform helper copy found: {path}'
    runner = (root / 'src/android/app/src/main/java/com/openminis/app/tools/SubagentRunner.kt').read_text()
    for call in ('SubagentBudgetClock.startRun(', 'SubagentRoleLimits.clampMinutes(',
                 'SubagentRoleLimits.narrowAllowed(', 'SubagentRoleLimits.unionDenied('):
        assert call in runner, f'Android runner no longer consumes shared {call}'
    service = root / 'src/desktop/service/src/main/kotlin/com/rikkaminis/desktop'
    consumers = {
        'Upstream.kt': ('SubagentBudgetClock.startRun(', 'remainingMillisAt()'),
        'DesktopSubagents.kt': ('SubagentRoleLimits.clampMinutes(',),
    }
    for name, calls in consumers.items():
        text = (service / name).read_text()
        for call in calls:
            assert call in text, f'Desktop {name} no longer consumes shared {call}'

def check():
    check_regression_inputs()
    check_prompt_context()
    check_execution_helpers()
    subprocess.run([sys.executable, str(ROOT / 'scripts/p1-regression/run.py'), '--check-sources'], check=True)
    for name in ('LLMModel.kt', 'ThinkingLevel.kt'):
        canonical = SHARED / 'com/openminis/app/data/model' / name
        assert canonical.is_file(), f'Missing shared model: {name}'
        assert not (ANDROID / 'app/src/main/java/com/openminis/app/data/model' / name).exists(), f'Duplicate mobile model: {name}'
        for directory in (DESKTOP / 'service/src', ANDROID / 'app/src'):
            copies = list(directory.rglob(name))
            assert not copies, f'Platform copy found: {copies}'
    for relative in (
        'src/android/app/src/main/java/com/openminis/app/data/routing/GroupRouter.kt',
        'src/desktop/service/src/main/kotlin/com/rikkaminis/desktop/GroupTargets.kt',
    ):
        router = (ROOT / relative).read_text()
        assert 'GroupRouting.select(' in router and 'GroupRouting.fallbackOrder(' in router, f'{relative}: use the shared ordering engine'
    for name in ('GroupRouting.kt',):
        assert (SHARED / 'com/openminis/core' / name).is_file(), f'Missing shared router: {name}'
        for directory in (DESKTOP / 'service/src', ANDROID / 'app/src'):
            assert not list(directory.rglob(name)), f'Duplicate group ordering in {directory}'
    for platform in (ANDROID, DESKTOP):
        settings = (platform / 'settings.gradle.kts').read_text()
        assert 'include(' in settings and '\":shared-core\"' in settings
        assert 'file("../shared/core")' in settings, f'{platform.name}: shared core maps elsewhere'
        consumer = platform / ('app' if platform == ANDROID else 'service') / 'build.gradle.kts'
        assert 'implementation(project(":shared-core"))' in consumer.read_text(), f'{platform.name}: missing dependency'
    for path in SHARED.rglob('*.kt'):
        assert not re.search(r'^import (?:android\.|androidx\.|com\.sun\.)', path.read_text(), re.M), f'Platform-dependent shared file: {path.name}'
    for name in ('gradle-wrapper.jar', 'gradle-wrapper.properties'):
        relative = Path('gradle/wrapper') / name
        assert (ANDROID / relative).read_bytes() == (DESKTOP / relative).read_bytes(), f'Wrapper drift: {name}'
    tokens = (SHARED / 'com/openminis/core/design/PorcelainTokens.kt').read_text()
    values = set(re.findall(r'const val (\w+): Long', tokens))
    palette = (ANDROID / 'app/src/main/java/com/openminis/app/ui/theme/PorcelainPalette.kt').read_text()
    references = re.findall(r'Color\(PorcelainTokens\.(\w+)\)', palette)
    assert len(references) >= 45 and set(references) <= values, 'Mobile palette no longer consumes shared tokens'
    print('PASS single shared model/thinking/execution source, both Gradle consumers, platform isolation, wrapper parity and brand tokens')

if __name__ == '__main__':
    check()
