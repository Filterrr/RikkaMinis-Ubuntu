"""Fail CI if either platform starts maintaining copied models, wrappers or colors."""
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
SHARED = ROOT / 'src/shared/core/src/main/kotlin'
ANDROID = ROOT / 'src/android'
DESKTOP = ROOT / 'src/desktop'


def check():
    for name in ('LLMModel.kt', 'ThinkingLevel.kt'):
        canonical = SHARED / 'com/openminis/app/data/model' / name
        assert canonical.is_file(), f'Missing shared model: {name}'
        assert not (ANDROID / 'app/src/main/java/com/openminis/app/data/model' / name).exists(), f'Duplicate mobile model: {name}'
        for directory in (DESKTOP / 'service/src', ANDROID / 'app/src'):
            copies = list(directory.rglob(name))
            assert not copies, f'Platform copy found: {copies}'
    for platform in (ANDROID, DESKTOP):
        settings = (platform / 'settings.gradle.kts').read_text()
        assert 'include(' in settings and '":shared-core"' in settings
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
    print('PASS single shared model/thinking source, both Gradle consumers, platform isolation, wrapper parity and brand tokens')


if __name__ == '__main__':
    check()
