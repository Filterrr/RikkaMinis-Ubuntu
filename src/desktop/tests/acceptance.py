"""Renderer visual + real local-service integration acceptance. No paid model APIs."""
from pathlib import Path
from playwright.sync_api import sync_playwright
from PIL import Image
import numpy as np
import subprocess, threading, tempfile, json, os, urllib.request, uuid, sys, time
ROOT=Path(__file__).resolve().parents[3]
RENDERER=ROOT/'src/desktop/renderer'
OUT=ROOT/'docs/desktop/qa'
OUT.mkdir(parents=True,exist_ok=True)
SCENES=[('chat','light','01-workspace-light'),('artifact','dark','02-workspace-dark'),('settings','light','03-settings-light')]

class Service:
    def __init__(self, home, data):
        self.token=uuid.uuid4().hex+uuid.uuid4().hex
        env={**os.environ,'RIKKA_DESKTOP_TOKEN':self.token,'RIKKA_DESKTOP_DATA':str(data)}
        self.proc=subprocess.Popen(['java','-cp',str(home/'lib/*'),'com.rikkaminis.desktop.MainKt'],env=env,stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True)
        line=self.proc.stdout.readline().strip()
        if not line.startswith('RIKKA_READY '):raise RuntimeError('JVM service did not become ready')
        self.port=json.loads(line[len('RIKKA_READY '):])['port']
    def request(self, method, path, body=None):
        payload=json.dumps(body).encode() if body is not None else None
        request=urllib.request.Request(f'http://127.0.0.1:{self.port}'+path,data=payload,method=method,headers={'Authorization':'Bearer '+self.token,'Content-Type':'application/json'})
        try:
            with urllib.request.urlopen(request,timeout=45) as r:return json.load(r)
        except urllib.error.HTTPError as e:
            result=json.load(e)
            raise RuntimeError(result.get('error','local service error')) from None
    def stop(self):
        self.proc.terminate()
        try:self.proc.wait(timeout=5)
        except subprocess.TimeoutExpired:self.proc.kill();self.proc.wait()

def pixels(actual, expected, output):
    a=np.array(Image.open(actual).convert('RGB'));b=np.array(Image.open(expected).convert('RGB'))
    assert a.shape==b.shape,(a.shape,b.shape)
    diff=np.any(a!=b,axis=2)
    mask=np.ones(diff.shape,dtype=bool)
    # Exact approved icon rectangles: title 22x22 and sidebar 38x38; no other masking.
    mask[26:70,40:84]=False
    mask[148:224,40:116]=False
    mismatch=int((diff & mask).sum())
    overlay=a.copy();overlay[diff & mask]=[240,40,70]
    Image.fromarray(overlay).save(output)
    return {'width':a.shape[1],'height':a.shape[0],'changedPixels':int(diff.sum()),'nonIconChangedPixels':mismatch,'comparedPixels':int(mask.sum()),'nonIconMatch':1-mismatch/int(mask.sum()),'iconExclusions':[[20,13,42,35],[20,74,58,112]]}

def main():
    report={'visual':{},'functional':{},'errors':[]}
    with sync_playwright() as p:
        browser=p.chromium.launch(channel='chromium',headless=True,args=['--no-sandbox','--disable-dev-shm-usage','--disable-gpu','--no-zygote','--disable-crash-reporter'])
        context=browser.new_context(viewport={'width':1600,'height':1000},device_scale_factor=2)
        page=context.new_page();page.on('pageerror',lambda e:report['errors'].append(str(e)))
        design=ROOT.parent/'desktop-design'
        expected_dir=design/'renders'
        for view,theme,name in SCENES:
            page.goto((RENDERER/'index.html').as_uri()+f'?fixture=reference&view={view}&theme={theme}',wait_until='load')
            page.evaluate('document.fonts.ready');page.wait_for_function('() => window.DesktopApp?.fixture===true')
            page.screenshot(path=str(OUT/f'{name}.png'),animations='disabled')
            expected=expected_dir/f'{name}.png'
            if expected.exists():
                result=pixels(OUT/f'{name}.png',expected,OUT/f'diff-{name}.png')
                report['visual'][view]=result
                assert result['nonIconChangedPixels']==0,(view,result)
            assert page.evaluate('document.documentElement.scrollWidth===innerWidth')
        page.goto((RENDERER/'index.html').as_uri()+'?fixture=reference&view=chat&theme=light')
        page.click('#theme-toggle');assert page.locator('html').get_attribute('data-theme')=='dark'
        page.click('[data-workspace="files"]');assert '项目文件' in page.locator('#workspace-content').inner_text()
        page.keyboard.press('Control+k');assert page.locator('#command-modal').is_visible()
        page.keyboard.press('Escape');page.keyboard.press('Control+2');assert page.locator('.preview-pane').is_visible()
        page.click('[data-preview="source"]');assert page.locator('.source-view').is_visible()
        report['functional']['reference_interactions']='passed'
        for width,height in [(1100,720),(1280,800),(1920,1080),(2560,1440)]:
            page.set_viewport_size({'width':width,'height':height});page.goto((RENDERER/'index.html').as_uri())
            page.wait_for_function('() => window.DesktopApp && document.querySelector(".welcome-state")')
            assert page.evaluate('document.documentElement.scrollWidth===innerWidth'),(width,height,'horizontal overflow')
            page.keyboard.press('Control+k');assert page.locator('#command-modal').is_visible();page.keyboard.press('Escape')
        report['functional']['viewport_sizes']=['1100x720','1280x800','1920x1080','2560x1440']
        page.set_viewport_size({'width':1600,'height':1000})
        home=Path(os.environ.get('RIKKA_QA_SERVICE_HOME',str(ROOT/'src/desktop/service/build/install/rikka-service')))
        if (home/'lib').exists():
            with tempfile.TemporaryDirectory(prefix='rikka-qa-') as temp:
                temp=Path(temp);workspace=temp/'project';workspace.mkdir();(workspace/'notes.md').write_text('# 真正的项目文件\n\n本地读取验收，不是静态占位。\n')
                service=Service(home,temp/'data')
                try:
                    state=service.request('GET','/api/state');pid=state['projects'][0]['id'];service.request('PATCH','/api/projects/'+pid,{'name':'视觉施工验收','directory':str(workspace)})
                    def handle(source,args):
                        try:return {'value':service.request(args['method'],args['path'],args.get('body'))}
                        except Exception as e:return {'error':str(e)}
                    ctx=browser.new_context(viewport={'width':1600,'height':1000},device_scale_factor=2)
                    ctx.expose_binding('__testBridge',handle)
                    ctx.add_init_script('''window.rikka={platform:'linux',version:'0.1.0',request:async(method,path,body)=>{const r=await window.__testBridge({method,path,body});if(r.error)throw Error(r.error);return r.value;},selectDirectory:async()=>null,window:async()=>{},saveFile:async({name,content})=>name,openExternal:async()=>true};''')
                    ui=ctx.new_page();ui.on('pageerror',lambda e:report['errors'].append(str(e)))
                    ui.goto((RENDERER/'index.html').as_uri());ui.wait_for_function('() => window.DesktopApp?.health?.sharedCore===true')
                    assert ui.locator('.welcome-state').is_visible()
                    assert '运行中' not in ui.locator('#workspace-content').inner_text()
                    ui.screenshot(path=str(OUT/'production-welcome.png'),animations='disabled')
                    ui.click('[data-setting="providers"]');ui.click('[data-saction="provider-add"]')
                    ui.fill('[name="name"]','本地验收服务');ui.select_option('[name="type"]','compatible');ui.fill('[name="baseUrl"]','http://127.0.0.1:9/v1');ui.fill('[name="apiKey"]','qa-local-not-a-real-credential');ui.click('#desktop-dialog button[type="submit"]')
                    ui.wait_for_function('() => window.DesktopApp.state.providers.length===1')
                    ui.click('[data-saction="model-add"]');ui.fill('[name="id"]','test-chat');ui.fill('[name="name"]','QA Chat');ui.fill('[name="contextWindow"]','128000');ui.click('#desktop-dialog button[type="submit"]')
                    ui.wait_for_function('() => window.DesktopApp.state.providers[0].models.length===1')
                    assert ui.locator('#settings-provider-key').input_value()==''
                    assert 'qa-local-not-a-real-credential' not in ui.locator('body').inner_text()
                    ui.screenshot(path=str(OUT/'production-settings.png'),animations='disabled')
                    # Connection failure must not invent a successful latency or connection.
                    ui.click('[data-saction="provider-test"]');ui.wait_for_function('() => document.querySelector("#toast").classList.contains("visible")')
                    ui.wait_for_function('() => document.querySelector("#provider-detail").textContent.includes("测试失败")')
                    ui.click('[data-setting="soul"]');ui.fill('#settings-soul','只在本地测试使用的系统提示');ui.click('[data-saction="soul-save"]');ui.wait_for_function('() => window.DesktopApp.state.settings.soul.includes("本地测试")')
                    ui.click('[data-setting="memory"]');ui.click('[data-saction="collection-add"]');ui.fill('[name="name"]','验收记录');ui.fill('[name="content"]','记录已通过真实持久化');ui.click('#desktop-dialog button[type="submit"]');ui.wait_for_function('() => window.DesktopApp.state.collections.memory.length===1')
                    ui.click('.new-chat');ui.wait_for_selector('#message-input');ui.fill('#message-input','保留输入检查');ui.click('#theme-toggle');assert ui.locator('#message-input').input_value()=='保留输入检查'
                    ui.click('[data-workspace="files"]');ui.wait_for_selector('[data-file-path="notes.md"]');ui.click('[data-file-path="notes.md"]');assert '真正的项目文件' in ui.locator('#document-content').inner_text()
                    ui.fill('#terminal-command',"printf 'desktop-command-ok'");ui.press('#terminal-command','Enter');ui.wait_for_function('() => document.querySelector("#terminal-content").textContent.includes("desktop-command-ok")')
                    assert 'exit 0' in ui.locator('#terminal-content').inner_text()
                    ui.click('[data-preview="source"]');assert '# 真正的项目文件' in ui.locator('.source-view').inner_text()
                    ui.screenshot(path=str(OUT/'production-files.png'),animations='disabled')
                    exported=service.request('GET','/api/export');assert 'qa-local-not-a-real-credential' not in json.dumps(exported)
                    ui.reload();ui.wait_for_function('() => window.DesktopApp?.state?.providers?.length===1');assert len(service.request('GET','/api/state')['collections']['memory'])==1
                    report['functional']['local_service_ui']=['provider CRUD','model CRUD','honest failed connection','write-only key','Soul persisted','typed collection persisted','new conversation','theme preserves draft','real Markdown file read','real command exit 0','source preview','secret-free export','state survives reload']
                    ctx.close()
                finally:service.stop()
        else:report['functional']['local_service_ui']='not run: installDist unavailable'
        browser.close()
    assert not report['errors'],report['errors']
    (OUT/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2))
    print(json.dumps(report,ensure_ascii=False,indent=2))
if __name__=='__main__':main()
