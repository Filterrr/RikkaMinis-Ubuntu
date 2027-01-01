'use strict';
const fs = require('node:fs');
const path = require('node:path');
const { execFileSync } = require('node:child_process');
const root = path.join(__dirname, '..');
const out = path.join(root, 'runtime');
const bin = process.platform === 'win32' ? 'jlink.exe' : 'jlink';
const jlink = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, 'bin', bin) : bin;
if (fs.existsSync(out)) throw Error('runtime already exists; remove it before regenerating.');
// Use an installed, trusted, matching-architecture JDK; this script downloads nothing.
execFileSync(jlink, ['--add-modules', 'java.net.http,jdk.httpserver,jdk.crypto.ec,jdk.charsets,java.logging,java.naming,java.management,jdk.unsupported',
  '--no-man-pages', '--no-header-files', '--output', out], { stdio: 'inherit' });
// Ubuntu links the JDK truststore to /etc/ssl; embed a regular file for portability.
const cacerts = path.join(out, 'lib', 'security', 'cacerts');
if (fs.lstatSync(cacerts).isSymbolicLink()) {
  const certs = fs.readFileSync(cacerts);
  fs.unlinkSync(cacerts);
  fs.writeFileSync(cacerts, certs, { mode: 0o644 });
}
