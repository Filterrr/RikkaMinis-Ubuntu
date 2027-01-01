#!/usr/bin/env python3
"""Compile Android's existing execution-budget tests against the canonical shared helpers.
Offline JDK 17 + cached project Gradle distribution; no Android SDK, token or fixture logic.
The broad run_subagent_tests.sh remains available for the full subsystem dependency set.
"""
import os
from pathlib import Path
import subprocess
import tempfile
from test_shared_group_routing import gradle_lib

ROOT = Path(__file__).resolve().parents[1]
TEST = ROOT / 'src/android/app/src/test/java/com/openminis/app'
SHARED = ROOT / 'src/shared/core/src/main/kotlin/com/openminis/app/tools'
NAMES = ('SubagentBudgetClockTest', 'SubagentBudgetClockWiringTest', 'SubagentHumanWaitBudgetTest', 'SubagentRoleLimitsTest')


def main():
    lib = gradle_lib()
    jars = []
    for name in ('kotlin-stdlib', 'junit', 'hamcrest-core'):
        jar = next(lib.glob(f'{name}-[0-9]*.jar'), None)
        if not jar:
            raise SystemExit(f'Missing {name} in the cached Gradle distribution')
        jars.append(str(jar))
    cp = os.pathsep.join(jars)
    sources = [SHARED / (name + '.kt') for name in ('SubagentBudgetClock', 'SubagentRoleLimits')]
    sources += [TEST / 'ProductionSources.kt'] + [TEST / 'tools' / (name + '.kt') for name in NAMES]
    with tempfile.TemporaryDirectory(prefix='shared-execution-jvm-') as tmp:
        classes = Path(tmp) / 'classes'
        subprocess.run(['java', '-cp', str(lib / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                        '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp,
                        '-d', str(classes), *map(str, sources)], check=True, cwd=ROOT)
        subprocess.run(['java', '-cp', str(classes) + os.pathsep + cp, 'org.junit.runner.JUnitCore',
                        *('com.openminis.app.tools.' + name for name in NAMES)], check=True, cwd=ROOT)


if __name__ == '__main__':
    main()
