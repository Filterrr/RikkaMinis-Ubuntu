'use strict';
const { existsSync, readdirSync } = require('node:fs');
const { resolve } = require('node:path');
const root = resolve(__dirname, '..');
const lib = resolve(root, 'service/build/install/rikka-service/lib');
if (!existsSync(lib) || !readdirSync(lib).some(name => name.startsWith('service') && name.endsWith('.jar'))) {
  console.error('JVM service missing. Run :service:installDist first (see resources/BUILD.md).');
  process.exit(1);
}
for (const file of ['renderer/index.html', 'resources/icon.png', 'resources/icon.ico', 'resources/icon.icns']) {
  if (!existsSync(resolve(root, file))) throw Error(`Missing package input: ${file}`);
}
