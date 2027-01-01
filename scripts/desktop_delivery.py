#!/usr/bin/env python3
"""Fail-closed Desktop delivery: audit evidence, archive a matching snapshot, verify bytes.

Only Python's standard library is needed. SHA-256 proves consistency, not publisher identity.
Creating a release never builds, launches, downloads, commits or overwrites an existing release.
"""
from __future__ import annotations

import argparse
from collections import Counter
import hashlib
import importlib.util
import json
import os
from pathlib import Path, PurePosixPath
import posixpath
import shutil
import stat
import struct
import subprocess
import sys
import tarfile
import tempfile
import time
import xml.etree.ElementTree as ET
import zipfile

# verify must stay standalone/stdlib-only; import supervision lazily in recheck.

ROOT = Path(__file__).resolve().parents[1]
EXPECTED_JUNIT = {'shared-core': 87, 'service': 139}
EXPECTED_STAGES = {'kotlin': 1, 'regression': 15, 'native': 1, 'package': 3}
RECHECK_SPECS = (
    ('shared-core', ('scripts/check_shared_core.py',), '.'),
    ('theme-tokens', ('scripts/generate_desktop_tokens.py', '--check'), '.'),
    ('unified-workflow', ('scripts/test_unified_build_workflow.py', '-v'), '.'),
    ('shared-inputs', ('scripts/test_shared_regression_inputs.py', '-v'), '.'),
    ('package-negative', ('-m', 'unittest', 'discover', '-s', 'src/desktop/tests', '-p', 'test_package_smoke.py', '-v'), '.'),
    ('delivery-negative', ('-m', 'unittest', 'discover', '-s', 'tests', '-p', 'test_desktop_delivery.py', '-v'), '.'),
    ('acceptance-process', ('-m', 'unittest', 'discover', '-s', 'tests', '-p', 'test_acceptance_process.py', '-v'), '.'),
    ('node-ui', ('npm', 'test'), 'src/desktop'),
    ('android-shared-execution', ('scripts/test_shared_execution.py',), '.'),
    ('android-shared-routing', ('scripts/test_shared_group_routing.py',), '.'),
    ('android-shared-prompt', ('scripts/test_shared_prompt_context.py',), '.'),
    ('shared-tools-portability', ('scripts/test_shared_tools.py',), '.'),
    ('android-p1-inputs', ('scripts/p1-regression/run.py', '--check-sources'), '.'),
    ('android-p1', ('scripts/p1-regression/run.py',), '.'),
    ('diff-whitespace', ('git', 'diff', '--check'), '.'),
)
RECHECK_NAMES = tuple(spec[0] for spec in RECHECK_SPECS)
NON_PYTHON_CHECKS = {'node-ui', 'diff-whitespace'}
ACCEPTANCE = 'docs/desktop/qa/MCP-RESOURCES-ACCEPTANCE.md'
SCOPE = 'Linux ARM64 / Ubuntu 24.04 Android PRoot / Xvfb / explicit --no-sandbox; not an installer or cross-platform acceptance'


def need(condition, message):
    if not condition:
        raise ValueError(message)


def digest(path):
    with Path(path).open('rb') as stream:
        return stream_digest(stream)[0]


def stream_digest(stream):
    sha, size = hashlib.sha256(), 0
    for chunk in iter(lambda: stream.read(1024 * 1024), b''):
        size += len(chunk)
        sha.update(chunk)
    return sha.hexdigest(), size


def read_json(path):
    return json.loads(Path(path).read_text(encoding='utf-8'))


def write_json(path, value):
    Path(path).parent.mkdir(parents=True, exist_ok=True)
    Path(path).write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')


def relative_name(name):
    need(isinstance(name, str) and bool(name), 'Empty relative path')
    p = PurePosixPath(name)
    need(not p.is_absolute() and all(part not in ('', '.', '..') for part in name.split('/')),
         'Unsafe relative path: ' + name)
    need('\\' not in name and '\n' not in name and '\r' not in name, 'Unsupported path spelling: ' + repr(name))
    return name


def safe_link(name, target):
    relative_name(name)
    need(bool(target) and not target.startswith('/') and '\\' not in target and '\n' not in target,
         'Unsafe symlink: ' + name)
    resolved = posixpath.normpath(posixpath.join(posixpath.dirname(name), target))
    need(resolved != '..' and not resolved.startswith('../'), 'Escaping symlink: ' + name)


def file_record(path, base):
    name = relative_name(Path(path).relative_to(base).as_posix())
    mode = stat.S_IMODE(path.lstat().st_mode)
    need(not mode & 0o7000, 'Privileged mode is not allowed in portable archive: ' + name)
    record = {'path': name, 'mode': oct(mode)}
    if path.is_symlink():
        target = os.readlink(path)
        safe_link(name, target)
        need(path.resolve().is_relative_to(Path(base).resolve()), 'Symlink escapes live tree: ' + name)
        record.update(type='symlink', target=target)
    else:
        need(path.is_file(), 'Not a regular file: ' + name)
        record.update(type='file', bytes=path.stat().st_size, sha256=digest(path))
    return record


def manifest(paths, base):
    result = [file_record(path, base) for path in sorted(paths)]
    names = {record['path']: record for record in result}
    need(len(result) == len(names), 'Duplicate manifest path')
    for name in names:
        for parent in PurePosixPath(name).parents:
            need(str(parent) not in names, 'Manifest file is also an ancestor: ' + name)
    return result


def tree_files(root):
    return sorted(p for p in Path(root).rglob('*') if p.is_file() or p.is_symlink())


def source_files(repo):
    raw = subprocess.check_output(['git', 'ls-files', '--cached', '--others', '--exclude-standard', '-z'], cwd=repo)
    paths = []
    for name in sorted(set(raw.decode().split('\0')) - {''}):
        relative_name(name)
        path = repo / name
        if not (path.is_file() or path.is_symlink()):
            continue  # Deleted tracked inputs and uninitialized gitlinks are not regular files.
        parts = PurePosixPath(name).parts
        lower = path.name.lower()
        need(not any(part in ('.git', 'node_modules', '.gradle', '__pycache__') for part in parts),
             'Private/cache path in source selection: ' + name)
        need(lower not in ('local.properties', 'id_rsa', 'id_ed25519', 'credentials.json', 'cookies.json')
             and not lower.endswith(('.keystore', '.jks', '.p12', '.pfx', '.pem'))
             and not (lower == '.env' or lower.startswith('.env.') and lower not in ('.env.example', '.env.sample')),
             'Credential candidate must be removed before delivery: ' + name)
        paths.append(path)
    need(bool(paths), 'Empty source selection')
    return paths


def production_inputs(repo):
    desktop = repo / 'src/desktop'
    paths = []
    for directory in ('electron', 'renderer', 'resources', 'service/src/main', 'gradle/wrapper'):
        paths.extend(tree_files(desktop / directory))
    paths.extend(tree_files(repo / 'src/shared/core/src/main'))
    for relative in ('package.json', 'package-lock.json', 'build.gradle.kts', 'settings.gradle.kts',
                     'gradle.properties', 'gradlew', 'gradlew.bat', 'service/build.gradle.kts',
                     'scripts/check.cjs', 'scripts/runtime.cjs'):
        paths.append(desktop / relative)
    paths.extend([repo / 'src/shared/core/build.gradle.kts', repo / 'LICENSE'])
    return manifest(set(paths), repo)


class Asar:
    """Read packed regular files with bounds checks; never follow asar links or extract."""
    def __init__(self, path):
        self.path = Path(path)
        with self.path.open('rb') as stream:
            prefix = stream.read(16)
            need(len(prefix) == 16, 'Truncated ASAR header')
            _, header_bytes, _, json_bytes = struct.unpack('<4I', prefix)
            need(0 < json_bytes <= 16 * 1024 * 1024 and json_bytes + 8 <= header_bytes,
                 'Invalid ASAR header lengths')
            self.header = json.loads(stream.read(json_bytes))
        self.start = 8 + header_bytes
        self.files = {}
        self.walk(self.header)

    def walk(self, node, prefix=''):
        for name, entry in node.get('files', {}).items():
            full = relative_name(prefix + name)
            if 'files' in entry:
                self.walk(entry, full + '/')
            else:
                self.files[full] = entry

    def read(self, name):
        entry = self.files[name]
        need(not entry.get('unpacked') and 'link' not in entry, 'Unsupported ASAR entry: ' + name)
        offset, size = int(entry['offset']), int(entry['size'])
        need(0 <= offset and 0 <= size <= 64 * 1024 * 1024
             and self.start + offset + size <= self.path.stat().st_size, 'Invalid ASAR file range: ' + name)
        with self.path.open('rb') as stream:
            stream.seek(self.start + offset)
            result = stream.read(size)
        need(len(result) == size, 'Truncated ASAR file: ' + name)
        return result


def compare_runtime_records(source, packed):
    need(len(source) == len(packed), 'Packaged runtime entry count differs')
    normalized = []
    for original, bundled in zip(source, packed):
        before, after = dict(original), dict(bundled)
        before_mode, after_mode = before.pop('mode'), after.pop('mode')
        need(before == after, 'Packaged runtime bytes/links differ: ' + original['path'])
        if before_mode != after_mode:
            # electron-builder normalizes copied regular files, not their content or executable status.
            expected = 0o755 if int(before_mode, 8) & 0o111 else 0o644
            need(original['type'] == 'file' and int(after_mode, 8) == expected,
                 'Unexpected runtime permission change: ' + original['path'])
            normalized.append({'path': original['path'], 'sourceMode': before_mode, 'packedMode': after_mode})
    return normalized


def compare_inputs(repo, unpacked):
    desktop = repo / 'src/desktop'
    asar = Asar(unpacked / 'resources/app.asar')
    records = []
    expected_names = set()
    for directory in ('electron', 'renderer'):
        for path in tree_files(desktop / directory):
            name = path.relative_to(desktop).as_posix()
            expected_names.add(name)
            need(path.read_bytes() == asar.read(name), 'Stale ASAR input: ' + name)
            records.append({'file': name, 'sha256': digest(path), 'exactMatch': True})
    for name in ('resources/icon.png',):
        expected_names.add(name)
        path = desktop / name
        need(path.read_bytes() == asar.read(name), 'Stale ASAR input: ' + name)
        records.append({'file': name, 'sha256': digest(path), 'exactMatch': True})
    metadata = read_json(desktop / 'package.json')
    for key in ('scripts', 'devDependencies', 'build'):
        metadata.pop(key, None)
    expected_names.add('package.json')
    need(json.loads(asar.read('package.json')) == metadata, 'Unexpected packaged metadata change')
    need(set(asar.files) == expected_names, 'ASAR has unexpected or missing files')
    records.append({'file': 'package.json', 'semanticMatch': True,
                    'allowedRemovedFields': ['scripts', 'devDependencies', 'build']})
    libs = desktop / 'service/build/install/rikka-service/lib'
    jars = sorted(libs.glob('*.jar'))
    need({p.name for p in jars} == {p.name for p in (unpacked / 'resources/service/lib').glob('*.jar')},
         'Packaged JAR set differs from installed distribution')
    for jar in jars:
        need(digest(jar) == digest(unpacked / 'resources/service/lib' / jar.name), 'Stale JAR: ' + jar.name)
        records.append({'file': 'service/lib/' + jar.name, 'sha256': digest(jar), 'exactMatch': True})
    for jar_name, entry in (('service.jar', 'com/rikkaminis/desktop/ExplicitContext.class'),
                            ('service.jar', 'com/rikkaminis/desktop/DesktopTools.class'),
                            ('service.jar', 'com/rikkaminis/desktop/ControlledWorkspace.class'),
                            ('service.jar', 'com/rikkaminis/desktop/ToolHistory.class'),
                            ('shared-core.jar', 'com/openminis/core/PromptContext.class'),
                            ('shared-core.jar', 'com/openminis/core/ToolProtocol.class'),
                            ('shared-core.jar', 'com/openminis/core/WorkspaceToolPolicy.class')):
        with zipfile.ZipFile(libs / jar_name) as archive:
            need(entry in archive.namelist(), 'Milestone class missing: ' + entry)
    runtime_source = manifest(tree_files(desktop / 'runtime'), desktop / 'runtime')
    runtime_packed = manifest(tree_files(unpacked / 'resources/runtime'), unpacked / 'resources/runtime')
    normalized_modes = compare_runtime_records(runtime_source, runtime_packed)
    records.append({'file': 'runtime/bin/java', 'sha256': digest(desktop / 'runtime/bin/java'), 'exactMatch': True})
    for source, packed in ((repo / 'LICENSE', unpacked / 'resources/LICENSE-RikkaMinis.txt'),
                            (desktop / 'resources/BUILD.md', unpacked / 'resources/BUILD.md')):
        need(digest(source) == digest(packed), 'Packaged license/build notice differs: ' + source.name)
    return {'passed': True, 'count': len(records), 'checks': records, 'runtimeEntriesCompared': len(runtime_source),
            'fullRuntimeBytesAndLinksEqual': True, 'runtimeModeNormalizations': normalized_modes,
            'runtimeModePolicy': 'unchanged or electron-builder 0755 executable / 0644 non-executable; links unchanged',
            'appAsarSHA256': digest(unpacked / 'resources/app.asar')}


def junit_summary(evidence, live_repo=None):
    result = {}
    for name, expected in EXPECTED_JUNIT.items():
        directory = evidence / 'junit' / name
        paths = sorted(directory.glob('TEST-*.xml'))
        need(bool(paths), 'Missing archived JUnit XML: ' + name)
        counts = Counter({key: 0 for key in ('tests', 'failures', 'errors', 'skipped')})
        for path in paths:
            suite = ET.parse(path).getroot()
            for key in counts:
                counts[key] += int(suite.get(key, 0))
        need(counts['tests'] == expected and not any(counts[key] for key in ('failures', 'errors', 'skipped')),
             'JUnit count/failure mismatch: ' + name)
        if live_repo:
            relative = 'src/shared/core' if name == 'shared-core' else 'src/desktop/service'
            live = live_repo / relative / 'build/test-results/test'
            need({p.name for p in paths} == {p.name for p in live.glob('TEST-*.xml')}, 'Live JUnit suite set changed')
            need(all(digest(p) == digest(live / p.name) for p in paths), 'Live JUnit XML changed: ' + name)
        result[name] = dict(counts)
    return result


def audit_build_provenance(evidence, repo=None, unpacked=None):
    provenance = read_json(evidence / 'BUILD-PROVENANCE.json')
    need(provenance['passed'] is True and provenance['createdBeforeCompilation'] is True,
         'Missing completed build-time source provenance')
    need(provenance['productionInputsBefore'] == provenance['productionInputsAfter'], 'Build-time production source drift')
    need(provenance['acceptanceInputsBefore'] == provenance['acceptanceInputsAfter'], 'Build-time acceptance source drift')
    need([item['stage'] for item in provenance['stages']] == list(EXPECTED_STAGES), 'Incomplete provenance stages')
    for step in provenance['stages']:
        need(step['productionInputsUnchanged'] and step['acceptanceInputsUnchanged']
             and digest(evidence / (step['stage'] + '-results.json')) == step['resultSHA256'],
             'Changed/missing build-stage provenance: ' + step['stage'])
    kotlin = read_json(evidence / 'kotlin-results.json')['steps']
    need(len(kotlin) == 1 and kotlin[0]['command'] == ['bash', './gradlew', '--offline', '--no-daemon', '--rerun-tasks',
         ':shared-core:test', ':service:test', ':service:installDist'] and kotlin[0]['cwd'] == 'src/desktop',
         'Build provenance did not force real Kotlin recompilation')
    report = read_json(evidence / 'package/report.json')
    jars = provenance['packageJars']
    compare_runtime_records(provenance['installedJarsAfterCompilation'], jars)
    need({item['path']: item['sha256'] for item in jars} ==
         {item['name']: item['sha256'] for item in report['package']['jars']}, 'Build JARs differ from accepted package')
    need(provenance['appAsarSHA256'] == report['package']['appAsarSHA256']
         and provenance['packageJavaSHA256'] == report['package']['javaSHA256']
         and provenance['packageExecutableSHA256'] == report['executableSHA256'], 'Accepted package differs from fresh build')
    if repo is not None:
        need(provenance['productionInputsBefore'] == production_inputs(repo), 'Current source differs from pre-compilation inputs')
        sys.path.insert(0, str(repo / 'scripts'))
        from desktop_acceptance import acceptance_inputs
        need(provenance['acceptanceInputsBefore'] == acceptance_inputs(repo), 'Current test sources differ from acceptance')
    if unpacked is not None:
        lib = unpacked / 'resources/service/lib'
        need(jars == manifest(sorted(lib.glob('*.jar')), lib), 'Current JARs differ from freshly accepted package')
    return provenance


def need_clean_command(step):
    need(step.get('exitCode') == 0 and step.get('timedOut') is False
         and step.get('cleanupComplete') is True and step.get('cleanupDeadlineExceeded') is False
         and step.get('remainingPIDs') == [] and step.get('cleanupErrors') == [],
         'Failed/incomplete command supervision: ' + str(step.get('name', 'unnamed')))


def audit_controlled_tools(directory, runs):
    need(isinstance(runs, list) and len(runs) == 2, 'Missing controlled-tools cold starts')
    first = runs[0].get('controlledTools', {})
    second = runs[1].get('controlledTools', {})
    first_flags = ('realPreload', 'defaultOff', 'explicitOptInCheckbox', 'perCallReadConfirmation',
                   'fixedDirectoryAndFullArgumentsVisible', 'readBytesCreatedAfterPending',
                   'approvedReadAndListRoundTrip', 'htmlEscaped',
                   'duplicateCrossSessionWrongRunAndExtraFieldsRejected', 'denialReturnsErrorWithoutData',
                   'stopCancelsApproval', 'settingsUnsavedInputPreserved', 'draftOptInIsolated',
                   'followUpToolsOffWithVisibleHistory', 'pendingLeftForColdRestart')
    second_flags = ('realPreload', 'noAutomaticResend', 'oldDecisionRejected',
                    'noApprovalAuthorityRestored', 'draftOptInNotPersisted', 'approvedHistoryVisibleAndEscaped')
    need(all(first.get(name) is True for name in first_flags)
         and all(second.get(name) is True for name in second_flags), 'Controlled-tools evidence incomplete')
    need(first.get('loopbackRequests') == second.get('loopbackRequestsUnchanged') == 12,
         'Controlled-tools request/restart count mismatch')
    need(second.get('recoveredApprovalStatus') in ('cancelled', 'interrupted')
         and second.get('shutdownScope') == 'Real graceful window close and cold restart; not a SIGKILL/crash test',
         'Controlled-tools recovery scope changed')
    need(first.get('evidence') == second.get('evidence') == 'tools-evidence.json', 'Unexpected tools evidence path')
    evidence = read_json(directory / 'tools-evidence.json')
    need(evidence.get('privateReasoningCaptured') is False and evidence.get('fixtureErrors') == []
         and evidence.get('readFixtureCreatedAfterPending') is True, 'Invalid tools fixture/privacy evidence')
    checks = evidence.get('runs', [])
    need(len(checks) == 2 and all(item.get('passed') is True for item in checks)
         and [item.get('coldStart') for item in checks] == [1, 2]
         and [item.get('checks') for item in checks] == [first, second], 'Tools evidence/run summary mismatch')
    need(len(evidence.get('loopbackRequests', [])) == 12, 'Missing tools loopback exchanges')
    for name in ('tools-read-pending.png', 'tools-approval-requires-checkbox.png',
                 'tools-approved-escaped-result.png', 'tools-denied-no-file-data.png',
                 'tools-stopped-no-approval.png', 'tools-cold-restart-no-authority.png'):
        need(name in evidence.get('screenshots', []) and (directory / name).is_file()
             and (directory / name).stat().st_size > 0, 'Missing tools screenshot: ' + name)
    return {'toolColdStarts': 2, 'perCallApproval': True, 'noAuthorityRestored': True,
            'fixtureRequests': 12, 'crashRecoveryClaimed': False}


def audit_mcp_resources(directory, runs):
    need(isinstance(runs, list) and len(runs) == 2, 'Missing MCP-resource cold starts')
    first, second = (runs[0].get('mcpResources', {}), runs[1].get('mcpResources', {}))
    first_flags = ('realPreload', 'defaultOff', 'previewNoNetwork', 'explicitMcpOnlyScopeWithoutLocalDirectory',
                   'perCallEndpointApproval', 'listReadNativeRoundTrip', 'denialZeroMcpRequests',
                   'rawTextLfCrlfAndHtmlSafe', 'stopDuringInitializePreventsFurtherDispatch',
                   'followUpNoToolsWithHistory', 'portableHistoryNoRuntimeEndpoint', 'pendingLeftForColdRestart')
    second_flags = ('realPreload', 'noAutomaticConnection', 'oldDecisionRejected', 'noAuthorityRestored', 'safeVisibleTextHistory')
    need(all(first.get(key) is True for key in first_flags)
         and all(second.get(key) is True for key in second_flags), 'MCP-resource native evidence incomplete')
    need(first.get('evidence') == second.get('evidence') == 'mcp-resources-evidence.json', 'Unexpected MCP evidence path')
    need(second.get('shutdownScope') == 'Graceful window close and new cold launch, not crash/SIGKILL', 'MCP recovery scope changed')
    evidence = read_json(directory / 'mcp-resources-evidence.json')
    need(evidence.get('privateReasoningCaptured') is False and evidence.get('fixtureErrors') == [], 'Invalid MCP privacy/fixture evidence')
    checks = evidence.get('runs', [])
    need(len(checks) == 2 and [check.get('coldStart') for check in checks] == [1, 2]
         and all(check.get('passed') is True for check in checks)
         and [check.get('checks') for check in checks] == [first, second], 'MCP evidence/run mismatch')
    remote = evidence.get('mcpRequests', [])
    need([entry.get('method') for entry in remote] == [
        'initialize', 'notifications/initialized', 'resources/list',
        'initialize', 'notifications/initialized', 'resources/read', 'initialize'],
        'Unexpected MCP method/count; no remote tools or automatic replay allowed')
    requests = evidence.get('modelRequests', [])
    need(len(requests) == 10, 'MCP model exchange count mismatch')
    for task, expected in (('native-mcp-default-off', 1), ('native-mcp-deny', 2), ('native-mcp-list', 2),
                           ('native-mcp-read', 2), ('native-mcp-follow-up', 1), ('native-mcp-stop', 1), ('native-mcp-recovery', 1)):
        need(sum(entry.get('task') == task for entry in requests) == expected, 'Missing MCP model task: ' + task)
    selected = evidence.get('selectedServerId')
    need(isinstance(selected, str) and bool(selected.strip()) and len(selected) <= 128,
         'Missing selected MCP server identity')
    for request in requests:
        expected_tools = request.get('task') not in ('native-mcp-default-off', 'native-mcp-follow-up')
        need(request.get('hasTools') is expected_tools, 'MCP model tools missing or unexpectedly enabled')
        names, enums = request.get('toolNames'), request.get('serverEnums')
        if expected_tools:
            need(isinstance(names, list) and len(names) == 2 and
                 sorted(names) == ['mcp_resource_read', 'mcp_resources_list'], 'MCP-only model tool scope changed')
            need(enums == [[selected], [selected]], 'MCP selected server enum missing or changed')
        else:
            need(names == [] and enums == [], 'Tools-off model request included tool definitions')
    for name in ('mcp-resources-explicit-endpoint-review.png', 'mcp-resources-per-call-approval.png',
                 'mcp-resources-native-mcp-read-complete.png', 'mcp-resources-cold-history-no-authority.png'):
        need(name in evidence.get('screenshots', []) and (directory / name).is_file()
             and (directory / name).stat().st_size > 0, 'Missing MCP screenshot: ' + name)
    return {'coldStarts': 2, 'perCallApproval': True, 'noAuthorityRestored': True,
            'mcpRequests': 7, 'modelRequests': 10, 'remoteToolsCallAllowed': False, 'remoteSideEffectsGuaranteedAbsent': False}


def audit_evidence(evidence, live_repo=None, unpacked=None):
    provenance = audit_build_provenance(evidence, live_repo, unpacked)
    stages = {}
    for stage, expected in EXPECTED_STAGES.items():
        data = read_json(evidence / (stage + '-results.json'))
        steps = data['steps']
        need(data.get('passed') is True and data['completed'] == data['expected'] == expected == len(steps),
             'Incomplete evidence stage: ' + stage)
        need(len({step['name'] for step in steps}) == expected, 'Duplicate evidence steps')
        for step in steps:
            need_clean_command(step)
            name = relative_name(step['log'])
            need(step['exitCode'] == 0 and digest(evidence / name) == step['logSHA256'],
                 'Failed/changed evidence log: ' + name)
        stages[stage] = {'steps': expected, 'allLogHashesMatch': True}
    reports = {}
    for mode in ('native', 'package'):
        data = read_json(evidence / mode / 'report.json')
        need(data.get('passed') is True and data['mode'] == mode and len(data['runs']) == 2,
             'Incomplete native acceptance: ' + mode)
        need(data['platform'] == 'Linux' and data['hostArch'] in ('aarch64', 'arm64')
             and data['noSandboxExplicit'] is True, 'Native scope changed')
        cleanup = data['cleanup']
        need(cleanup.get('remainingPIDs') == [] and cleanup.get('isolatedDataRemoved') is True
             and cleanup.get('errors', []) == []
             and set(cleanup) <= {'remainingPIDs', 'isolatedDataRemoved', 'errors'}, 'Native cleanup incomplete')
        for number, run in enumerate(data['runs'], 1):
            need(run['coldStart'] == number and run['realIPC'] and run['sharedCore'] and run['contextIsolation']
                 and run['rendererNodeDisabled'] and run['gracefulShutdown'] and not run['remainingPIDs'],
                 'Native process/IPC assertions failed')
        context = data['runs'][0]['explicitContext']
        race = context['draftRaces']
        need(context['fullReviewedText'] and context['leadingNewlinesExact'] and context['upstreamEqualsVisibleSnapshot']
             and context['loopbackRequests'] == 6, 'Explicit-context evidence incomplete')
        need(race['responseGateInstrumentation'] is True and race['fullyUninstrumented'] is False
             and race['gateRunsOriginalIpcBeforeHoldingResponse'] is True
             and race['uiCreateCalls'] == 2 and race['uiMessageCalls'] == 4
             and race['backendUserMessagesPerCreatedSession'] == [2, 2], 'Draft-race scope is not explicit')
        need(data['runs'][1]['explicitContext']['noAutomaticResend'], 'Cold restart resend evidence missing')
        reports[mode] = {'coldStarts': 2, 'gracefulShutdowns': 2, 'noResidualPIDs': True,
                         'responseGateInstrumentation': True, 'fullyUninstrumented': False,
                         'controlledTools': audit_controlled_tools(evidence / mode, data['runs']),
                         'mcpResources': audit_mcp_resources(evidence / mode, data['runs'])}
        if unpacked:
            need(digest(unpacked / 'rikkaminis') == data['executableSHA256'], 'Native executable changed')
    equality = read_json(evidence / 'package-input-equality.json')
    need(equality['passed'] is True and equality['count'] == len(equality['checks']) == 28,
         'Original production-input checks missing')
    package = read_json(evidence / 'package/report.json')['package']
    static = read_json(evidence / 'package/package-static.json')
    need(static == package and static['staticPassed'] and static['staticDoesNotProveRuntime'],
         'Static package evidence differs from runtime package')
    need(equality['appAsarSHA256'] == package['appAsarSHA256'], 'Evidence refers to different app.asar files')
    result = {'passed': True, 'scope': SCOPE, 'stages': stages, 'junit': junit_summary(evidence, live_repo), 'reports': reports,
              'buildSourceBoundBeforeCompilation': True, 'buildProvenanceSHA256': digest(evidence / 'BUILD-PROVENANCE.json')}
    regression = read_json(evidence / 'regression-results.json')
    validate_rechecks(evidence, {**regression, 'productionInputsBefore': provenance['productionInputsBefore'],
                               'productionInputsAfter': provenance['productionInputsAfter']})
    if live_repo is not None and unpacked is not None:
        sys.path.insert(0, str(live_repo / 'src/desktop/tests'))
        from package_smoke import inspect
        _, current = inspect(unpacked)
        for key in ('appAsarSHA256', 'javaSHA256', 'jars', 'platform', 'appArch', 'javaArch'):
            need(current[key] == package[key], 'Live package no longer matches acceptance: ' + key)
        current_inputs = compare_inputs(live_repo, unpacked)
        need(current_inputs['count'] == 28, 'Production-input count changed; rebaseline acceptance explicitly')
        hashes = {item['file']: item.get('sha256') for item in current_inputs['checks']}
        need(all(item.get('sha256') == hashes.get(item['file']) for item in equality['checks']),
             'Original input-equality record is stale')
        result.update(packageInputs=current_inputs, productionInputs=production_inputs(live_repo))
    return result


def verify_archive(path, records, prefix):
    relative_name(prefix)
    expected = {prefix + '/' + item['path']: item for item in records}
    need(len(expected) == len(records), 'Duplicate archive manifest path')
    seen, total = set(), 0
    with tarfile.open(path, 'r:gz') as archive:
        for member in archive:
            relative_name(member.name)
            need(member.name not in seen and member.name in expected, 'Unexpected/duplicate archive member: ' + member.name)
            seen.add(member.name)
            record = expected[member.name]
            need(member.mode == int(record['mode'], 8), 'Archive mode changed: ' + member.name)
            need(member.uid == member.gid == 0, 'Non-normalized archive ownership')
            if record['type'] == 'symlink':
                safe_link(record['path'], member.linkname)
                need(member.issym() and member.linkname == record['target'], 'Archive symlink changed: ' + member.name)
            else:
                need(member.isfile() and member.size == record['bytes'], 'Archive size/type changed: ' + member.name)
                actual_sha, size = stream_digest(archive.extractfile(member))
                need(size == record['bytes'] and actual_sha == record['sha256'], 'Archive bytes changed: ' + member.name)
                total += size
    need(seen == set(expected), 'Archive is missing manifest members')
    return {'members': len(seen), 'bytesRead': total, 'allMemberHashesModesAndLinksMatch': True}


def make_archive(path, files, base, prefix, records):
    print('ARCHIVE ' + path.name + ' files=' + str(len(files)), flush=True)
    temporary = path.with_name(path.name + '.part')
    with tarfile.open(temporary, 'w:gz', compresslevel=3, dereference=False) as archive:
        for file in sorted(files):
            info = archive.gettarinfo(str(file), arcname=prefix + '/' + file.relative_to(base).as_posix())
            info.uid = info.gid = 0
            info.uname = info.gname = 'root'
            if file.is_symlink():
                archive.addfile(info)
            else:
                info.type, info.linkname = tarfile.REGTYPE, ''  # No implicit inode hardlinks.
                with file.open('rb') as stream:
                    archive.addfile(info, stream)
    report = verify_archive(temporary, records, prefix)
    os.replace(temporary, path)
    print('VERIFIED ' + path.name, flush=True)
    return {'file': path.name, 'bytes': path.stat().st_size, 'sha256': digest(path), 'prefix': prefix, **report}


def verify_delivery(directory):
    directory = Path(directory)
    lines = (directory / 'SHA256SUMS').read_text(encoding='utf-8').splitlines()
    expected = {}
    for line in lines:
        sha, separator, name = line.partition('  ')
        need(separator and len(sha) == 64 and all(c in '0123456789abcdef' for c in sha), 'Malformed SHA256SUMS')
        relative_name(name)
        need(name not in expected and name != 'SHA256SUMS', 'Duplicate/self-referencing checksum path')
        expected[name] = sha
    actual = {p.relative_to(directory).as_posix() for p in tree_files(directory) if p != directory / 'SHA256SUMS'}
    need(actual == set(expected), 'Delivery has missing or unexpected files')
    for name, sha in expected.items():
        path = directory / name
        need(not path.is_symlink() and digest(path) == sha, 'Delivery checksum mismatch: ' + name)
    delivery = read_json(directory / 'DELIVERY.json')
    need(delivery['passed'] is True and delivery['notCommittedOrPushed'] is True, 'Incomplete delivery metadata')
    results = []
    for archive in delivery['archives']:
        path = directory / relative_name(archive['file'])
        need(path.stat().st_size == archive['bytes'] and digest(path) == archive['sha256'], 'Archive digest mismatch')
        records = read_json(directory / relative_name(archive['manifest']))['files']
        report = verify_archive(path, records, archive['prefix'])
        need(report['members'] == archive['members'], 'Archive manifest count mismatch')
        results.append({'file': path.name, **report})
    evidence = audit_evidence(directory / 'evidence')
    checks = read_json(directory / 'delivery-checks/recheck-results.json')
    validate_rechecks(directory / 'delivery-checks', checks)
    need(checks['productionInputsBefore'] == checks['productionInputsAfter']
         == delivery['productionInputs'], 'Production-input fingerprint changed')
    return {'passed': True, 'scope': delivery['scope'], 'checksumsVerified': len(expected),
            'archives': results, 'junit': evidence['junit'], 'recheckSteps': checks['completed'],
            'publisherAuthenticated': False, 'extractionOrGuiImplied': False}


def validate_rechecks(directory, checks):
    need(checks['passed'] is True and checks['completed'] == checks['expected'] == len(checks['steps'])
         == len(RECHECK_SPECS), 'Incomplete delivery recheck')
    need(tuple(step['name'] for step in checks['steps']) == RECHECK_NAMES,
         'Missing/duplicate/reordered delivery recheck step')
    need(len({step['log'] for step in checks['steps']}) == len(RECHECK_SPECS), 'Shared recheck log path')
    need(checks['productionInputsBefore'] == checks['productionInputsAfter'], 'Production inputs changed during recheck')
    for step, (name, arguments, cwd) in zip(checks['steps'], RECHECK_SPECS):
        need_clean_command(step)
        command = step['command']
        need(bool(command), 'Empty recheck command')
        if name in NON_PYTHON_CHECKS:
            expected = list(arguments)
            need(command == expected, 'Wrong recheck command: ' + name)
        else:
            need(Path(command[0]).name in ('python', 'python3', 'python3.12', 'python3.13', 'python3.exe', 'python.exe')
                 and command[1:] == list(arguments), 'Wrong Python recheck command: ' + name)
        need(step['cwd'] == cwd and step['log'] == name + '.log', 'Wrong recheck cwd/log: ' + name)
        need(step['exitCode'] == 0 and digest(directory / relative_name(step['log'])) == step['logSHA256'],
             'Failed/changed delivery recheck log: ' + name)


def recheck(args):
    from acceptance_process import run_command
    repo, output = args.repo.resolve(), args.output.resolve()
    need(not output.exists(), 'Recheck output already exists; choose a fresh path')
    output.mkdir(parents=True)
    before = production_inputs(repo)
    steps = [(name, list(arguments) if name in NON_PYTHON_CHECKS else [sys.executable, *arguments], repo / cwd)
             for name, arguments, cwd in RECHECK_SPECS]
    records = []
    for name, command, cwd in steps:
        print('RECHECK ' + name, flush=True)
        log = output / (name + '.log')
        started = time.time()
        with log.open('w', encoding='utf-8') as stream:
            stream.write('cwd: ' + cwd.relative_to(repo).as_posix() + '\ncommand: ' + ' '.join(command) + '\n')
            stream.flush()
            outcome = run_command(command, cwd=cwd, stdout=stream, timeout=600,
                                  terminate_grace=15, cleanup_timeout=10)
            code = outcome['exitCode']
            if outcome['timedOut']:
                stream.write('\nRECHECK TIMEOUT\n')
        records.append({'name': name, 'command': command, 'cwd': cwd.relative_to(repo).as_posix(),
                        **outcome, 'log': log.name, 'logSHA256': digest(log),
                        'elapsedSeconds': round(time.time() - started, 2)})
        after = production_inputs(repo)
        report = {'passed': not code and len(records) == len(steps) and before == after,
                  'completed': len(records), 'expected': len(steps), 'steps': records,
                  'productionInputsBefore': before, 'productionInputsAfter': after,
                  'noJVMRebuildOrPackageRebuild': True, 'existingAcceptanceReusedWithLivePackageAudit': True}
        write_json(output / 'recheck-results.json', report)
        need(code == 0, 'Recheck failed: ' + name + '; see ' + str(log))
        need(before == after, 'Production inputs changed while checking; rerun on a frozen tree')
    print(json.dumps({'passed': True, 'completed': len(records)}), flush=True)


def create(args):
    repo, unpacked, evidence, checks, output = (p.resolve() for p in (args.repo, args.unpacked, args.evidence, args.checks, args.output))
    need(not output.exists(), 'Delivery already exists; never overwrite an accepted snapshot')
    need(not output.is_relative_to(repo), 'Delivery output must be outside source repository')
    audit = audit_evidence(evidence, repo, unpacked)
    check_report = read_json(checks / 'recheck-results.json')
    validate_rechecks(checks, check_report)
    need(check_report['productionInputsAfter'] == audit['productionInputs'], 'Source changed after recheck')
    paths = source_files(repo)
    binary_paths = tree_files(unpacked)
    source_manifest = {'kind': 'Application source/resources working-tree snapshot; not a Git commit',
                       'baseHEAD': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=repo, text=True).strip(),
                       'branch': subprocess.check_output(['git', 'branch', '--show-current'], cwd=repo, text=True).strip(),
                       'workingTreeDirty': bool(subprocess.check_output(['git', 'status', '--porcelain'], cwd=repo)),
                       'gitlinks': [], 'files': manifest(paths, repo)}
    for item in subprocess.check_output(['git', 'ls-files', '--stage', '-z'], cwd=repo).decode().split('\0'):
        if item.startswith('160000 '):
            fields, name = item.split('\t', 1)
            source_manifest['gitlinks'].append({'path': name, 'commit': fields.split()[1], 'contentsIncluded': False,
                                               'note': 'Not needed for Desktop; full Android native builds require submodules separately'})
    binary_manifest = {'kind': 'Linux ARM64 unpacked test application', 'scope': SCOPE,
                       'productionInputChecks': audit['packageInputs']['count'], 'files': manifest(binary_paths, unpacked)}
    output.parent.mkdir(parents=True, exist_ok=True)
    staging = Path(tempfile.mkdtemp(prefix='.' + output.name + '.building-', dir=output.parent))
    # Preserve a failed staging directory for diagnosis; it is never named as an accepted delivery.
    shutil.copytree(evidence, staging / 'evidence')
    shutil.copytree(checks, staging / 'delivery-checks')
    write_json(staging / 'SOURCE-MANIFEST.json', source_manifest)
    write_json(staging / 'BINARY-MANIFEST.json', binary_manifest)
    write_json(staging / 'AUDIT.json', audit)
    acceptance = (repo / ACCEPTANCE).read_text(encoding='utf-8')
    (staging / 'MCP-RESOURCES-ACCEPTANCE.md').write_text(acceptance.replace('](mcp-resources/final-20270101/', '](evidence/'), encoding='utf-8')
    shutil.copy2(repo / 'docs/desktop/CONTINUATION.md', staging / 'CONTINUATION.md')
    shutil.copy2(args.readme, staging / 'README.md')
    tools = staging / 'verification-tools'
    tools.mkdir()
    shutil.copy2(Path(__file__), tools / 'desktop_delivery.py')
    version = read_json(repo / 'src/desktop/package.json')['version']
    base = source_manifest['baseHEAD'][:7]
    names = [('RikkaMinis-' + version + '-linux-arm64-mcp-resources.tar.gz', binary_paths, unpacked,
              'RikkaMinis-' + version + '-linux-arm64', binary_manifest, 'BINARY-MANIFEST.json'),
             ('RikkaMinis-source-' + base + '-working-tree-mcp-resources.tar.gz', paths, repo,
              'RikkaMinis-source', source_manifest, 'SOURCE-MANIFEST.json')]
    archives = []
    for name, files, root, prefix, data, manifest_name in names:
        record = make_archive(staging / name, files, root, prefix, data['files'])
        archives.append({**record, 'manifest': manifest_name})
    need(source_manifest['files'] == manifest(paths, repo), 'Source mutated during archive creation')
    need(binary_manifest['files'] == manifest(binary_paths, unpacked), 'Binary mutated during archive creation')
    need(audit['productionInputs'] == production_inputs(repo), 'Production inputs changed before finalization')
    summary = {'schema': 1, 'passed': True, 'createdAt': time.time(), 'scope': SCOPE, 'archives': archives,
               'junit': audit['junit'], 'sourceFiles': len(paths), 'binaryFiles': len(binary_paths),
               'packageAppAsarSHA256': audit['packageInputs']['appAsarSHA256'],
               'productionInputs': audit['productionInputs'], 'recheckSteps': check_report['completed'],
               'notCommittedOrPushed': True, 'publisherAuthenticated': False,
               'reusedPriorNativeAcceptance': False, 'newJVMOrBinaryBuildInThisDeliveryTurn': True,
               'buildProvenanceSHA256': digest(evidence / 'BUILD-PROVENANCE.json')}
    write_json(staging / 'DELIVERY.json', summary)
    files = tree_files(staging)
    (staging / 'SHA256SUMS').write_text(''.join(digest(p) + '  ' + p.relative_to(staging).as_posix() + '\n' for p in files), encoding='utf-8')
    verified = verify_delivery(staging)
    os.replace(staging, output)
    print(json.dumps({'passed': True, 'output': str(output), 'verification': verified}, ensure_ascii=False), flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    audit = commands.add_parser('audit')
    audit.add_argument('--repo', type=Path, default=ROOT)
    audit.add_argument('--evidence', type=Path, required=True)
    audit.add_argument('--unpacked', type=Path, required=True)
    audit.add_argument('--output', type=Path)
    verify = commands.add_parser('verify')
    verify.add_argument('directory', type=Path)
    check = commands.add_parser('recheck')
    check.add_argument('--repo', type=Path, default=ROOT)
    check.add_argument('--output', type=Path, required=True)
    release = commands.add_parser('create')
    release.add_argument('--repo', type=Path, default=ROOT)
    for name in ('evidence', 'unpacked', 'checks', 'output', 'readme'):
        release.add_argument('--' + name, type=Path, required=True)
    args = parser.parse_args()
    try:
        if args.command == 'audit':
            report = audit_evidence(args.evidence.resolve(), args.repo.resolve(), args.unpacked.resolve())
            if args.output:
                write_json(args.output, report)
            print(json.dumps({'passed': True, 'junit': report['junit'], 'packageInputChecks': report['packageInputs']['count'],
                              'runtimeEntriesCompared': report['packageInputs']['runtimeEntriesCompared']}), flush=True)
        elif args.command == 'verify':
            print(json.dumps(verify_delivery(args.directory.resolve()), ensure_ascii=False), flush=True)
        elif args.command == 'recheck':
            recheck(args)
        else:
            create(args)
    except (ValueError, OSError, KeyError, ET.ParseError, tarfile.TarError, zipfile.BadZipFile, subprocess.SubprocessError) as error:
        print(json.dumps({'passed': False, 'error': str(error)}, ensure_ascii=False), file=sys.stderr, flush=True)
        return 1
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
