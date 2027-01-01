"""Local-only model-group scenario for native_smoke; real preload, never a fake bridge."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import threading


class NativeGroups:
    def __init__(self):
        self.hits = []
        self.requests = []
        self.cancel_release = threading.Event()
        self.cancel_session = None
        owner = self
        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass
            def do_POST(self):
                data = json.loads(self.rfile.read(int(self.headers.get('Content-Length', '0'))))
                model = data.get('model')
                users = [m.get('content', '') for m in data.get('messages', []) if m.get('role') == 'user']
                prompt = users[-1] if users else ''
                owner.hits.append((model, prompt))
                owner.requests.append({'model': model, 'prompt': prompt, 'effort': data.get('reasoning_effort')})
                if model == 'alpha' and 'fallback-smoke' in prompt:
                    body = b'{"error":{"message":"synthetic-failure-not-forwarded"}}'
                    self.send_response(503)
                    self.send_header('Content-Length', str(len(body)))
                    self.end_headers()
                    self.wfile.write(body)
                    return
                text = f'Local {model.upper()} response / native group acceptance'
                event = {'choices': [{'delta': {'content': text}}], 'usage': {'prompt_tokens': 7, 'completion_tokens': 3}}
                if 'cancel-after-text' in prompt:
                    self.send_response(200)
                    self.send_header('Content-Type', 'text/event-stream')
                    self.end_headers()
                    self.wfile.write(('data: ' + json.dumps(event) + '\n\n').encode())
                    self.wfile.flush()
                    owner.cancel_release.wait(20)
                    return
                payload = ('data: ' + json.dumps(event) + '\n\ndata: [DONE]\n\n').encode()
                if 'error-after-text' in prompt:
                    payload = ('data: ' + json.dumps(event) + '\n\ndata: invalid-json\n\n').encode()
                self.send_response(200)
                self.send_header('Content-Type', 'text/event-stream')
                self.send_header('Content-Length', str(len(payload)))
                self.end_headers()
                self.wfile.write(payload)
        self.server = ThreadingHTTPServer(('localhost', 0), Handler)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.group_id = None

    def close(self):
        self.cancel_release.set()
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(5)

    @staticmethod
    def call(page, method, path, body=None):
        return page.evaluate('(p) => window.rikka.request(p.method,p.path,p.body)', {'method': method, 'path': path, 'body': body})

    def check(self, page, index, out, provider_name):
        state = self.call(page, 'GET', '/api/state')
        provider = next(p for p in state['providers'] if p['name'] == provider_name)
        pid = provider['id']
        refs = [pid + ':alpha', pid + ':beta']
        if index == 1:
            self.call(page, 'PATCH', '/api/providers/' + pid, {'baseUrl': f'http://localhost:{self.server.server_port}/v1',
                'models': [{'id': mid, 'name': label, 'outputModalities': ['text']} for mid, label in [('alpha', 'Alpha local'), ('beta', 'Beta local'), ('gpt-5-native-thinking', 'Thinking local')]]})
            page.evaluate('() => window.DesktopApp.reload()')
            page.locator('.settings-nav-button[data-setting="groups"]').click()
            page.click('[data-saction="collection-add"][data-collection="groups"]')
            page.fill('#desktop-dialog [name="name"]', 'Native group routing')
            page.fill('#desktop-dialog [name="memberModelIds"]', '\n'.join(refs))
            assert page.locator('#desktop-dialog [name="modelReferenceCatalog"]').get_attribute('readonly') is not None
            page.select_option('#desktop-dialog [name="strategy"]', 'loadBalance')
            page.select_option('#desktop-dialog [name="defaultThinkingLevel"]', 'LOW')
            page.fill('#desktop-dialog [name="memberCosts"]', json.dumps({refs[0]: 1, refs[1]: 2}))
            page.click('#desktop-dialog button[type="submit"]')
            page.wait_for_function('() => window.DesktopApp.state.collections.groups.some(g=>g.name==="Native group routing")')
            groups = self.call(page, 'GET', '/api/collections/groups')
            self.group_id = next(g['id'] for g in groups if g['name'] == 'Native group routing')
            page.screenshot(path=str(out/'group-settings.png'))
            page.locator('.settings-nav-button[data-setting="general"]').click()
            page.click('[data-saction="general-edit"]')
            page.select_option('#desktop-dialog [name="defaultModelId"]', 'group:' + self.group_id)
            page.click('#desktop-dialog button[type="submit"]')
            page.wait_for_function('(target) => window.DesktopApp.state.settings.defaultModelId===target', arg='group:' + self.group_id)
        else:
            group = next(g for g in state['collections']['groups'] if g['id'] == self.group_id)
            assert group['memberModelIds'] == refs and group['strategy'] == 'loadBalance'
            assert group['defaultThinkingLevel'] == 'LOW'
            assert state['settings']['defaultModelId'] == 'group:' + self.group_id
            stopped = self.call(page, 'GET', '/api/sessions/' + self.cancel_session)
            assert not stopped['running'] and stopped['messages'][-1]['status'] == 'stopped'
            assert len(stopped['messages'][-1]['attempts']) == 1
            # Combined scenarios may leave another project selected after restart.
            # Scope the sidebar to this retained conversation before selecting it.
            page.click(f'[data-project-id="{stopped["projectId"]}"]')
            page.click(f'.conversation-item[data-session-id="{self.cancel_session}"]')
            page.wait_for_function('(sid) => window.DesktopApp.currentSession === sid', arg=self.cancel_session)
        previous_id = page.evaluate('window.DesktopApp.currentSession')
        page.click('.new-chat')
        page.wait_for_function('''old => {
            const A=window.DesktopApp;
            return A.currentSession && A.currentSession!==old &&
                document.querySelector('.conversation-item.selected')?.dataset.sessionId===A.currentSession;
        }''', arg=previous_id)
        page.wait_for_selector('#message-input')
        sid = page.evaluate('window.DesktopApp.currentSession')
        target = 'group:' + self.group_id
        assert self.call(page, 'GET', '/api/sessions/' + sid)['modelId'] == target
        errors = []
        page.on('pageerror', lambda error: errors.append(str(error)))
        def send(text, status='complete'):
            before = len(self.call(page, 'GET', '/api/sessions/' + sid)['messages'])
            page.fill('#message-input', text)
            page.press('#message-input', 'Enter')
            try:
                page.wait_for_function('(p) => {const s=window.DesktopApp.state.sessions.find(s=>s.id===p.sid);return s&&!s.running&&s.messages.length>p.before&&s.messages.at(-1).status===p.status}', arg={'sid': sid, 'before': before, 'status': status}, timeout=20000)
            except Exception as error:
                page.screenshot(path=str(out / f'group-send-failed-{index}.png'))
                actual = self.call(page, 'GET', '/api/sessions/' + sid)
                detail = page.evaluate('''() => ({current:window.DesktopApp.currentSession,
                    toast:document.querySelector('#toast')?.textContent,input:document.querySelector('#message-input')?.value})''')
                detail.update({'expectedSession': sid, 'before': before, 'actualCount': len(actual['messages']),
                               'running': actual['running'], 'statuses': [m.get('status') for m in actual['messages']]})
                raise AssertionError('Group send incomplete: ' + json.dumps(detail)) from error
            return self.call(page, 'GET', '/api/sessions/' + sid)
        assert '轻量思考' in page.locator('.think-picker').inner_text()
        first = send('native-round-one')
        assert first['messages'][-1]['modelId'] == refs[0], first['messages'][-1]
        second = send('native-round-two')
        assert second['messages'][-1]['modelId'] == refs[1]
        assert len(second['messages'][-1]['attempts']) == 1
        assert second['modelId'] == target
        assert 'Beta local' in page.locator('.assistant-message').last.inner_text()
        page.screenshot(path=str(out/f'cold-{index}-group-round-robin.png'))
        if index == 1:
            global_thinking = self.call(page, 'GET', '/api/state')['settings']['thinkingLevel']
            page.click('.think-picker')
            assert page.locator('#desktop-dialog [name="thinkingLevel"]').input_value() == 'LOW'
            page.select_option('#desktop-dialog [name="thinkingLevel"]', 'MEDIUM')
            page.click('#desktop-dialog button[type="submit"]')
            page.wait_for_function('(id) => window.DesktopApp.state.collections.groups.find(g=>g.id===id)?.defaultThinkingLevel==="MEDIUM"', arg=self.group_id)
            assert self.call(page, 'GET', '/api/state')['settings']['thinkingLevel'] == global_thinking
            self.call(page, 'PATCH', '/api/collections/groups/' + self.group_id, {'memberModelIds': [pid + ':gpt-5-native-thinking'], 'memberCosts': {}})
            page.evaluate('() => window.DesktopApp.reload()')
            send('native-group-thinking')
            assert next(r for r in reversed(self.requests) if r['prompt'] == 'native-group-thinking')['effort'] == 'medium'
            self.call(page, 'PATCH', '/api/collections/groups/' + self.group_id, {'memberModelIds': refs, 'memberCosts': {refs[0]: 1, refs[1]: 2}, 'defaultThinkingLevel': 'LOW'})
            self.call(page, 'PATCH', '/api/collections/groups/' + self.group_id, {'strategy': 'fallback'})
            before_fallback = len(self.call(page, 'GET', '/api/sessions/' + sid)['messages'])
            page.evaluate('() => window.DesktopApp.reload()')
            result = send('fallback-smoke')
            last = result['messages'][-1]
            assert [a['modelId'] for a in last['attempts']] == refs
            assert [a['status'] for a in last['attempts']] == ['error', 'complete']
            assert last['attempts'][0]['httpStatus'] == 503 and last['modelId'] == refs[1]
            assert len(result['messages']) == before_fallback + 2 and result['modelId'] == target
            assert '503' in page.locator('.assistant-message').last.inner_text()
            page.screenshot(path=str(out/'group-fallback.png'))
            hits = len(self.hits)
            result = send('error-after-text', status='error')
            assert len(self.hits) == hits + 1 and result['messages'][-1]['content']
            assert len(result['messages'][-1]['attempts']) == 1 and result['messages'][-1]['modelId'] == refs[0]
            self.cancel_session = sid
            before = len(result['messages'])
            hits = len(self.hits)
            page.fill('#message-input', 'cancel-after-text')
            page.press('#message-input', 'Enter')
            page.wait_for_function('(p) => {const s=window.DesktopApp.state.sessions.find(s=>s.id===p.sid);return s?.running&&s.messages.length>p.before&&s.messages.at(-1).content.length>0}', arg={'sid': sid, 'before': before}, timeout=20000)
            page.click('.send-button.stop-button')
            page.wait_for_function('(sid) => {const s=window.DesktopApp.state.sessions.find(s=>s.id===sid);return s&&!s.running&&s.messages.at(-1).status==="stopped"}', arg=sid, timeout=20000)
            self.cancel_release.set()
            result = self.call(page, 'GET', '/api/sessions/' + sid)
            assert len(self.hits) == hits + 1 and len(result['messages'][-1]['attempts']) == 1
            assert result['messages'][-1]['content'] and result['messages'][-1]['attempts'][0]['status'] == 'stopped'
            page.screenshot(path=str(out/'group-cancel.png'))
            self.call(page, 'PATCH', '/api/collections/groups/' + self.group_id, {'strategy': 'loadBalance'})
            before = len(result['messages'])
            hits = len(self.hits)
            self.call(page, 'PATCH', '/api/sessions/' + sid, {'modelId': 'group:missing-native-test'})
            page.evaluate('() => window.DesktopApp.reload()')
            page.fill('#message-input', 'must-not-send')
            page.press('#message-input', 'Enter')
            page.wait_for_function('() => document.querySelector("#toast").textContent.includes("不会自动")')
            assert len(self.call(page, 'GET', '/api/sessions/' + sid)['messages']) == before
            assert len(self.hits) == hits
            self.call(page, 'PATCH', '/api/sessions/' + sid, {'modelId': target})
            page.evaluate('() => window.DesktopApp.reload()')
            # An actual settings import must surface normalization warnings, not
            # merely pass a mocked response through a unit-test renderer.
            imported_backup = {'format': 'rikka-desktop', 'version': 1, 'state': {
                'providers': [{'id': 'old-native-import', 'name': 'Alias import local', 'type': 'openAI',
                    'baseUrl': f'http://localhost:{self.server.server_port}/v1', 'models': [{'id': 'alpha'}]}],
                'collections': {'groups': [{'id': 'old-native-alias', 'name': 'Native alias roundtrip',
                    'memberModelIds': ['alpha', 'old-native-import:alpha'],
                    'memberCosts': {'alpha': 9, 'old-native-import:alpha': 1}}]}}}
            page.click('.sidebar-settings')
            page.locator('.settings-nav-button[data-setting="backup"]').click()
            page.click('[data-saction="backup-import"]')
            page.fill('#desktop-dialog [name="json"]', json.dumps(imported_backup))
            page.click('#desktop-dialog button[type="submit"]')
            page.wait_for_function('() => document.querySelector("#desktop-dialog h2")?.textContent==="确认操作"')
            page.click('#desktop-dialog button[type="submit"]')
            page.wait_for_function('() => document.querySelector("#toast").textContent.includes("首个成员的成本")')
            imported_state = self.call(page, 'GET', '/api/state')
            imported_group = next(g for g in imported_state['collections']['groups'] if g['name'] == 'Native alias roundtrip')
            imported_provider = next(p for p in imported_state['providers'] if p['name'] == 'Alias import local')
            canonical = imported_provider['id'] + ':alpha'
            assert imported_group['memberModelIds'] == [canonical] and imported_group['memberCosts'] == {canonical: 9}
            page.screenshot(path=str(out/'group-import-alias-warning.png'))
        assert not errors, errors
        return {'realPreload': True, 'groupSettingsUI': index == 1, 'roundRobin': ['alpha', 'beta'],
            'fallback503': index == 1, 'unknownTargetBlocked': index == 1, 'restartCursorReset': index == 2,
            'groupThinkingWire': index == 1, 'groupThinkingRetained': True, 'aliasImportWarningUI': index == 1,
            'textErrorNoFallback': index == 1, 'stopNoFallback': index == 1, 'stoppedStatePersisted': index == 2,
            'requestedTargetPreserved': True, 'actualModelVisible': True, 'localRequests': len(self.hits)}
