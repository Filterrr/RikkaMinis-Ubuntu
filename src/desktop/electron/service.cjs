'use strict';
const { randomBytes } = require('node:crypto');
const { spawn } = require('node:child_process');
const fs = require('node:fs');
const path = require('node:path');
const http = require('node:http');
const { createInterface } = require('node:readline');
const { prepare, readyPort, MAX_RESPONSE } = require('./policy.cjs');

function launchSpec(root, packaged, env = process.env) {
  const home = env.RIKKA_SERVICE_HOME || path.join(root, packaged ? 'service' : 'service/build/install/rikka-service');
  const bundled = path.join(root, 'runtime', 'bin', process.platform === 'win32' ? 'java.exe' : 'java');
  const java = env.RIKKA_JAVA || (fs.existsSync(bundled) ? bundled : 'java');
  return { java, args: ['-Djava.net.preferIPv4Stack=true', '-cp', path.join(home, 'lib', '*'), 'com.rikkaminis.desktop.MainKt'] };
}

// No proxy discovery, redirects, retries or upstream exception text across the bridge.
function request(port, token, method, route, body, timeout = 45000) {
  const json = prepare(method, route, body);
  return new Promise((resolve, reject) => {
    const headers = { Authorization: `Bearer ${token}`, Accept: 'application/json' };
    if (json) {
      headers['Content-Type'] = 'application/json; charset=utf-8';
      headers['Content-Length'] = Buffer.byteLength(json);
    }
    const req = http.request({ host: '127.0.0.1', port, method, path: route, headers, agent: false }, res => {
      const chunks = [];
      let size = 0;
      res.on('data', chunk => {
        size += chunk.length;
        if (size > MAX_RESPONSE) {
          reject(Error('响应超过 32 MiB'));
          req.destroy();
        } else chunks.push(chunk);
      });
      res.on('error', failed);
      res.on('end', () => {
        if (size > MAX_RESPONSE) return;
        let result;
        try { result = JSON.parse(Buffer.concat(chunks).toString('utf8')); }
        catch { return reject(Error('本地服务返回格式错误')); }
        if (res.statusCode >= 200 && res.statusCode < 300) return resolve(result);
        // Service guarantees sanitized errors. Only relay a short single-line message.
        const text = result?.error;
        const safe = typeof text === 'string' && text.length <= 180 && !text.includes(token) &&
          !/[\x00-\x1f]|bearer|api.?key\s*[:=]|sk-[\w-]+/i.test(text);
        const error=Error(safe && text ? text : `本地请求失败 (${res.statusCode})`);
        if(Number.isInteger(res.statusCode)&&res.statusCode>=400&&res.statusCode<=599)error.httpStatus=res.statusCode;
        reject(error);
      });
    });
    function failed() { reject(Error('本地服务连接中断')); }
    const timer = setTimeout(() => {
      reject(Error('本地服务请求超时'));
      req.destroy();
    }, timeout);
    req.on('close', () => clearTimeout(timer));
    req.on('error', failed);
    req.end(json);
  });
}

function launch(root, packaged, data, onExit) {
  const { java, args } = launchSpec(root, packaged);
  const token = randomBytes(32).toString('hex');
  const child = spawn(java, args, {
    windowsHide: true, stdio: ['ignore', 'pipe', 'ignore'],
    env: { ...process.env, RIKKA_DESKTOP_TOKEN: token, RIKKA_DESKTOP_DATA: data },
  });
  let stopping = false, port = null;
  function stop() {
    if (stopping || child.exitCode !== null || child.signalCode !== null) return;
    stopping = true;
    child.kill();
    const timer = setTimeout(() => child.kill('SIGKILL'), 3000);
    child.once('close', () => clearTimeout(timer));
  }
  const ready = new Promise((resolve, reject) => {
    const lines = createInterface({ input: child.stdout, crlfDelay: Infinity });
    const timer = setTimeout(() => {
      reject(Error('本地服务启动超时，请检查 Java 17 和服务安装。'));
      stop();
    }, 30000);
    lines.on('line', line => {
      if (port || stopping) return;
      port = readyPort(line);
      if (port) {
        clearTimeout(timer);
        lines.close();
        child.stdout.resume();
        resolve();
      }
    });
    child.on('error', () => {
      clearTimeout(timer);
      reject(Error('无法启动 Java。请安装 Java 17+ 或设置 RIKKA_JAVA。'));
    });
    child.once('close', () => {
      clearTimeout(timer);
      if (!port) reject(Error('服务启动失败。请检查 Java 17+ 和 RIKKA_SERVICE_HOME/lib。'));
      else if (!stopping) onExit();
      port = null;
    });
  });
  return { ready, stop, request(method, route, body) {
    if (!port || stopping) throw Error('本地服务未就绪');
    return request(port, token, method, route, body);
  } };
}
module.exports = { launch, launchSpec, request };
