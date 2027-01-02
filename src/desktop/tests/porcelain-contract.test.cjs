/* Shared visual contract; no screenshot or Android runtime claims here. */
'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const {spawnSync} = require('node:child_process');
const root = path.resolve(__dirname, '../../..');
const renderer = path.join(root, 'src/desktop/renderer');
const read = file => fs.readFileSync(path.join(renderer, file), 'utf8');
const css = read('porcelain.css');
const index = read('index.html');
const tokens = read('tokens.css');
const kotlin = fs.readFileSync(path.join(root, 'src/shared/core/src/main/kotlin/com/openminis/core/design/PorcelainTokens.kt'), 'utf8');
const android = fs.readFileSync(path.join(root, 'src/android/app/src/main/java/com/openminis/app/ui/theme/PorcelainPalette.kt'), 'utf8');
let checked = 0;
function test(name, run) { run(); checked++; console.log('PASS '+name); }

test('production alignment layer loads last and every selector remains scoped', () => {
  assert(index.indexOf('porcelain.css') > index.indexOf('settings.css'));
  const withoutComments = css.replace(/\/\*[\s\S]*?\*\//g, '');
  for (const rule of withoutComments.matchAll(/([^{}]+)\{/g)) {
    const selector = rule[1].trim();
    if (selector.startsWith('@')) continue;
    for (const item of selector.split(',')) assert(item.trim().startsWith('.production'), item);
  }
  assert(!/display\s*:\s*none|visibility\s*:\s*hidden|max-height\s*:/.test(css), 'alignment must not hide review content');
});
test('shared Kotlin is the generated CSS source, including shape tokens', () => {
  const result = spawnSync(process.env.PYTHON || 'python3', [path.join(root, 'scripts/generate_desktop_tokens.py'), '--check'], {encoding:'utf8'});
  assert.equal(result.status, 0, result.stderr || result.stdout);
  for (const [name, value] of [['card-radius',16],['stack-radius',14],['input-radius',20],['user-radius',16],['user-tail-radius',4],['icon-radius',9]]) {
    assert(tokens.includes(`--${name}:${value}px;`));
    assert(css.includes(`var(--${name})`));
  }
});
test('Android and desktop share destructive container foreground pairs', () => {
  for (const name of ['error','errorContainer','onErrorContainer','nightError','nightErrorContainer','nightOnErrorContainer']) {
    assert(kotlin.includes(`const val ${name}: Long =`), name);
    assert(android.includes(`val ${name} = Color(PorcelainTokens.${name})`), name);
  }
  for (const name of ['error-container', 'on-error-container', 'secondary-text', 'bubble-border', 'input-border', 'on-action']) {
    assert.equal((tokens.match(new RegExp(`--${name}:`, 'g')) || []).length, 2, name);
    assert(css.includes(`var(--${name})`), name);
  }
});
test('reading hierarchy and accessible hint colors do not reuse reference decoration', () => {
  assert(css.includes('.production .assistant-copy{font-size:13px;line-height:1.75;color:var(--ink)}'));
  assert(css.includes('.production .assistant-copy h4{font-family:var(--sans);font-weight:600}'));
  assert(css.includes('color:var(--secondary-text);opacity:1'));
  assert(css.includes('prefers-reduced-motion:reduce'));
  assert(css.includes('max-width:74%'));
});
test('destructive confirmation is explicit and still goes through the form', () => {
  const source = read('app.js');
  assert(source.includes("tone:'danger',submitLabel:'删除项目'"));
  assert(source.includes('data-tone="${tone===\'danger\'?\'danger\':\'default\'}"'));
  assert(css.includes('.desktop-dialog[data-tone="danger"]'));
});
console.log(`porcelain design contract: ${checked}/${checked} passed`);
