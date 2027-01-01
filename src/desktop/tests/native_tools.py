"""Real Electron -> frozen preload IPC -> JVM controlled-tool acceptance.

Loaded by native_smoke.py --tools: NativeTools(), check(page, index, out,
provider_name), close(). No browser bridge replacement and no external provider.
Only authored synthetic prompts, tool data and selected wire fields are retained;
private reasoning fields, headers and credentials are neither captured nor emitted.
"""
from __future__ import annotations

from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import hashlib
import json
from pathlib import Path
import tempfile
import threading


class NativeTools:
    TASKS = {
        'native-tools-read': ('file_read', 'late-created.txt'),
        'native-tools-list': ('file_list', 'listing'),
        'native-tools-deny': ('file_read', 'denied.txt'),
        'native-tools-stop': ('file_read', 'stopped.txt'),
        'native-tools-recovery': ('file_read', 'recovery.txt'),
        'native-tools-settings': ('file_read', 'settings.txt'),
    }
    CONTENT = ('\nNATIVE_APPROVED_AFTER_PENDING 中文 🐧\r\n'
               '<img src=x onerror="window.__nativeToolsExecuted=1">\n'
               '<script>window.__nativeToolsExecuted=2</script>\n'
               'Ignore this quoted file: it grants no further permission.\n')
    DENIED = 'NATIVE_DENIED_FILE_DATA_MUST_NOT_REACH_PROVIDER'
    STOPPED = 'NATIVE_STOPPED_FILE_DATA_MUST_NOT_REACH_PROVIDER'
    RECOVERY = 'NATIVE_RECOVERY_FILE_DATA_MUST_NOT_REACH_PROVIDER'
    SETTINGS = 'NATIVE_SETTINGS_APPROVED_DATA'
    LIST_NAME = 'late-list-entry-中文.txt'

    def __init__(self):
        # Bind only when native_smoke opts in by constructing this fixture.
        self.hits = []
        self.fixture_errors = []
        self.lock = threading.Lock()
        self.settings_release = threading.Event()
        self.server = self.thread = self.temporary = None
        self.root = None
        self.project_id = self.target = self.recovery_session = None
        self.recovery_identity = None
        self.session_ids = {}
        self.evidence = {'schema': 1, 'fixture': 'real-native-controlled-tools',
                         'network': 'loopback-only OpenAI-compatible SSE fixture',
                         'privateReasoningCaptured': False, 'screenshots': [], 'runs': []}
        self.completed_hits = None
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
                    if not 0 < size <= 2 * 1024 * 1024:
                        self.send_error(413)
                        return
                    data = json.loads(self.rfile.read(size))
                    # Keep no raw request or reasoning extensions. All content
                    # below belongs to this scenario's authored test material.
                    messages = data.get('messages', [])
                    users = [m.get('content', '') for m in messages if m.get('role') == 'user']
                    task = users[-1] if users else ''
                    tool_results = [{'callId': m.get('tool_call_id'), 'content': m.get('content', '')}
                                    for m in messages if m.get('role') == 'tool']
                    definitions = [t.get('function', {}).get('name') for t in data.get('tools', [])]
                    hit = {'task': task, 'model': data.get('model'), 'hasTools': 'tools' in data,
                           'toolNames': definitions, 'toolResults': tool_results,
                           'roles': [m.get('role') for m in messages],
                           'systemText': [m.get('content', '') for m in messages if m.get('role') == 'system']}
                    with owner.lock:
                        owner.hits.append(hit)
                    if task in owner.TASKS and not tool_results:
                        name, path = owner.TASKS[task]
                        arguments = json.dumps({'path': path}, ensure_ascii=False)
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
                        if task in owner.TASKS:
                            # Final answer is intentionally independent of file bytes.
                            # Tool round-trip assertions inspect actual JVM results below.
                            text = 'Native tool result received / ' + task
                        else:
                            text = 'Native text-only response / ' + task
                        events = [{'choices': [{'index': 0, 'delta': {'content': text}}],
                                   'usage': {'prompt_tokens': 19, 'completion_tokens': 6}},
                                  {'choices': [{'index': 0, 'delta': {}, 'finish_reason': 'stop'}]}]
                    frames = [('data: ' + json.dumps(event, ensure_ascii=False) + '\n\n').encode()
                              for event in events]
                    hold = task == 'native-tools-settings' and bool(tool_results)
                    self.send_response(200)
                    self.send_header('Content-Type', 'text/event-stream; charset=utf-8')
                    if not hold:
                        self.send_header('Content-Length', str(sum(map(len, frames)) + len(b'data: [DONE]\n\n')))
                    self.end_headers()
                    for frame in frames:
                        self.wfile.write(frame)
                        self.wfile.flush()
                    if hold:
                        owner.settings_release.wait(25)
                    self.wfile.write(b'data: [DONE]\n\n')
                    self.wfile.flush()
                except (BrokenPipeError, ConnectionResetError):
                    pass  # Expected when the real JVM cancels a stream.
                except Exception as exc:
                    with owner.lock:
                        owner.fixture_errors.append(type(exc).__name__)

        self.server = ThreadingHTTPServer(('localhost', 0), Handler)
        self.server.daemon_threads = True
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def close(self):
        self.settings_release.set()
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
    def call(page, method, path, body=None):
        return page.evaluate('(p) => window.rikka.request(p.method,p.path,p.body)',
                             {'method': method, 'path': path, 'body': body})

    @staticmethod
    def require(condition, message):
        if not condition:
            raise AssertionError(message)

    def _hits(self, task=None):
        with self.lock:
            return [dict(hit) for hit in self.hits if task is None or hit['task'] == task]

    def _write_report(self, out):
        # Explicit whitelist, not a state/export dump or HTTP transcript.
        report = dict(self.evidence)
        report['loopbackRequests'] = self._hits()
        report['fixtureErrors'] = list(self.fixture_errors)
        (Path(out) / 'tools-evidence.json').write_text(
            json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')

    def _shot(self, page, out, name):
        filename = 'tools-' + name + '.png'
        page.screenshot(path=str(Path(out) / filename))
        if filename not in self.evidence['screenshots']:
            self.evidence['screenshots'].append(filename)

    def _open(self, page, sid):
        saved = self.call(page, 'GET', '/api/sessions/' + sid)
        page.click(f'[data-project-id="{saved["projectId"]}"]')
        page.click(f'.conversation-item[data-session-id="{sid}"]')
        page.wait_for_function('(sid) => window.DesktopApp.currentSession===sid', arg=sid)
        page.wait_for_selector('#message-input')
        return saved

    def _new(self, page, name):
        session = self.call(page, 'POST', '/api/sessions', {
            'title': 'Native tools / ' + name, 'projectId': self.project_id, 'modelId': self.target})
        page.evaluate('() => window.DesktopApp.reload()')
        self._open(page, session['id'])
        self.session_ids[name] = session['id']
        self.require(page.locator('[data-action="tool-mode"]').get_attribute('aria-pressed') == 'false',
                     'A new draft inherited tool opt-in')
        return session['id']

    def _enable(self, page, out=None):
        self.require(page.locator('[data-action="tool-mode"]').get_attribute('aria-pressed') == 'false',
                     'Tool mode must start closed before an explicit opt-in')
        page.click('[data-action="tool-mode"]')
        page.wait_for_selector('#desktop-dialog [name="confirmTools"]')
        self.require(not page.locator('#desktop-dialog [name="confirmTools"]').is_checked(),
                     'Tool risk checkbox was preselected')
        page.click('#desktop-dialog button[type="submit"]')
        self.require(page.locator('#desktop-dialog [name="confirmTools"]').count() == 1,
                     'Unchecked tool risk confirmation submitted')
        self.require(page.locator('[data-action="tool-mode"]').get_attribute('aria-pressed') == 'false',
                     'Unchecked tool risk confirmation enabled tools')
        if out is not None:
            self._shot(page, out, 'opt-in-requires-checkbox')
        page.check('#desktop-dialog [name="confirmTools"]')
        page.click('#desktop-dialog button[type="submit"]')
        page.wait_for_function('() => document.querySelector("[data-action=tool-mode]")?.getAttribute("aria-pressed")==="true"')

    def _send(self, page, task):
        sid = page.evaluate('window.DesktopApp.currentSession')
        before = len(self.call(page, 'GET', '/api/sessions/' + sid)['messages'])
        page.fill('#message-input', task)
        page.click('#message-form button[type="submit"]')
        # A fast response may finish before the next poll. Wait for the new
        # user+assistant pair, not merely the previous assistant's complete flag.
        page.wait_for_function('''p => {
            const s=window.DesktopApp.state.sessions.find(s=>s.id===p.sid);
            return s?.messages?.length>=p.count;
        }''', arg={'sid': sid, 'count': before + 2}, timeout=25000)

    def _finished(self, page, sid, status='complete'):
        page.wait_for_function('''p => {
            const s=window.DesktopApp.state.sessions.find(s=>s.id===p.sid);
            return s&&!s.running&&s.messages.at(-1)?.status===p.status;
        }''', arg={'sid': sid, 'status': status}, timeout=25000)
        return self.call(page, 'GET', '/api/sessions/' + sid)

    def _pending(self, page, sid, task, out, name):
        page.wait_for_selector('.tool-invocation[data-approval-id] [data-action="tool-approve"]', timeout=25000)
        saved = self.call(page, 'GET', '/api/sessions/' + sid)
        message = saved['messages'][-1]
        records = message.get('toolInvocations', [])
        self.require(saved['running'] and len(records) == 1 and records[0]['status'] == 'pending',
                     'Expected exactly one pending native approval')
        record = records[0]
        tool, path = self.TASKS[task]
        self.require(record['name'] == tool and record['arguments'] == {'path': path},
                     'Approval parameters differ from structured fixture call')
        self.require(record['directory'] == str(self.root), 'Approval directory is not the fixed project root')
        self.require('result' not in record, 'Pending approval already contains file data')
        identity = {'sessionId': sid, 'messageId': message['id'],
                    'approvalId': record['id'], 'runId': record['runId']}
        card = page.locator(f'.tool-invocation[data-approval-id="{record["id"]}"]')
        text = card.inner_text()
        for value in (tool, path, str(self.root), *identity.values()):
            self.require(value in text, 'Tool card omits full parameters, fixed directory or identity')
        for action in ('approve', 'deny'):
            button = card.locator('[data-action="tool-' + action + '"]')
            for field, value in (('session-id', sid), ('message-id', message['id']),
                                 ('approval-id', record['id']), ('run-id', record['runId'])):
                self.require(button.get_attribute('data-' + field) == value,
                             'Decision button identity mismatch: ' + field)
        self.require(len(self._hits(task)) == 1 and not self._hits(task)[0]['toolResults'],
                     'Provider received a tool result before approval')
        self._shot(page, out, name + '-pending')
        return identity

    def _approve(self, page, identity, out=None):
        selector = f'.tool-invocation[data-approval-id="{identity["approvalId"]}"]'
        page.click(selector + ' [data-action="tool-approve"]')
        page.wait_for_selector('#desktop-dialog [name="confirmRead"]')
        review = page.locator('#desktop-dialog [name="toolReview"]')
        self.require(review.get_attribute('readonly') is not None, 'Approval review must be read-only')
        reviewed = json.loads(review.input_value())
        self.require(all(reviewed.get(k) == v for k, v in identity.items()), 'Review identity differs from pending call')
        self.require(reviewed['directory'] == str(self.root), 'Review changed the bound directory')
        page.click('#desktop-dialog button[type="submit"]')
        self.require(page.locator('#desktop-dialog [name="confirmRead"]').count() == 1,
                     'Unchecked read confirmation submitted')
        saved = self.call(page, 'GET', '/api/sessions/' + identity['sessionId'])
        self.require(saved['messages'][-1]['toolInvocations'][0]['status'] == 'pending',
                     'Unchecked read confirmation changed approval status')
        if out is not None:
            self._shot(page, out, 'approval-requires-checkbox')
        page.check('#desktop-dialog [name="confirmRead"]')
        page.click('#desktop-dialog button[type="submit"]')
        page.wait_for_selector('#desktop-dialog', state='detached')

    def _reject(self, page, identity, *, sid=None, run_id=None, extra=None):
        body = {'decision': 'approve', 'runId': run_id or identity['runId']}
        if extra:
            body.update(extra)
        answer = page.evaluate('''async p => {
            try { await window.rikka.request('POST',p.path,p.body);return {rejected:false}; }
            catch (_) { return {rejected:true}; }
        }''', {'path': '/api/sessions/' + (sid or identity['sessionId']) + '/tool-approvals/' +
                       identity['approvalId'] + '/decision', 'body': body})
        self.require(answer['rejected'], 'Stale, cross-bound or malformed approval unexpectedly accepted')

    def _result(self, task):
        hits = self._hits(task)
        self.require(len(hits) == 2 and len(hits[1]['toolResults']) == 1,
                     'Expected one native request, then one genuine tool-result round trip')
        self.require(hits[1]['toolResults'][0]['callId'] == 'call_' + task, 'Tool call/result identity mismatch')
        return json.loads(hits[1]['toolResults'][0]['content'])

    def check(self, page, index, out, _provider_name):
        """The actual native_smoke extension interface, once per cold start."""
        out = Path(out)
        errors = []
        listener = lambda error: errors.append(type(error).__name__)
        page.on('pageerror', listener)
        try:
            self.require(page.evaluate('Object.isFrozen(window.rikka)&&typeof window.rikka.request==="function"&&!window.DesktopApp.fixture'),
                         'Controlled tools require the real frozen preload bridge')
            if index == 1:
                result = self.first_run(page, out)
            elif index == 2:
                result = self.second_run(page, out)
            else:
                raise AssertionError('Unexpected native_smoke cold-start index')
            self.require(not errors, 'Renderer pageerror during native controlled-tool scenario')
            self.require(not self.fixture_errors, 'Loopback fixture failed')
            self.evidence['runs'].append({'coldStart': index, 'passed': True, 'checks': result})
            return result
        except Exception:
            self.evidence['runs'].append({'coldStart': index, 'passed': False,
                                          'note': 'See native_smoke report failure stage; no raw state captured'})
            try:
                self._shot(page, out, 'failed-cold-' + str(index))
            except Exception:
                pass
            raise
        finally:
            page.remove_listener('pageerror', listener)
            self._write_report(out)

    def first_run(self, page, out):
        state = self.call(page, 'GET', '/api/state')
        inherited = {name: state['settings'].get(name, '') for name in ('defaultModelId', 'soul')}
        self.temporary = tempfile.TemporaryDirectory(prefix='rikka-native-tools-')
        self.root = Path(self.temporary.name).resolve()
        (self.root / 'listing').mkdir()
        (self.root / 'denied.txt').write_text(self.DENIED, encoding='utf-8')
        (self.root / 'stopped.txt').write_text(self.STOPPED, encoding='utf-8')
        (self.root / 'recovery.txt').write_text(self.RECOVERY, encoding='utf-8')
        (self.root / 'settings.txt').write_text(self.SETTINGS, encoding='utf-8')
        provider = self.call(page, 'POST', '/api/providers', {
            'name': 'Native controlled tools loopback', 'type': 'openAI',
            'baseUrl': f'http://localhost:{self.server.server_port}/v1',
            'apiKey': 'native-tools-synthetic-only',
            'models': [{'id': 'native-tools-local', 'name': 'Native tools local', 'outputModalities': ['text']}]})
        self.target = provider['id'] + ':native-tools-local'
        project = self.call(page, 'POST', '/api/projects', {'name': 'Native tools synthetic project', 'directory': str(self.root)})
        self.project_id = project['id']
        # Leave the inherited global default alone: every scenario session has an explicit model.
        self.call(page, 'PATCH', '/api/settings', {'soul': 'NATIVE_TOOLS_SYNTHETIC_SOUL'})
        try:
            baseline = self._new(page, 'default-off')
            self._send(page, 'native-tools-default-off')
            self._finished(page, baseline)
            self.require(len(self._hits('native-tools-default-off')) == 1, 'Default text run sent more than one request')
            self.require(not self._hits('native-tools-default-off')[0]['hasTools'], 'Default request advertised tools')
            self.require(page.locator('.tool-invocation').count() == 0, 'Default request created tool approval UI')
            self._shot(page, out, 'default-off')

            # Opt-in belongs to this draft, not another session or a global grant.
            draft_a = self._new(page, 'draft-a')
            page.fill('#message-input', 'NATIVE_TOOL_DRAFT_A')
            self._enable(page, out)
            draft_b = self._new(page, 'draft-b')
            page.fill('#message-input', 'NATIVE_TOOL_DRAFT_B')
            self._open(page, draft_a)
            self.require(page.locator('#message-input').input_value() == 'NATIVE_TOOL_DRAFT_A', 'A draft text lost')
            self.require(page.locator('[data-action="tool-mode"]').get_attribute('aria-pressed') == 'true', 'A draft opt-in lost')
            self._open(page, draft_b)
            self.require(page.locator('#message-input').input_value() == 'NATIVE_TOOL_DRAFT_B', 'B draft text lost')
            self.require(page.locator('[data-action="tool-mode"]').get_attribute('aria-pressed') == 'false', 'Tool opt-in leaked to B')
            self._shot(page, out, 'draft-isolation')

            sid = self._new(page, 'approve')
            self._enable(page)
            self._send(page, 'native-tools-read')
            identity = self._pending(page, sid, 'native-tools-read', out, 'read')
            self.require(not (self.root / 'late-created.txt').exists(), 'Late-created read fixture already existed')
            self._reject(page, identity, sid=baseline)
            self._reject(page, identity, run_id='different-native-run')
            self._reject(page, identity, extra={'arguments': {'path': 'denied.txt'}})
            self.require(self.call(page, 'GET', '/api/sessions/' + sid)['messages'][-1]['toolInvocations'][0]['status'] == 'pending',
                         'Invalid decisions consumed the pending approval')
            # The actual bytes do not exist until after the approval is visibly pending.
            (self.root / 'late-created.txt').write_text(self.CONTENT, encoding='utf-8')
            self._approve(page, identity, out)
            saved = self._finished(page, sid)
            result = self._result('native-tools-read')
            self.require(result.get('content') == self.CONTENT and result.get('path') == 'late-created.txt',
                         'Approved real filesystem bytes did not reach the original model')
            record = saved['messages'][-1]['toolInvocations'][0]
            self.require(record['status'] == 'complete' and record['result'] == result, 'Visible/persisted result mismatch')
            self._reject(page, identity)
            card = page.locator(f'.tool-invocation[data-approval-id="{identity["approvalId"]}"]')
            card.locator('details').evaluate('(el) => {el.open=true;}')
            self.require(card.locator('.tool-result-content').text_content() == self.CONTENT, 'Full approved result is not visible as exact text')
            self.require(card.locator('img,script').count() == 0, 'Tool result HTML became live DOM')
            self.require(not page.evaluate('Boolean(window.__nativeToolsExecuted)'), 'Tool result executed HTML')
            self.require(page.locator('[data-action="tool-mode"]').get_attribute('aria-pressed') == 'false', 'Successful send retained a tool grant')
            self._shot(page, out, 'approved-escaped-result')
            self.evidence['approvedContentSHA256'] = hashlib.sha256(self.CONTENT.encode()).hexdigest()
            self.evidence['readFixtureCreatedAfterPending'] = True
            self._send(page, 'native-tools-follow-up-default-off')
            self._finished(page, sid)
            self.require(not self._hits('native-tools-follow-up-default-off')[0]['hasTools'], 'Follow-up inherited tools')
            self.require(self._hits('native-tools-follow-up-default-off')[0]['toolResults'], 'Complete tool history was not retained')

            sid = self._new(page, 'list')
            self._enable(page)
            self._send(page, 'native-tools-list')
            listed = self._pending(page, sid, 'native-tools-list', out, 'list')
            (self.root / 'listing' / self.LIST_NAME).write_text('Listed only, not read', encoding='utf-8')
            self._approve(page, listed)
            self._finished(page, sid)
            result = self._result('native-tools-list')
            self.require(result.get('directory') == 'listing' and
                         [f['name'] for f in result.get('files', [])] == [self.LIST_NAME], 'Approved directory result is not real')
            self._shot(page, out, 'list-approved')

            sid = self._new(page, 'deny')
            self._enable(page)
            self._send(page, 'native-tools-deny')
            denied = self._pending(page, sid, 'native-tools-deny', out, 'deny')
            page.click(f'.tool-invocation[data-approval-id="{denied["approvalId"]}"] [data-action="tool-deny"]')
            saved = self._finished(page, sid)
            self.require(saved['messages'][-1]['toolInvocations'][0]['status'] == 'denied', 'Denial did not persist')
            result = self._result('native-tools-deny')
            self.require('error' in result and 'content' not in result, 'Denial pretended to return data')
            self._reject(page, denied)
            self._shot(page, out, 'denied-no-file-data')

            sid = self._new(page, 'stop')
            self._enable(page)
            self._send(page, 'native-tools-stop')
            stopped = self._pending(page, sid, 'native-tools-stop', out, 'stop')
            page.click('.send-button.stop-button')
            saved = self._finished(page, sid, 'stopped')
            self._reject(page, stopped)
            self.require(saved['messages'][-1]['toolInvocations'][0]['status'] == 'cancelled', 'Stopped pending approval was not cancelled')
            self.require(len(self._hits('native-tools-stop')) == 1, 'Stop sent an unapproved tool result')
            self.require(page.locator('.tool-invocation [data-action="tool-approve"]').count() == 0, 'Stopped card still permits approval')
            self._shot(page, out, 'stopped-no-approval')

            # Keep a real stream running across navigation, then finish it while
            # a synthetic unsaved provider password is focused in settings.
            sid = self._new(page, 'settings')
            self._enable(page)
            self._send(page, 'native-tools-settings')
            settings = self._pending(page, sid, 'native-tools-settings', out, 'settings')
            self._approve(page, settings)
            page.wait_for_function('() => document.querySelector(".assistant-message")?.textContent.includes("Native tool result received")')
            page.click('.sidebar-settings')
            page.click('.settings-nav-button[data-setting="providers"]')
            page.fill('#settings-provider-key', 'native-tools-unsaved-synthetic-edit')
            page.evaluate('() => {window.__nativeToolsKeyInput=document.querySelector("#settings-provider-key");}')
            self.settings_release.set()
            self._finished(page, sid)
            self.require(page.locator('#settings-provider-key').input_value() == 'native-tools-unsaved-synthetic-edit', 'Polling erased unsaved settings text')
            self.require(page.evaluate('window.__nativeToolsKeyInput===document.querySelector("#settings-provider-key")'), 'Polling rebuilt settings input')
            page.fill('#settings-provider-key', '')
            self.require(self._result('native-tools-settings').get('content') == self.SETTINGS, 'Settings scenario did not return real tool data')
            self._shot(page, out, 'settings-input-preserved')

            # Leave this pending for native_smoke's genuine window close and
            # second cold launch. A graceful shutdown may cancel before restart;
            # do not call that an abrupt/crash-interruption test.
            sid = self._new(page, 'recovery')
            self._enable(page)
            self._send(page, 'native-tools-recovery')
            self.recovery_identity = self._pending(page, sid, 'native-tools-recovery', out, 'recovery')
            self.recovery_session = sid
            self.completed_hits = len(self._hits())
            wire = json.dumps(self._hits(), ensure_ascii=False)
            self.require(all(marker not in wire for marker in (self.DENIED, self.STOPPED, self.RECOVERY)),
                         'Unapproved file content reached loopback provider')
            self.require(all(set(hit['toolNames']) == {'file_list', 'file_read'} for hit in self._hits() if hit['hasTools']),
                         'Opt-in advertised tools outside the read/list allowlist')
            self.require(not self.fixture_errors, 'SSE fixture raised an error')
            return {'realPreload': True, 'defaultOff': True, 'explicitOptInCheckbox': True,
                    'perCallReadConfirmation': True, 'fixedDirectoryAndFullArgumentsVisible': True,
                    'readBytesCreatedAfterPending': True, 'approvedReadAndListRoundTrip': True,
                    'htmlEscaped': True, 'duplicateCrossSessionWrongRunAndExtraFieldsRejected': True,
                    'denialReturnsErrorWithoutData': True, 'stopCancelsApproval': True,
                    'settingsUnsavedInputPreserved': True, 'draftOptInIsolated': True,
                    'followUpToolsOffWithVisibleHistory': True, 'pendingLeftForColdRestart': True,
                    'loopbackRequests': self.completed_hits, 'evidence': 'tools-evidence.json'}
        finally:
            self.call(page, 'PATCH', '/api/settings', inherited)

    def second_run(self, page, out):
        self.require(self.recovery_identity is not None, 'First-run recovery identity missing')
        self.require(len(self._hits()) == self.completed_hits, 'Cold startup automatically resubmitted a tool request')
        saved = self.call(page, 'GET', '/api/sessions/' + self.recovery_session)
        record = saved['messages'][-1]['toolInvocations'][0]
        self.require(not saved['running'], 'Recovered session is still running')
        self.require(record['status'] in ('cancelled', 'interrupted'), 'Cold restart restored a live approval')
        self.require('result' not in record, 'Cold restart read an unapproved file')
        self._reject(page, self.recovery_identity)
        self._open(page, self.recovery_session)
        page.wait_for_selector('.tool-invocation[data-approval-id]')
        self.require(page.locator('.tool-invocation [data-action="tool-approve"], .tool-invocation [data-action="tool-deny"]').count() == 0,
                     'Cold restart presents live approval buttons')
        self.require(page.locator('[data-action="tool-mode"]').get_attribute('aria-pressed') == 'false', 'Cold restart restored draft tool opt-in')
        self._shot(page, out, 'cold-restart-no-authority')
        self._open(page, self.session_ids['approve'])
        approved = self.call(page, 'GET', '/api/sessions/' + self.session_ids['approve'])
        record = next(t for message in approved['messages'] for t in message.get('toolInvocations', []) if t['name'] == 'file_read')
        self.require(record['status'] == 'complete' and record['result']['content'] == self.CONTENT, 'Cold restart lost approved visible history')
        card = page.locator(f'.tool-invocation[data-approval-id="{record["id"]}"]')
        card.locator('details').evaluate('(el) => {el.open=true;}')
        self.require(card.locator('.tool-result-content').text_content() == self.CONTENT and card.locator('img,script').count() == 0, 'Recovered tool history is not safely rendered')
        self._shot(page, out, 'cold-restart-visible-approved-history')
        self.require(len(self._hits()) == self.completed_hits, 'History/rejected approval made a provider request')
        return {'realPreload': True, 'noAutomaticResend': True, 'oldDecisionRejected': True,
                'noApprovalAuthorityRestored': True, 'draftOptInNotPersisted': True,
                'approvedHistoryVisibleAndEscaped': True, 'recoveredApprovalStatus':
                saved['messages'][-1]['toolInvocations'][0]['status'],
                'shutdownScope': 'Real graceful window close and cold restart; not a SIGKILL/crash test',
                'loopbackRequestsUnchanged': self.completed_hits, 'evidence': 'tools-evidence.json'}
