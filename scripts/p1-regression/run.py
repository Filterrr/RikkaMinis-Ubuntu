#!/usr/bin/env python3
"""Run real production ViewModels with Android API fixtures and actual SQLite DAO SQL.
No device data, provider, Android UI or full APK is exercised here.
"""
from pathlib import Path
import argparse
import os
import subprocess
import tempfile
import urllib.request
import zipfile

here = Path(__file__).resolve().parent
repo = here.parent.parent
src = repo / 'src/android/app/src/main/java/com/openminis/app'
modules = {
    'workflow': 'AcceptanceEngine WorkflowJsonSchema WorkflowCommand WorkflowModel WorkflowRunner WorkflowCodec WorkflowTemplateStore WorkflowSchema WorkflowTemplateDeletion',
    'artifacts': 'VersionDiff ArtifactPathPolicy ArtifactTreeScan ArtifactModels EditDraftPolicy SelectiveRollback ArtifactBlobStore ArtifactBlobGarbageCollector ArtifactMime ArtifactRecorder ArtifactSchema ArtifactRepository ArtifactCenter ArtifactExporter',
    'project': 'ProjectPolicy ProjectStore ProjectSchema',
    # ProjectStore.delete clears the project's on-disk reply preferences.
    'conversation': 'ProjectReplies ProjectPreferences AnalysisOrder TaskFocus ProjectMemorySpace',
    'ui/chat': 'SessionWriteGate ComposerInputEffects',
    'ui/project': 'ProjectBindingBridge ProjectPickerViewModel',
    'ui/workflow': 'WorkflowRunViewModel WorkflowTemplatesViewModel',
    'ui/artifacts': 'ArtifactsViewModel EditCanvasViewModel',
    'data': 'ComposerDraftStore',
    'data/db': 'ProjectDao ProjectEntity ArtifactDao ArtifactEntities WorkflowDao WorkflowEntities',
}
production = [str(src / folder / f'{name}.kt') for folder, names in modules.items() for name in names.split()]
# [fix/session-title-garbled] ChatViewModel's promoteDraftIfNeeded / restore
# block call the pure-JVM title sanitizer, so the generated DraftLifecycle
# harness must compile it too.
production.append(str(src / 'data/SessionTitleSanitizer.kt'))
production.append(str(repo / 'src/shared/core/src/main/kotlin/com/openminis/app/data/model/ThinkingLevel.kt'))
# Resolver added by the managed-root fix is also production code, not a fixture.
for path in (src / 'artifacts').glob('*Resolver.kt'):
    if str(path) not in production:
        production.append(str(path))
production.append(str(src / 'data/SessionComposerDraft.kt'))
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--check-sources', action='store_true', help='Validate production inputs offline, without tools or build outputs')
args = parser.parse_args()
missing = [str(Path(path).relative_to(repo)) for path in production if not Path(path).is_file()]
if missing:
    parser.error('Missing production sources: ' + ', '.join(missing))
if args.check_sources:
    print(f'PASS P1 production inputs: {len(production)} files, including shared ThinkingLevel.kt')
    raise SystemExit(0)

tools = Path(os.environ.get('P1_TOOLCHAIN', '/tmp/rma'))
tools.mkdir(parents=True, exist_ok=True)
compiler = tools / 'kotlinc/bin/kotlinc'
if not compiler.exists():
    archive = tools / 'kotlin-compiler-2.1.0.zip'
    urllib.request.urlretrieve('https://github.com/JetBrains/kotlin/releases/download/v2.1.0/kotlin-compiler-2.1.0.zip', archive)
    with zipfile.ZipFile(archive) as z:
        z.extractall(tools)
    compiler.chmod(0o755)
java_home = os.environ.get('JAVA_HOME')
if not java_home and (tools / 'jre/bin/java').exists():
    java_home = str(tools / 'jre')
env = dict(os.environ)
if java_home:
    env['JAVA_HOME'] = java_home
env['LC_ALL'] = 'C.UTF-8'
java = str(Path(java_home) / 'bin/java') if java_home else 'java'
artifacts = [
    ('com/google/re2j/re2j/1.8', 're2j-1.8.jar'),
    ('org/json/json/20231013', 'json-20231013.jar'),
    ('org/xerial/sqlite-jdbc/3.45.1.0', 'sqlite-jdbc-3.45.1.0.jar'),
    ('org/slf4j/slf4j-api/2.0.13', 'slf4j-api-2.0.13.jar'),
    ('org/slf4j/slf4j-nop/2.0.13', 'slf4j-nop-2.0.13.jar'),
    # ThinkingLevel.kt is a shared kotlinx.serialization @Serializable enum.
    ('org/jetbrains/kotlinx/kotlinx-serialization-core-jvm/1.7.3', 'kotlinx-serialization-core-jvm-1.7.3.jar'),
]
for url, name in artifacts:
    if not (tools / name).exists():
        urllib.request.urlretrieve(f'https://repo.maven.apache.org/maven2/{url}/{name}', tools / name)
cp = os.pathsep.join(str(p) for p in [tools / 'kotlinc/lib/kotlinx-coroutines-core-jvm.jar', tools / 'kotlinc/lib/kotlin-stdlib.jar', tools / 'kotlinc/lib/kotlin-reflect.jar'] + [tools / name for _, name in artifacts])
with tempfile.TemporaryDirectory(prefix='p1-regression-') as tmp:
    output = Path(tmp) / 'regression.jar'
    subprocess.run(['python3', str(here / 'generate_draft.py'), tmp], env=env, check=True)
    generated = str(Path(tmp) / 'DraftLifecycle.kt')
    cmd = [str(compiler), '-J-Xmx512m', '-J-XX:ActiveProcessorCount=3', '-nowarn', '-cp', cp, *production, *[str(p) for p in here.glob('*.kt')], generated, '-d', str(output)]
    subprocess.run(cmd, env=env, check=True)
    mains = os.environ.get('P1_MAINS', 'EditorRegressionKt WorkflowRegressionKt ArtifactRegressionKt DraftLifecycleKt').split()
    for main in mains:
        subprocess.run([java, '-Xmx256m', '-cp', cp + os.pathsep + str(output), f'audit.{main}'], env=env, check=True)
