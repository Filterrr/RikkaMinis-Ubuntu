#!/usr/bin/env python3
"""Real Chromium DOM/visual regression using the production renderer + isolated IPC.

Requires Playwright and a locally installed Chromium. No provider, app database,
network or user files. This is not Electron packaging or Android GUI acceptance.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path

from playwright.sync_api import sync_playwright

DESKTOP = Path(__file__).resolve().parents[1]


def need(condition, message):
    if not condition:
        raise AssertionError(message)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--browser', type=Path, help='Optional installed Chromium executable')
    args = parser.parse_args()
    out = args.output.resolve()
    out.mkdir(parents=True, exist_ok=True)
    report = {'passed': False, 'scope': 'Chromium + real renderer + isolated IPC; not Electron or Android', 'checks': []}
    output = out / 'visual-results.json'
    output.write_text(json.dumps(report, indent=2) + '\n')
    fixture = DESKTOP / 'tests/fixtures/porcelain-bridge.js'
    with sync_playwright() as runtime:
        options = {'headless': True, 'args': ['--no-sandbox', '--disable-dev-shm-usage', '--disable-gpu', '--no-zygote']}
        if args.browser:
            options['executable_path'] = str(args.browser)
        browser = runtime.chromium.launch(**options)
        page = browser.new_page(viewport={'width': 1440, 'height': 1000}, device_scale_factor=1)
        errors = []
        page.on('pageerror', lambda error: errors.append(str(error)))
        page.add_init_script(path=str(fixture))
        try:
            page.goto((DESKTOP / 'renderer/index.html').as_uri())
            page.wait_for_selector('.production .assistant-copy>p')
            page.evaluate('document.fonts.ready')
            for theme in ('light', 'dark'):
                page.evaluate('(theme)=>DesktopApp.setTheme(theme)', theme)
                page.wait_for_function('(theme)=>document.documentElement.dataset.theme===theme', arg=theme)
                values = page.evaluate('''() => {
                  const style=s=>getComputedStyle(document.querySelector(s));
                  const css=getComputedStyle(document.documentElement);
                  return {font:style('.assistant-copy').fontSize,
                    paragraph:style('.assistant-copy>p').color,ink:css.getPropertyValue('--ink').trim(),
                    heading:style('.assistant-copy h2,.assistant-copy h3,.assistant-copy h4').fontFamily,
                    composer:style('.composer').borderTopLeftRadius,
                    bubble:style('.user-message').borderRadius,
                    bubbleMax:style('.user-message').maxWidth,
                    send:style('.send-button').borderRadius,
                    input:style('.composer textarea').fontSize,
                    body:document.body.scrollWidth,viewport:innerWidth};
                }''')
                need(values['font'] == '13px' and values['input'] == '13px', str(values))
                need(values['composer'] == '20px', 'composer shape must come from shared inputRadius')
                need(values['bubble'] == '16px 16px 4px', 'bubble shape hierarchy drifted: ' + str(values))
                need(values['bubbleMax'] == '74%' and values['send'] == '50%', str(values))
                need('Sans' in values['heading'] and 'Serif' not in values['heading'], 'body headings must not be serif')
                need(values['body'] <= values['viewport'], 'standard desktop viewport overflow')
                # Compare parsed computed colors rather than #hex vs rgb() string representations.
                need(page.evaluate('''() => {const p=document.querySelector('.assistant-copy>p');
                  const expected=document.createElement('span');expected.style.color='var(--ink)';document.body.append(expected);
                  const same=getComputedStyle(p).color===getComputedStyle(expected).color;expected.remove();return same;}'''),
                  'active reading copy must use primary ink')
                need(page.locator('.project-list button button').count() == 0, 'nested project buttons')
                for button in page.locator('.project-action').all():
                    need(button.is_visible(), 'row action must stay visible')
                    need(button.evaluate('''b=>{const a=b.getBoundingClientRect(),r=b.parentElement.getBoundingClientRect();
                      return a.width>=26&&a.height>=27&&a.left>=r.left&&a.right<=r.right;}'''), 'project action overflow')
                page.screenshot(path=str(out / f'chat-{theme}.png'))
                page.locator('[data-action="delete-project"][data-target-id="two"]').click()
                page.wait_for_selector('.desktop-dialog[data-tone="danger"]')
                need('解除项目关联' in page.locator('.dialog-description').inner_text(), 'deletion boundary missing')
                need(page.locator('.desktop-dialog button[type="submit"]').inner_text() == '删除项目', 'ambiguous delete button')
                need(page.locator('.desktop-dialog').evaluate('(e)=>getComputedStyle(e).borderRadius') == '16px', 'dialog shape drift')
                page.screenshot(path=str(out / f'delete-{theme}.png'))
                page.locator('.desktop-dialog [data-dialog-cancel]').first.click()
                need(not page.evaluate("browserEvidence.calls.some(c=>c.method==='DELETE')"), 'cancel wrote to backend')
                page.locator('[data-action="edit-project"][data-target-id="two"]').click()
                page.locator('input[name="name"]').fill('长名称编辑后 · 仍是第二个项目')
                page.locator('.desktop-dialog button[type="submit"]').click()
                page.wait_for_function("DesktopApp.state.projects.some(p=>p.id==='two'&&p.name.startsWith('长名称编辑后'))")
                need(page.evaluate('DesktopApp.currentProject') == 'one', 'editing retargeted current context')
                page.evaluate("DesktopApp.setSetting('providers')")
                page.wait_for_selector('.provider-detail')
                need(page.locator('.provider-detail').evaluate('(e)=>getComputedStyle(e).borderRadius') == '16px', 'settings card shape drift')
                page.screenshot(path=str(out / f'settings-{theme}.png'))
                page.evaluate("DesktopApp.navigate('chat')")
                for width, height in ((1100, 720), (1280, 800), (1920, 1080)):
                    page.set_viewport_size({'width': width, 'height': height})
                    need(page.evaluate('document.body.scrollWidth<=innerWidth'), f'{theme} overflow at {width}')
                    need(page.locator('#message-input').is_visible(), f'{theme} composer lost at {width}')
                    need(page.locator('[data-action="delete-project"][data-target-id="two"]').is_visible(), 'actions disappeared')
                page.set_viewport_size({'width': 1100, 'height': 800})
                page.evaluate('''() => {
                  browserEvidence.state.sessions[0].title='这是一个常见长度的中文会话标题用于验证右上角按钮是否完整';
                  browserEvidence.state.projects[0].name='这是一个比较长的中文项目名称用于核对按钮边界';
                  browserEvidence.state.providers[0].models[0].name='这是一个中文超长模型名称用于验证按钮边界'.repeat(3);
                  return DesktopApp.reload();
                }''')
                edges = page.evaluate('''() => {
                  const chat=document.querySelector('.chat-pane').getBoundingClientRect();
                  const composer=document.querySelector('.composer').getBoundingClientRect();
                  const measure=(e,bounds)=>{const r=e.getBoundingClientRect();return {
                    width:r.width,height:r.height,inside:r.left>=bounds.left&&r.right<=bounds.right,
                    hit:document.elementFromPoint(r.x+r.width/2,r.y+r.height/2)?.closest('button')===e};};
                  return {header:[...document.querySelectorAll('.chat-header-actions button')].map(e=>measure(e,chat)),
                    send:measure(document.querySelector('.send-button'),composer),
                    composerOverflow:document.querySelector('.composer').scrollWidth-document.querySelector('.composer').clientWidth};
                }''')
                need(all(button['inside'] and button['hit'] for button in edges['header']), 'long label hides header action: '+str(edges))
                need(edges['send']['width'] == 36 and edges['send']['height'] == 36 and edges['send']['inside'] and edges['send']['hit'], 'send must stay round and clickable: '+str(edges))
                need(edges['composerOverflow'] <= 1, 'long model label overflow: '+str(edges))
                page.screenshot(path=str(out / f'long-labels-{theme}.png'))
                page.evaluate('''() => {
                  browserEvidence.state.sessions[0].title='让双端回到同一套视觉语言';
                  browserEvidence.state.projects[0].name='RikkaMinis 项目';
                  browserEvidence.state.providers[0].models[0].name='离线界面验收';
                  return DesktopApp.reload();
                }''')
                page.set_viewport_size({'width': 1440, 'height': 1000})
                report['checks'].append({'theme': theme, 'computed': values, 'viewports': [1100, 1280, 1440, 1920], 'longLabelEdges':edges})
            # Disable only the new production layer to prove the shape assertions detect the old UI.
            baseline = page.evaluate('''() => {const sheet=[...document.styleSheets].find(s=>s.href?.endsWith('/porcelain.css'));
              sheet.disabled=true;const before=getComputedStyle(document.querySelector('.composer')).borderTopLeftRadius;
              sheet.disabled=false;return before;}''')
            need(baseline != '20px', 'negative control did not detect pre-alignment composer')
            page.emulate_media(reduced_motion='reduce')
            page.locator('.send-button').hover()
            need(page.locator('.send-button').evaluate('(e)=>getComputedStyle(e).transitionDuration') == '0s', 'reduced motion regression')
            need(not errors, str(errors))
            need(not page.evaluate("browserEvidence.calls.some(c=>c.url.includes('/messages'))"), 'visual test sent a model message')
            report.update(passed=True, pageErrors=errors, negativeControlComposerRadius=baseline)
        finally:
            output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n')
            browser.close()
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
