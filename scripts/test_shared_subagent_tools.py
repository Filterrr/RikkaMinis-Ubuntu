#!/usr/bin/env python3
"""Offline compile of the canonical explicit child scope and Android's real runtime-gate tests.
Uses the same shared SubagentAllowedTools as both platforms; no Android SDK or model requests.
"""
import os
from pathlib import Path
import subprocess
import tempfile

from test_shared_group_routing import gradle_lib

ROOT = Path(__file__).resolve().parents[1]


def main():
    lib = gradle_lib()
    cache = Path(os.environ.get('GRADLE_USER_HOME') or Path.home() / '.gradle') / 'caches/modules-2/files-2.1'
    jars = []
    for name in ('kotlin-stdlib-2.1.0.jar', 'kotlin-test-2.1.0.jar', 'kotlin-test-junit-2.1.0.jar',
                 'kotlinx-serialization-core-jvm-1.7.3.jar', 'kotlinx-serialization-json-jvm-1.7.3.jar',
                 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar', 'annotations-13.0.jar'):
        matches = sorted(cache.rglob(name))
        if not matches:
            raise SystemExit('Missing cached dependency: ' + name)
        jars.append(str(matches[0]))
    cp = os.pathsep.join(jars)
    core = ROOT / 'src/shared/core/src'
    android = ROOT / 'src/android/app/src/test/java/com/openminis/app'
    names = ('SubagentAllowedToolsTest', 'SubagentAllowedToolsTypoTest', 'SubagentAllowedToolsWiringTest')
    sources = [core / 'main/kotlin/com/openminis/app/tools/SubagentAllowedTools.kt',
               core / 'main/kotlin/com/openminis/core/ExplicitSubagentToolPolicy.kt',
               core / 'test/kotlin/com/openminis/core/ExplicitSubagentToolPolicyTest.kt',
               android / 'ProductionSources.kt', *[android / 'tools' / (name + '.kt') for name in names]]
    with tempfile.TemporaryDirectory(prefix='shared-child-tools-') as temporary:
        classes = Path(temporary) / 'classes'
        subprocess.run(['java', '-cp', str(lib / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                        '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp,
                        '-d', str(classes), *map(str, sources)], check=True, cwd=ROOT)
        subprocess.run(['java', '-cp', str(classes) + os.pathsep + cp, 'org.junit.runner.JUnitCore',
                        'com.openminis.core.ExplicitSubagentToolPolicyTest',
                        *('com.openminis.app.tools.' + name for name in names)], check=True, cwd=ROOT)
    print('PASS canonical child selection and original Android runtime gate tests; no APK/runtime parity claim')


if __name__ == '__main__':
    main()
