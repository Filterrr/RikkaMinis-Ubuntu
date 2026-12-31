'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const http = require('node:http');
const { prepare, readyPort, external, saveName, trusted } = require('../electron/policy.cjs');
const { launchSpec, request } = require('../electron/service.cjs');

test('accept exact contract routes and encoded file query values', () => {
  assert.equal(prepare('GET', '/api/files?projectId=a&path=a%2Fb'), undefined);
  assert.equal(prepare('POST', '/api/sessions/uuid/messages', { value: '中文' }), '{"value":"中文"}');
  assert.equal(prepare('PATCH', '/api/collections/mcp/a', {}), '{}');
});
test('reject unsupported verbs, origins, routes, normalization and oversized bodies', () => {
  for (const [method, path] of [
    ['PUT', '/api/state'], ['get', '/api/state'], ['GET', 'https://host/api/state'],
    ['GET', '//api/state'], ['GET', '/api/admin'], ['GET', '/api/sessions/..'],
    ['GET', '/api/%2e/state'], ['GET', '/api/state?x=y'], ['GET', '/api/file?path=%xy'],
    ['GET', '/api/file?path=a#b'], ['GET', '/api/file?path=a\\b'],
  ]) assert.throws(() => prepare(method, path));
  assert.throws(() => prepare('GET', '/api/state', {}));
  assert.throws(() => prepare('POST', '/api/file', {content: '李'.repeat(2_000_000)}), /4 MiB/);
});
test('backup import can restore an export larger than ordinary requests', () => {
  const backup = { data: {format:'rikka-desktop',version:1,state:{content:'x'.repeat(5 * 1024 * 1024)}} };
  assert.ok(prepare('POST','/api/import',backup).length > 4 * 1024 * 1024);
  assert.throws(()=>prepare('POST','/api/sessions/a/messages',backup), /4 MiB/);
  assert.throws(()=>prepare('POST','/api/import',{data:'x'.repeat(64 * 1024 * 1024)}), /64 MiB/);
});
test('only the canonical single-line, valid JVM readiness message is accepted', () => {
  assert.equal(readyPort('RIKKA_READY {"port":65535}'), 65535);
  for (const s of ['RIKKA_READY {"port":0}', 'RIKKA_READY {"port":65536}',
    'RIKKA_READY {"port":2} ', 'INFO RIKKA_READY {"port":2}', 'RIKKA_READY {"port":"2"}']) {
    assert.equal(readyPort(s), null);
  }
});
test('safe URLs and save suggestions', () => {
  assert.equal(external('https://example.com/'), 'https://example.com/');
  for (const value of ['file:///etc/passwd', 'javascript:foo', 'https://u:p@example.com/', 'https:\\example.com']) {
    assert.equal(external(value), null);
  }
  assert.equal(saveName('中文.json'), '中文.json');
  for (const value of ['../outside', '..', 'a\\b', 'LPT1.txt', 'a.']) assert.equal(saveName(value), 'RikkaMinis.txt');
});
test('reject other WebContents and child frames even with the same URL', () => {
  const frame = { url: 'file:///app/index.html' };
  const win = { isDestroyed: () => false, webContents: { mainFrame: frame } };
  assert.ok(trusted({ sender: win.webContents, senderFrame: frame }, win, frame.url));
  assert.ok(!trusted({ sender: win.webContents, senderFrame: { ...frame } }, win, frame.url));
  assert.ok(!trusted({ sender: { ...win.webContents }, senderFrame: frame }, win, frame.url));
});
test('launch args identify overrides and runnable class without shell expansion', () => {
  const spec = launchSpec('/test/app', true, { RIKKA_JAVA: '/custom/bin/java', RIKKA_SERVICE_HOME: '/custom/service' });
  assert.equal(spec.java, '/custom/bin/java');
  assert.deepEqual(spec.args, ['-Djava.net.preferIPv4Stack=true', '-cp', require('node:path').join('/custom/service', 'lib', '*'), 'com.rikkaminis.desktop.MainKt']);
});
test('proxy binds to loopback, authenticates, rejects non-JSON and times out', async () => {
  const token = 'test-token';
  const host = [127, 0, 0, 1].join('.');
  const server = http.createServer((req, res) => {
    if (req.headers.authorization !== `Bearer ${token}`) { res.writeHead(403); res.end(); return; }
    if (req.url === '/api/state') return; // hangs
    if (req.url === '/api/export') { res.end('wrong type'); return; }
    if (req.url === '/api/projects') { res.writeHead(400); res.end(JSON.stringify({error: `private: ${token}`})); return; }
    res.end('{"ok":true}');
  });
  await new Promise(resolve => server.listen(0, host, resolve));
  try {
    const { port } = server.address();
    assert.deepEqual(await request(port, token, 'GET', '/api/health'), { ok: true });
    await assert.rejects(request(port, token, 'GET', '/api/export'), /格式错误/);
    await assert.rejects(request(port, token, 'POST', '/api/projects', {}), /本地请求失败 \(400\)/);
    await assert.rejects(request(port, token, 'GET', '/api/state', undefined, 30), /请求超时/);
  } finally { server.closeAllConnections(); await new Promise(resolve => server.close(resolve)); }
});
