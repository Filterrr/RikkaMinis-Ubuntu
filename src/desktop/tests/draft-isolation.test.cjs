/* Offline renderer draft regression. Run with Node 22; no service/model/dependencies. */
'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

// An explicit path also allows reviewing this standalone artifact before installation.
const appPath = process.env.RIKKA_APP_JS || path.join(__dirname, '../renderer/app.js');
const original = fs.readFileSync(appPath, 'utf8');
const initLine = '  init().catch(err=>{A.toast(err.message);render();});';
const injection = `  window.testUI = {
    newChat, manageSession, attachFiles, addDroppedFiles, switchContext, saveDraft,
    selectContext, sendMessage, showForm, closeDialog,
    getDraft:()=>({text:draft,attachments,context:contextSelection}),
    getSaved:key=>localDrafts.get(key), getPending:key=>pendingNewSessions.get(key),
    setAttachments:items=>{attachments=items;}
  };`;
assert.equal(original.split(initLine).length, 2, 'init injection must match exactly once');
const source = original.replace(initLine, injection);
const plain = value => value === undefined ? undefined : JSON.parse(JSON.stringify(value));
const deferred = () => {
  let resolve, reject;
  const promise = new Promise((yes, no) => { resolve = yes; reject = no; });
  return {promise, resolve, reject};
};
const revision = 'a'.repeat(64);

function setup() {
  const elements = new Map();
  const events = new Map();
  let renderWrites = 0;
  const ctx = {};
  function element(selector = '') {
    let html = '';
    return {
      value:'', textContent:'', dataset:{}, style:{}, hidden:false, childElementCount:0,
      scrollTop:0, scrollHeight:100, clientHeight:100, outerHTML:'',
      get innerHTML() { return html; },
      set innerHTML(value) {
        html = value;
        if (selector === '#main-view') {
          renderWrites++;
          // Browser main.innerHTML replaces the editor. Catch ordering bugs, not just state bugs.
          if (elements.has('#message-input')) elements.get('#message-input').value = '';
        }
      },
      classList:{add(){}, remove(){}, toggle(){}, contains(){return false;}},
      addEventListener(name, fn) { this[name] = fn; },
      querySelectorAll:()=>[], querySelector:()=>null,
      replaceChildren() { html = ''; this.childElementCount = 0; },
      focus(){}, remove(){}, setAttribute(){}, getAttribute(){return null;},
    };
  }
  const get = selector => {
    if (!elements.has(selector)) elements.set(selector, element(selector));
    return elements.get(selector);
  };
  const document = {
    documentElement:element(), activeElement:null,
    querySelector(selector) {
      if (selector === '#message-input' && ctx.window?.DesktopApp?.screen === 'settings') return null;
      return get(selector);
    },
    querySelectorAll:()=>[],
    addEventListener(name, fn) { events.set(name, fn); },
    createElement:()=>element(), fonts:{ready:Promise.resolve()},
  };
  Object.assign(ctx, {
    window:{rikka:{}, ReferenceUI:{icon:()=>'', hydrateIcons(){}, renderSettings:()=>'<div>settings</div>'}},
    document, location:{search:'', hash:''}, history:{replaceState(){}}, URLSearchParams,
    matchMedia:()=>({addEventListener(){}}), console, setTimeout, clearTimeout,
    requestAnimationFrame:fn=>fn(),
  });
  vm.runInNewContext(source, ctx, {filename:appPath});
  const A = ctx.window.DesktopApp, T = ctx.window.testUI;
  let backend = {
    projects:[{id:'one', name:'One'}, {id:'two', name:'Two'}],
    sessions:[
      {id:'A', title:'Session A', projectId:'one', modelId:'p:m', messages:[]},
      {id:'B', title:'Session B', projectId:'two', modelId:'p:m', messages:[]},
      {id:'child', kind:'subagent', parentSessionId:'unrelated', projectId:'two', messages:[]},
    ],
    providers:[{id:'p', name:'Provider', enabled:true, hasKey:true, models:[{id:'m', name:'Model'}]}],
    settings:{theme:'light', defaultModelId:'p:m', thinkingLevel:'HIGH'},
    collections:{skills:[{id:'skill', name:'Skill', content:'local is not the preview'}], memory:[], agents:[], groups:[]},
    agentRuns:[], usage:[], events:[],
  };
  A.state = plain(backend);
  A.currentSession = 'A'; A.currentProject = 'one'; A.screen = 'chat';
  A.toast = message => { A.notice = message; };
  const calls = [];
  let sequence = 0;
  async function respond(method, url, body) {
    if (method === 'GET' && url === '/api/state') return plain(backend);
    if (url === '/api/context/preview') {
      const items = body.contextRefs.map(ref=>({...ref, revision, name:'Skill', content:'SERVER FULL TEXT'}));
      return {text:'SERVER FULL TEXT', bytes:16, items,
        contextRefs:items.map(({kind,id,revision})=>({kind,id,revision}))};
    }
    if (method === 'POST' && url === '/api/sessions') {
      const session = {id:++sequence === 1 ? 'created' : `created-${sequence}`, title:body.title,
        projectId:body.projectId, modelId:body.modelId, messages:[]};
      backend.sessions.push(session);
      return plain(session);
    }
    const match = url.match(/^\/api\/sessions\/([^/]+)(\/messages)?$/);
    if (match) {
      const id = decodeURIComponent(match[1]);
      const session = backend.sessions.find(item=>item.id===id);
      assert(session, `request targets an existing backend session: ${url}`);
      if (method === 'DELETE') backend.sessions = backend.sessions.filter(item=>item.id!==id);
      else if (method === 'PATCH') Object.assign(session, body);
      else if (method === 'POST' && match[2]) {
        session.messages.push({role:'user', content:body.content});
        return {runId:'run'};
      } else return plain(session);
      return {};
    }
    throw Error(`unexpected offline API request: ${method} ${url}`);
  }
  let hook = null;
  A.request = async (method, url, body) => {
    calls.push({method,url,body:plain(body)});
    return hook ? hook(method,url,body,()=>respond(method,url,body)) : respond(method,url,body);
  };
  A.form = async config => config.fields.some(field=>field.name==='confirmContext')
    ? {confirmContext:true} : {'context-0':true};
  A.confirm = async()=>true;
  const navigate = (id, projectId = id === 'A' ? 'one' : 'two') => {
    T.switchContext(id, projectId); A.navigate('chat');
  };
  const edit = (text, attachments) => {
    get('#message-input').value = text;
    events.get('input')({target:{id:'message-input', value:text}});
    if (attachments) T.setAttachments(plain(attachments));
    T.saveDraft();
  };
  async function fullDraft(text) {
    edit(text, [{name:`${text}.txt`,content:`file:${text}`}]);
    await T.selectContext();
    T.saveDraft();
    return plain(T.getDraft());
  }
  const snapshot = () => ({session:A.currentSession,project:A.currentProject,screen:A.screen,
    draft:plain(T.getDraft()), input:get('#message-input').value});
  const count = (method,url) => calls.filter(call=>call.method===method&&call.url===url).length;
  function gate(method, url) {
    const started = deferred(), finish = deferred();
    hook = async (verb, endpoint, body, next) => {
      if (verb===method && endpoint===url) { started.resolve(); await finish.promise; }
      return next();
    };
    return {started:started.promise, resolve:()=>finish.resolve(), reject:error=>finish.reject(error)};
  }
  A.render();
  assert(get('#main-view').innerHTML.includes('message-form'), 'harness executes the real chat render');
  return {A,T,get,edit,fullDraft,navigate,snapshot,count,calls,gate,
    bridge:ctx.window.rikka, get backend(){return backend;},
    setHook:fn=>{hook=fn;}, renders:()=>renderWrites};
}

const cases = [];
function test(name, run) { cases.push({name,run}); }
function assertDraft(m, expected, message) {
  assert.deepEqual(plain(m.T.getDraft()), expected, `${message}: in-memory draft`);
  assert.equal(m.get('#message-input').value, expected.text, `${message}: visible textarea`);
}
const empty = {text:'',attachments:[],context:null};

for (const hasDestination of [true,false]) test(`delete active A restores ${hasDestination?'complete':'empty'} new:one draft through real reload/render`, async()=>{
  const m=setup();
  m.navigate('', 'one');
  const expected=hasDestination ? await m.fullDraft('new project draft') : empty;
  m.navigate('A'); await m.fullDraft('deleted A body');
  m.A.form=async()=>({action:'delete'});
  const renders=m.renders();
  await m.T.manageSession();
  assert.equal(m.A.currentSession,'','deleted session falls back to project new composer');
  assertDraft(m,expected,'destination is restored, not overwritten by deleted body/files/context');
  assert.equal(m.T.getSaved('A'),undefined,'deleted draft is discarded');
  assert(m.count('GET','/api/state')>0,'management really calls reload API');
  assert(m.renders()>renders,'management really renders after reload');
});

for (const phase of ['form','confirm','DELETE']) test(`delete freezes A while ${phase} pending and user switches to B`, async()=>{
  const m=setup(); await m.fullDraft('A body');
  const form=deferred(), confirm=deferred(), contextForm=m.A.form;
  m.A.form=config=>config.title==='会话管理'
    ? (phase==='form'?form.promise:Promise.resolve({action:'delete'})) : contextForm(config);
  m.A.confirm=()=>phase==='confirm'?confirm.promise:Promise.resolve(true);
  const request=phase==='DELETE'?m.gate('DELETE','/api/sessions/A'):null;
  const deleting=m.T.manageSession();
  if (request) await request.started;
  else if (phase==='confirm') await Promise.resolve();
  m.navigate('B'); const expected=await m.fullDraft('B must survive');
  if (phase==='form') form.resolve({action:'delete'});
  if (phase==='confirm') confirm.resolve(true);
  if (request) request.resolve();
  await deleting;
  assert.equal(m.count('DELETE','/api/sessions/A'),1,'only original A is deleted');
  assert.equal(m.count('DELETE','/api/sessions/B'),0,'B must never be deleted');
  assert.equal(m.A.currentSession,'B','delete completion must not steal B navigation');
  assert.equal(m.A.currentProject,'two','B project is retained');
  assertDraft(m,expected,'B survives deletion of background A');
});

test('rename freezes original A across deferred management form', async()=>{
  const m=setup(), form=deferred(); m.A.form=()=>form.promise;
  const rename=m.T.manageSession(); m.navigate('B'); m.edit('B draft');
  form.resolve({action:'rename',title:'Renamed A'}); await rename;
  assert.equal(m.backend.sessions.find(s=>s.id==='A').title,'Renamed A','rename applies to captured A');
  assert.equal(m.backend.sessions.find(s=>s.id==='B').title,'Session B','B title is untouched');
  assert.equal(m.A.currentSession,'B','rename must not navigate away from B');
  assert.equal(m.get('#message-input').value,'B draft','real reload preserves B editor');
});

test('real reload restores new:one when current session disappeared remotely', async()=>{
  const m=setup(); m.navigate('','one'); const expected=await m.fullDraft('destination');
  m.navigate('A'); await m.fullDraft('removed remote session');
  m.backend.sessions=m.backend.sessions.filter(s=>s.id!=='A');
  const renders=m.renders(); await m.A.reload();
  assert.equal(m.A.currentSession,'','missing session selects project new target');
  assertDraft(m,expected,'remote deletion cannot overwrite target draft');
  assert.equal(m.T.getSaved('A'),undefined,'missing session stale draft is discarded');
  assert(m.renders()>renders,'real reload invokes actual render');
});

test('real reload recovers an orphan project draft without overwriting a surviving project draft', async()=>{
  const m=setup(); m.navigate('','two'); const destination=await m.fullDraft('new two destination');
  m.navigate('','one'); const orphan=await m.fullDraft('new one orphan');
  m.backend.projects=m.backend.projects.filter(p=>p.id!=='one');
  await m.A.reload();
  assert.equal(m.A.currentProject,'','deleted project draft moves to personal workspace');
  assertDraft(m,orphan,'full orphan draft remains reachable instead of hidden under a deleted id');
  assert.equal(m.T.getSaved('new:one'),undefined,'unreachable source key is retired');
  m.navigate('','two');assertDraft(m,destination,'surviving project draft is never overwritten');
});

for (const stage of ['create','message']) test(`implicit create + send migrates same-place edits made during ${stage} and creates only once`, async()=>{
  const m=setup(); m.navigate('','one'); await m.fullDraft('first send');
  const gate=m.gate('POST',stage==='create'?'/api/sessions':'/api/sessions/created/messages');
  const sending=m.T.sendMessage('first send'); await gate.started;
  const edited=await m.fullDraft('new unsent edit');
  gate.resolve(); await sending;
  assert.equal(m.A.currentSession,'created','successful implicit send adopts created session even with newer edits');
  assertDraft(m,edited,'newer same-place draft migrates into created session');
  assert.deepEqual(plain(m.T.getSaved('created')),edited,'created map receives edited text, attachments and selection');
  assert.equal(m.T.getSaved('new:one'),undefined,'migrated new draft is removed');
  await m.T.sendMessage('new unsent edit');
  assert.equal(m.count('POST','/api/sessions'),1,'next message must not create another session');
  assert.equal(m.count('POST','/api/sessions/created/messages'),2,'both sends use the created session');
});

test('implicit send migrates background edited draft without touching B; opening created restores it', async()=>{
  const m=setup(); m.navigate('','one'); await m.fullDraft('send original');
  const gate=m.gate('POST','/api/sessions/created/messages');
  const sending=m.T.sendMessage('send original'); await gate.started;
  const edited=await m.fullDraft('source edited pending');
  m.navigate('B'); const other=await m.fullDraft('B remains active');
  gate.resolve(); await sending;
  assert.equal(m.A.currentSession,'B','background success does not navigate away from B');
  assertDraft(m,other,'B is unchanged after background migration');
  assert.deepEqual(plain(m.T.getSaved('created')),edited,'background edited source migrates to created');
  m.navigate('created','one'); assertDraft(m,edited,'opening created restores migrated source');
});

for (const stage of ['create','message']) test(`${stage} failure retains complete draft and retries without duplicate accepted creation`, async()=>{
  const m=setup(); m.navigate('','one'); const expected=await m.fullDraft('retry full');
  let fail=true;
  const url=stage==='create'?'/api/sessions':'/api/sessions/created/messages';
  m.setHook(async(method,endpoint,body,next)=>{
    if (method==='POST'&&endpoint===url&&fail) {fail=false; throw Error(`${stage} failed`);}
    return next();
  });
  await assert.rejects(()=>m.T.sendMessage('retry full'),new RegExp(`${stage} failed`),'failure is visible to caller');
  assert.equal(m.A.currentSession,'','failed send keeps original new selection');
  assertDraft(m,expected,'failed send retains body, files and confirmed context');
  assert.equal(m.T.getPending('new:one'),stage==='message'?'created':undefined,'only accepted create becomes pending target');
  await m.T.sendMessage('retry full');
  assert.equal(m.count('POST','/api/sessions'),stage==='message'?1:2,'retry does not duplicate a successfully created target');
  assert.equal(m.backend.sessions.filter(s=>s.id.startsWith('created')).length,1,'only one created session exists');
  assert.equal(m.A.currentSession,'created','retry adopts accepted target');
  assertDraft(m,empty,'successful retry clears sent draft');
  assert.equal(m.T.getPending('new:one'),undefined,'successful retry clears pending target');
});

for (const navigation of ['B','settings','A-B-A']) test(`newChat pending respects ${navigation} navigation and preserves drafts/settings`, async()=>{
  const m=setup(); await m.fullDraft('A unsent');
  const gate=m.gate('POST','/api/sessions');
  const creating=m.T.newChat(); await gate.started;
  if (navigation==='settings') {
    m.A.setSetting('providers');
    m.get('#settings-provider-key').value='unsaved secret';
    m.get('#main-view').innerHTML='settings sentinel';
  } else {
    m.navigate('B'); await m.fullDraft('B unsent');
    if (navigation==='A-B-A') m.navigate('A');
  }
  const expected=m.snapshot(), renders=m.renders();
  gate.resolve(); await creating;
  assert.deepEqual(m.snapshot(),expected,'late explicit create cannot steal navigation or mutate active draft');
  assert.equal(m.count('POST','/api/sessions'),1,'exactly one explicit create is sent');
  assert(m.count('GET','/api/state')>0,'late newChat still uses real reload');
  if (navigation==='settings') {
    assert.equal(m.get('#settings-provider-key').value,'unsaved secret','unsaved key survives late completion');
    assert.equal(m.get('#main-view').innerHTML,'settings sentinel','settings markup is not replaced');
    assert.equal(m.renders(),renders,'preserveSettings prevents actual settings render');
  }
});

for (const first of ['newChat','sendMessage']) test(`${first} pending excludes concurrent newChat and send`, async()=>{
  const m=setup(); m.navigate('','one'); m.edit('one pending');
  const gate=m.gate('POST','/api/sessions');
  const pending=first==='newChat'?m.T.newChat():m.T.sendMessage('one pending');
  await gate.started;
  await m.T.newChat(); await m.T.sendMessage('must not race');
  assert.equal(m.count('POST','/api/sessions'),1,'only first operation can create while pending');
  assert.equal(m.count('POST','/api/sessions/created/messages'),0,'no message can overtake pending create');
  gate.resolve(); await pending;
  assert.equal(m.count('POST','/api/sessions'),1,'completion did not cause hidden second creation');
  assert.equal(m.count('POST','/api/sessions/created/messages'),first==='sendMessage'?1:0,'only intended send is issued');
});

for (const kind of ['native','drop']) for (const navigation of ['B','child','A-B-A']) {
  test(`${kind} attachment batch pending + ${navigation} cancels whole batch, including already-read first file`, async()=>{
    const m=setup(); const original=await m.fullDraft('A before attach');
    const delayed=deferred(), reading=deferred();
    let pending;
    if (kind==='native') {
      m.bridge.selectFiles=()=>{reading.resolve(); return delayed.promise;};
      pending=m.T.attachFiles();
    } else {
      pending=m.T.addDroppedFiles([
        {name:'first.txt',size:5,text:async()=>'first'},
        {name:'second.txt',size:6,text:()=>{reading.resolve(); return delayed.promise;}},
      ]);
    }
    await reading.promise;
    assertDraft(m,original,'no partially read batch may appear before final commit');
    m.navigate(navigation==='child'?'child':'B');
    if (navigation!=='child') await m.fullDraft('B before completion');
    if (navigation==='A-B-A') m.navigate('A');
    const active=m.snapshot();
    delayed.resolve(kind==='native'?[{name:'first.txt',content:'first'},{name:'second.txt',content:'second'}]:'second');
    await pending;
    assert.deepEqual(m.snapshot(),active,'stale attachment result does not mutate destination or returned source');
    assert.deepEqual(plain(m.T.getSaved('A')),original,'whole stale batch is absent from original A saved draft');
    if (navigation!=='A-B-A') {m.navigate('A'); assertDraft(m,original,'returning to A cannot reveal a split or stale batch');}
  });
}

for (const kind of ['native','drop']) test(`${kind} attachment unchanged target commits complete batch`, async()=>{
  const m=setup(); m.edit('keep body');
  if (kind==='native') {
    m.bridge.selectFiles=async()=>[{name:'one.txt',content:'one'},{name:'two.txt',content:'two'}];
    await m.T.attachFiles();
  } else await m.T.addDroppedFiles([
    {name:'one.txt',size:3,text:async()=>'one'}, {name:'two.txt',size:3,text:async()=>'two'},
  ]);
  assert.equal(m.get('#message-input').value,'keep body','successful attachment does not clear composer');
  assert.deepEqual(plain(m.T.getDraft().attachments),[{name:'one.txt',content:'one'},{name:'two.txt',content:'two'}],'both valid files commit in order');
});

test('implicit first success restores an existing target draft even when source stayed unchanged', async()=>{
  const m=setup();m.navigate('','one');await m.fullDraft('frozen first');
  const gate=m.gate('POST','/api/sessions/created/messages');
  const sending=m.T.sendMessage('frozen first');await gate.started;
  m.navigate('created','one');const target=await m.fullDraft('independent target draft');
  m.navigate('','one');gate.resolve();await sending;
  assert.equal(m.A.currentSession,'created');assertDraft(m,target,'pre-existing target must survive unchanged source cleanup');
  assert.deepEqual(plain(m.T.getSaved('created')),target,'render must not overwrite target with cleared source');
});

test('conflict preserves both drafts and explicit resend adopts target without overwriting it', async()=>{
  const m=setup();m.navigate('','one');await m.fullDraft('frozen first');
  const gate=m.gate('POST','/api/sessions/created/messages');
  const sending=m.T.sendMessage('frozen first');await gate.started;
  const source=await m.fullDraft('source edited');
  m.navigate('created','one');const target=await m.fullDraft('independent target');
  m.navigate('','one');gate.resolve();await sending;
  assert.equal(m.A.currentSession,'');assertDraft(m,source,'conflict leaves source untouched');
  assert.deepEqual(plain(m.T.getSaved('created')),target);assert.equal(m.T.getPending('new:one'),'created');
  assert(m.A.notice.includes('未覆盖'));
  await m.T.sendMessage('source edited');
  assert.equal(m.count('POST','/api/sessions'),1);assert.equal(m.count('POST','/api/sessions/created/messages'),2);
  assert.equal(m.A.currentSession,'created');assertDraft(m,target,'explicit retry must restore independent target');
  assert.equal(m.T.getSaved('new:one'),undefined);assert.equal(m.T.getPending('new:one'),undefined);
});

for(const operation of ['newChat','sendMessage']) test(`old state predating ${operation} creation preserves real navigation and complete target draft`,async()=>{
  const m=setup();m.navigate('','one');m.edit('source');
  const oldState=plain(m.backend),release=deferred(),admitted=deferred();let first=true;
  m.setHook(async(method,url,body,next)=>{
    if(method==='GET'&&url==='/api/state'&&first){first=false;admitted.resolve();return release.promise;}
    return next();
  });
  const reload=m.A.reload();await admitted.promise;
  await (operation==='newChat'?m.T.newChat():m.T.sendMessage('source'));
  assert.equal(m.A.currentSession,'created');const expected=await m.fullDraft('created unsent body');
  release.resolve(oldState);await reload;
  assert.equal(m.A.currentSession,'created','pre-create snapshot must not remove newly selected target');
  assertDraft(m,expected,'accepted target keeps text/files/context after stale full render');
  assert(m.A.state.sessions.some(s=>s.id==='created'));
  // A subsequent actual deletion is authoritative even for a locally created session.
  m.backend.sessions=m.backend.sessions.filter(s=>s.id!=='created');await m.A.reload();
  assert.equal(m.A.currentSession,'');assert(!m.A.state.sessions.some(s=>s.id==='created'));
  assert.equal(m.T.getSaved('created'),undefined);
});

(async()=>{
  let failures=0;
  for (const {name,run} of cases) {
    let timer;
    try {
      await Promise.race([run(),new Promise((_,reject)=>{timer=setTimeout(()=>reject(Error('case timed out waiting for expected deferred stage')),3000);})]);
      console.log(`PASS ${name}`);
    } catch (error) {
      failures++;
      console.error(`FAIL ${name}\n${error.stack}`);
    } finally {clearTimeout(timer);}
  }
  console.log(`draft isolation: ${cases.length-failures}/${cases.length} passed; ${failures} failed (real A.reload + A.render, offline VM)`);
  if (failures) process.exitCode=1;
})();
