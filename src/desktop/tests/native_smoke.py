#!/usr/bin/env python3
"""Real Electron -> preload IPC -> JVM acceptance; never installs a browser bridge.
Copy this file into src/desktop/tests, or pass --desktop-root explicitly.
Requires Python Playwright, Xvfb and xdpyinfo on Linux. No downloaded browser needed.
"""
from __future__ import annotations
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import secrets
import signal
import socket
import struct
import subprocess
import tempfile
import time
import urllib.request

LOOPBACK = socket.inet_ntoa(bytes((127, 0, 0, 1)))


def desktop_default():
    return Path(__file__).resolve().parents[1]


def parser(description=__doc__):
    p = argparse.ArgumentParser(description=description)
    p.add_argument('--desktop-root', type=Path, default=desktop_default())
    p.add_argument('--output', type=Path, required=True)
    p.add_argument('--no-sandbox', action='store_true', help='Explicit PRoot test launch only; never changes product settings')
    p.add_argument('--timeout', type=float, default=60)
    p.add_argument('--groups', action='store_true', help='Exercise model-group UI/routing using a loopback-only fake provider')
    p.add_argument('--subagents', action='store_true', help='Exercise explicit text-child UI, isolated requests, stop, timeout and recovery')
    p.add_argument('--tools', action='store_true', help='Exercise read-only tool opt-in, per-call human approvals, results and recovery')
    p.add_argument('--host-tools', action='store_true', help='Exercise explicit high-risk host write/command scopes, per-call approvals and cold recovery')
    p.add_argument('--mcp-resources', action='store_true', help='Exercise explicitly selected MCP HTTP resources, approvals, stop and cold recovery')
    p.add_argument('--automation', action='store_true', help='Exercise reviewed text workflows, actual due schedules, stop and cold recovery')
    p.add_argument('--context', action='store_true', help='Exercise explicit skill/memory selection, reviewed bytes, stale rejection and history')
    return p


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def wait_for(check, timeout, message):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        result = check()
        if result:
            return result
        time.sleep(.1)  # bounded readiness polling, not blind startup sleeps
    raise RuntimeError(message)


def free_port():
    with socket.socket() as s:
        s.bind((LOOPBACK, 0))
        return s.getsockname()[1]


def group_members(group):
    result = []
    for item in Path('/proc').iterdir():
        if not item.name.isdigit():
            continue
        try:
            fields = (item / 'stat').read_text().rsplit(')', 1)[1].split()
            if int(fields[2]) == group and fields[0] != 'Z':
                result.append(int(item.name))
        except (OSError, ValueError, IndexError):
            pass
    return result


def terminate(proc):
    if proc is None:
        return []
    group = proc.pid
    for sig in (signal.SIGTERM, signal.SIGKILL):
        if not group_members(group):
            break
        try:
            os.killpg(group, sig)
        except ProcessLookupError:
            pass
        deadline = time.monotonic() + 5
        while group_members(group) and time.monotonic() < deadline:
            proc.poll()
            time.sleep(.1)
    try:
        proc.wait(timeout=2)
    except subprocess.TimeoutExpired:
        pass
    return group_members(group)


def elf_arch(path):
    with open(path, 'rb') as f:
        h = f.read(20)
    require(h[:4] == b'\x7fELF', 'Expected Linux ELF executable')
    machine = struct.unpack('<H' if h[5] == 1 else '>H', h[18:20])[0]
    return {183: 'arm64', 62: 'x64', 3: 'ia32', 40: 'arm'}.get(machine, str(machine))


def sha256(path):
    h = hashlib.sha256()
    with open(path, 'rb') as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b''):
            h.update(chunk)
    return h.hexdigest()


def run(args, executable=None, package_evidence=None):
    from playwright.sync_api import sync_playwright
    require(platform.system() == 'Linux', 'Dynamic native smoke currently requires Linux')
    desktop = args.desktop_root.resolve()
    out = args.output.resolve()
    out.mkdir(parents=True, exist_ok=True)
    executable = Path(executable or desktop / 'node_modules/electron/dist/electron').resolve()
    report = {'schema': 1, 'mode': 'package' if package_evidence else 'native',
              'platform': platform.system(), 'hostArch': platform.machine(),
              'noSandboxExplicit': args.no_sandbox, 'runs': [], 'passed': False,
              'scope': 'This Linux host only; no Windows, macOS or Android claim',
              'executableSHA256': sha256(executable), 'cleanup': {}}
    if package_evidence:
        report['package'] = package_evidence
    secret = 'synthetic-' + secrets.token_hex(24)
    marker = 'Native recovery ' + secrets.token_hex(5)
    stage = 'initialization'
    xvfb = None
    processes = []
    rawlogs = []
    error = None
    groups = None
    subagents = None
    context = None
    tools = None
    mcp_resources = None
    host_tools = None
    automation = None
    def interrupted(signum, _frame):
        raise RuntimeError('Native acceptance interrupted by signal ' + str(signum))
    previous_sigterm = signal.signal(signal.SIGTERM, interrupted)
    try:
        if getattr(args, 'groups', False):
            from native_groups import NativeGroups
            groups = NativeGroups()
        if getattr(args, 'subagents', False):
            from native_subagents import NativeSubagents
            subagents = NativeSubagents()
        if getattr(args, 'context', False):
            from native_context import NativeContext
            context = NativeContext()
        if getattr(args, 'tools', False):
            from native_tools import NativeTools
            tools = NativeTools()
        if getattr(args, 'mcp_resources', False):
            from native_mcp_resources import NativeMcpResources
            mcp_resources = NativeMcpResources()
        if getattr(args, 'host_tools', False):
            from native_host_tools import NativeHostTools
            host_tools = NativeHostTools()
        if getattr(args, 'automation', False):
            from native_automation import NativeAutomation
            automation = NativeAutomation()
        with tempfile.TemporaryDirectory(prefix='native-smoke-') as temporary:
            temp = Path(temporary)
            env = dict(os.environ)
            # Do not accept external Java/service overrides; especially for package checks.
            for name in ('RIKKA_JAVA', 'RIKKA_SERVICE_HOME', 'RIKKA_DESKTOP_TOKEN', 'ELECTRON_RUN_AS_NODE',
                         'NODE_OPTIONS', 'JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS'):
                env.pop(name, None)
            env.update({'XDG_CONFIG_HOME': str(temp/'config'), 'XDG_CACHE_HOME': str(temp/'cache'),
                        'RIKKA_DESKTOP_DATA': str(temp/'data')})
            stage = 'Xvfb readiness'
            xlog = open(temp/'xvfb.log', 'w+')
            rawlogs.append((xlog, 'xvfb.log'))
            # Xvfb allocates its own free display atomically, avoiding fixed :98 collisions.
            readfd, writefd = os.pipe()
            xvfb = subprocess.Popen(['Xvfb', '-displayfd', str(writefd), '-screen', '0', '1800x1200x24', '-nolisten', 'tcp'],
                                    pass_fds=(writefd,), stdout=xlog, stderr=xlog, start_new_session=True)
            os.close(writefd)
            import select
            require(bool(select.select([readfd], [], [], args.timeout)[0]), 'Xvfb display allocation timeout')
            with os.fdopen(readfd) as reader:
                display = reader.readline().strip()
            require(display.isdigit(), 'Xvfb failed to allocate a display')
            env['DISPLAY'] = ':' + display
            wait_for(lambda: subprocess.run(['xdpyinfo', '-display', env['DISPLAY']], stdout=subprocess.DEVNULL,
                     stderr=subprocess.DEVNULL, timeout=3).returncode == 0, args.timeout, 'X display not ready')
            with sync_playwright() as pw:
                for index in (1, 2):
                    stage = f'cold start {index}: launch'
                    port = free_port()
                    log = open(temp/f'electron-{index}.log', 'w+')
                    rawlogs.append((log, f'electron-{index}.log'))
                    cmd = [str(executable)] + ([] if package_evidence else [str(desktop)])
                    cmd += ['--disable-gpu', '--disable-dev-shm-usage', f'--remote-debugging-address={LOOPBACK}',
                            f'--remote-debugging-port={port}', f'--user-data-dir={temp / "electron-profile"}']
                    if args.no_sandbox:
                        cmd.append('--no-sandbox')
                    proc = subprocess.Popen(cmd, env=env, stdout=log, stderr=log, start_new_session=True)
                    processes.append(proc)
                    endpoint = f'http://{LOOPBACK}:{port}'
                    def metadata_ready():
                        require(proc.poll() is None, 'Electron exited before CDP ready')
                        try:
                            with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(endpoint+'/json/version', timeout=1) as response:
                                return json.load(response)
                        except (OSError, ValueError):
                            return None
                    metadata = wait_for(metadata_ready, args.timeout, 'CDP readiness timeout')
                    browser = pw.chromium.connect_over_cdp(endpoint, timeout=args.timeout*1000)
                    target_session = browser.new_browser_cdp_session()
                    def native_page_ready():
                        target_session.send('Target.getTargets')  # pump CDP events while JVM starts
                        return next((p for c in browser.contexts for p in c.pages if p.url.startswith('file:')), None)
                    page = wait_for(native_page_ready, args.timeout, 'No native file renderer')
                    stage = f'cold start {index}: shared core readiness'
                    page.wait_for_function('() => window.DesktopApp?.health?.sharedCore === true && window.APP_READY !== undefined', timeout=args.timeout*1000)
                    page.evaluate('document.fonts.ready')
                    require(page.evaluate("typeof require === 'undefined' && typeof process === 'undefined' && typeof module === 'undefined'"), 'Renderer Node globals exposed')
                    require(page.evaluate('Object.isFrozen(window.rikka) && typeof window.rikka.request === "function" && !window.DesktopApp.fixture'), 'Expected real frozen preload bridge')
                    # Inspect the preload isolated world through CDP, not renderer-owned claims.
                    session = browser.contexts[0].new_cdp_session(page)
                    contexts = []
                    session.on('Runtime.executionContextCreated', lambda event: contexts.append(event['context']))
                    session.send('Runtime.enable')
                    isolated = wait_for(lambda: next((c for c in contexts if c.get('name') == 'Electron Isolated Context'), None),
                                        10, 'Electron isolated preload world missing')
                    security = session.send('Runtime.evaluate', {'contextId': isolated['id'],
                        'expression': '({isolated:typeof process !== "undefined" ? process.contextIsolated : null,sandboxed:typeof process !== "undefined" ? process.sandboxed : null,hasRequire:typeof require})', 'returnByValue': True})
                    security = security['result'].get('value', {})
                    require(isolated.get('auxData', {}).get('isDefault') is False, 'Preload context not separate from main world')
                    # With --no-sandbox Electron may omit process globals in inspector evaluations.
                    # A distinct Electron isolated world plus frozen contextBridge is runtime evidence.
                    security['isolated'] = isolated.get('auxData', {}).get('isDefault') is False
                    require(args.no_sandbox or security.get('sandboxed') is True, 'Preload OS sandbox not enabled')
                    health = page.evaluate("window.rikka.request('GET', '/api/health')")
                    require(health.get('sharedCore') is True, 'Real JVM shared core not healthy')
                    dimensions = page.evaluate('({width:innerWidth,height:innerHeight,scrollWidth:document.documentElement.scrollWidth})')
                    require(dimensions['width'] == 1600 and dimensions['height'] == 1000, 'Viewport must be 1600x1000')
                    java = []
                    for pid in group_members(proc.pid):
                        try:
                            exe = Path(f'/proc/{pid}/exe').resolve(strict=True)
                            if exe.name == 'java':
                                java.append({'pid': pid, 'executable': str(exe), 'arch': elf_arch(exe)})
                        except OSError:
                            pass
                    require(len(java) == 1, 'Expected one real JVM descendant')
                    if package_evidence:
                        require(Path(java[0]['executable']) == Path(package_evidence['java']).resolve(), 'Package did not use bundled JVM')
                    page.screenshot(path=str(out/f'cold-{index}-chat.png'))
                    stage = f'cold start {index}: settings IPC and credentials'
                    page.click('.sidebar-settings')
                    page.wait_for_function('() => window.DesktopApp.screen === "settings"')
                    # Explicit same-document hash regression case: policy must retain authority.
                    page.evaluate("location.hash = 'settings'")
                    require(page.evaluate("window.rikka.request('GET','/api/health')").get('sharedCore') is True, 'IPC broken after settings hash navigation')
                    page.locator('.settings-nav-button[data-setting="providers"]').click()
                    if index == 1:
                        page.click('[data-saction="provider-add"]')
                        page.fill('#desktop-dialog [name="name"]', marker)
                        page.fill('#desktop-dialog [name="baseUrl"]', 'http://localhost:9/v1')
                        page.fill('#desktop-dialog [name="apiKey"]', secret)
                        page.click('#desktop-dialog button[type="submit"]')
                    page.wait_for_function('(name) => window.DesktopApp.state.providers.some(p => p.name === name && p.hasKey === true)', arg=marker)
                    require(page.locator('#settings-provider-key').input_value() == '', 'Saved key input not empty')
                    # Check raw IPC snapshots, not only password masking. Never log those snapshots.
                    for route in ('/api/state', '/api/export'):
                        snapshot = page.evaluate('(route) => window.rikka.request("GET", route)', route)
                        require(secret not in json.dumps(snapshot), 'Synthetic key leaked through IPC snapshot')
                    require(not page.evaluate('(s) => document.documentElement.outerHTML.includes(s) || document.body.innerText.includes(s) || [...document.querySelectorAll("input,textarea")].some(i => i.value.includes(s))', secret), 'Synthetic key remains in DOM')
                    page.click('[data-saction="provider-save"]')
                    page.wait_for_function('() => document.getElementById("toast").textContent.includes("服务商配置已保存")')
                    require(page.evaluate('(name) => window.DesktopApp.state.providers.find(p => p.name === name)?.hasKey === true', marker), 'Blank save removed key')
                    page.screenshot(path=str(out/f'cold-{index}-settings.png'))
                    report['runs'].append({'coldStart': index, 'electronPID': proc.pid, 'debugPort': port,
                        'electronVersion': metadata.get('Browser'), 'sharedCore': True, 'realIPC': True,
                        'contextIsolation': security['isolated'], 'preloadSandboxed': security['sandboxed'],
                        'contextIsolationEvidence': 'Distinct Electron Isolated Context plus frozen contextBridge',
                        'rendererNodeDisabled': True, 'viewport': dimensions, 'jvm': java,
                        'settingsHashIPC': True, 'providerHasKey': True, 'savedKeyInputEmpty': True,
                        'credentialNotEchoed': True, 'blankSavePreservesKey': True,
                        'persistedAcrossColdStart': index == 2})
                    if groups:
                        stage = f'cold start {index}: model-group routing'
                        report['runs'][-1]['modelGroups'] = groups.check(page, index, out, marker)
                    if subagents:
                        stage = f'cold start {index}: explicit text-subagent execution'
                        report['runs'][-1]['subagents'] = subagents.check(page, index, out, marker)
                    if context:
                        stage = f'cold start {index}: explicitly reviewed context'
                        report['runs'][-1]['explicitContext'] = context.check(page, index, out, marker)
                    if tools:
                        stage = f'cold start {index}: controlled read-only tools'
                        report['runs'][-1]['controlledTools'] = tools.check(page, index, out, marker)
                    if mcp_resources:
                        stage = f'cold start {index}: MCP resource execution'
                        report['runs'][-1]['mcpResources'] = mcp_resources.check(page, index, out, marker)
                    if host_tools:
                        stage = f'cold start {index}: approved host write and command tools'
                        report['runs'][-1]['hostTools'] = host_tools.check(page, index, out, marker)
                    if automation:
                        stage = f'cold start {index}: reviewed text automation'
                        report['runs'][-1]['automation'] = automation.check(page, index, out, marker)
                    stage = f'cold start {index}: clean shutdown'
                    # Electron can close the CDP target before Playwright receives its
                    # click acknowledgement. Record that race, but still require the
                    # real process to exit 0 and every JVM descendant to disappear.
                    require(not page.is_closed() and proc.poll() is None, 'Window exited before requested shutdown')
                    close_ack_lost = False
                    try:
                        page.click('.window-control.close', no_wait_after=True)
                    except Exception as exc:
                        if type(exc).__name__ != 'TargetClosedError':
                            raise
                        close_ack_lost = True
                    proc.wait(timeout=15)
                    report['runs'][-1]['shutdownClickAckLost'] = close_ack_lost
                    require(proc.returncode == 0, 'Electron graceful shutdown failed')
                    # Do not let cleanup SIGTERM/SIGKILL turn a JVM shutdown leak into a pass.
                    deadline = time.monotonic() + 8
                    leftovers = group_members(proc.pid)
                    while leftovers and time.monotonic() < deadline:
                        time.sleep(.1)
                        leftovers = group_members(proc.pid)
                    report['runs'][-1]['remainingPIDs'] = leftovers
                    report['runs'][-1]['gracefulShutdown'] = not leftovers
                    require(not leftovers, 'Native process group remains after shutdown')
            report['passed'] = True
    except Exception as exc:
        # Playwright exception strings may contain fill arguments. Never echo them.
        error = {'stage': stage, 'type': type(exc).__name__}
        error['message'] = str(exc).replace(secret, '[REDACTED]')[:900]
        # File/line/function only; do not include frame locals, source or request bodies.
        import traceback
        error['frames'] = [{'file': Path(frame.filename).name, 'line': frame.lineno, 'function': frame.name}
                           for frame in traceback.extract_tb(exc.__traceback__)]
        report['failure'] = error
    finally:
        # Give a termination-triggered finally one bounded cleanup attempt; repeated TERM
        # must not interrupt it and strand the independently-sessioned Electron/Xvfb.
        signal.signal(signal.SIGTERM, signal.SIG_IGN)
        try:
            cleanup_errors = []
            for name, fixture in (('groups', groups), ('subagents', subagents), ('context', context), ('tools', tools), ('mcp-resources', mcp_resources), ('host-tools', host_tools), ('automation', automation)):
                if fixture:
                    try:
                        fixture.close()
                    except Exception as exc:
                        cleanup_errors.append({'fixture': name, 'type': type(exc).__name__})
            remaining = []
            for proc in processes + [xvfb]:
                try:
                    remaining.extend(terminate(proc))
                except Exception as exc:
                    cleanup_errors.append({'process': proc.pid if proc else None, 'type': type(exc).__name__})
            report['cleanup']['remainingPIDs'] = sorted(set(remaining))
            report['cleanup']['errors'] = cleanup_errors
            report['cleanup']['isolatedDataRemoved'] = True
            for log, name in rawlogs:
                try:
                    log.flush()
                    log.seek(0)
                    text = log.read().replace(secret, '[SYNTHETIC-REDACTED]')
                    (out/name).write_text(text)
                    log.close()
                except (ValueError, OSError):
                    pass
            if remaining or cleanup_errors:
                report['passed'] = False
            (out/'report.json').write_text(json.dumps(report, ensure_ascii=False, indent=2)+'\n')
        finally:
            signal.signal(signal.SIGTERM, previous_sigterm)
    print(json.dumps({'passed': report['passed'], 'runs': len(report['runs']), 'failure': error,
                      'remainingPIDs': report['cleanup']['remainingPIDs'], 'report': str(out/'report.json')}, ensure_ascii=False))
    return 0 if report['passed'] else 1


if __name__ == '__main__':
    raise SystemExit(run(parser().parse_args()))
