#!/usr/bin/env python3
"""Compile canonical automation policy + Android ScheduledTask consumer offline, no APK claim."""
import os
from pathlib import Path
import subprocess
import tempfile
from test_shared_group_routing import gradle_lib

ROOT = Path(__file__).resolve().parents[1]
CORE = ROOT / 'src/shared/core/src'
ANDROID = ROOT / 'src/android/app/src/main/java/com/openminis/app/data/ScheduledTaskStore.kt'

def main():
    cache = Path(os.environ.get('GRADLE_USER_HOME', Path.home() / '.gradle')) / 'caches/modules-2/files-2.1'
    names = ('kotlin-stdlib-2.1.0.jar','kotlin-test-2.1.0.jar','kotlin-test-junit-2.1.0.jar',
             'kotlinx-serialization-core-jvm-1.7.3.jar','kotlinx-serialization-json-jvm-1.7.3.jar',
             'junit-4.13.2.jar','hamcrest-core-1.3.jar','annotations-13.0.jar')
    jars = []
    for name in names:
        matches = sorted(cache.rglob(name))
        if not matches:
            raise SystemExit('Missing cached dependency: ' + name)
        jars.append(str(matches[0]))
    cp = os.pathsep.join(jars)
    source = ANDROID.read_text(encoding='utf-8')
    source = source[source.index('data class ScheduledTask('):source.index('/**\n * 读写')]
    # The entire public DTO/companion is actual Android source, only Context/JSON/file IO omitted.
    with tempfile.TemporaryDirectory(prefix='shared-automation-') as temporary:
        temp = Path(temporary)
        android = temp / 'ScheduledTask.kt'
        android.write_text('package com.openminis.app.data\n' + source, encoding='utf-8')
        check = temp / 'AndroidAutomationCheck.kt'
        check.write_text('''package com.openminis.app.data
object AndroidAutomationCheck {
 @JvmStatic fun main(args: Array<String>) {
  check(ScheduledTask.MIN_AGENT_MINUTES == com.openminis.core.AutomationPolicy.MIN_MINUTES)
  check(ScheduledTask.MAX_AGENT_MINUTES == com.openminis.core.AutomationPolicy.MAX_MINUTES)
  check(ScheduledTask.DEFAULT_AGENT_MINUTES == com.openminis.core.AutomationPolicy.DEFAULT_MINUTES)
  for (n in listOf(Int.MIN_VALUE,-1,0,1,10,30,31,Int.MAX_VALUE))
   check(ScheduledTask.clampAgentMinutes(n) == com.openminis.core.AutomationPolicy.clampMinutes(n))
  check(ScheduledTask.normalizeMode("invalid") == ScheduledTask.MODE_NOTIFY)
  check(ScheduledTask.normalizeMode(" agent ") == ScheduledTask.MODE_AGENT)
  check(ScheduledTask.normalizeOutputMode("invalid") == ScheduledTask.OUTPUT_DEDICATED)
  println("PASS Android canonical automation budget consumer; existing mode/routing defaults unchanged")
 }
}
''', encoding='utf-8')
        sources = [CORE / 'main/kotlin/com/openminis/core/AutomationPolicy.kt', CORE / 'test/kotlin/com/openminis/core/AutomationPolicyTest.kt', android, check]
        classes = temp / 'classes'
        subprocess.run(['java','-cp',str(gradle_lib() / '*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                        '-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',str(classes),*map(str,sources)],check=True,cwd=ROOT)
        runtime = str(classes) + os.pathsep + cp
        subprocess.run(['java','-cp',runtime,'org.junit.runner.JUnitCore','com.openminis.core.AutomationPolicyTest'],check=True,cwd=ROOT)
        subprocess.run(['java','-cp',runtime,'com.openminis.app.data.AndroidAutomationCheck'],check=True,cwd=ROOT)
    print('PASS canonical shared automation portability and real Android DTO consumer; no full APK or platform scheduler claim')

if __name__ == '__main__':
    main()
