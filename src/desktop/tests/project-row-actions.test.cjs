/* Real project-row controller and rendered HTML regression; offline, Node 22. */
'use strict';
const {parseFragment}=require('parse5');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

// An explicit path also allows reviewing this standalone artifact before installation.
const appPath = process.env.RIKKA_APP_JS || path.join(__dirname, '../renderer/app.js');
const original = fs.readFileSync(appPath, 'utf8');
const initLine = '  init().catch(err=>{A.toast(err.message);render();});';
const injection = `  window.testUI = {
    editProject, deleteProject, click, updateSidebar, newChat, manageSession, attachFiles, addDroppedFiles, switchContext, saveDraft, poll, openSession, chooseDirectory,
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
    const projectMatch=url.match(/^\/api\/projects\/([^/]+)$/);
    if(projectMatch){
      const id=decodeURIComponent(projectMatch[1]);
      const project=backend.projects.find(p=>p.id===id);assert(project);
      if(method==='PATCH')Object.assign(project,body);
      else if(method==='DELETE'){
        backend.projects=backend.projects.filter(p=>p.id!==id);
        backend.sessions.forEach(s=>{if(s.projectId===id)s.projectId=null;});
      }else throw Error('unexpected project request');
      return {};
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
  ctx.window.rikka.request = async (method, url, body) => {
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


const cases=[];
function test(name,run){cases.push({name,run});}
function row(m,action,id){
  const button={dataset:{action,targetId:id},id:'',hasAttribute:()=>false,
    classList:{contains:()=>false},closest:()=>null};
  return m.T.click({target:{closest:selector=>selector==='button'?button:null},preventDefault(){}});
}
test('real sidebar renders independent accessible buttons and escapes hostile names/ids',()=>{
  const m=setup();
  m.A.state.projects=[{id:'x" data-action="bad',name:'<img src=x onerror="bad"> & long'.repeat(20)}];
  m.T.updateSidebar();const html=m.get('.project-list').innerHTML;
  assert(html.startsWith('<div class="project-item '));
  assert.equal((html.match(/<button /g)||[]).length,3);
  assert.equal((html.match(/<\/button>/g)||[]).length,3);
  const fragment=parseFragment(html),container=fragment.childNodes[0];
  assert.equal(fragment.childNodes.length,1,'hostile input cannot create sibling elements');
  assert.equal(container.tagName,'div');
  assert.equal(container.childNodes.length,3,'select/edit/delete are sibling buttons');
  for(const button of container.childNodes){
    assert.equal(button.tagName,'button');
    const attrs=Object.fromEntries(button.attrs.map(a=>[a.name,a.value]));
    assert.equal(attrs.type,'button');
    assert(!('onerror' in attrs));
  }
  assert.equal(container.childNodes[1].attrs.find(a=>a.name==='data-target-id').value,m.A.state.projects[0].id);
  assert.equal(container.childNodes[0].childNodes.find(n=>n.tagName==='span').childNodes[0].value,m.A.state.projects[0].name);
  assert(!html.includes('<img'));assert(html.includes('&lt;img'));assert(html.includes('&quot;'));
  assert(html.includes('aria-label="编辑项目：'));assert(html.includes('aria-label="删除项目：'));
  assert.equal((html.match(/data-project-id=/g)||[]).length,1,'only select button navigates');
  assert.equal((html.match(/data-target-id=/g)||[]).length,2);
});
test('edit background row uses its own name/id and never navigates',async()=>{
  const m=setup();let config;m.A.form=async c=>{config=c;return {name:'Renamed Two'};};
  await row(m,'edit-project','two');
  assert.equal(config.fields[0].value,'Two');
  assert.equal(m.backend.projects.find(p=>p.id==='two').name,'Renamed Two');
  assert.equal(m.A.currentSession,'A');assert.equal(m.A.currentProject,'one');
  assert.equal(m.count('PATCH','/api/projects/two'),1);
});
for(const operation of ['edit','delete'])test(`${operation} cancellation makes zero requests and leaves selection`,async()=>{
  const m=setup(),before=m.snapshot();m.A.form=async()=>null;m.A.confirm=async()=>false;
  await row(m,`${operation}-project`,'two');
  assert.equal(m.calls.length,0);assert.deepEqual(m.snapshot(),before);
});
for(const operation of ['edit','delete'])for(const phase of ['dialog','request'])test(`${operation} freezes target across ${phase} and preserves newer selection`,async()=>{
  const m=setup(),wait=deferred();
  if(operation==='edit')m.A.form=()=>phase==='dialog'?wait.promise:Promise.resolve({name:'Frozen One'});
  else m.A.confirm=()=>phase==='dialog'?wait.promise:Promise.resolve(true);
  const request=phase==='request'?m.gate(operation==='edit'?'PATCH':'DELETE','/api/projects/one'):null;
  const pending=row(m,`${operation}-project`,'one');
  if(request)await request.started;
  m.navigate('B');m.edit('B stays');
  if(request)request.resolve();else wait.resolve(operation==='edit'?{name:'Frozen One'}:true);
  await pending;
  assert.equal(m.count(operation==='edit'?'PATCH':'DELETE','/api/projects/one'),1);
  assert.equal(m.count(operation==='edit'?'PATCH':'DELETE','/api/projects/two'),0);
  assert.equal(m.A.currentSession,'B');assert.equal(m.A.currentProject,'two');
  assert.equal(m.get('#message-input').value,'B stays');
});
test('delete confirms preservation, retains active session and unbinds its project without fallback mismatch',async()=>{
  const m=setup();m.edit('A unsent');let confirmation;
  m.A.confirm=async text=>{confirmation=text;return true;};
  await row(m,'delete-project','one');
  assert.match(confirmation,/保留所有会话与磁盘文件/);
  assert.equal(m.A.currentSession,'A');assert.equal(m.A.currentProject,'');
  assert.equal(m.A.state.sessions.find(s=>s.id==='A').projectId,null);
  assert.equal(m.get('#message-input').value,'A unsent');
  assert.equal(m.A.state.sessions.length,3);assert.equal(m.A.state.projects.length,1);
});
test('failed delete does not change selection, state or draft and does not reload',async()=>{
  const m=setup();m.edit('safe draft');const before=m.snapshot(),state=plain(m.A.state);
  m.setHook(async(method,url,body,next)=>{if(method==='DELETE')throw Error('denied');return next();});
  await assert.rejects(()=>row(m,'delete-project','one'),/denied/);
  assert.deepEqual(m.snapshot(),before);assert.deepEqual(plain(m.A.state),state);
  assert.equal(m.count('GET','/api/state'),0);
});
test('last project deletion supports fresh no-project chat',async()=>{
  const m=setup();m.navigate('','one');m.backend.projects=m.backend.projects.filter(p=>p.id==='one');
  await row(m,'delete-project','one');
  assert.equal(m.A.currentProject,'');assert.equal(m.A.currentSession,'');
  assert.equal(m.A.state.projects.length,0);
  await m.T.newChat();assert.equal(m.count('POST','/api/sessions'),1);
  assert.equal(m.A.currentProject,'');assert(m.A.currentSession);
});
test('opening an unbound session never borrows selected project context',async()=>{
  const m=setup();m.backend.sessions.find(s=>s.id==='A').projectId=null;await m.A.reload();
  assert.equal(m.A.currentProject,'');m.navigate('B');
  const button={dataset:{sessionId:'A'},id:'',hasAttribute:()=>false,classList:{contains:()=>false},closest:()=>null};
  await m.T.click({target:{closest:s=>s==='button'?button:null}});
  assert.equal(m.A.currentSession,'A');assert.equal(m.A.currentProject,'');
});
for(const operation of ['edit','delete'])test(`${operation} obeys child readonly guard, including navigation during dialog`,async()=>{
  const m=setup();m.navigate('child');let forms=0;m.A.form=async()=>{forms++;return {name:'bad'};};m.A.confirm=async()=>{forms++;return true;};
  await row(m,`${operation}-project`,'one');assert.equal(forms,0);assert.equal(m.calls.length,0);
  m.navigate('A');const wait=deferred();m.A.form=()=>wait.promise;m.A.confirm=()=>wait.promise;
  const pending=row(m,`${operation}-project`,'one');m.navigate('child');wait.resolve(operation==='edit'?{name:'bad'}:true);await pending;
  assert.equal(m.calls.length,0);
});
test('project target path is encoded, not injected',async()=>{
  const m=setup(),id='a/b?x="';m.backend.projects.push({id,name:'Special'});m.A.state.projects=plain(m.backend.projects);
  m.A.form=async()=>({name:'Safe'});await row(m,'edit-project',id);
  assert.equal(m.count('PATCH','/api/projects/'+encodeURIComponent(id)),1);
});
test('older full-state response cannot overwrite a newer accepted reload',async()=>{
  const m=setup(),started=deferred(),release=deferred();let reads=0;
  m.edit('keep this draft');
  m.setHook(async(method,url,body,next)=>{
    const result=await next();
    if(method==='GET'&&url==='/api/state'&&++reads===1){started.resolve();await release.promise;}
    return result;
  });
  const older=m.A.reload();await started.promise;
  m.backend.projects[0].name='Newest name';await m.A.reload();
  const accepted=m.renders();release.resolve();await older;
  assert.equal(m.A.state.projects[0].name,'Newest name');
  assert.equal(m.renders(),accepted,'rejected snapshots must not repaint');
  assert.equal(m.get('#message-input').value,'keep this draft');
});
for(const operation of ['edit','delete'])test(`pre-${operation} reload cannot undo a confirmed project mutation`,async()=>{
  const m=setup(),started=deferred(),release=deferred();let reads=0;
  m.edit('A unsent');m.A.form=async()=>({name:'Confirmed name'});
  m.setHook(async(method,url,body,next)=>{
    const result=await next();
    if(method==='GET'&&url==='/api/state'&&++reads===1){started.resolve();await release.promise;}
    return result;
  });
  const older=m.A.reload();await started.promise;await row(m,`${operation}-project`,'one');
  const accepted=plain(m.A.state),selection=m.snapshot(),writes=m.renders();
  release.resolve();await older;
  assert.deepEqual(plain(m.A.state),accepted);assert.deepEqual(m.snapshot(),selection);
  assert.equal(m.renders(),writes);
  if(operation==='delete'){
    assert(!m.A.state.projects.some(p=>p.id==='one'));
    assert.equal(m.A.state.sessions.find(s=>s.id==='A').projectId,null);
    assert.equal(m.A.currentProject,'');
  }
});
test('delayed edit reload cannot resurrect the project after a subsequent delete',async()=>{
  const m=setup(),started=deferred(),release=deferred();let reads=0;
  m.A.form=async()=>({name:'Edited before deletion'});
  m.setHook(async(method,url,body,next)=>{
    const result=await next();
    if(method==='GET'&&url==='/api/state'&&++reads===1){started.resolve();await release.promise;}
    return result;
  });
  const editing=row(m,'edit-project','one');await started.promise;
  await row(m,'delete-project','one');m.navigate('B');m.edit('B must stay');
  const accepted=plain(m.A.state),selection=m.snapshot(),writes=m.renders();
  release.resolve();await editing;
  assert.deepEqual(plain(m.A.state),accepted);assert.deepEqual(m.snapshot(),selection);
  assert.equal(m.renders(),writes);
});
for(const phase of ['before','during'])test(`${phase}-mutation read is rejected before the follow-up reload arrives`,async()=>{
  const m=setup(),oldStarted=deferred(),oldRelease=deferred(),mutationStarted=deferred(),mutationRelease=deferred(),freshStarted=deferred(),freshRelease=deferred();
  let reads=0;
  m.setHook(async(method,url,body,next)=>{
    if(method==='DELETE'){mutationStarted.resolve();await mutationRelease.promise;return next();}
    const result=await next();
    if(method==='GET'&&url==='/api/state'){
      if(++reads===1){result.projects[0].name='STALE SNAPSHOT';oldStarted.resolve();await oldRelease.promise;}
      else{freshStarted.resolve();await freshRelease.promise;}
    }
    return result;
  });
  let older,deleting;
  if(phase==='before'){older=m.A.reload();await oldStarted.promise;deleting=row(m,'delete-project','one');await mutationStarted.promise;}
  else{deleting=row(m,'delete-project','one');await mutationStarted.promise;older=m.A.reload();await oldStarted.promise;}
  mutationRelease.resolve();await freshStarted.promise;
  const writes=m.renders();oldRelease.resolve();await older;
  assert.equal(m.A.state.projects[0].name,'One');assert.equal(m.renders(),writes);
  freshRelease.resolve();await deleting;
  assert(!m.A.state.projects.some(p=>p.id==='one'));assert.equal(m.A.currentProject,'');
});
test('read completed while a project mutation is pending does not repaint unconfirmed state',async()=>{
  const m=setup(),started=deferred(),release=deferred();
  m.setHook(async(method,url,body,next)=>{
    if(method==='DELETE'){started.resolve();await release.promise;}
    const result=await next();
    if(method==='GET'&&url==='/api/state'&&m.backend.projects.some(p=>p.id==='one'))result.projects[0].name='STALE SNAPSHOT';
    return result;
  });
  const deleting=row(m,'delete-project','one');await started.promise;
  const writes=m.renders();await m.A.reload();
  assert.equal(m.A.state.projects[0].name,'One');assert.equal(m.renders(),writes);
  release.resolve();await deleting;assert(!m.A.state.projects.some(p=>p.id==='one'));
});
test('failed newer read does not suppress an earlier still-valid successful read',async()=>{
  const m=setup(),started=deferred(),release=deferred();let reads=0;
  m.backend.projects[0].name='Server name';
  m.setHook(async(method,url,body,next)=>{
    if(method==='GET'&&url==='/api/state'){
      if(++reads===2)throw Error('temporary read failure');
      const result=await next();started.resolve();await release.promise;return result;
    }
    return next();
  });
  const older=m.A.reload();await started.promise;
  await assert.rejects(()=>m.A.reload(),/temporary read failure/);
  release.resolve();await older;assert.equal(m.A.state.projects[0].name,'Server name');
});
for(const reader of ['poll','open'])test(`late ${reader} session read cannot restore a deleted project binding`,async()=>{
  const m=setup(),started=deferred(),release=deferred();
  m.A.state.sessions[0].running=true;m.backend.sessions[0].running=true;
  m.setHook(async(method,url,body,next)=>{
    if(url==='/api/subagent-runs')return [];
    const result=await next();
    if(method==='GET'&&url==='/api/sessions/A'){started.resolve();await release.promise;}
    return result;
  });
  const reading=reader==='poll'?m.T.poll():m.T.openSession('A');await started.promise;
  await row(m,'delete-project','one');release.resolve();await reading;
  assert(!m.A.state.projects.some(p=>p.id==='one'));
  assert.equal(m.A.state.sessions.find(s=>s.id==='A').projectId,null);
  assert.equal(m.A.currentProject,'');
});
test('concurrent accepted project writes wait for an idle post-mutation snapshot',async()=>{
  const m=setup(),started=deferred(),release=deferred();let readsWhileWriting=0;
  m.A.form=async()=>({name:'Concurrent rename'});
  m.setHook(async(method,url,body,next)=>{
    if(method==='PATCH'){started.resolve();await release.promise;}
    if(method==='GET'&&url==='/api/state'&&m.backend.projects.find(p=>p.id==='two')?.name==='Two')readsWhileWriting++;
    return next();
  });
  const editing=row(m,'edit-project','two');await started.promise;
  const deleting=row(m,'delete-project','one');
  await new Promise(resolve=>setTimeout(resolve,0));
  assert.equal(readsWhileWriting,0,'refresh must wait while another project write is pending');
  release.resolve();await Promise.all([editing,deleting]);
  assert(!m.A.state.projects.some(p=>p.id==='one'));
  assert.equal(m.A.state.projects.find(p=>p.id==='two').name,'Concurrent rename');
  assert.equal(m.A.state.sessions.find(s=>s.id==='A').projectId,null);
});
test('confirmed project refresh retries when another write starts before its snapshot returns',async()=>{
  const m=setup(),started=deferred(),release=deferred();let reads=0;
  m.A.form=async()=>({name:'Final rename'});
  m.setHook(async(method,url,body,next)=>{
    const result=await next();
    if(method==='GET'&&url==='/api/state'&&++reads===1){started.resolve();await release.promise;}
    return result;
  });
  const editing=row(m,'edit-project','two');await started.promise;
  await m.A.request('DELETE','/api/projects/one');release.resolve();await editing;
  assert.equal(reads,2);assert(!m.A.state.projects.some(p=>p.id==='one'));
  assert.equal(m.A.state.sessions.find(s=>s.id==='A').projectId,null);
});
test('failed project mutation releases refresh gating for a later successful operation',async()=>{
  const m=setup();m.A.form=async()=>({name:'After failure'});
  m.setHook(async(method,url,body,next)=>{if(method==='DELETE')throw Error('failed delete');return next();});
  await assert.rejects(()=>row(m,'delete-project','one'),/failed delete/);
  await row(m,'edit-project','two');
  assert.equal(m.A.state.projects.find(p=>p.id==='two').name,'After failure');
  assert(m.A.state.projects.some(p=>p.id==='one'));
});
for(const operation of ['edit','delete'])test(`${operation} from settings refreshes only sidebar and preserves unsaved fields`,async()=>{
  const m=setup();m.A.setSetting('providers');
  m.get('#settings-provider-key').value='synthetic unsaved input';
  m.get('#main-view').innerHTML='settings form must survive';const writes=m.renders();
  m.A.form=async()=>({name:'Sidebar rename'});
  await row(m,`${operation}-project`,'two');
  const sidebar=m.get('.project-list').innerHTML;
  if(operation==='edit')assert(sidebar.includes('Sidebar rename'));
  else assert(!sidebar.includes('data-project-id="two"'));
  assert.equal(m.renders(),writes);assert.equal(m.get('#main-view').innerHTML,'settings form must survive');
  assert.equal(m.get('#settings-provider-key').value,'synthetic unsaved input');
});
for(const remaining of [true,false])test(`deleting the current empty chat project preserves its complete draft; other project=${remaining}`,async()=>{
  const m=setup();m.navigate('','one');const expected=await m.fullDraft('Unsent project body');
  if(!remaining)m.backend.projects=m.backend.projects.filter(p=>p.id==='one');
  await row(m,'delete-project','one');
  assert.equal(m.A.currentSession,'');assert.equal(m.A.currentProject,'');
  assert.deepEqual(plain(m.T.getDraft()),expected);assert.equal(m.get('#message-input').value,expected.text);
  assert.equal(m.T.getSaved('new:one'),undefined,'deleted project must not trap an unreachable draft');
});
test('deleting a background project makes its saved unsent draft recoverable without overwriting the current one',async()=>{
  const m=setup();m.navigate('','two');const recovered=await m.fullDraft('Background project body');
  m.navigate('A');const current=await m.fullDraft('Current A draft');
  await row(m,'delete-project','two');
  assert.deepEqual(plain(m.T.getDraft()),current);assert.equal(m.A.currentSession,'A');
  m.navigate('','');assert.deepEqual(plain(m.T.getDraft()),recovered);
  assert.equal(m.T.getSaved('new:two'),undefined);
});
test('late created-session POST does not restore the deleted binding if its follow-up refresh fails',async()=>{
  const m=setup(),started=deferred(),release=deferred();let failRead=false;
  m.setHook(async(method,url,body,next)=>{
    if(method==='GET'&&url==='/api/state'&&failRead)throw Error('temporary refresh failure');
    const result=await next();
    if(method==='POST'&&url==='/api/sessions'){started.resolve();await release.promise;}
    return result;
  });
  const creating=m.T.newChat();await started.promise;await row(m,'delete-project','one');
  assert.equal(m.A.state.sessions.find(s=>s.id==='created').projectId,null);
  failRead=true;release.resolve();await assert.rejects(()=>creating,/temporary refresh failure/);
  assert.equal(m.A.state.sessions.find(s=>s.id==='created').projectId,null);
  assert(!m.A.state.projects.some(p=>p.id==='one'));
});
test('choose directory after project deletion binds the retained session to the new project',async()=>{
  const m=setup();await row(m,'delete-project','one');m.bridge.selectDirectory=async()=>'/fixed/selected-work';
  m.setHook(async(method,url,body,next)=>{
    if(method==='POST'&&url==='/api/projects'){const p={id:'selected-work',...body};m.backend.projects.push(p);return plain(p);}
    if(url.startsWith('/api/files?'))return {files:[]};
    return next();
  });
  await m.T.chooseDirectory();
  assert.equal(m.A.currentSession,'A');assert.equal(m.A.currentProject,'selected-work');
  assert.equal(m.A.state.sessions.find(s=>s.id==='A').projectId,'selected-work');
  assert.equal(m.A.state.projects.find(p=>p.id==='selected-work').directory,'/fixed/selected-work');
});
test('directory picker freezes the target and refuses to retarget after navigation',async()=>{
  const m=setup(),picked=deferred();m.bridge.selectDirectory=()=>picked.promise;
  const choosing=m.T.chooseDirectory();m.navigate('B');picked.resolve('/wrong-target');
  await assert.rejects(()=>choosing,/切换/);
  assert.equal(m.calls.length,0);assert.equal(m.A.currentProject,'two');
});
test('recovering a deleted-project draft cycles conflicts without losing either draft',async()=>{
  const m=setup();m.navigate('','');const personal=await m.fullDraft('Personal unsent');
  m.navigate('','one');const removed=await m.fullDraft('Deleted project unsent');
  await row(m,'delete-project','one');
  assert.deepEqual(plain(m.T.getDraft()),personal);
  assert(m.get('.project-list').innerHTML.includes('data-action="recover-draft"'));
  await row(m,'recover-draft','');assert.deepEqual(plain(m.T.getDraft()),removed);
  await row(m,'recover-draft','');assert.deepEqual(plain(m.T.getDraft()),personal);
});
for(const operation of ['newChat','sendMessage'])test(`${operation} from an explicitly unbound context cannot inherit another project`,async()=>{
  const m=setup();m.navigate('','');m.edit('Personal message');
  m.setHook(async(method,url,body,next)=>{
    if(method==='POST'&&url==='/api/sessions'&&body.projectId===undefined)body.projectId='one';
    return next();
  });
  await (operation==='newChat'?m.T.newChat():m.T.sendMessage('Personal message'));
  const created=m.A.state.sessions.find(s=>s.id===m.A.currentSession);
  assert.equal(created.projectId,'');assert.equal(m.A.currentProject,'');
  assert.equal(m.calls.find(c=>c.method==='POST'&&c.url==='/api/sessions').body.projectId,'');
});
for(const reader of ['poll','open','state'])test(`late ${reader} read cannot erase a newly chosen directory binding`,async()=>{
  const m=setup(),started=deferred(),release=deferred();
  await row(m,'delete-project','one');
  m.A.state.sessions.find(s=>s.id==='A').running=true;
  m.backend.sessions.find(s=>s.id==='A').running=true;
  m.bridge.selectDirectory=async()=>'/fixed/selected-work';
  let delayed=false,reading;
  m.setHook(async(method,url,body,next)=>{
    if(url==='/api/subagent-runs')return [];
    if(method==='POST'&&url==='/api/projects'){
      const project={id:'selected-work',...body};m.backend.projects.push(project);return plain(project);
    }
    if(url.startsWith('/api/files?'))return {files:[]};
    // Start the old read AFTER project creation, but before this session PATCH.
    // A read spanning the earlier project POST is already protected by the old code.
    if(method==='PATCH'&&url==='/api/sessions/A'){
      reading=reader==='poll'?m.T.poll():reader==='open'?m.T.openSession('A'):m.A.reload();
      await started.promise;
    }
    const result=await next();
    const target=reader==='state'?'/api/state':'/api/sessions/A';
    if(method==='GET'&&url===target&&!delayed){delayed=true;started.resolve();await release.promise;}
    return result;
  });
  await m.T.chooseDirectory();
  assert.equal(m.A.state.sessions.find(s=>s.id==='A').projectId,'selected-work');
  release.resolve();await reading;
  assert.equal(m.A.state.sessions.find(s=>s.id==='A').projectId,'selected-work');
  assert.equal(m.A.currentProject,'selected-work');
  await m.T.poll();
  const button={dataset:{sessionId:'A'},id:'',hasAttribute:()=>false,
    classList:{contains:()=>false},closest:()=>null};
  await m.T.click({target:{closest:selector=>selector==='button'?button:null},preventDefault(){}});
  assert.equal(m.A.currentProject,'selected-work','reopening the retained session keeps directory context');
});
test('failed session binding releases the project-read barrier for later refreshes',async()=>{
  const m=setup();
  m.setHook(async(method,url,body,next)=>{
    if(method==='PATCH'&&url==='/api/sessions/A'&&body.projectId)throw Error('binding rejected');
    return next();
  });
  await assert.rejects(()=>m.A.request('PATCH','/api/sessions/A',{projectId:'two'}),/binding rejected/);
  await m.A.reload({waitForProjects:true});
  assert.equal(m.A.state.sessions.find(s=>s.id==='A').projectId,'one');
});
(async()=>{let failed=0;for(const {name,run} of cases){try{await run();console.log('PASS '+name);}catch(e){failed++;console.error('FAIL '+name+'\n'+e.stack);}}console.log(`project row actions: ${cases.length-failed}/${cases.length} passed`);if(failed)process.exitCode=1;})();
