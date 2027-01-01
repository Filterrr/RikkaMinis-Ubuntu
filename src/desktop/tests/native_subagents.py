"""Loopback-only explicit text-subagent acceptance via real native preload and production UI."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import threading


class NativeSubagents:
    def __init__(self):
        self.hits = []
        self.holds = [threading.Event(), threading.Event()]
        self.parent = self.agent = self.stopped = self.timed_out = None
        owner = self
        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass
            def do_POST(self):
                try:
                    data = json.loads(self.rfile.read(int(self.headers.get('Content-Length', '0'))))
                    messages = data.get('messages', [])
                    users = [m.get('content', '') for m in messages if m.get('role') == 'user']
                    task = users[-1] if users else ''
                    owner.hits.append({'task': task, 'model': data.get('model'), 'effort': data.get('reasoning_effort'),
                                       'messages': messages, 'hasTools': 'tools' in data})
                    self.send_response(200)
                    self.send_header('Content-Type', 'text/event-stream')
                    text = 'Native isolated child text / ' + task
                    event = {'choices': [{'delta': {'content': text}}], 'usage': {'prompt_tokens': 13, 'completion_tokens': 5}}
                    payload = ('data: ' + json.dumps(event) + '\n\n').encode()
                    hold = 0 if task == 'native-child-stop' else 1 if task == 'native-child-timeout' else None
                    if hold is None:
                        payload += b'data: [DONE]\n\n'
                        self.send_header('Content-Length', str(len(payload)))
                    self.end_headers()
                    self.wfile.write(payload)
                    self.wfile.flush()
                    if hold is not None:
                        owner.holds[hold].wait(25)
                except (BrokenPipeError, ConnectionResetError):
                    pass
        self.server = ThreadingHTTPServer(('localhost', 0), Handler)
        self.server.daemon_threads = True
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def close(self):
        for hold in self.holds:
            hold.set()
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(5)

    @staticmethod
    def call(page, method, path, body=None):
        return page.evaluate('(p) => window.rikka.request(p.method,p.path,p.body)', {'method': method, 'path': path, 'body': body})

    def check(self, page, index, out, provider_name):
        call = lambda method, path, body=None: self.call(page, method, path, body)
        errors = []
        page.on('pageerror', lambda err: errors.append(str(err)))
        state = call('GET', '/api/state')
        if index == 2:
            for rid, wanted in [(self.stopped, 'stopped'), (self.timed_out, 'timed_out')]:
                run = call('GET', '/api/subagent-runs/' + rid)
                assert run['status'] == wanted and run['remainingMillis'] == 0
                child = call('GET', '/api/sessions/' + run['childSessionId'])
                assert child['kind'] == 'subagent' and child['parentSessionId'] == self.parent
                assert child['messages'][-1]['content'] and not child['running']
            parent = call('GET', '/api/sessions/' + self.parent)
            assert parent['messages'] == []
            page.click(f'[data-project-id="{parent["projectId"]}"]')
            page.click(f'.conversation-item[data-session-id="{self.parent}"]')
            page.wait_for_function('(id) => window.DesktopApp.currentSession===id', arg=self.parent)
            page.wait_for_selector('#subagent-runs [data-action="open-subagent"]')
            page.screenshot(path=str(out/'subagent-restart-history.png'))
            assert not errors, errors
            return {'coldRestartTerminalHistory': True, 'parentUnchanged': True, 'realPreload': True}
        # Keep this scenario composable with --groups: never replace another
        # acceptance fixture's models, endpoint, or persisted default target.
        inherited_settings = {name: state['settings'].get(name, '') for name in ('defaultModelId', 'soul')}
        provider = call('POST', '/api/providers', {'name': 'Native child isolated provider', 'type': 'openAI',
             'baseUrl': f'http://localhost:{self.server.server_port}/v1', 'apiKey': 'native-child-synthetic-only',
             'models': [{'id': 'gpt-5-native-child', 'name': 'Native child local', 'outputModalities': ['text']}]})
        pid = provider['id']
        target = pid + ':gpt-5-native-child'
        group = call('POST', '/api/collections/groups', {'name': 'Native child group', 'memberModelIds': [target], 'defaultThinkingLevel': 'LOW'})
        call('PATCH', '/api/settings', {'defaultModelId': target, 'soul': 'GLOBAL_SOUL_MUST_NOT_REACH_CHILD'})
        page.evaluate('() => window.DesktopApp.reload()')
        page.click('.settings-nav-button[data-setting="agents"]')
        page.click('[data-saction="collection-add"][data-collection="agents"]')
        page.fill('#desktop-dialog [name="name"]', 'Native text analyst')
        page.fill('#desktop-dialog [name="description"]', 'Explicit isolated text-only task')
        page.select_option('#desktop-dialog [name="modelId"]', 'group:' + group['id'])
        page.fill('#desktop-dialog [name="maxMinutes"]', '1')
        page.select_option('#desktop-dialog [name="thinkingLevel"]', 'MEDIUM')
        page.fill('#desktop-dialog [name="systemPrompt"]', 'ROLE_NATIVE_ONLY')
        page.click('#desktop-dialog button[type="submit"]')
        page.wait_for_function('() => window.DesktopApp.state.collections.agents.some(a=>a.name==="Native text analyst")')
        self.agent = next(a['id'] for a in call('GET', '/api/state')['collections']['agents'] if a['name'] == 'Native text analyst')
        page.screenshot(path=str(out/'subagent-role-settings.png'))
        previous_id = page.evaluate('window.DesktopApp.currentSession')
        page.click('.new-chat')
        page.wait_for_function('''old => {
            const A=window.DesktopApp;
            return A.currentSession && A.currentSession!==old &&
                document.querySelector('.conversation-item.selected')?.dataset.sessionId===A.currentSession;
        }''', arg=previous_id)
        page.wait_for_selector('#message-input')
        self.parent = page.evaluate('window.DesktopApp.currentSession')
        assert call('GET', '/api/sessions/' + self.parent)['messages'] == []
        page.click('.workspace-tab[data-workspace="tasks"]')
        def launch(task, seconds):
            page.click(f'[data-action="start-subagent"][data-agent-id="{self.agent}"]')
            assert '不自动发送父会话历史' in page.locator('#desktop-dialog .dialog-description').inner_text()
            page.fill('#desktop-dialog [name="task"]', task)
            page.fill('#desktop-dialog [name="timeoutSeconds"]', str(seconds))
            # Catch cross-field focus errors before submitting any unintended task.
            assert page.locator('#desktop-dialog [name="task"]').input_value() == task
            assert page.locator('#desktop-dialog [name="timeoutSeconds"]').input_value() == str(seconds)
            page.click('#desktop-dialog button[type="submit"]')
            try:
                page.wait_for_function('(task) => window.DesktopApp.state.agentRuns.some(r=>r.task===task)', arg=task)
            except Exception as error:
                # Only authored synthetic test input and sanitized UI status; no provider keys/state dump.
                page.screenshot(path=str(out / ('subagent-launch-failed-' + task + '.png')))
                detail = page.evaluate('''() => ({session:window.DesktopApp.currentSession,
                    screen:window.DesktopApp.screen,dialog:!!document.querySelector('#desktop-dialog'),
                    toast:document.querySelector('#toast')?.textContent})''')
                raise AssertionError('Subagent launch did not appear: ' + json.dumps(detail)) from error
            run = next(r for r in call('GET', '/api/subagent-runs') if r['task'] == task)
            assert run['timeoutSeconds'] == seconds, 'Persisted budget differs from the reviewed form'
            return run
        def finished(run, status):
            page.wait_for_function('(p) => window.DesktopApp.state.agentRuns.some(r=>r.id===p.id&&r.status===p.status)', arg={'id': run['id'], 'status': status}, timeout=20000)
            return call('GET', '/api/subagent-runs/' + run['id'])
        first = launch('native-child-complete', 30)
        finished(first, 'complete')
        assert call('GET', '/api/sessions/' + self.parent)['messages'] == []
        hit = next(h for h in self.hits if h['task'] == 'native-child-complete')
        assert hit['effort'] == 'medium' and not hit['hasTools']
        assert [m['content'] for m in hit['messages']] == ['ROLE_NATIVE_ONLY', 'native-child-complete']
        page.click(f'#subagent-runs [data-action="open-subagent"][data-run-id="{first["id"]}"]')
        page.wait_for_selector('#subagent-summary')
        assert page.locator('#message-input').count() == 0 and page.locator('[data-action="more"]').count() == 0
        assert 'Native isolated child text' in page.locator('.assistant-copy').inner_text()
        assert 'Native child local' in page.locator('.assistant-copy').inner_text()
        page.screenshot(path=str(out/'subagent-child-complete.png'))
        page.click('#subagent-summary [data-action="return-parent"]')
        page.wait_for_selector('#message-input')
        stopped = launch('native-child-stop', 30)
        self.stopped = stopped['id']
        page.click(f'#subagent-runs [data-action="open-subagent"][data-run-id="{stopped["id"]}"]')
        page.wait_for_function('() => document.querySelector(".assistant-copy")?.textContent.includes("Native isolated child text")')
        page.click('#subagent-summary [data-action="stop-subagent"]')
        finished(stopped, 'stopped')
        assert call('GET', '/api/sessions/' + stopped['childSessionId'])['messages'][-1]['content']
        self.holds[0].set()
        page.screenshot(path=str(out/'subagent-child-stopped.png'))
        page.click('#subagent-summary [data-action="return-parent"]')
        page.wait_for_selector('#message-input')
        timed = launch('native-child-timeout', 3)
        self.timed_out = timed['id']
        # Settings polling must not replace the provider key input even as the child finishes.
        page.click('.sidebar-settings')
        page.click('.settings-nav-button[data-setting="providers"]')
        page.fill('#settings-provider-key', 'unsaved-synthetic-edit')
        page.evaluate('() => {window.__nativeKeyInput=document.querySelector("#settings-provider-key");}')
        finished(timed, 'timed_out')
        assert page.locator('#settings-provider-key').input_value() == 'unsaved-synthetic-edit'
        assert page.evaluate('window.__nativeKeyInput===document.querySelector("#settings-provider-key")')
        page.fill('#settings-provider-key', '')
        self.holds[1].set()
        page.evaluate('() => window.DesktopApp.navigate("chat")')
        page.wait_for_function('() => document.querySelector("#subagent-runs")?.textContent.includes("已超时")')
        page.screenshot(path=str(out/'subagent-parent-task-history.png'))
        state = call('GET', '/api/state')
        assert len([h for h in self.hits if h['task'].startswith('native-child-')]) == 3
        runs = [r for r in state['agentRuns'] if r['parentSessionId'] == self.parent]
        assert len(runs) == 3 and {r['status'] for r in runs} == {'complete', 'stopped', 'timed_out'}
        assert all('requestId' not in r and 'requestHash' not in r for r in runs)
        assert all(u.get('agentRunId') in {r['id'] for r in runs} for u in state['usage'] if u['sessionId'] in {r['childSessionId'] for r in runs})
        assert call('GET', '/api/sessions/' + self.parent)['messages'] == []
        call('PATCH', '/api/settings', inherited_settings)
        page.evaluate('() => window.DesktopApp.reload()')
        assert not errors, errors
        return {'realPreload': True, 'roleEditorUI': True, 'explicitTaskUI': True, 'textOnlyNoTools': True,
                'noParentOrSoulInheritance': True, 'groupAndRoleThinking': True, 'idleParentPolls': True,
                'readonlyChild': True, 'nativeChildStop': True, 'nativeBudgetTimeout': True,
                'settingsUnsavedKeyPreserved': True, 'parentUnchanged': True, 'localRequests': 3}
