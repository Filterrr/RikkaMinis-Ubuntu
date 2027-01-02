/* Deferred-response regressions against the real settings + app controllers. No network. */
'use strict';
const fs=require('node:fs'),vm=require('node:vm'),path=require('node:path'),assert=require('node:assert/strict');
const renderer=path.join(__dirname,'../renderer');
const clone=x=>JSON.parse(JSON.stringify(x));
const run=(status='running',extra={})=>({id:'r',sourceId:'s',kind:'workflow',name:'Synthetic',status,steps:[{sessionId:'t',name:'First',status:status==='running'?'running':status}],...extra});
const status=(value='running',extra={})=>({available:true,mode:'text-only-app-open',maxActive:4,armed:[],runs:[run(value)],...extra});
const button=(action,id='')=>({dataset:{saction:'automation-'+action,id,runId:'r'},disabled:false});
const deferred=()=>{let resolve;return {promise:new Promise(r=>resolve=r),resolve:v=>resolve(v)};};
function setup(){
  const elements=new Map();
  const get=s=>{if(!elements.has(s))elements.set(s,{value:'',innerHTML:'',outerHTML:'',scrollTop:0,scrollHeight:100,clientHeight:100,addEventListener(){},querySelectorAll:()=>[],classList:{add(){},remove(){},toggle(){}},focus(){}});return elements.get(s);};
  const context={window:{rikka:{},ReferenceUI:{icon:()=>''}},document:{querySelector:get,querySelectorAll:()=>[],addEventListener(){},activeElement:null},location:{search:'',hash:''},URLSearchParams,URL,Intl,matchMedia:()=>({addEventListener(){}}),console,setTimeout,clearTimeout,requestAnimationFrame:f=>f()};
  vm.runInNewContext(fs.readFileSync(path.join(renderer,'settings.js'),'utf8'),context);
  const original=fs.readFileSync(path.join(renderer,'app.js'),'utf8');
  const init='  init().catch(err=>{A.toast(err.message);render();});';
  assert.equal(original.split(init).length,2);
  vm.runInNewContext(original.replace(init,'  window.testAutomation={poll,composer,chatHeader};'),context);
  const A=context.window.DesktopApp,S=context.window.DesktopSettings,T=context.window.testAutomation;
  A.state={projects:[],providers:[],settings:{},sessions:[{id:'t',kind:'automation',automationRunId:'r',running:true,messages:[]}],agentRuns:[],automation:status(),collections:{groups:[],agents:[],mcp:[],memory:[],skills:[]}};
  A.currentSession='t';A.screen='chat';A.setting='workflows';A.render=()=>{};A.toast=message=>{throw Error(message);};
  return {A,S,T,get};
}
const cases=[];const test=(name,fn)=>cases.push([name,fn]);
test('late status read cannot revive a run after confirmed Stop',async()=>{
 const {A,S}=setup(),old=deferred();let count=0;
 A.request=async(method,url)=>{if(method==='POST')return run('stopped');assert.equal(url,'/api/automation/status');return ++count===1?old.promise:status('stopped');};
 const refreshing=S.handleClick(button('refresh'),A);
 await S.handleClick(button('stop','s'),A);
 assert.equal(A.state.automation.runs[0].status,'stopped');old.resolve(status());await refreshing;
 assert.equal(A.state.automation.runs[0].status,'stopped');
});
test('full state reload predating Stop preserves stopped status and records',async()=>{
 const {A,S}=setup(),old=deferred(),snapshot=clone(A.state);
 A.screen='settings';A.request=async(method,url)=>url==='/api/state'?old.promise:method==='POST'?run('stopped'):status('stopped');
 const loading=A.reload({preserveSettings:true});await S.handleClick(button('stop','s'),A);old.resolve(snapshot);await loading;
 assert.equal(A.state.automation.runs[0].status,'stopped');assert.equal(A.state.automationRuns[0].status,'stopped');
});
test('late status read cannot restore a disarmed schedule',async()=>{
 const {A,S}=setup(),old=deferred();A.state.automation.armed=[{sourceId:'s',revision:'old'}];let count=0;
 A.request=async(method,url)=>method==='DELETE'?status():++count===1?old.promise:status();
 const refreshing=S.handleClick(button('refresh'),A);await S.handleClick(button('disarm','s'),A);
 old.resolve(status('running',{armed:[{sourceId:'s',revision:'old'}]}));await refreshing;assert.equal(A.state.automation.armed.length,0);
});
test('late run POST cannot revive a terminal run already observed',async()=>{
 const {A,S}=setup();S.acceptAutomationStatus(A,status('complete'));S.acceptAutomationRun(A,run());assert.equal(A.state.automation.runs[0].status,'complete');
});
test('reads are ordered by admission; a late older snapshot cannot erase a newly observed run',async()=>{
 const {A,S}=setup(),early=S.beginAutomationRead(A),later=S.beginAutomationRead(A);
 S.acceptAutomationStatus(A,status('running',{runs:[run(),run('complete',{id:'new'})]}),later);
 assert.equal(S.acceptAutomationStatus(A,status('running',{runs:[]}),early),false);
 assert(A.state.automation.runs.some(r=>r.id==='new'));
});
test('generation invalidates pre-mutation and during-mutation reads including arms',async()=>{
 const {A,S}=setup(),before=S.beginAutomationRead(A);S.noteAutomationMutation(A);const during=S.beginAutomationRead(A);S.noteAutomationMutation(A);
 assert.equal(S.acceptAutomationStatus(A,status('running',{armed:[{sourceId:'s'}]}),before),false);
 assert.equal(S.acceptAutomationStatus(A,status('running',{armed:[{sourceId:'s'}]}),during),false);assert.equal(A.state.automation.armed.length,0);
});
test('in-flight step terminal status cannot return to pending in another running aggregate',async()=>{
 const {A,S}=setup();S.acceptAutomationRun(A,run('running',{steps:[{sessionId:'t',status:'complete'}]}));S.acceptAutomationRun(A,run('running',{steps:[{sessionId:'t',status:'pending'}]}));
 assert.equal(A.state.automation.runs[0].steps[0].status,'complete');
});
for(const terminal of ['complete','error','stopped','timed_out','interrupted'])test('transcript polls authoritative aggregate '+terminal+' and refreshes only chat chrome',async()=>{
 const {A,T,get}=setup(),calls=[];
 A.request=async(method,url)=>{calls.push(url);if(url==='/api/subagent-runs')return [];if(url==='/api/automation/runs/r')return run(terminal);if(url==='/api/sessions/t')return {...A.state.sessions[0],running:false,messages:[{id:'answer',role:'assistant',status:terminal,content:'real response'}]};throw Error(url);};
 await T.poll();assert.equal(A.state.automation.runs[0].status,terminal);assert(calls.includes('/api/automation/runs/r'));
 assert(!T.composer().includes('执行中'));assert(!T.chatHeader().includes('执行中'));assert(get('#automation-summary').outerHTML.includes('只读自动化步骤'));
});
test('a completed first step never fabricates aggregate completion while second step runs',async()=>{
 const {A,T}=setup();A.request=async(_method,url)=>url==='/api/subagent-runs'?[]:url==='/api/automation/runs/r'?run('running',{steps:[{sessionId:'t',status:'complete'},{sessionId:'t2',status:'running'}]}):{...A.state.sessions[0],running:false,messages:[{id:'m',role:'assistant',status:'complete',content:'step one'}]};
 await T.poll();assert(T.composer().includes('执行中'));assert.equal(A.state.automation.runs[0].status,'running');
});
test('transcript poll never replaces settings secrets or draft nodes',async()=>{
 const {A,T,get}=setup();A.screen='settings';get('#settings-provider-key').value='synthetic-unsaved';get('#main-view').innerHTML='same fields';
 A.request=async(_method,url)=>url==='/api/subagent-runs'?[]:url==='/api/automation/runs/r'?run('complete'):{...A.state.sessions[0],running:false};
 await T.poll();assert.equal(get('#settings-provider-key').value,'synthetic-unsaved');assert.equal(get('#main-view').innerHTML,'same fields');assert.equal(get('#automation-summary').outerHTML,'');
});
(async()=>{let failed=0;for(const [name,fn]of cases){try{await fn();console.log('PASS '+name);}catch(e){failed++;console.error('FAIL '+name+'\n'+e.stack);}}console.log(`automation state: ${cases.length-failed}/${cases.length} passed`);if(failed)process.exitCode=1;})();
