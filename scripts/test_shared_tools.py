#!/usr/bin/env python3
"""Compile the canonical tool policy/wire core without platform or Gradle task wiring.
Requires JDK17 and cached Gradle compiler/test/serialization JARs; never downloads.
This is a shared-library portability check, not a complete APK build or Android tool migration.
"""
import os
from pathlib import Path
import subprocess
import tempfile
from test_shared_group_routing import gradle_lib

ROOT = Path(__file__).resolve().parents[1]


def main():
    lib = gradle_lib()
    cache = Path(os.environ.get('GRADLE_USER_HOME', Path.home() / '.gradle')) / 'caches/modules-2/files-2.1'
    jars = []
    names = ('kotlin-stdlib-2.1.0.jar', 'kotlin-test-2.1.0.jar', 'kotlin-test-junit-2.1.0.jar',
             'kotlinx-serialization-core-jvm-1.7.3.jar', 'kotlinx-serialization-json-jvm-1.7.3.jar',
             'junit-4.13.2.jar', 'hamcrest-core-1.3.jar', 'annotations-13.0.jar')
    for name in names:
        matches = sorted(cache.rglob(name))
        if not matches:
            raise SystemExit('Missing cached dependency: ' + name)
        jars.append(str(matches[0]))
    cp = os.pathsep.join(jars)
    core = ROOT / 'src/shared/core/src'
    sources = [core / 'main/kotlin/com/openminis/app/data/model/ThinkingLevel.kt']
    sources += [core / ('main/kotlin/com/openminis/core/' + name + '.kt')
                for name in ('ProviderProtocol', 'ToolProtocol', 'WorkspaceToolPolicy', 'McpResourcePolicy', 'HostToolPolicy')]
    tests = ('ToolProtocolTest', 'WorkspaceToolPolicyTest', 'StreamCompletionTest', 'McpResourcePolicyTest', 'HostToolPolicyTest', 'HostToolProtocolTest')
    sources += [core / ('test/kotlin/com/openminis/core/' + name + '.kt') for name in tests]
    with tempfile.TemporaryDirectory(prefix='shared-tools-portability-') as temporary:
        classes = Path(temporary) / 'classes'
        subprocess.run(['java', '-cp', str(lib / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                        '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp,
                        '-d', str(classes), *map(str, sources)], check=True, cwd=ROOT)
        subprocess.run(['java', '-cp', str(classes) + os.pathsep + cp, 'org.junit.runner.JUnitCore',
                        *('com.openminis.core.' + name for name in tests)], check=True, cwd=ROOT)
    print('PASS canonical shared tools policy/protocol without Android/Desktop platform sources; not APK acceptance')


if __name__ == '__main__':
    main()
