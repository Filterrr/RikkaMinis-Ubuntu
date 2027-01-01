#!/usr/bin/env python3
"""Run Android's real prompt assembler against canonical shared PromptContext.
Requires JDK 17 on PATH and an existing wrapper distribution (or GRADLE_HOME).
Uses cached compiler/JUnit jars only: no downloads, Gradle invocation or Android SDK.
"""
from pathlib import Path
import os
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
from test_shared_group_routing import gradle_lib


def main():
    lib = gradle_lib()
    jars = []
    for name in ('kotlin-stdlib', 'junit', 'hamcrest-core'):
        jar = next(lib.glob(f'{name}-[0-9]*.jar'), None)
        if jar is None:
            raise SystemExit('Missing cached Gradle dependency: ' + name)
        jars.append(str(jar))
    cp = os.pathsep.join(jars)
    app = ROOT / 'src/android/app/src'
    sources = [
        ROOT / 'src/shared/core/src/main/kotlin/com/openminis/core/PromptContext.kt',
        ROOT / 'src/shared/core/src/test/kotlin/com/openminis/core/PromptContextTest.kt',
        app / 'main/java/com/openminis/app/agent/SystemPromptAssembler.kt',
        app / 'test/java/com/openminis/app/ProductionSources.kt',
        *[app / ('test/java/com/openminis/app/agent/' + name + '.kt') for name in (
            'SystemPromptAssemblerTest', 'SystemPromptAssemblerWiringTest', 'PromptContextCompatibilityTest')],
    ]
    with tempfile.TemporaryDirectory(prefix='android-shared-prompt-') as temporary:
        classes = Path(temporary) / 'classes'
        subprocess.run(['java', '-cp', str(lib / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                        '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp,
                        '-d', str(classes), *map(str, sources)], check=True, cwd=ROOT)
        subprocess.run(['java', '-cp', str(classes) + os.pathsep + cp, 'org.junit.runner.JUnitCore',
                        'com.openminis.core.PromptContextTest',
                        'com.openminis.app.agent.SystemPromptAssemblerTest',
                        'com.openminis.app.agent.SystemPromptAssemblerWiringTest',
                        'com.openminis.app.agent.PromptContextCompatibilityTest'], check=True, cwd=ROOT)
    print('PASS Android production assembler + shared engine; compatibility exhausts 2187 combinations in both memory modes')


if __name__ == '__main__':
    main()
