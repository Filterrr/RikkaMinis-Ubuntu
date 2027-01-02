#!/usr/bin/env python3
"""Android project presentation SOURCE guards.

No Android SDK, Compose measurement or device rendering. Executes the real test
files against production source; never substitutes a copied source tree.
"""
import os
from pathlib import Path
import subprocess
import tempfile

from test_shared_group_routing import gradle_lib

ROOT = Path(__file__).resolve().parents[1]
ANDROID = ROOT / 'src/android/app/src'


def main():
    lib = gradle_lib()
    jars = []
    for name in ('kotlin-stdlib', 'junit', 'hamcrest-core'):
        jar = next(lib.glob(f'{name}-[0-9]*.jar'), None)
        if not jar:
            raise SystemExit(f'Missing cached {name}')
        jars.append(str(jar))
    cp = os.pathsep.join(jars)
    tests = [
        'com.openminis.app.ui.project.ProjectsSwipeRevealTest',
        'com.openminis.app.ui.project.ProjectsPorcelainSourceGuardTest',
    ]
    files = [ANDROID / 'test/java/com/openminis/app/ProductionSources.kt']
    files += [ANDROID / 'test/java' / (name.replace('.', '/') + '.kt') for name in tests]
    with tempfile.TemporaryDirectory(prefix='project-presentation-jvm-') as temporary:
        classes = Path(temporary) / 'classes'
        subprocess.run(['java', '-cp', str(lib / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                        '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp,
                        '-d', str(classes), *map(str, files)], check=True, cwd=ROOT)
        subprocess.run(['java', '-cp', str(classes) + os.pathsep + cp, 'org.junit.runner.JUnitCore',
                        *tests], check=True, cwd=ROOT)
    print('PASS project source guards; not Android compilation or GUI acceptance')


if __name__ == '__main__':
    main()
