#!/usr/bin/env python3
"""Check Android status contrast against the canonical shared palette without Android SDK.

JDK 17 and the cached project Gradle distribution are required; never downloads,
uses no Compose/Android stubs, and retains the full source-guard/WCAG assertions.
"""
import os
from pathlib import Path
import subprocess
import tempfile

from test_shared_group_routing import gradle_lib

ROOT = Path(__file__).resolve().parents[1]


def main():
    lib = gradle_lib()
    jars = []
    for name in ('kotlin-stdlib', 'junit', 'hamcrest-core'):
        jar = next(lib.glob(f'{name}-[0-9]*.jar'), None)
        if not jar:
            raise SystemExit(f'Missing {name} in the cached project wrapper')
        jars.append(str(jar))
    cp = os.pathsep.join(jars)
    tests = ROOT / 'src/android/app/src/test/java/com/openminis/app'
    sources = [ROOT / 'src/shared/core/src/main/kotlin/com/openminis/core/design/PorcelainTokens.kt',
               tests / 'ProductionSources.kt', tests / 'ui/PorcelainStackPresentationTest.kt']
    with tempfile.TemporaryDirectory(prefix='shared-palette-jvm-') as temporary:
        classes = Path(temporary) / 'classes'
        subprocess.run(['java', '-cp', str(lib / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                        '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp,
                        '-d', str(classes), *map(str, sources)], check=True, cwd=ROOT)
        subprocess.run(['java', '-cp', str(classes) + os.pathsep + cp, 'org.junit.runner.JUnitCore',
                        'com.openminis.app.ui.PorcelainStackPresentationTest'], check=True, cwd=ROOT)
    print('PASS Android stack source guards and AA contrast using canonical shared palette; not GUI acceptance')


if __name__ == '__main__':
    main()
