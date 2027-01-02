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
  assert.equal(prepare('POST', '/api/sessions/parent/subagent-runs', {agentId:'a',task:'local',requestId:'retry'}), '{"agentId":"a","task":"local","requestId":"retry"}');
  for (const route of ['/api/subagent-runs', '/api/subagent-runs/run-1']) assert.equal(prepare('GET',route), undefined);
  assert.equal(prepare('POST','/api/subagent-runs/run-1/stop',{}),'{}');
  for (const [method,route] of [['POST','/api/subagent-runs'],['DELETE','/api/subagent-runs/run'],['POST','/api/subagent-runs/run/extend'],['GET','/api/subagent-runs?parent=a'],['POST','/api/sessions/a/subagent-runs/extra']]) assert.throws(()=>prepare(method,route,{}));
});
test('subagent tool preview permits only one exact local scope route', () => {
  const body={toolMode:'read_only',workspaceTools:true,mcpRefs:[]};
  assert.equal(prepare('POST','/api/sessions/parent/subagent-tools/preview',body),JSON.stringify(body));
  for(const [method,route] of [
    ['GET','/api/sessions/parent/subagent-tools/preview'],['PATCH','/api/sessions/parent/subagent-tools/preview'],
    ['POST','/api/sessions/parent/subagent-tools/preview/extra'],['POST','/api/sessions/parent/subagent-tools/preview?execute=1'],
    ['POST','/api/subagent-tools/preview'],['POST','/api/sessions/parent/subagent-tools/execute'],
  ])assert.throws(()=>prepare(method,route,body));
});
test('context preview is the only new read-only context bridge route', () => {
  const refs = {contextRefs:[{kind:'memory',id:'note'}]};
  assert.equal(prepare('POST','/api/context/preview',refs), JSON.stringify(refs));
  for (const [method,path] of [['GET','/api/context/preview'],['PATCH','/api/context/preview'],
    ['POST','/api/context'],['POST','/api/context/preview/extra'],['POST','/api/context/preview?x=y']]) {
    assert.throws(() => prepare(method,path,refs));
  }
});
test('MCP resource preview is pure selection, not a remote execution IPC route', () => {
  const body = {serverIds:['resource-server']};
  assert.equal(prepare('POST','/api/mcp/resources/preview',body),JSON.stringify(body));
  for (const [method,path] of [
    ['GET','/api/mcp/resources/preview'], ['PATCH','/api/mcp/resources/preview'],
    ['POST','/api/mcp/resources/preview?execute=1'], ['POST','/api/mcp/resources/preview/extra'],
    ['POST','/api/mcp/resources/read'], ['POST','/api/mcp/tools/call'],
    ['POST','/api/mcp/execute'], ['POST','/api/mcp/connect'],
  ]) assert.throws(() => prepare(method,path,body));
});
test('automation bridge permits only reviewed text execution lifecycle routes', () => {
  for (const path of ['/api/automation/status','/api/automation/runs/run-1']) assert.equal(prepare('GET',path),undefined);
  for (const path of ['/api/automation/preview','/api/automation/runs','/api/automation/arms','/api/automation/runs/run-1/stop']) assert.equal(prepare('POST',path,{}),'{}');
  assert.equal(prepare('DELETE','/api/automation/arms/source-1'),undefined);
  for (const [method,path] of [
    ['POST','/api/automation/status'],['DELETE','/api/automation/runs/run-1'],
    ['PATCH','/api/automation/arms/source-1'],['GET','/api/automation/arms'],
    ['POST','/api/automation/runs/run-1/retry'],['POST','/api/automation/runs/run-1/stop/extra'],
    ['POST','/api/automation/arms?enabled=1'],['POST','/api/automation/execute'],
  ]) assert.throws(()=>prepare(method,path,method==='GET'||method==='DELETE'?undefined:{}));
});
test('once-only tool decisions have exactly one bridge route', () => {
  const decision={decision:'approve',runId:'run-1'};
  assert.equal(prepare('POST','/api/sessions/chat-1/tool-approvals/call-1/decision',decision),JSON.stringify(decision));
  for(const [method,path] of [
    ['GET','/api/sessions/chat-1/tool-approvals/call-1/decision'],
    ['POST','/api/tool-approvals/call-1/decision'],
    ['POST','/api/sessions/chat-1/tool-approvals/call-1/execute'],
    ['POST','/api/sessions/chat-1/tool-approvals/call-1/decision/extra'],
    ['POST','/api/sessions/chat-1/tool-approvals/call-1/decision?approve=1'],
    ['POST','/api/sessions/chat-1/tool-approvals'],
  ])assert.throws(()=>prepare(method,path,decision));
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
test('same-document fragments retain IPC but changed documents remain denied', () => {
  const page = 'file:///app/renderer/index.html?mode=production';
  const frame = { url: page };
  let destroyed = false;
  const win = { isDestroyed: () => destroyed, webContents: { mainFrame: frame } };
  const event = { sender: win.webContents, senderFrame: frame };
  for (const fragment of ['', '#settings', '#files', '#', '#settings#providers']) {
    frame.url = page + fragment;
    assert.ok(trusted(event, win, page), frame.url);
    assert.ok(trusted(event, win, page + '#chat'), frame.url);
  }
  for (const other of [
    'file:///app/renderer/other.html?mode=production#settings',
    'file:///app/renderer/index.html#settings',
    'file:///app/renderer/index.html?mode=fixture#settings',
    'file:///app/renderer/index.html?mode=production&extra=1#settings',
    'file://other/app/renderer/index.html?mode=production#settings',
    'https://example.com/app/renderer/index.html?mode=production#settings',
    'about:blank#settings', '', null, undefined,
  ]) {
    frame.url = other;
    assert.equal(trusted(event, win, page), false, String(other));
  }
  frame.url = page + '#settings';
  assert.equal(trusted({ sender: win.webContents, senderFrame: { ...frame } }, win, page), false);
  assert.equal(trusted({ sender: { ...win.webContents }, senderFrame: frame }, win, page), false);
  assert.equal(trusted({ sender: win.webContents }, win, page), false);
  assert.equal(trusted(undefined, win, page), false);
  assert.equal(trusted(event, null, page), false);
  assert.equal(trusted(event, win, undefined), false);
  destroyed = true;
  assert.equal(trusted(event, win, page), false);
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
    await assert.rejects(request(port, token, 'GET', '/api/export'), error=>/格式错误/.test(error.message)&&error.httpStatus===undefined);
    await assert.rejects(request(port, token, 'POST', '/api/projects', {}), error=>/本地请求失败 \(400\)/.test(error.message)&&error.httpStatus===400);
    await assert.rejects(request(port, token, 'GET', '/api/state', undefined, 30), error=>/请求超时/.test(error.message)&&error.httpStatus===undefined);
  } finally { server.closeAllConnections(); await new Promise(resolve => server.close(resolve)); }
});
