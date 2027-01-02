'use strict';
const { app, BrowserWindow, dialog, ipcMain, shell } = require('electron');
const fs = require('node:fs/promises');
const path = require('node:path');
const { pathToFileURL } = require('node:url');
const { launch } = require('./service.cjs');
const { external, saveName, trusted, MAX_RESPONSE, MAX_TEXT } = require('./policy.cjs');

const root = path.join(__dirname, '..');
const page = pathToFileURL(path.join(root, 'renderer', 'index.html'));
const fixture = !app.isPackaged && process.argv.includes('--fixture=reference');
if (fixture) {
  const view = process.argv.find(a => /^--view=(chat|artifact|settings)$/.test(a));
  page.search = new URLSearchParams({ fixture: 'reference', view: view?.slice(7) || 'chat',
    theme: process.argv.includes('--theme=dark') ? 'dark' : 'light' });
}
let win, service;

async function attachment(file) {
  const info = await fs.stat(file);
  if (!info.isFile()) throw Error();
  const item = { name: path.basename(file), path: file, size: info.size };
  if (info.size > MAX_TEXT) return item;
  const handle = await fs.open(file, 'r');
  try {
    const buffer = Buffer.alloc(info.size + 1);
    const { bytesRead } = await handle.read(buffer);
    if (bytesRead === info.size && buffer.indexOf(0) >= info.size) {
      try { item.content = new TextDecoder('utf-8', { fatal: true }).decode(buffer.subarray(0, bytesRead)); }
      catch { /* Omit non-text content. */ }
    }
    return item;
  } finally { await handle.close(); }
}

const actions = {
  window(action) {
    if (action === 'minimize') win.minimize();
    else if (action === 'maximize') win.isMaximized() ? win.unmaximize() : win.maximize();
    else if (action === 'close') win.close();
    else throw Error();
  },
  request: (method, route, body) => service.request(method, route, body),
  async selectDirectory() {
    const result = await dialog.showOpenDialog(win, { properties: ['openDirectory'] });
    return result.canceled ? null : result.filePaths[0];
  },
  async selectFiles() {
    const result = await dialog.showOpenDialog(win, { properties: ['openFile', 'multiSelections'] });
    if (result.canceled) return [];
    if (result.filePaths.length > 16) {
      await dialog.showMessageBox(win, { type: 'warning', message: '每次最多选择 16 个文件。' });
      return [];
    }
    return Promise.all(result.filePaths.map(attachment));
  },
  async saveFile({ name, content }) {
    if (typeof content !== 'string' || Buffer.byteLength(content) > MAX_RESPONSE) throw Error();
    const result = await dialog.showSaveDialog(win, { defaultPath: saveName(name), properties: ['showOverwriteConfirmation'] });
    if (result.canceled) return null;
    await fs.writeFile(result.filePath, content, { encoding: 'utf8', mode: 0o600 });
    return result.filePath;
  },
  async openExternal(value) {
    const url = external(value);
    if (!url) return false;
    const choice = await dialog.showMessageBox(win, {
      message: '在默认浏览器中打开此链接？', detail: url, buttons: ['取消', '打开'],
      type: 'question', defaultId: 0, cancelId: 0,
    });
    if (choice.response !== 1) return false;
    await shell.openExternal(url);
    return true;
  },
};

function register() {
  for (const [name, action] of Object.entries(actions)) {
    ipcMain.handle(`rikka:${name}`, async (event, ...args) => {
      if (!trusted(event, win, page.href) || (fixture && name !== 'window')) return { error: '操作不可用' };
      try { return { value: await action(...args) }; }
      catch (err) { return { error: name === 'request' ? err.message : '系统操作失败',
        ...(name==='request'&&Number.isInteger(err.httpStatus)&&err.httpStatus>=400&&err.httpStatus<=599?{httpStatus:err.httpStatus}:{}) }; }
    });
  }
}

async function openWindow() {
  win = new BrowserWindow({
    width: 1600, height: 1000, minWidth: 1100, minHeight: 720,
    frame: false, show: false, backgroundColor: '#f3f1ea', title: 'RikkaMinis',
    icon: path.join(root, 'resources', 'icon.png'),
    webPreferences: {
      preload: path.join(__dirname, 'preload.cjs'), contextIsolation: true, sandbox: true,
      nodeIntegration: false, webSecurity: true, webviewTag: false, navigateOnDragDrop: false,
      additionalArguments: [`--rikka-version=${app.getVersion()}`],
    },
  });
  win.setMenu(null);
  const wc = win.webContents;
  wc.setWindowOpenHandler(() => ({ action: 'deny' }));
  wc.on('will-navigate', event => event.preventDefault());
  wc.on('will-attach-webview', event => event.preventDefault());
  wc.session.setPermissionRequestHandler((_wc, _permission, callback) => callback(false));
  wc.session.setPermissionCheckHandler(() => false);
  wc.session.on('will-download', event => event.preventDefault());
  win.once('closed', () => { win = null; });
  await win.loadURL(page.href);
  win.show();
}

function fail(message) {
  dialog.showErrorBox('RikkaMinis', message);
  app.quit();
}
app.on('before-quit', () => service?.stop());
app.on('window-all-closed', () => app.quit());
if (!app.requestSingleInstanceLock()) app.quit();
else {
  app.on('second-instance', () => {
    if (win?.isMinimized()) win.restore();
    win?.focus();
  });
  app.whenReady().then(async () => {
    if (!fixture) {
      service = launch(app.isPackaged ? process.resourcesPath : root, app.isPackaged,
        process.env.RIKKA_DESKTOP_DATA || path.join(app.getPath('userData'), 'service'),
        () => fail('本地服务已退出，请重新启动应用。'));
      try { await service.ready; } catch (error) { return fail(error.message); }
    }
    register();
    await openWindow();
  }).catch(() => fail('桌面启动失败，请检查安装文件。'));
}
