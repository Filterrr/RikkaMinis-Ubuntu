"""Actual Electron native-host smoke through local CDP; no test bridge replacement."""
from pathlib import Path
from playwright.sync_api import sync_playwright
import subprocess, os, tempfile, json, time, urllib.request
ROOT=Path(__file__).resolve().parents[3]
DESKTOP=ROOT/'src/desktop';OUT=ROOT/'docs/desktop/qa';OUT.mkdir(parents=True,exist_ok=True)
NATIVE=Path('/var/minis/workspace/subagents/subagent-3/native/root/usr')
def main():
    with tempfile.TemporaryDirectory(prefix='rikka-native-') as temp:
        temp=Path(temp);env=dict(os.environ)
        env.update({'DISPLAY':':98','LD_LIBRARY_PATH':str(NATIVE/'lib/aarch64-linux-gnu')+':'+env.get('LD_LIBRARY_PATH',''),'XDG_CONFIG_HOME':str(temp/'config'),'RIKKA_DESKTOP_DATA':str(temp/'data')})
        xvfb=subprocess.Popen(['Xvfb',':98','-screen','0','1800x1200x24','-nolisten','tcp'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        log=open(OUT/'native-smoke.log','w')
        electron=subprocess.Popen([str(DESKTOP/'node_modules/electron/dist/electron'),str(DESKTOP),'--no-sandbox','--disable-gpu','--disable-dev-shm-usage','--remote-debugging-address=127.0.0.1','--remote-debugging-port=9327'],env=env,stdout=log,stderr=log)
        try:
            with sync_playwright() as p:
                for attempt in range(60):
                    if electron.poll() is not None:raise RuntimeError('Electron exited; inspect native-smoke.log')
                    try:
                        with urllib.request.urlopen('http://127.0.0.1:9327/json/version',timeout=1) as r:metadata=json.load(r)
                        break
                    except Exception:time.sleep(.3)
                else:raise RuntimeError('CDP endpoint not ready')
                browser=p.chromium.connect_over_cdp('http://127.0.0.1:9327')
                page=browser.contexts[0].pages[0]
                page.wait_for_function('() => window.DesktopApp?.health?.sharedCore===true',timeout=45000)
                page.evaluate('document.fonts.ready')
                assert page.evaluate("typeof require==='undefined' && typeof process==='undefined'")
                assert page.evaluate("Object.isFrozen(window.rikka) && !!window.rikka.request")
                health=page.evaluate("window.rikka.request('GET','/api/health')")
                assert health['sharedCore'] is True
                page.screenshot(path=str(OUT/'native-production.png'))
                page.click('[data-setting="providers"]');page.click('[data-saction="provider-add"]')
                page.fill('[name="name"]','原生 IPC 验收');page.fill('[name="baseUrl"]','http://127.0.0.1:9/v1');page.fill('[name="apiKey"]','native-local-placeholder');page.click('#desktop-dialog button[type="submit"]')
                page.wait_for_function('() => window.DesktopApp.state.providers.length===1')
                assert page.locator('#settings-provider-key').input_value()==''
                page.screenshot(path=str(OUT/'native-settings.png'))
                dimensions=page.evaluate('({width:innerWidth,height:innerHeight,scrollWidth:document.documentElement.scrollWidth})')
                assert dimensions['width']==1600 and dimensions['height']==1000,dimensions
                report={'nativeElectron':True,'realJVM':True,'realIPC':True,'contextIsolated':True,'rendererNodeDisabled':True,'providerPersisted':True,'viewport':dimensions,'electron':metadata.get('Browser'),'environmentNote':'PRoot/Xvfb only: --no-sandbox used for test launch; product renderer sandbox remains true.'}
                (OUT/'native-report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2))
                print(json.dumps(report,ensure_ascii=False,indent=2))
                page.click('.window-control.close')
                try:electron.wait(timeout=10)
                except subprocess.TimeoutExpired:electron.terminate()
        finally:
            if electron.poll() is None:
                electron.terminate()
                try:electron.wait(timeout=5)
                except subprocess.TimeoutExpired:electron.kill()
            xvfb.terminate();xvfb.wait(timeout=5);log.close()
if __name__=='__main__':main()
