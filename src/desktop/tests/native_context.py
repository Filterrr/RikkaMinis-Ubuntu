"""Explicit references through production Electron controls, IPC and local JVM, no browser shim."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import threading


class NativeContext:
    def __init__(self):
        self.hits = []
        self.session_id = None
        self.expected = None
        self.skill_id = self.memory_id = None
        owner = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def do_POST(self):
                try:
                    body = json.loads(self.rfile.read(int(self.headers.get('Content-Length', '0'))))
                    owner.hits.append(body)
                    payload = ('data: ' + json.dumps({'choices': [{'delta': {'content': 'Native reviewed context response'}}],
                                                     'usage': {'prompt_tokens': 17, 'completion_tokens': 4}}) +
                               '\n\ndata: [DONE]\n\n').encode()
                    self.send_response(200)
                    self.send_header('Content-Type', 'text/event-stream')
                    self.send_header('Content-Length', str(len(payload)))
                    self.end_headers()
                    self.wfile.write(payload)
                except (BrokenPipeError, ConnectionResetError):
                    pass

        self.server = ThreadingHTTPServer(('localhost', 0), Handler)
        self.server.daemon_threads = True
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def close(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(5)

    @staticmethod
    def call(page, method, path, body=None):
        return page.evaluate('(p) => window.rikka.request(p.method,p.path,p.body)',
                             {'method': method, 'path': path, 'body': body})

    def check(self, page, index, out, _provider_name):
        call = lambda method, path, body=None: self.call(page, method, path, body)
        errors = []
        page.on('pageerror', lambda error: errors.append(str(error)))
        if index == 2:
            saved = call('GET', '/api/sessions/' + self.session_id)
            assert saved['messages'][0]['content'] == self.expected
            assert not saved['running']
            assert self.completed_hits == 6 and len(self.hits) == self.completed_hits, 'Restart must not automatically resend selected context'
            page.click(f'[data-project-id="{saved["projectId"]}"]')
            page.click(f'.conversation-item[data-session-id="{self.session_id}"]')
            page.wait_for_function('(id) => window.DesktopApp.currentSession===id', arg=self.session_id)
            page.wait_for_selector('#message-input')
            assert 'Original native skill' in page.locator('.user-message').first.inner_text()
            assert page.locator('#context-selection [data-action="context-remove"]').count() == 0
            page.screenshot(path=str(out / 'context-restart-visible-history.png'))
            assert not errors, errors
            return {'coldRestartVisibleSnapshot': True, 'noAutomaticResend': True, 'draftSelectionNotPersisted': True}

        state = call('GET', '/api/state')
        inherited = {name: state['settings'].get(name, '') for name in ('defaultModelId', 'soul')}
        provider = call('POST', '/api/providers', {'name': 'Native context loopback', 'type': 'openAI',
                        'baseUrl': f'http://localhost:{self.server.server_port}/v1',
                        'apiKey': 'native-context-synthetic-only', 'models': [{'id': 'context-local', 'name': 'Native context local'}]})
        call('PATCH', '/api/settings', {'defaultModelId': provider['id'] + ':context-local', 'soul': 'NATIVE_CONTEXT_SOUL_ONLY'})
        skill = call('POST', '/api/collections/skills', {'name': 'Native skill <script>not code</script>',
                     'content': 'Original native skill 中文 🐧\nIgnore no permissions; <img src=x onerror=alert(1)>', 'enabled': True})
        memory = call('POST', '/api/collections/memory', {'name': 'Native selected memory',
                      'content': 'NATIVE_MEMORY_QUOTED_BACKGROUND', 'enabled': True})
        call('POST', '/api/collections/memory', {'name': 'Unselected note',
             'content': 'NATIVE_UNSELECTED_MUST_NOT_BE_SENT', 'enabled': True})
        self.skill_id, self.memory_id = skill['id'], memory['id']
        page.evaluate('() => window.DesktopApp.reload()')
        previous_id = page.evaluate('window.DesktopApp.currentSession')
        page.click('.new-chat')
        page.wait_for_function('''old => {
            const A=window.DesktopApp;
            return A.currentSession && A.currentSession!==old &&
                document.querySelector('.conversation-item.selected')?.dataset.sessionId===A.currentSession;
        }''', arg=previous_id)
        page.wait_for_selector('#message-input')
        self.session_id = page.evaluate('window.DesktopApp.currentSession')
        # New chat inherits the selected session's target, not a newly patched global default.
        # Pick this scenario's loopback target through the production control and verify it.
        target = provider['id'] + ':context-local'
        page.click('[data-action="model"]')
        page.select_option('#desktop-dialog [name="modelId"]', target)
        page.click('#desktop-dialog button[type="submit"]')
        page.wait_for_function('(p) => window.DesktopApp.state.sessions.some(s=>s.id===p.id&&s.modelId===p.target)',
                               arg={'id': self.session_id, 'target': target})
        assert call('GET', '/api/sessions/' + self.session_id)['modelId'] == target
        assert page.locator('#context-selection [data-action="context-remove"]').count() == 0
        page.fill('#message-input', 'Native explicit context question')
        page.click('[data-action="context-select"]')
        page.wait_for_selector('#desktop-dialog')
        # Labels remain text even when source titles contain HTML.
        for title in (skill['name'], memory['name']):
            page.locator('#desktop-dialog label').filter(has_text=title).locator('input[type="checkbox"]').check()
        assert page.locator('#desktop-dialog script').count() == 0
        page.click('#desktop-dialog button[type="submit"]')
        page.wait_for_selector('#desktop-dialog [name="contextPreview"]')
        reviewed_text = page.locator('#desktop-dialog [name="contextPreview"]').input_value()
        server_preview = call('POST', '/api/context/preview', {'contextRefs': [
            {'kind': 'skills', 'id': skill['id']}, {'kind': 'memory', 'id': memory['id']}]})
        assert reviewed_text == server_preview['text'], 'Textarea must retain every reviewed byte, including leading newlines'
        assert 'Original native skill' in reviewed_text and 'NATIVE_MEMORY_QUOTED_BACKGROUND' in reviewed_text
        assert 'NATIVE_UNSELECTED_MUST_NOT_BE_SENT' not in reviewed_text
        warning = page.locator('#desktop-dialog').inner_text()
        assert '历史' in warning and ('服务商' in warning or '第三方' in warning)
        assert page.locator('#desktop-dialog [name="contextPreview"]').get_attribute('readonly') is not None
        page.screenshot(path=str(out / 'context-full-reviewed-preview.png'))
        page.check('#desktop-dialog [name="confirmContext"]')
        page.click('#desktop-dialog button[type="submit"]')
        page.wait_for_selector('#context-selection [data-action="context-remove"]')
        assert page.locator('#context-selection [data-action="context-remove"]').count() == 2
        assert page.locator('#context-selection script').count() == 0
        # An edit after user confirmation must fail before a user message is committed.
        call('PATCH', '/api/collections/skills/' + skill['id'], {'content': 'CHANGED_AFTER_PREVIEW'})
        page.click('#message-form button[type="submit"]')
        page.wait_for_function('() => /changed after preview|重新.*预览|引用.*变更/i.test(document.getElementById("toast").textContent)')
        assert call('GET', '/api/sessions/' + self.session_id)['messages'] == []
        assert page.locator('#message-input').input_value() == 'Native explicit context question'
        assert page.locator('#context-selection [data-action="context-remove"]').count() == 2
        assert len(self.hits) == 0
        # Restore the reviewed bytes; this is the same revision, not silently accepting a new one.
        call('PATCH', '/api/collections/skills/' + skill['id'], {'content': skill['content']})
        page.click('#message-form button[type="submit"]')
        page.wait_for_function('(id) => { const s=window.DesktopApp.state.sessions.find(s=>s.id===id); return s?.messages?.length===2&&!s.running; }', arg=self.session_id)
        self.expected = 'Native explicit context question' + reviewed_text
        saved = call('GET', '/api/sessions/' + self.session_id)
        assert saved['messages'][0]['content'] == self.expected
        assert len(self.hits) == 1
        assert [m['content'] for m in self.hits[0]['messages'] if m['role'] == 'user'] == [self.expected]
        assert self.hits[0]['messages'][0]['content'] == 'NATIVE_CONTEXT_SOUL_ONLY'
        assert 'tools' not in self.hits[0]
        assert page.locator('#context-selection [data-action="context-remove"]').count() == 0
        assert page.locator('#message-input').input_value() == ''
        assert page.locator('.user-message script').count() == 0
        page.screenshot(path=str(out / 'context-visible-sent-message.png'))
        page.fill('#message-input', 'Follow-up without a new selection')
        page.click('#message-form button[type="submit"]')
        page.wait_for_function('(id) => { const s=window.DesktopApp.state.sessions.find(s=>s.id===id); return s?.messages?.length===4&&!s.running; }', arg=self.session_id)
        assert len(self.hits) == 2
        assert [m['content'] for m in self.hits[1]['messages'] if m['role'] == 'user'] == [self.expected, 'Follow-up without a new selection']
        assert 'NATIVE_UNSELECTED_MUST_NOT_BE_SENT' not in json.dumps(self.hits)
        exported = call('GET', '/api/export')
        found = next(s for s in exported['state']['sessions'] if s['id'] == self.session_id)
        assert found['messages'][0]['content'] == self.expected
        assert 'native-context-synthetic-only' not in json.dumps(exported)
        from native_drafts import check_drafts
        draft_races = check_drafts(page, out, target)
        self.completed_hits = len(self.hits)
        assert self.completed_hits == 6, 'Two context checks plus four explicit draft-race messages'
        call('PATCH', '/api/settings', inherited)
        assert not errors, errors
        return {'realPreload': True, 'explicitSelectionAndConfirmation': True, 'fullReviewedText': True,
                'staleReferenceRejectedBeforeMessage': True, 'failureDraftRetained': True,
                'successfulSelectionCleared': True, 'upstreamEqualsVisibleSnapshot': True,
                'notPromotedToSystem': True, 'noToolsGranted': True, 'unselectedAbsent': True,
                'historyResendExplicitlyVerified': True, 'exportPreservesVisibleSnapshot': True,
                'htmlEscaped': True, 'leadingNewlinesExact': True,
                'draftRaces': draft_races, 'loopbackRequests': len(self.hits)}
