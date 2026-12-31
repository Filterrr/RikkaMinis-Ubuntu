'use strict';
const { contextBridge, ipcRenderer } = require('electron');
async function invoke(name, ...args) {
  const response = await ipcRenderer.invoke(`rikka:${name}`, ...args);
  if (response.error) throw Error(response.error);
  return response.value;
}
contextBridge.exposeInMainWorld('rikka', {
  platform: process.platform,
  version: process.argv.find(a => a.startsWith('--rikka-version='))?.slice(16),
  request: (method, path, body) => invoke('request', method, path, body),
  window: action => invoke('window', action),
  selectFiles: () => invoke('selectFiles'),
  selectDirectory: () => invoke('selectDirectory'),
  saveFile: options => invoke('saveFile', options),
  openExternal: url => invoke('openExternal', url),
});
