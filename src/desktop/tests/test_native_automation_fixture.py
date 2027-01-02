"""Only stdlib HTTP fixture and AST tests. Does NOT run or simulate GUI."""
import ast
import copy
import http.client
import json
from pathlib import Path
import socket
import threading
import time
import unittest

from native_automation import NativeAutomation, SYSTEM, PROMPT, INPUT, OUTPUT, step_text


class FixtureTests(unittest.TestCase):
    def setUp(self):
        self.fixture = NativeAutomation()
        self.addCleanup(self.fixture.close)

    def body(self):
        return {'model': 'native-auto-a', 'stream': True, 'stream_options': {'include_usage': True},
                'messages': [{'role': 'system', 'content': SYSTEM},
                             {'role': 'user', 'content': step_text(PROMPT, INPUT, '')}]}

    def post(self, body=None, raw=None, path='/v1/chat/completions', headers=None):
        conn = http.client.HTTPConnection(self.fixture.host, self.fixture.server.server_port, timeout=5)
        try:
            payload = raw if raw is not None else json.dumps(body if body is not None else self.body(), ensure_ascii=False).encode()
            conn.request('POST', path, payload, headers or {'Content-Type': 'application/json'})
            response = conn.getresponse()
            return response.status, response.read()
        finally:
            conn.close()

    def expect(self, **kw):
        return self.fixture.expect('unit', PROMPT, INPUT, **kw)

    def test_literal_loopback_and_close_idempotent(self):
        self.assertEqual(self.fixture.host, socket.inet_ntoa(bytes((127, 0, 0, 1))))
        self.assertEqual(self.fixture.server.server_address[0], socket.inet_ntoa(bytes((127, 0, 0, 1))))
        self.fixture.close()
        self.fixture.close()
        self.assertFalse(self.fixture.thread.is_alive())

    def test_exact_valid_sse_and_no_headers_retained(self):
        self.expect(response=OUTPUT)
        status, raw = self.post()
        self.assertEqual(status, 200)
        self.assertIn(b'data: [DONE]', raw)
        event = json.loads(raw.decode().split('\n\n')[0].removeprefix('data: '))
        self.assertEqual(event['choices'][0]['delta']['content'], OUTPUT)
        self.assertEqual(self.fixture.hits[0]['userText'], self.body()['messages'][1]['content'])
        self.assertNotIn('headers', self.fixture.hits[0])
        self.assertNotIn('system', self.fixture.hits[0])
        self.assertEqual(self.fixture.fixture_errors, [])

    def test_replay_unexpected_rejected(self):
        self.expect()
        self.assertEqual(self.post()[0], 200)
        self.assertEqual(self.post()[0], 422)
        self.assertEqual(len(self.fixture.hits), 1)

    def test_error_response_is_exactly_one_attempt(self):
        self.expect(mode='error')
        self.assertEqual(self.post()[0], 503)
        self.assertEqual(len(self.fixture.hits), 1)
        self.assertEqual(self.fixture.hits[0]['responseMode'], 'error')
        self.assertFalse(self.fixture.pending)

    def test_gate_and_close_release_threads(self):
        gate = self.expect(gated=True)
        result = []
        worker = threading.Thread(target=lambda: result.append(self.post()))
        worker.start()
        deadline = time.monotonic() + 3
        while not self.fixture.hits and time.monotonic() < deadline:
            time.sleep(.01)
        self.assertEqual(len(self.fixture.hits), 1)
        self.assertTrue(worker.is_alive())
        gate.set()
        worker.join(5)
        self.assertFalse(worker.is_alive())
        self.assertEqual(result[0][0], 200)

    def test_reject_scope_model_history_and_exact_data_mismatches(self):
        mutations = []
        for key in ('tools', 'tool_choice', 'attachments', 'reasoning', 'history', 'soul', 'context'):
            body = self.body()
            body[key] = []
            mutations.append(body)
        body = self.body(); body['model'] = 'native-auto-b'; mutations.append(body)
        body = self.body(); body['stream'] = 1; mutations.append(body)
        body = self.body(); body['stream_options']['include_usage'] = 1; mutations.append(body)
        body = self.body(); body['messages'].append({'role': 'assistant', 'content': 'history'}); mutations.append(body)
        body = self.body(); body['messages'][0]['content'] += 'SOUL'; mutations.append(body)
        body = self.body(); body['messages'][1]['content'] += 'extra'; mutations.append(body)
        body = self.body(); body['messages'][1]['content'] = step_text(PROMPT, INPUT, 'wrong previous'); mutations.append(body)
        body = self.body(); body['messages'][1]['content'] = step_text(PROMPT.replace('\r\n', '\n'), INPUT, ''); mutations.append(body)
        body = self.body(); body['messages'][1]['tool_calls'] = []; mutations.append(body)
        self.expect()
        for body in mutations:
            with self.subTest(bodyKeys=sorted(body)):
                self.assertEqual(self.post(body)[0], 422)
                self.assertEqual(self.fixture.hits, [])
                self.assertEqual(len(self.fixture.pending), 1)
        # Invalid requests do not consume the explicitly expected valid request.
        self.assertEqual(self.post()[0], 200)
        self.assertEqual(len(self.fixture.hits), 1)

    def test_wrong_path_json_size_content_type_fail_closed(self):
        self.expect()
        for kwargs in ({'path': '/v1/models'}, {'raw': b'{'}, {'raw': b'{"a":1,"a":2}'},
                       {'raw': b'{"x":NaN}'}, {'raw': b'\xff'}, {'raw': b''},
                       {'headers': {'Content-Type': 'text/plain'}}):
            with self.subTest(kwargs=kwargs):
                self.assertEqual(self.post(**kwargs)[0], 422)
        self.assertEqual(self.fixture.hits, [])
        self.assertEqual(len(self.fixture.pending), 1)

    def test_oversize_and_duplicate_content_length_rejected_without_body(self):
        for length_headers in ('Content-Length: 2097153\r\n',
                               'Content-Length: 1\r\nContent-Length: 1\r\n',
                               'Content-Length: -1\r\n',
                               'Transfer-Encoding: chunked\r\nContent-Length: 1\r\n'):
            with self.subTest(headers=length_headers):
                with socket.create_connection((self.fixture.host, self.fixture.server.server_port), timeout=3) as conn:
                    request = ('POST /v1/chat/completions HTTP/1.1\r\nHost: 127.0.0.1\r\n'
                               'Content-Type: application/json\r\n' + length_headers + '\r\n')
                    conn.sendall(request.encode())
                    self.assertIn(b'422', conn.recv(4096).split(b'\r\n')[0])
        self.assertEqual(self.fixture.hits, [])

    def test_immediate_previous_and_models_order(self):
        self.expect(response=OUTPUT)
        self.fixture.expect('step2', 'SECOND', INPUT, OUTPUT, model='native-auto-b')
        self.assertEqual(self.post()[0], 200)
        second = self.body()
        second['model'] = 'native-auto-b'
        second['messages'][1]['content'] = step_text('SECOND', INPUT, OUTPUT)
        self.assertEqual(self.post(second)[0], 200)
        self.assertEqual([r['ordinal'] for r in self.fixture.hits], [1, 2])
        self.assertEqual(self.fixture.hits[1]['previous'], OUTPUT)


class SourceTests(unittest.TestCase):
    def test_ast_and_interface_without_gui(self):
        root = Path(__file__).resolve().parent
        for name in ('native_automation.py', 'test_native_automation_fixture.py'):
            tree = ast.parse((root / name).read_text(encoding='utf-8'), filename=name)
            compile(tree, name, 'exec')
        tree = ast.parse((root / 'native_automation.py').read_text(encoding='utf-8'))
        cls = next(n for n in tree.body if isinstance(n, ast.ClassDef) and n.name == 'NativeAutomation')
        check = next(n for n in cls.body if isinstance(n, ast.FunctionDef) and n.name == 'check')
        self.assertEqual([a.arg for a in check.args.args], ['self', 'page', 'index', 'out', 'provider_name'])
        self.assertIn('close', [n.name for n in cls.body if isinstance(n, ast.FunctionDef)])
        forbidden = ('subprocess', 'playwright', 'requests', 'urllib', 'os')
        imports = [n for n in ast.walk(tree) if isinstance(n, (ast.Import, ast.ImportFrom))]
        for node in imports:
            names = [a.name for a in node.names] if isinstance(node, ast.Import) else [node.module]
            self.assertTrue(all(n.split('.')[0] not in forbidden for n in names))
        text = (root / 'native_automation.py').read_text(encoding='utf-8')
        for forbidden_text in ('add_init_script', 'page.route(', 'window.rikka =', 'window.DesktopApp =', 'setSystemTime'):
            self.assertNotIn(forbidden_text, text)
        self.assertIn('data-raw-field', text)


if __name__ == '__main__':
    unittest.main(verbosity=2)
