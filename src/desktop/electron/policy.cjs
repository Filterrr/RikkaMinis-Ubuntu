'use strict';
const MiB = 1024 * 1024;
const MAX_REQUEST = 4 * MiB;
const MAX_RESPONSE = 32 * MiB;
const MAX_TEXT = MiB;

// Keep the set of operations in sync with docs/desktop/IMPLEMENTATION-CONTRACT.md.
const routes = [
  ['GET', /^\/(health|state|export|files?)$/],
  ['POST', /^\/(projects|sessions|providers|file|terminal|import)$/],
  ['PATCH', /^\/settings$/],
  ['GET', /^\/sessions\/[\w.-]+$/],
  ['GET', /^\/subagent-runs(?:\/[\w.-]+)?$/],
  ['POST', /^\/subagent-runs\/[\w.-]+\/stop$/],
  ['PATCH DELETE', /^\/(projects|sessions|providers)\/[\w.-]+$/],
  ['POST', /^\/sessions\/[\w.-]+\/(messages|stop|subagent-runs)$/],
  ['POST', /^\/sessions\/[\w.-]+\/subagent-tools\/preview$/],
  ['POST', /^\/providers\/[\w.-]+\/test$/],
  ['POST', /^\/sessions\/[\w.-]+\/tool-approvals\/[\w.-]+\/decision$/],
  ['POST', /^\/context\/preview$/],
  ['POST', /^\/mcp\/resources\/preview$/],
  ['GET', /^\/automation\/status$/],
  ['POST', /^\/automation\/(preview|runs|arms)$/],
  ['GET', /^\/automation\/runs\/[\w.-]+$/],
  ['POST', /^\/automation\/runs\/[\w.-]+\/stop$/],
  ['DELETE', /^\/automation\/arms\/[\w.-]+$/],
  ['GET POST', /^\/collections\/[\w-]+$/],
  ['PATCH DELETE', /^\/collections\/[\w-]+\/[\w.-]+$/],
];

function prepare(method, path, body) {
  if (typeof path !== 'string' || !path.startsWith('/api/') || path.length > 8192 ||
      /[^\x21-\x7e]|[\\#]|%(?![\da-f]{2})/i.test(path)) throw Error('请求路径无效');
  const [route, ...query] = path.slice(4).split('?');
  if (route.split('/').some(part => part === '.' || part === '..') ||
      !routes.some(([methods, pattern]) => methods.split(' ').includes(method) && pattern.test(route)) ||
      (query.length && !(method === 'GET' && /^\/files?$/.test(route)))) throw Error('不支持的请求');
  if (body == null) return undefined;
  if (method === 'GET' || method === 'DELETE' || typeof body !== 'object' || Array.isArray(body)) {
    throw Error('请求正文无效');
  }
  let json;
  try { json = JSON.stringify(body); } catch { throw Error('请求正文无效'); }
  const limit = method === 'POST' && route === '/import' ? 64 * MiB : MAX_REQUEST;
  if (Buffer.byteLength(json) > limit) throw Error(`请求超过 ${limit / MiB} MiB`);
  return json;
}

function readyPort(line) {
  const match = /^RIKKA_READY \{"port":([1-9]\d{0,4})\}$/.exec(line);
  return match && Number(match[1]) <= 65535 ? Number(match[1]) : null;
}

function external(value) {
  if (typeof value !== 'string' || value.length > 4096 || !/^https?:\/\//i.test(value) ||
      /[\s\\\x00-\x1f\x7f]/.test(value)) return null;
  try {
    const url = new URL(value);
    return url.hostname && !url.username && !url.password ? url.href : null;
  } catch { return null; }
}

function saveName(value) {
  if (typeof value !== 'string' || !value.trim() || value.length > 200 ||
      /[<>:"/\\|?*\x00-\x1f]|[. ]$/.test(value) || /^(con|prn|aux|nul|com\d|lpt\d)(\.|$)/i.test(value)) {
    return 'RikkaMinis.txt';
  }
  return value;
}

function trusted(event, win, url) {
  const frame = event?.senderFrame;
  // Same-document navigation changes only the fragment, never the IPC authority.
  // Compare everything before '#': protocol, host, path and query stay exact.
  return !!win && !win.isDestroyed() && event?.sender === win.webContents &&
    !!frame && frame === win.webContents.mainFrame &&
    typeof url === 'string' && url.length > 0 && typeof frame.url === 'string' &&
    frame.url.split('#', 1)[0] === url.split('#', 1)[0];
}

module.exports = { MAX_RESPONSE, MAX_TEXT, prepare, readyPort, external, saveName, trusted };
