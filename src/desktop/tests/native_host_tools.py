"""Real Electron -> frozen preload IPC -> JVM host-tool acceptance.

Interface: NativeHostTools(); check(page, cold_start_index, output_dir,
provider_name); close(). Reuse ONE instance across two genuine cold launches
with ONE user-data directory. native_tools.py must be importable (existing
native_smoke tests directory). No bridge injection, external model or shell
outside this fixture's TemporaryDirectory. This module never launches Electron.
"""
from __future__ import annotations

from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import hashlib
import json
from pathlib import Path
import tempfile
import socket
import threading
import time

from native_tools import NativeTools


class NativeHostTools(NativeTools):
    CONTENT = ('\nNATIVE_HOST_CREATE 中文 🐧\r\nLF line\nCRLF line\r\n'
               '<script>window.__nativeHostExecuted=1</script>\n'
               '{"secret":"business-secret-not-a-credential",'
               '"password":"business-password-not-a-credential"}\n')
    REPLACEMENT = ('\nNATIVE_HOST_REPLACE 中文 🐧\r\n'
                   '<script>window.__nativeHostExecuted=2</script>\n'
                   '{"secret":"business-replaced-secret",'
                   '"password":"business-replaced-password"}\n')
    FILE = 'host-中文.txt'
    SCOPES = {
        'native-host-create': (False, True, False),
        'native-host-read': (True, False, False),
        'native-host-overwrite': (False, True, False),
        'native-host-read-replaced': (True, False, False),
        'native-host-command': (False, False, True),
        'native-host-deny-write': (False, True, False),
        'native-host-deny-command': (False, False, True),
        'native-host-stop-pending': (False, False, True),
        'native-host-stop-running': (False, False, True),
        'native-host-recovery': (False, False, True),
    }
    TEXT_TASKS = {'native-host-default-off', 'native-host-follow-up', 'native-host-after-restart'}
    PROPERTY_SCHEMAS = {
        'file_list': {'path': {'type': 'string'}},
        'file_read': {'path': {'type': 'string'}},
        'file_write': {'path': {'type': 'string'}, 'content': {'type': 'string'},
                       'expectedSha256': {'type': 'string'}},
        'shell_execute': {'command': {'type': 'string'},
                          'timeoutSeconds': {'type': 'integer', 'minimum': 1, 'maximum': 120}},
    }

    def __init__(self):
        self.lock = threading.Lock()
        self.hits, self.fixture_errors = [], []
        self.session_ids, self.identities, self.expected_history = {}, {}, {}
        self.project_id = self.target = self.recovery_session = self.recovery_identity = None
        self.completed_hits = None
        self.server = self.thread = None
        self.temporary = tempfile.TemporaryDirectory(prefix='rikka-native-host-tools-')
        self.root = Path(self.temporary.name).resolve()
        self.read_hash = None
        self.evidence = {'schema': 1, 'fixture': 'real-native-host-tools',
                         'network': 'literal-loopback synthetic OpenAI SSE only',
                         'privateReasoningCaptured': False, 'headersCaptured': False,
                         'scope': 'Temporary project only; host cwd is NOT a sandbox; no rollback claim',
                         'screenshots': [], 'runs': []}
        owner = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def do_POST(self):
                try:
                    if self.path != '/v1/chat/completions':
                        self.send_error(404)
                        return
                    size = int(self.headers.get('Content-Length', '0'))
                    owner.require(0 < size <= 2 * 1024 * 1024, 'Request size out of bounds')
                    body = json.loads(self.rfile.read(size))
                    messages = body.get('messages', [])
                    users = [m.get('content') for m in messages if m.get('role') == 'user']
                    task = users[-1] if users else None
                    # Validate BEFORE emitting a tool call. Missing definitions fail closed.
                    owner._validate_model_scope(task, body)
                    results = [{'callId': m.get('tool_call_id'), 'content': m.get('content')}
                               for m in messages if m.get('role') == 'tool']
                    hit = {'task': task, 'hasTools': 'tools' in body,
                           'toolNames': [t['function']['name'] for t in body.get('tools', [])],
                           'selectedScope': dict(zip(('workspaceTools', 'writeTools', 'commandTools'),
                                                     owner.SCOPES.get(task, (False, False, False)))),
                           'validatedDefinitions': [{'name': t['function']['name'],
                                                     'strict': t['function']['strict'],
                                                     'parameters': t['function']['parameters']}
                                                    for t in body.get('tools', [])],
                           'toolResults': results, 'schemaValidatedBeforeResponse': True}
                    with owner.lock:
                        owner.hits.append(hit)
                    if task in owner.SCOPES and not results:
                        name, args = owner._spec(task)
                        arguments = json.dumps(args, ensure_ascii=False)
                        middle = len(arguments) // 2
                        events = [
                            {'choices': [{'index': 0, 'delta': {'tool_calls': [{
                                'index': 0, 'id': 'call_' + task, 'type': 'function',
                                'function': {'name': name, 'arguments': arguments[:middle]}}]}}]},
                            {'choices': [{'index': 0, 'delta': {'tool_calls': [{
                                'index': 0, 'function': {'arguments': arguments[middle:]}}]}}]},
                            {'choices': [{'index': 0, 'delta': {}, 'finish_reason': 'tool_calls'}]},
                        ]
                    else:
                        events = [{'choices': [{'index': 0, 'delta': {
                            'content': 'Native host result received / ' + task}, 'finish_reason': 'stop'}]}]
                    data = (''.join('data: ' + json.dumps(e, ensure_ascii=False) + '\n\n'
                                    for e in events) + 'data: [DONE]\n\n').encode('utf-8')
                    self.send_response(200)
                    self.send_header('Content-Type', 'text/event-stream; charset=utf-8')
                    self.send_header('Content-Length', str(len(data)))
                    self.end_headers()
                    self.wfile.write(data)
                except (BrokenPipeError, ConnectionResetError):
                    pass
                except Exception as exc:
                    # Never retain request bodies, headers, system text or exception values.
                    with owner.lock:
                        owner.fixture_errors.append(type(exc).__name__)
                    try:
                        self.send_error(422, 'Host fixture validation failed')
                    except (BrokenPipeError, ConnectionResetError):
                        pass

        self.host = socket.inet_ntoa(bytes((127, 0, 0, 1)))
        self.server = ThreadingHTTPServer((self.host, 0), Handler)
        self.server.daemon_threads = True
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def close(self):
        # Release only our own synthetic gate; never enumerate or kill host processes.
        if self.temporary is not None:
            (self.root / 'running-release').touch()
        if self.server is not None:
            self.server.shutdown()
            self.server.server_close()
            self.server = None
        if self.thread is not None:
            self.thread.join(5)
            self.thread = None
        if self.temporary is not None:
            self.temporary.cleanup()
            self.temporary = None

    @staticmethod
    def digest(text):
        return hashlib.sha256(text.encode('utf-8')).hexdigest()

    def _spec(self, task):
        if task == 'native-host-create':
            return 'file_write', {'path': self.FILE, 'content': self.CONTENT, 'expectedSha256': ''}
        if task in ('native-host-read', 'native-host-read-replaced'):
            return 'file_read', {'path': self.FILE}
        if task == 'native-host-overwrite':
            self.require(self.read_hash == self.digest(self.CONTENT), 'Overwrite requires genuine file_read hash')
            return 'file_write', {'path': self.FILE, 'content': self.REPLACEMENT, 'expectedSha256': self.read_hash}
        if task == 'native-host-deny-write':
            return 'file_write', {'path': 'denied-write.txt', 'content': self.CONTENT, 'expectedSha256': ''}
        commands = {
            'native-host-command': "printf 'HOST_STDOUT 中文 🐧\\n'; printf 'HOST_STDERR 中文\\n' >&2; printf '%s\\n' \"$PWD\" > command-cwd.txt; exit 7",
            'native-host-deny-command': "printf 'must-not-exist\\n' > denied-command.txt",
            'native-host-stop-pending': "printf 'must-not-exist\\n' > stopped-pending.txt",
            'native-host-recovery': "printf 'must-not-exist\\n' > recovered-command.txt",
            # Gate is entirely inside our temp directory. Stop is dispatched by real UI/JVM.
            # There is a bounded fallback even if cancellation is broken.
            'native-host-stop-running': "printf 'started\\n' > running-started.txt; n=0; while [ ! -f running-release ] && [ \"$n\" -lt 100 ]; do /bin/sleep 0.1; n=$((n+1)); done; if [ -f running-release ]; then printf 'must-not-exist\\n' > running-after-stop.txt; fi",
        }
        self.require(task in commands, 'Unknown host fixture task')
        return 'shell_execute', {'command': commands[task], 'timeoutSeconds': 15}

    def _validate_model_scope(self, task, body):
        self.require(task in self.SCOPES or task in self.TEXT_TASKS, 'Unexpected model task')
        enabled = task in self.SCOPES
        self.require(('tools' in body) is enabled, 'Missing definitions or unexpected inherited tool scope')
        if not enabled:
            return
        workspace, write, command = self.SCOPES[task]
        names = (['file_list', 'file_read'] if workspace else []) + (['file_write'] if write else []) + (['shell_execute'] if command else [])
        definitions = body.get('tools')
        self.require(isinstance(definitions, list) and len(definitions) == len(names), 'Incorrect tool definition count')
        actual = []
        for definition in definitions:
            self.require(isinstance(definition, dict) and set(definition) == {'type', 'function'} and definition['type'] == 'function', 'Invalid function wrapper')
            function = definition['function']
            self.require(isinstance(function, dict) and set(function) == {'name', 'description', 'strict', 'parameters'}, 'Invalid function fields')
            name = function['name']
            self.require(name in names and function['strict'] is True, 'Unselected tool or non-strict definition')
            self.require(isinstance(function['description'], str) and bool(function['description']), 'Missing description')
            expected = self.PROPERTY_SCHEMAS[name]
            params = function['parameters']
            self.require(isinstance(params, dict) and set(params) == {'type', 'properties', 'required', 'additionalProperties'}, 'Invalid parameters fields')
            self.require(params['type'] == 'object' and params['properties'] == expected and
                         params['required'] == list(expected) and params['additionalProperties'] is False,
                         'Parameter schema differs: properties/required/additionalProperties')
            actual.append(name)
        self.require(sorted(actual) == sorted(names), 'Missing, duplicate or extra selected-scope definitions')

    def _shot(self, page, out, name):
        filename = 'host-tools-' + name + '.png'
        page.screenshot(path=str(Path(out) / filename))
        if filename not in self.evidence['screenshots']:
            self.evidence['screenshots'].append(filename)

    def _write_report(self, out):
        # Only synthetic fixture content and selected protocol fields; no state export dump.
        report = dict(self.evidence)
        report['modelRequests'] = self._hits()
        report['fixtureErrors'] = list(self.fixture_errors)
        (Path(out) / 'host-tools-evidence.json').write_text(
            json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')

    def _assert_off(self, page):
        self.require(page.locator('[data-action="tool-mode"]').get_attribute('aria-pressed') == 'false',
                     'Tool authorization inherited or retained')

    def _enable_scope(self, page, task, out=None):
        workspace, write, command = self.SCOPES[task]
        self._assert_off(page)
        before = len(self._hits())
        page.click('[data-action="tool-mode"]')
        page.wait_for_selector('#desktop-dialog [name="confirmTools"]')
        for name, expected in (('confirmTools', False), ('workspaceTools', True), ('writeTools', False), ('commandTools', False)):
            field = page.locator('#desktop-dialog [name="' + name + '"]')
            self.require(field.count() == 1 and field.is_checked() is expected, 'Risk/scope default differs: ' + name)
        page.locator('#desktop-dialog [name="workspaceTools"]').set_checked(workspace)
        page.locator('#desktop-dialog [name="writeTools"]').set_checked(write)
        page.locator('#desktop-dialog [name="commandTools"]').set_checked(command)
        self.require(page.locator('#desktop-dialog input[name^="mcp_"]:checked').count() == 0, 'MCP selected implicitly')
        page.click('#desktop-dialog button[type="submit"]')
        self.require(page.locator('#desktop-dialog [name="confirmTools"]').count() == 1, 'Unchecked first consent submitted')
        self._assert_off(page)
        page.check('#desktop-dialog [name="confirmTools"]')
        page.click('#desktop-dialog button[type="submit"]')
        if write or command:
            page.wait_for_selector('#desktop-dialog [name="hostReview"]')
            review = page.locator('#desktop-dialog [name="hostReview"]')
            self.require(review.get_attribute('readonly') is not None, 'Host scope review is editable')
            reviewed = json.loads(review.input_value())
            self.require(reviewed.get('directory') == str(self.root) and reviewed.get('projectId') == self.project_id,
                         'Host scope changed frozen project/directory')
            self.require(all(reviewed.get(k) is v for k, v in (('workspaceTools', workspace), ('writeTools', write), ('commandTools', command))), 'Host scope flags differ')
            self.require(reviewed.get('scope') == (['file_write'] if write else []) + (['shell_execute'] if command else []), 'Host scope list differs')
            self.require(not page.locator('#desktop-dialog [name="confirmHost"]').is_checked(), 'Second consent preselected')
            page.click('#desktop-dialog button[type="submit"]')
            self.require(page.locator('#desktop-dialog [name="confirmHost"]').count() == 1, 'Unchecked second consent submitted')
            self._assert_off(page)
            if out is not None:
                self._shot(page, out, 'two-stage-scope-review')
            page.check('#desktop-dialog [name="confirmHost"]')
            page.click('#desktop-dialog button[type="submit"]')
        page.wait_for_function('() => document.querySelector("[data-action=tool-mode]")?.getAttribute("aria-pressed")==="true"')
        self.require(len(self._hits()) == before, 'Scope confirmation contacted provider')

    def _pending_host(self, page, sid, task, out):
        page.wait_for_selector('.tool-invocation[data-approval-id] [data-action="tool-approve"]', timeout=25000)
        saved = self.call(page, 'GET', '/api/sessions/' + sid)
        message = saved['messages'][-1]
        records = message.get('toolInvocations', [])
        self.require(saved['running'] and len(records) == 1 and records[0]['status'] == 'pending', 'Expected single pending host call')
        record = records[0]
        name, args = self._spec(task)
        self.require(record['name'] == name and record['arguments'] == args and record['directory'] == str(self.root), 'Pending host call differs from exact fixture')
        self.require(record.get('projectId') == self.project_id and 'result' not in record, 'Pending call lost project or executed early')
        identity = {'sessionId': sid, 'messageId': message['id'], 'approvalId': record['id'], 'runId': record['runId']}
        card = page.locator(f'.tool-invocation[data-approval-id="{record["id"]}"]')
        # JSON is read as textContent, preserving CR/LF and Unicode inside arguments.
        pre = card.locator('dl pre').all_text_contents()
        self.require(any(value == str(self.root) for value in pre) and any(value == args for value in self._json_values(pre)), 'Approval card omits full raw arguments/directory')
        for action in ('approve', 'deny'):
            button = card.locator('[data-action="tool-' + action + '"]')
            for field, value in (('session-id', sid), ('message-id', message['id']), ('approval-id', record['id']), ('run-id', record['runId'])):
                self.require(button.get_attribute('data-' + field) == value, 'Decision identity differs')
        self.require(len(self._hits(task)) == 1 and not self._hits(task)[0]['toolResults'], 'Provider received result before approval')
        self.require(card.locator('script,img').count() == 0 and not page.evaluate('Boolean(window.__nativeHostExecuted)'), 'Arguments executed HTML')
        self.identities[task] = identity
        self._shot(page, out, task + '-pending')
        return identity

    @staticmethod
    def _json_values(values):
        result = []
        for value in values:
            try:
                result.append(json.loads(value))
            except (ValueError, TypeError):
                pass
        return result

    def _approve_host(self, page, identity, task, out=None):
        page.click(f'.tool-invocation[data-approval-id="{identity["approvalId"]}"] [data-action="tool-approve"]')
        name, args = self._spec(task)
        field = 'confirmRead' if name == 'file_read' else 'confirmHost'
        page.wait_for_selector('#desktop-dialog [name="' + field + '"]')
        review = page.locator('#desktop-dialog [name="toolReview"]')
        self.require(review.get_attribute('readonly') is not None, 'Per-call review is editable')
        reviewed = json.loads(review.input_value())
        self.require(all(reviewed.get(k) == v for k, v in identity.items()) and reviewed.get('name') == name and
                     reviewed.get('arguments') == args and reviewed.get('directory') == str(self.root), 'Per-call review changed identity/full raw parameters')
        self.require(not page.locator('#desktop-dialog [name="' + field + '"]').is_checked(), 'Per-call consent preselected')
        page.click('#desktop-dialog button[type="submit"]')
        self.require(page.locator('#desktop-dialog [name="' + field + '"]').count() == 1, 'Unchecked call consent submitted')
        saved = self.call(page, 'GET', '/api/sessions/' + identity['sessionId'])
        self.require(saved['messages'][-1]['toolInvocations'][0]['status'] == 'pending', 'Unchecked consent consumed approval')
        if out is not None:
            self._shot(page, out, task + '-call-review')
        page.check('#desktop-dialog [name="' + field + '"]')
        page.click('#desktop-dialog button[type="submit"]')
        page.wait_for_selector('#desktop-dialog', state='detached')

    def _begin(self, page, task, out):
        sid = self._new(page, task)
        self._enable_scope(page, task, out if task == 'native-host-create' else None)
        self._send(page, task)
        identity = self._pending_host(page, sid, task, out)
        return sid, identity

    def _complete(self, page, task, sid, identity, out):
        saved = self._finished(page, sid)
        result = self._result(task)
        record = saved['messages'][-1]['toolInvocations'][0]
        self.require(record['status'] == 'complete' and record.get('result') == result, 'Persisted genuine result mismatch')
        self.require(bool(saved['messages'][-1].get('toolTranscript')), 'Native tool transcript missing')
        self._reject(page, identity)
        self._assert_off(page)
        self.expected_history[task] = {'arguments': self._spec(task)[1], 'result': result}
        self._shot(page, out, task + '-complete')
        return result

    def _assert_safe_raw_read(self, page, identity, content):
        card = page.locator(f'.tool-invocation[data-approval-id="{identity["approvalId"]}"]')
        card.locator('details').evaluate('(el) => {el.open=true;}')
        self.require(card.locator('.tool-result-content').text_content() == content, 'Visible file text changed LF/CRLF or Unicode')
        self.require(card.locator('img,script').count() == 0 and not page.evaluate('Boolean(window.__nativeHostExecuted)'), 'Tool text became executable HTML')

    def _assert_no_effects(self):
        for name in ('denied-write.txt', 'denied-command.txt', 'stopped-pending.txt', 'recovered-command.txt', 'running-after-stop.txt'):
            self.require(not (self.root / name).exists(), 'Forbidden synthetic side effect: ' + name)
        self.require((self.root / self.FILE).read_bytes() == self.REPLACEMENT.encode('utf-8'), 'Unrelated operations changed approved file')

    def _assert_portable(self, page):
        exported = self.call(page, 'GET', '/api/export')
        sessions = {s['id']: s for s in exported['state']['sessions']}
        for task, expected in self.expected_history.items():
            session = sessions[self.session_ids[task]]
            records = [r for m in session['messages'] for r in m.get('toolInvocations', [])]
            self.require(len(records) == 1, 'Portable tool record missing')
            record = records[0]
            self.require(record.get('arguments') == expected['arguments'] and record.get('result') == expected['result'],
                         'Portable export changed authored arguments/results (including business secret/password keys)')
            self.require(record.get('runId', '') == '' and record.get('directory', '') == '', 'Portable export retained executable authority')
            # No export bytes enter evidence; inspect only the known synthetic tool messages.
            original = self.call(page, 'GET', '/api/sessions/' + session['id'])
            a = [m.get('toolTranscript') for m in original['messages'] if m.get('toolTranscript')]
            b = [m.get('toolTranscript') for m in session['messages'] if m.get('toolTranscript')]
            self.require(a == b, 'Portable export rewrote synthetic tool transcript')

    def first_run(self, page, out):
        provider = self.call(page, 'POST', '/api/providers', {
            'name': 'Native host tools loopback', 'type': 'openAI',
            'baseUrl': f'http://{self.host}:{self.server.server_port}/v1',
            'apiKey': 'native-host-synthetic-only',
            'models': [{'id': 'native-host-local', 'name': 'Native host local', 'outputModalities': ['text']}]})
        self.target = provider['id'] + ':native-host-local'
        project = self.call(page, 'POST', '/api/projects', {'name': 'Native host temporary project', 'directory': str(self.root)})
        self.project_id = project['id']
        sid = self._new(page, 'default-off')
        self._send(page, 'native-host-default-off')
        self._finished(page, sid)
        self.require(len(self._hits('native-host-default-off')) == 1 and not self._hits('native-host-default-off')[0]['hasTools'], 'Default request advertised host tools')
        baseline = sid

        task = 'native-host-create'
        sid, identity = self._begin(page, task, out)
        self.require(not (self.root / self.FILE).exists(), 'file_write executed while pending')
        self._reject(page, identity, sid=baseline)
        self._reject(page, identity, run_id='wrong-host-run')
        self._reject(page, identity, extra={'arguments': {'path': 'rebound.txt'}})
        self._approve_host(page, identity, task, out)
        result = self._complete(page, task, sid, identity, out)
        self.require(result.get('created') is True and result.get('path') == self.FILE and result.get('sha256') == self.digest(self.CONTENT) and
                     result.get('size') == len(self.CONTENT.encode('utf-8')) and (self.root / self.FILE).read_bytes() == self.CONTENT.encode('utf-8'), 'Create did not write exact real bytes')

        for task, content in (('native-host-read', self.CONTENT), ('native-host-read-replaced', self.REPLACEMENT)):
            if task.endswith('replaced'):
                overwrite = 'native-host-overwrite'
                sid, identity = self._begin(page, overwrite, out)
                self.require((self.root / self.FILE).read_bytes() == self.CONTENT.encode('utf-8'), 'Overwrite executed before approval')
                self._approve_host(page, identity, overwrite, out)
                result = self._complete(page, overwrite, sid, identity, out)
                self.require(result.get('created') is False and result.get('sha256') == self.digest(self.REPLACEMENT) and
                             (self.root / self.FILE).read_bytes() == self.REPLACEMENT.encode('utf-8'), 'Matching-hash overwrite failed')
            sid, identity = self._begin(page, task, out)
            self._approve_host(page, identity, task)
            result = self._complete(page, task, sid, identity, out)
            self.require(result.get('content') == content and result.get('sha256') == self.digest(content), 'Real file_read content/hash mismatch')
            self._assert_safe_raw_read(page, identity, content)
            self._shot(page, out, task + '-raw-text')
            if task == 'native-host-read':
                self.read_hash = result['sha256']

        task = 'native-host-command'
        sid, identity = self._begin(page, task, out)
        self.require(not (self.root / 'command-cwd.txt').exists(), 'Command executed before approval')
        self._approve_host(page, identity, task, out)
        result = self._complete(page, task, sid, identity, out)
        self.require(result.get('stdout') == 'HOST_STDOUT 中文 🐧\n' and result.get('stderr') == 'HOST_STDERR 中文\n' and
                     result.get('exitCode') == 7 and result.get('timedOut') is False and result.get('truncated') is False and
                     result.get('stdoutTruncated') is False and result.get('stderrTruncated') is False and
                     isinstance(result.get('durationMs'), int) and result['durationMs'] >= 0,
                     'Real shell stdout/stderr/exit/deadline metadata mismatch')
        self.require((self.root / 'command-cwd.txt').read_bytes() == (str(self.root) + '\n').encode('utf-8'), 'Shell did not start in fixed project cwd')
        self._send(page, 'native-host-follow-up')
        self._finished(page, sid)
        follow = self._hits('native-host-follow-up')
        self.require(len(follow) == 1 and not follow[0]['hasTools'] and bool(follow[0]['toolResults']), 'Follow-up restored tool scope or lost transcript')

        for task in ('native-host-deny-write', 'native-host-deny-command'):
            sid, identity = self._begin(page, task, out)
            page.click(f'.tool-invocation[data-approval-id="{identity["approvalId"]}"] [data-action="tool-deny"]')
            saved = self._finished(page, sid)
            self.require(saved['messages'][-1]['toolInvocations'][0]['status'] == 'denied' and 'error' in self._result(task), 'Denial did not persist/error round-trip')
            self._reject(page, identity)
            self._assert_off(page)
            self._assert_no_effects()
            self._shot(page, out, task + '-denied')

        task = 'native-host-stop-pending'
        sid, identity = self._begin(page, task, out)
        page.click('.send-button.stop-button')
        saved = self._finished(page, sid, 'stopped')
        self.require(saved['messages'][-1]['toolInvocations'][0]['status'] == 'cancelled' and len(self._hits(task)) == 1, 'Pending stop dispatched command/result')
        self._reject(page, identity)
        self._assert_off(page)
        self._assert_no_effects()
        self._shot(page, out, 'pending-command-stopped')

        self._running_stop(page, out)
        self._assert_portable(page)
        task = 'native-host-recovery'
        sid, identity = self._begin(page, task, out)
        self.recovery_session, self.recovery_identity = sid, identity
        self.completed_hits = len(self._hits())
        self._assert_no_effects()
        self.evidence['createContentSHA256'] = self.digest(self.CONTENT)
        self.evidence['replacementContentSHA256'] = self.digest(self.REPLACEMENT)
        return {'realPreload': True, 'defaultOff': True, 'exactSelectedSchemasValidatedBeforeCalls': True,
                'twoStageHostScopeAndPerCallUIConsent': True, 'createReadHashMatchingOverwrite': True,
                'realShellStdoutStderrExitCwd': True, 'denyWriteCommandZeroSideEffects': True,
                'pendingCommandStopNoExecution': True, 'runningCommandStopOwnGatedFixture': True,
                'rawLfCrlfUnicodeHtmlSafe': True, 'portableBusinessKeysAndTranscriptPreserved': True,
                'pendingLeftForGenuineColdRestart': True, 'evidence': 'host-tools-evidence.json'}

    def _running_stop(self, page, out):
        task = 'native-host-stop-running'
        sid, identity = self._begin(page, task, out)
        self._approve_host(page, identity, task)
        deadline = time.monotonic() + 5
        while not (self.root / 'running-started.txt').exists() and time.monotonic() < deadline:
            page.wait_for_timeout(25)
        self.require((self.root / 'running-started.txt').read_bytes() == b'started\n', 'Gated command never started')
        saved = self.call(page, 'GET', '/api/sessions/' + sid)
        self.require(saved['running'] and saved['messages'][-1]['toolInvocations'][0]['status'] == 'running', 'Cannot reliably stop an already-finished command')
        page.click('.send-button.stop-button')
        saved = self._finished(page, sid, 'stopped')
        self.require(saved['messages'][-1]['toolInvocations'][0]['status'] == 'cancelled', 'Running stop did not cancel invocation')
        (self.root / 'running-release').touch()
        # A live broken shell would pass its 0.1s polling gate and create the marker.
        # Observe a bounded 1s grace, without killing or inspecting any external PID.
        deadline = time.monotonic() + 1
        while time.monotonic() < deadline:
            self.require(not (self.root / 'running-after-stop.txt').exists(), 'Command continued after UI stop')
            page.wait_for_timeout(25)
        self.require(len(self._hits(task)) == 1, 'Running stop sent a successful tool result')
        self._reject(page, identity)
        self._assert_off(page)
        self._assert_no_effects()
        self._shot(page, out, 'running-command-stopped')
        self.evidence['runningStopObservation'] = {'startedMarkerRetained': True, 'postReleaseMarkerAbsent': True,
                                                  'observationMs': 1000, 'externalProcessesKilledByHelper': False,
                                                  'scope': 'Own gated process only; not a general rollback or process-tree guarantee'}

    def second_run(self, page, out):
        self.require(self.recovery_identity is not None and len(self._hits()) == self.completed_hits, 'Cold startup auto-resubmitted tool request')
        self._assert_no_effects()
        saved = self.call(page, 'GET', '/api/sessions/' + self.recovery_session)
        record = saved['messages'][-1]['toolInvocations'][0]
        self.require(not saved['running'] and record['status'] in ('cancelled', 'interrupted') and 'result' not in record, 'Restart recovered live command authority/result')
        self._reject(page, self.recovery_identity)
        self._open(page, self.recovery_session)
        self._assert_off(page)
        self.require(page.locator('.tool-invocation [data-action="tool-approve"], .tool-invocation [data-action="tool-deny"]').count() == 0, 'Recovered pending card still has approval controls')
        self._shot(page, out, 'cold-restart-no-authority')
        for task, expected in self.expected_history.items():
            session = self._open(page, self.session_ids[task])
            records = [r for m in session['messages'] for r in m.get('toolInvocations', [])]
            self.require(len(records) == 1 and records[0]['status'] == 'complete' and records[0]['arguments'] == expected['arguments'] and records[0]['result'] == expected['result'], 'Cold restart lost exact host-tool history')
            self._reject(page, self.identities[task])
            self._assert_off(page)
            if task in ('native-host-read', 'native-host-read-replaced'):
                self._assert_safe_raw_read(page, self.identities[task], self.CONTENT if task == 'native-host-read' else self.REPLACEMENT)
                self._shot(page, out, task + '-cold-raw-history')
        self._assert_portable(page)
        self.require(len(self._hits()) == self.completed_hits, 'History/replay inspection contacted provider')
        self._open(page, self.recovery_session)
        self._send(page, 'native-host-after-restart')
        self._finished(page, self.recovery_session)
        self.require(len(self._hits('native-host-after-restart')) == 1 and not self._hits('native-host-after-restart')[0]['hasTools'], 'Restart restored draft authorization')
        self._assert_no_effects()
        return {'realPreload': True, 'noAutomaticResend': True, 'noRecoveredAuthority': True,
                'oldPendingAndCompletedApprovalsNotReplayable': True, 'exactHistoryAndPortableBusinessKeys': True,
                'newSendToolsOff': True, 'recoveredApprovalStatus': record['status'],
                'shutdownScope': 'Real graceful close and cold restart; NOT a SIGKILL/crash test',
                'evidence': 'host-tools-evidence.json'}

    def check(self, page, index, out, provider_name):
        """Call once for each launch: index=1 then index=2, same fixture and profile."""
        out = Path(out)
        out.mkdir(parents=True, exist_ok=True)
        errors = []
        listener = lambda error: errors.append(type(error).__name__)
        page.on('pageerror', listener)
        try:
            self.require(index == len(self.evidence['runs']) + 1 and index in (1, 2), 'Expected exactly two ordered cold-start checks')
            self.require(page.evaluate('Object.isFrozen(window.rikka)&&typeof window.rikka.request==="function"&&!window.DesktopApp.fixture'), 'Host tools require real frozen preload, not an injected fixture bridge')
            result = self.first_run(page, out) if index == 1 else self.second_run(page, out)
            self.require(not errors and not self.fixture_errors, 'Renderer or loopback fixture error')
            self.evidence['runs'].append({'coldStart': index, 'passed': True, 'checks': result})
            return result
        except Exception:
            self.evidence['runs'].append({'coldStart': index, 'passed': False,
                                          'note': 'See harness failure stage; no raw state or exception payload captured'})
            try:
                self._shot(page, out, 'failed-cold-' + str(index))
            except Exception:
                pass
            raise
        finally:
            page.remove_listener('pageerror', listener)
            self._write_report(out)
