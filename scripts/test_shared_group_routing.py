#!/usr/bin/env python3
"""Offline JVM routing regression. Requires JDK 17 and a cached wrapper distribution
(run `cd src/android && ./gradlew --version` once), or set GRADLE_HOME.
No Android SDK, Gradle configuration, app packaging or serialization tests.
"""
import os
from pathlib import Path
import re
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
ANDROID = ROOT / 'src/android/app/src'
ROUTING = Path('java/com/openminis/app/data/routing')
CORE = ROOT / 'src/shared/core/src'

# Only the ProviderConfig.kt types used by GroupRouterTest. No routing logic.
FIXTURES = '''package com.openminis.app.data.model

enum class RoutingStrategy { fallback, loadBalance, cheapestFirst }
class ModelGroup(val id: String, val name: String, val memberEntryIds: MutableList<String>,
                 var strategy: RoutingStrategy)
class ModelEntry(val providerInstanceId: String, val baseModel: LLMModel, val uuid: String,
                 val costTier: Int?) {
    val id: String get() = uuid
}
'''


def gradle_lib():
    props = ROOT / 'src/android/gradle/wrapper/gradle-wrapper.properties'
    dist = re.search(r'/(gradle-[\d.]+)-(bin|all)\.zip', props.read_text())
    if not dist:
        raise SystemExit('Unknown wrapper distribution; use the project wrapper')
    # Hosted runners may export GRADLE_HOME for an unrelated preinstalled version.
    # The earlier wrapper step, not that global installation, supplies this harness.
    cache = Path(os.environ.get('GRADLE_USER_HOME') or Path.home() / '.gradle')
    candidates = sorted((cache / 'wrapper/dists').glob(f'{dist[1]}-{dist[2]}/*/{dist[1]}/lib'))
    if os.environ.get('GRADLE_HOME'):
        candidates.append(Path(os.environ['GRADLE_HOME']) / 'lib')
    required = (f'{dist[1].replace("gradle-", "gradle-launcher-", 1)}.jar',
                'kotlin-compiler-embeddable-[0-9]*.jar', 'kotlin-stdlib-[0-9]*.jar',
                'kotlinx-serialization-core-jvm-[0-9]*.jar', 'junit-[0-9]*.jar',
                'hamcrest-core-[0-9]*.jar')
    for lib in candidates:
        if lib.is_dir() and all(any(lib.glob(pattern)) for pattern in required):
            return lib
    raise SystemExit('Cache the project wrapper with (cd src/desktop && bash ./gradlew --version); '
                     'GRADLE_HOME is usable only for the same complete project distribution')


def main():
    lib = gradle_lib()
    jars = []
    for name in ('kotlin-stdlib', 'kotlinx-serialization-core-jvm', 'junit', 'hamcrest-core'):
        jar = next(lib.glob(f'{name}-[0-9]*.jar'), None)
        if not jar:
            raise SystemExit(f'Missing {name} in {lib}; use the project wrapper distribution')
        jars.append(str(jar))
    cp = os.pathsep.join(jars)
    sources = [
        ROOT / 'src/shared/core/src/main/kotlin/com/openminis/app/data/model/LLMModel.kt',
        CORE / 'main/kotlin/com/openminis/core/GroupRouting.kt',
        CORE / 'test/kotlin/com/openminis/core/GroupRoutingTest.kt',
        ANDROID / 'main' / ROUTING / 'GroupRouter.kt',
        ANDROID / 'main' / ROUTING / 'MemberHealth.kt',
        ANDROID / 'main' / ROUTING / 'RouteOutcome.kt',
        ANDROID / 'test' / ROUTING / 'GroupRouterTest.kt',
        ANDROID / 'test' / ROUTING / 'CredentialRotationTest.kt',
    ]
    with tempfile.TemporaryDirectory(prefix='routing-jvm-') as tmp:
        fixture = Path(tmp) / 'ProviderFixtures.kt'
        fixture.write_text(FIXTURES, encoding='utf-8')
        classes = Path(tmp) / 'classes'
        subprocess.run(['java', '-cp', str(lib / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                        '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp,
                        '-d', classes, fixture, *sources], check=True)
        subprocess.run(['java', '-cp', str(classes) + os.pathsep + cp, 'org.junit.runner.JUnitCore',
                        'com.openminis.core.GroupRoutingTest',
                        'com.openminis.app.data.routing.GroupRouterTest',
                        'com.openminis.app.data.routing.CredentialRotationTest'], check=True)


if __name__ == '__main__':
    main()
