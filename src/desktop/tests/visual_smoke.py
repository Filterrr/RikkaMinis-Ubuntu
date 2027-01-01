from pathlib import Path
from playwright.sync_api import sync_playwright
import json
ROOT=Path(__file__).resolve().parents[3]
DESIGN=ROOT.parent/'desktop-design'
RENDERER=ROOT/'src/desktop/renderer'
OUT=ROOT/'docs/desktop/qa'
OUT.mkdir(parents=True,exist_ok=True)
with sync_playwright() as p:
    browser=p.chromium.launch(channel='chromium',headless=True,args=['--no-sandbox','--disable-dev-shm-usage','--disable-gpu','--no-zygote','--disable-crash-reporter'])
    page=browser.new_page(viewport={'width':1600,'height':1000},device_scale_factor=2)
    errors=[]
    page.on('pageerror',lambda e: errors.append(str(e)))
    page.on('console',lambda m: print('BROWSER',m.type,m.text[:350]) if m.type=='error' else None)
    for view,theme in [('chat','light'),('artifact','dark'),('settings','light')]:
        page.goto((RENDERER/'index.html').as_uri()+f'?fixture=reference&view={view}&theme={theme}')
        page.evaluate('document.fonts.ready')
        page.wait_for_timeout(200)
        print(view,page.evaluate('({app:!!window.DesktopApp,main:document.querySelector("#main-view").innerHTML.length})'))
        page.screenshot(path=str(OUT/f'actual-{view}.png'),animations='disabled')
    print('ERRORS',json.dumps(errors))
    browser.close()
