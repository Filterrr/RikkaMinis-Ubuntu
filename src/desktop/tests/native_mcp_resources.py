"""Real Electron/IPC/JVM MCP-resource acceptance, local synthetic servers only.

An extension for native_smoke --mcp-resources, not a replacement renderer bridge.
No private reasoning, credentials, arbitrary state dumps or live MCP servers captured.
"""
from __future__ import annotations

from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import hashlib
import json
from pathlib import Path
import socket
import threading

from native_tools import NativeTools


class NativeMcpResources(NativeTools):
    URI = 'fixture://resources/notes'
    CONTENT = ('\nNATIVE_MCP_RESOURCE 中文 🐧\r\n'
               '<img src=x onerror="window.__mcpResourceExecuted=1">\n'
               '<script>window.__mcpResourceExecuted=2</script>\n')
    TASKS = {
        'native-mcp-list': 'mcp_resources_list',
        'native-mcp-read': 'mcp_resource_read',
        'native-mcp-deny': 'mcp_resource_read',
        'native-mcp-stop': 'mcp_resource_read',
        'native-mcp-recovery': 'mcp_resource_read',
    }

    def __init__(self):
        self.lock = threading.Lock()
        self.hits, self.remote_hits, self.fixture_errors = [], [], []
        self.session_ids = {}
        self.server_id = self.project_id = self.target = None
        self.recovery_identity = self.recovery_session = None
        self.completed_hits = self.completed_remote_hits = None
        self.block_next = False
        self.blocked = threading.Event()
        self.release = threading.Event()
        self.release.set()
        self.evidence = {'schema': 1, 'fixture': 'real-native-mcp-resources',
                         'scope': 'Unauthenticated resource-only Streamable HTTP; no tools/call, no remote side-effect guarantee',
                         'network': 'synthetic literal-loopback MCP and model SSE only',
                         'privateReasoningCaptured': False, 'screenshots': [], 'runs': []}
        owner = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def reply(self, value, status=200):
                data = json.dumps(value, ensure_ascii=False).encode('utf-8')
                self.send_response(status)
                self.send_header('Content-Type', 'application/json')
                self.send_header('Content-Length', str(len(data)))
                if value.get('result', {}).get('protocolVersion'):
                    self.send_header('Mcp-Session-Id', 'synthetic-resource-session')
                self.end_headers()
                self.wfile.write(data)

            def do_POST(self):
                try:
                    size = int(self.headers.get('Content-Length', '0'))
                    if not 0 < size <= 2 * 1024 * 1024:
                        self.send_error(413)
                        return
                    body = json.loads(self.rfile.read(size))
                    if self.path == '/mcp':
                        method = body.get('method')
                        with owner.lock:
                            owner.remote_hits.append({'method': method, 'params': body.get('params', {})})
                        if method == 'initialize':
                            if owner.block_next:
                                owner.block_next = False
                                owner.blocked.set()
                                owner.release.wait(20)
                            result = {'protocolVersion': '2025-03-26', 'serverInfo': {'name': 'Native local resources', 'version': '1'},
                                      'capabilities': {'resources': {}}}
                        elif method == 'notifications/initialized':
                            self.send_response(202)
                            self.send_header('Content-Length', '0')
                            self.end_headers()
                            return
                        elif method == 'resources/list':
                            result = {'resources': [{'uri': owner.URI, 'name': 'Synthetic notes', 'mimeType': 'text/plain'}]}
                        elif method == 'resources/read':
                            if body.get('params') != {'uri': owner.URI}:
                                raise AssertionError('Resource URI changed')
                            result = {'contents': [{'uri': owner.URI, 'mimeType': 'text/plain', 'text': owner.CONTENT}]}
                        else:
                            raise AssertionError('Non-resource MCP method was sent')
                        self.reply({'jsonrpc': '2.0', 'id': body['id'], 'result': result})
                        return
                    if self.path != '/v1/chat/completions':
                        self.send_error(404)
                        return
                    messages = body.get('messages', [])
                    users = [m.get('content', '') for m in messages if m.get('role') == 'user']
                    task = users[-1] if users else ''
                    results = [{'callId': m.get('tool_call_id'), 'content': m.get('content', '')}
                               for m in messages if m.get('role') == 'tool']
                    definitions = [t.get('function', {}) for t in body.get('tools', [])]
                    hit = {'task': task, 'hasTools': 'tools' in body, 'toolNames': [t.get('name') for t in definitions],
                           'serverEnums': [t.get('parameters', {}).get('properties', {}).get('serverId', {}).get('enum') for t in definitions],
                           'toolResults': results}
                    with owner.lock:
                        owner.hits.append(hit)
                    owner._validate_model_scope(hit)
                    if task in owner.TASKS and not results:
                        args = {'serverId': owner.server_id}
                        name = owner.TASKS[task]
                        if name == 'mcp_resource_read':
                            args['uri'] = owner.URI
                        events = [
                            {'choices': [{'index': 0, 'delta': {'tool_calls': [{'index': 0, 'id': 'call_' + task, 'type': 'function',
                              'function': {'name': name, 'arguments': json.dumps(args)}}]}}]},
                            {'choices': [{'index': 0, 'delta': {}, 'finish_reason': 'tool_calls'}]},
                        ]
                    else:
                        events = [{'choices': [{'index': 0, 'delta': {'content': 'Native MCP result received / ' + task}, 'finish_reason': 'stop'}]}]
                    data = (''.join('data: ' + json.dumps(e) + '\n\n' for e in events) + 'data: [DONE]\n\n').encode('utf-8')
                    self.send_response(200)
                    self.send_header('Content-Type', 'text/event-stream')
                    self.send_header('Content-Length', str(len(data)))
                    self.end_headers()
                    self.wfile.write(data)
                except (BrokenPipeError, ConnectionResetError):
                    pass
                except Exception as exc:
                    with owner.lock:
                        owner.fixture_errors.append(type(exc).__name__)

        host = socket.inet_ntoa(bytes((127, 0, 0, 1)))
        self.server = ThreadingHTTPServer((host, 0), Handler)
        self.server.daemon_threads = True
        self.endpoint = f'http://{host}:{self.server.server_port}/mcp'
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def close(self):
        self.release.set()
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(5)

    def _remote(self):
        with self.lock:
            return [dict(h) for h in self.remote_hits]

    def _validate_model_scope(self, hit):
        task = hit.get('task')
        self.require(task in self.TASKS or task in ('native-mcp-default-off', 'native-mcp-follow-up'),
                     'Unexpected MCP model fixture task')
        enabled = task in self.TASKS
        self.require(hit.get('hasTools') is enabled, 'MCP model tools missing or unexpectedly enabled')
        if enabled:
            names = hit.get('toolNames')
            self.require(isinstance(names, list) and len(names) == 2 and
                         sorted(names) == ['mcp_resource_read', 'mcp_resources_list'],
                         'MCP-only run did not advertise exactly both resource tools')
            self.require(bool(self.server_id) and hit.get('serverEnums') == [[self.server_id], [self.server_id]],
                         'Model did not receive frozen selected server identity enums')
        else:
            self.require(hit.get('toolNames') == [] and hit.get('serverEnums') == [],
                         'Tools-off request included resource definitions')

    def _write_report(self, out):
        report = dict(self.evidence)
        report['selectedServerId'] = self.server_id
        report['modelRequests'] = self._hits()
        report['mcpRequests'] = self._remote()
        report['fixtureErrors'] = list(self.fixture_errors)
        (Path(out) / 'mcp-resources-evidence.json').write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n')

    def _shot(self, page, out, name):
        filename = 'mcp-resources-' + name + '.png'
        page.screenshot(path=str(Path(out) / filename))
        if filename not in self.evidence['screenshots']:
            self.evidence['screenshots'].append(filename)

    def _enable(self, page, out=None):
        before = len(self._remote())
        page.click('[data-action="tool-mode"]')
        page.wait_for_selector('#desktop-dialog [name="confirmTools"]')
        self.require(not page.locator('#desktop-dialog [name="confirmTools"]').is_checked(), 'Risk confirmation preselected')
        workspace = page.locator('#desktop-dialog [name="workspaceTools"]')
        self.require(workspace.count() == 1, 'Missing explicit workspace scope selector')
        workspace.uncheck()
        selected = page.locator(f'#desktop-dialog [name="mcp_{self.server_id}"]')
        self.require(selected.count() == 1 and not selected.is_checked(), 'MCP server selection missing or preselected')
        selected.check()
        page.check('#desktop-dialog [name="confirmTools"]')
        page.click('#desktop-dialog button[type="submit"]')
        page.wait_for_selector('#desktop-dialog [name="confirmMcp"]')
        self.require(not page.locator('#desktop-dialog [name="confirmMcp"]').is_checked(), 'MCP endpoint consent preselected')
        review = page.locator('#desktop-dialog').inner_text()
        fields = page.locator('#desktop-dialog textarea').all_text_contents()
        self.require(self.endpoint in review or any(self.endpoint in f for f in fields), 'Endpoint absent from review')
        if out:
            self._shot(page, out, 'explicit-endpoint-review')
        page.check('#desktop-dialog [name="confirmMcp"]')
        page.click('#desktop-dialog button[type="submit"]')
        page.wait_for_function('() => document.querySelector("[data-action=tool-mode]")?.getAttribute("aria-pressed")==="true"')
        self.require(len(self._remote()) == before, 'Configuration preview or opt-in connected to MCP')

    def _pending_mcp(self, page, sid, task):
        page.wait_for_selector('.tool-invocation [data-action="tool-approve"]', timeout=25000)
        saved = self.call(page, 'GET', '/api/sessions/' + sid)
        message = saved['messages'][-1]
        record = message['toolInvocations'][-1]
        self.require(record['status'] == 'pending' and record['name'] == self.TASKS[task], 'MCP approval not pending')
        self.require(record['endpoint'] == self.endpoint and record['serverId'] == self.server_id, 'MCP endpoint/identity changed')
        self.require(record.get('directory') == '' and 'result' not in record, 'MCP-only access unexpectedly gained local files or result')
        card = page.locator(f'.tool-invocation[data-approval-id="{record["id"]}"]')
        self.require(self.endpoint in card.inner_text(), 'Fixed endpoint not visible in approval card')
        return {'sessionId': sid, 'messageId': message['id'], 'approvalId': record['id'], 'runId': record['runId']}

    def _approve(self, page, identity, out=None):
        page.click(f'.tool-invocation[data-approval-id="{identity["approvalId"]}"] [data-action="tool-approve"]')
        page.wait_for_selector('#desktop-dialog [name="confirmRead"]')
        reviewed = json.loads(page.locator('#desktop-dialog [name="toolReview"]').input_value())
        self.require(reviewed.get('endpoint') == self.endpoint and reviewed.get('serverId') == self.server_id,
                     'Per-call review omits frozen endpoint/identity')
        self.require(not page.locator('#desktop-dialog [name="confirmRead"]').is_checked(), 'Per-call confirmation preselected')
        if out:
            self._shot(page, out, 'per-call-approval')
        page.check('#desktop-dialog [name="confirmRead"]')
        page.click('#desktop-dialog button[type="submit"]')
        page.wait_for_selector('#desktop-dialog', state='detached')

    def first_run(self, page, out):
        project = self.call(page, 'POST', '/api/projects', {'name': 'MCP resource test: no local directory', 'directory': ''})
        self.project_id = project['id']
        provider = self.call(page, 'POST', '/api/providers', {
            'name': 'MCP native local model', 'type': 'openAI',
            'baseUrl': f'http://localhost:{self.server.server_port}/v1', 'apiKey': 'mcp-native-synthetic-only',
            'models': [{'id': 'mcp-resource-model', 'outputModalities': ['text']}]})
        self.target = provider['id'] + ':mcp-resource-model'
        server = self.call(page, 'POST', '/api/collections/mcp', {'name': 'Native resource MCP', 'url': self.endpoint,
                           'transport': 'streamable-http', 'enabled': True, 'command': '', 'args': []})
        self.server_id = server['id']
        preview = self.call(page, 'POST', '/api/mcp/resources/preview', {'serverIds': [self.server_id]})
        self.require(preview['servers'][0]['url'] == self.endpoint and not self._remote(), 'Preview made a network request')

        sid = self._new(page, 'mcp-default-off')
        self._send(page, 'native-mcp-default-off')
        self._finished(page, sid)
        self.require(not self._hits('native-mcp-default-off')[0]['hasTools'] and not self._remote(), 'Default run enabled MCP')

        sid = self._new(page, 'mcp-deny')
        self._enable(page, out)
        self._send(page, 'native-mcp-deny')
        denied = self._pending_mcp(page, sid, 'native-mcp-deny')
        self.require(not self._remote(), 'MCP connected before first approval')
        page.click(f'.tool-invocation[data-approval-id="{denied["approvalId"]}"] [data-action="tool-deny"]')
        self._finished(page, sid)
        self.require(not self._remote() and 'error' in self._result('native-mcp-deny'), 'Denial accessed MCP')

        for task in ('native-mcp-list', 'native-mcp-read'):
            sid = self._new(page, task)
            self._enable(page)
            before = len(self._remote())
            self._send(page, task)
            approval = self._pending_mcp(page, sid, task)
            self.require(len(self._remote()) == before, 'Pending call contacted MCP')
            self._approve(page, approval, out if task.endswith('read') else None)
            saved = self._finished(page, sid)
            self._reject(page, approval)
            methods = [h['method'] for h in self._remote()[before:]]
            expected = 'resources/read' if task.endswith('read') else 'resources/list'
            self.require(methods == ['initialize', 'notifications/initialized', expected], 'Unexpected MCP transport method sequence')
            result = self._result(task)
            self.require(saved['messages'][-1]['toolInvocations'][-1]['result'] == result, 'Persisted MCP result mismatch')
            self.require('toolTranscript' in saved['messages'][-1], 'MCP native round-trip history missing')
            if task.endswith('read'):
                self.require(result['contents'][0]['text'] == self.CONTENT, 'MCP text changed LF/CRLF or Unicode')
                self.read_session = sid
                self.read_approval = approval
                card = page.locator(f'.tool-invocation[data-approval-id="{approval["approvalId"]}"]')
                card.locator('details').evaluate('(el) => {el.open=true;}')
                self.require(self.CONTENT in card.locator('.tool-result-content').all_text_contents(), 'MCP text is not shown raw and complete')
                self.require(card.locator('img,script').count() == 0 and not page.evaluate('Boolean(window.__mcpResourceExecuted)'), 'MCP HTML executed')
            self._shot(page, out, task + '-complete')
            self.require(page.locator('[data-action="tool-mode"]').get_attribute('aria-pressed') == 'false', 'Success retained MCP opt-in')

        self._send(page, 'native-mcp-follow-up')
        self._finished(page, self.read_session)
        hit = self._hits('native-mcp-follow-up')[0]
        self.require(not hit['hasTools'] and hit['toolResults'], 'Follow-up restored tools or dropped MCP transcript')
        exported = self.call(page, 'GET', '/api/export')
        portable = next(s for s in exported['state']['sessions'] if s['id'] == self.read_session)
        record = next(t for m in portable['messages'] for t in m.get('toolInvocations', []))
        self.require(record.get('endpoint') == '' and record.get('runId') == '' and record['result']['contents'][0]['text'] == self.CONTENT,
                     'Portable MCP history leaked runtime endpoint/authority or rewrote data')

        sid = self._new(page, 'mcp-stop')
        self._enable(page)
        self._send(page, 'native-mcp-stop')
        approval = self._pending_mcp(page, sid, 'native-mcp-stop')
        before = len(self._remote())
        self.release.clear()
        self.blocked.clear()
        self.block_next = True
        self._approve(page, approval)
        self.require(self.blocked.wait(5), 'Blocked MCP initialization not reached')
        page.click('.send-button.stop-button')
        self._finished(page, sid, 'stopped')
        self.release.set()
        self._reject(page, approval)
        self.require([h['method'] for h in self._remote()[before:]] == ['initialize'], 'Stop allowed subsequent MCP dispatch')

        sid = self._new(page, 'mcp-recovery')
        self._enable(page)
        self._send(page, 'native-mcp-recovery')
        self.recovery_identity = self._pending_mcp(page, sid, 'native-mcp-recovery')
        self.recovery_session = sid
        self.completed_hits = len(self._hits())
        self.completed_remote_hits = len(self._remote())
        for hit in self._hits():
            self._validate_model_scope(hit)
        self.evidence['textSHA256'] = hashlib.sha256(self.CONTENT.encode('utf-8')).hexdigest()
        return {'realPreload': True, 'defaultOff': True, 'previewNoNetwork': True, 'explicitMcpOnlyScopeWithoutLocalDirectory': True,
                'perCallEndpointApproval': True, 'listReadNativeRoundTrip': True, 'denialZeroMcpRequests': True,
                'rawTextLfCrlfAndHtmlSafe': True, 'stopDuringInitializePreventsFurtherDispatch': True,
                'followUpNoToolsWithHistory': True, 'portableHistoryNoRuntimeEndpoint': True,
                'pendingLeftForColdRestart': True, 'evidence': 'mcp-resources-evidence.json'}

    def second_run(self, page, out):
        self.require(len(self._hits()) == self.completed_hits and len(self._remote()) == self.completed_remote_hits,
                     'Cold startup made an unsolicited MCP/model request')
        saved = self.call(page, 'GET', '/api/sessions/' + self.recovery_session)
        record = saved['messages'][-1]['toolInvocations'][-1]
        self.require(not saved['running'] and record['status'] in ('cancelled', 'interrupted'), 'Cold startup restored pending MCP authority')
        self._reject(page, self.recovery_identity)
        self._open(page, self.recovery_session)
        self.require(page.locator('.tool-invocation [data-action="tool-approve"]').count() == 0, 'Restart restored MCP decision UI')
        self.require(page.locator('[data-action="tool-mode"]').get_attribute('aria-pressed') == 'false', 'Restart restored MCP draft opt-in')
        self._open(page, self.read_session)
        card = page.locator(f'.tool-invocation[data-approval-id="{self.read_approval["approvalId"]}"]')
        card.locator('details').evaluate('(el) => {el.open=true;}')
        self.require(self.CONTENT in card.locator('.tool-result-content').all_text_contents() and card.locator('img,script').count() == 0,
                     'Cold startup lost safe complete MCP text history')
        self._shot(page, out, 'cold-history-no-authority')
        self.require(len(self._remote()) == self.completed_remote_hits, 'Viewing history contacted MCP')
        return {'realPreload': True, 'noAutomaticConnection': True, 'oldDecisionRejected': True, 'noAuthorityRestored': True,
                'safeVisibleTextHistory': True, 'shutdownScope': 'Graceful window close and new cold launch, not crash/SIGKILL',
                'evidence': 'mcp-resources-evidence.json'}
