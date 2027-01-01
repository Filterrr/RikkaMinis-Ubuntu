/* Offline VM regression: no model, network, IPC, fixture or third-party DOM dependencies. */
'use strict';
const fs=require('node:fs'),vm=require('node:vm'),assert=require('node:assert/strict'),path=require('node:path');
let source=fs.readFileSync(path.join(__dirname,'../renderer/app.js'),'utf8');
source=source.replace("  init().catch(err=>{A.toast(err.message);render();});",'  window.testUI={startSubagent,stopSubagent,poll,switchContext,saveDraft,getSaved:key=>localDrafts.get(key),sendMessage,composer,chatHeader,renderMessages,renderSubagentRuns,renderWorkspace,click,addDroppedFiles};');
assert(source.includes('window.testUI='));
let sequence=0;
const elements=new Map();
function element(){return {value:'draft',innerHTML:'',outerHTML:'',scrollTop:10,scrollHeight:100,clientHeight:100,addEventListener(){},querySelectorAll:()=>[],classList:{add(){},remove(){},toggle(){}},focus(){}};}
const get=s=>{if(!elements.has(s))elements.set(s,element());return elements.get(s);};
const document={querySelector:get,querySelectorAll:()=>[],addEventListener(){},activeElement:null};
const context={window:{rikka:{},crypto:{randomUUID:()=>`uuid-${++sequence}`},ReferenceUI:{icon:()=>''}},document,location:{search:'',hash:''},URLSearchParams,matchMedia:()=>({addEventListener(){}}),console,setTimeout,clearTimeout,requestAnimationFrame:fn=>fn()};
vm.runInNewContext(source,context,{filename:'app.js'});
const A=context.window.DesktopApp,T=context.window.testUI,realReload=A.reload;
const values=(extra={})=>({task:' explicit task ',modelId:'',thinkingLevel:'',timeoutSeconds:300,...extra});
function reset(){
 elements.clear();
 A.state={providers:[{id:'p',name:'Provider',enabled:true,hasKey:true,models:[{id:'m',name:'Model'}]}],settings:{defaultModelId:'p:m'},collections:{groups:[{id:'g',name:'Group'}],agents:[{id:'a',name:'Analyst',modelId:'group:g',maxMinutes:7,thinkingLevel:'LOW',enabled:true}]},sessions:[{id:'parent',messages:[],modelId:'p:m',running:false}],projects:[],agentRuns:[]};
 A.currentSession='parent';A.currentProject='';A.screen='chat';A.notice='';A.toast=m=>{A.notice=m;};A.render=()=>{throw Error('unexpected full render');};A.reload=async()=>{throw Error('unexpected state reload');};
 const calls=[],forms=[];
 A.form=async f=>{forms.push(f);return values();};
 A.request=async(method,url,body)=>{calls.push({method,url,body});if(url==='/api/sessions')return {id:'new-parent',messages:[]};if(url==='/api/subagent-runs')return A.state.agentRuns.map(r=>({...r}));if(url.endsWith('/stop'))return {...A.state.agentRuns.find(r=>url.includes(`/${r.id}/`)),status:'running'};return {id:'r',parentSessionId:'parent',childSessionId:'child',agentId:'a',status:'running',task:body?.task,timeoutSeconds:body?.timeoutSeconds};};
 return {calls,forms};
}
function click(action,extra={}){const b={dataset:{action,...extra},hasAttribute:()=>false,closest:()=>null,classList:{contains:()=>false}};return T.click({target:{closest:s=>s==='button'?b:null}});}
(async()=>{
 let m=reset();A.form=async f=>{m.forms.push(f);return values({modelId:'group:g',thinkingLevel:'OFF',timeoutSeconds:'61'});};
 await T.startSubagent('a');assert.equal(m.calls.length,1);assert.equal(m.calls[0].url,'/api/sessions/parent/subagent-runs');
 let body=m.calls[0].body;assert.equal(body.task,'explicit task');assert.equal(body.modelId,'group:g');assert.equal(body.thinkingLevel,'OFF');assert.equal(body.timeoutSeconds,61);assert.match(body.requestId,/^uuid-/);
 assert.deepEqual(Object.keys(body).sort(),['agentId','modelId','requestId','task','thinkingLevel','timeoutSeconds'].sort());
 assert(m.forms[0].description.includes('不自动发送父会话历史'));assert(m.forms[0].description.includes('多个配置的服务商'));assert.equal(m.forms[0].fields.find(f=>f.name==='timeoutSeconds').value,420);assert(m.forms[0].fields.find(f=>f.name==='modelId').options.some(o=>o.value==='group:g'));
 m=reset();await T.startSubagent('a');body=m.calls[0].body;assert(!('modelId'in body));assert(!('thinkingLevel'in body));
 // Guard covers the form as well as the asynchronous POST.
 m=reset();let resolveForm;A.form=()=>new Promise(r=>{resolveForm=r;});const pending=T.startSubagent('a');await T.startSubagent('a');assert.equal(m.calls.length,0);resolveForm(values({task:'double click'}));await pending;assert.equal(m.calls.length,1);
 // Unknown POST outcome retains UUID, while a confirmed new launch gets a fresh one.
 m=reset();const ids=[];A.form=async()=>values({task:'lost response'});A.request=async(method,url,body)=>{ids.push(body.requestId);if(ids.length===1)throw Error('connection lost');return {id:'r',status:'running',parentSessionId:'parent'};};
 await assert.rejects(()=>T.startSubagent('a'),/connection lost/);await T.startSubagent('a');assert.equal(ids[0],ids[1]);await T.startSubagent('a');assert.notEqual(ids[1],ids[2]);
 for(const [extra,pattern] of [[{task:'  '},/任务不能为空/],[{timeoutSeconds:0},/整数秒/],[{timeoutSeconds:7201},/整数秒/],[{timeoutSeconds:1.2},/整数秒/],[{timeoutSeconds:'bad'},/整数秒/],[{thinkingLevel:'INVALID'},/思考强度/],[{modelId:'group:gone'},/不可用/]]){
   m=reset();A.form=async()=>values(extra);await assert.rejects(()=>T.startSubagent('a'),pattern);assert.equal(m.calls.length,0);
 }
 m=reset();A.currentSession='';A.form=async()=>values({createParent:false});await assert.rejects(()=>T.startSubagent('a'),/明确确认/);assert.equal(m.calls.length,0);
 m=reset();A.currentSession='';A.form=async f=>{m.forms.push(f);return values({createParent:true});};A.render=()=>{};await T.startSubagent('a');assert.equal(m.calls.length,2);assert.equal(m.calls[0].url,'/api/sessions');assert.equal(m.calls[1].url,'/api/sessions/new-parent/subagent-runs');assert.equal(A.currentSession,'new-parent');assert(!m.calls.some(c=>c.url.endsWith('/messages')));
 m=reset();A.form=async()=>{A.currentSession='other';return values();};await assert.rejects(()=>T.startSubagent('a'),/会话已切换/);assert.equal(m.calls.length,0);
 m=reset();A.state.collections.agents[0].enabled=false;await assert.rejects(()=>T.startSubagent('a'),/停用/);assert.equal(m.calls.length,0);
 m=reset();A.state.agentRuns=Array.from({length:4},(_,i)=>({id:`r${i}`,status:'running'}));await assert.rejects(()=>T.startSubagent('a'),/不排队/);assert.equal(m.calls.length,0);
 // A child is readable only: no mutations via hidden/forged controls or direct send.
 m=reset();A.state.sessions.push({id:'child',kind:'subagent',parentSessionId:'parent',agentRunId:'r',messages:[]});A.currentSession='child';A.state.agentRuns=[{id:'r',childSessionId:'child',parentSessionId:'parent',status:'timed_out',task:'<script>task</script>',error:'<img src=x>',timeoutSeconds:60}];
 assert(T.composer().includes('已超时'));assert(T.composer().includes('返回父会话'));assert(!T.composer().includes('message-input'));assert(!T.composer().includes('<script>'));assert(!T.chatHeader().includes('data-action="more"'));assert(!T.renderMessages().includes('data-prompt='));
 await T.sendMessage('blocked');await T.startSubagent('a');await T.addDroppedFiles([{text(){throw Error('must not read');}}]);
 for(const action of ['stop','more','model','thinking','regenerate','attach'])await click(action);assert.equal(m.calls.length,0);
 // Background runs refresh even with an idle parent; settings/form DOM is never replaced.
 m=reset();A.screen='settings';get('#settings-provider-key').value='unsaved';get('#main-view').innerHTML='settings edit';get('#workspace-content').innerHTML='unchanged';
 A.state.sessions[0].running=true;A.request=async(method,url)=>{m.calls.push({method,url});if(url==='/api/subagent-runs')return [{id:'background',parentSessionId:'other',status:'running',remainingMillis:9000}];return {...A.state.sessions[0],running:false};};
 await T.poll();assert.equal(A.state.agentRuns[0].id,'background');assert.equal(get('#settings-provider-key').value,'unsaved');assert.equal(get('#main-view').innerHTML,'settings edit');assert.equal(get('#workspace-content').innerHTML,'unchanged');
 m.calls.length=0;await T.poll();assert.equal(m.calls[0].url,'/api/subagent-runs');assert.equal(m.calls.length,1);
 m=reset();A.state.agentRuns=[{id:'r',parentSessionId:'parent',status:'running',agentName:'<img>',task:'<script>task</script>',remainingMillis:1900,timeoutSeconds:60},{id:'other',parentSessionId:'other',status:'running',task:'not this parent'}];
 let html=T.renderSubagentRuns();assert(html.includes('剩余 2 秒'));assert(!html.includes('<img>'));assert(!html.includes('<script>'));assert(!html.includes('not this parent'));
 await T.stopSubagent('r');await T.stopSubagent('r');assert.equal(m.calls.length,1);assert.equal(m.calls[0].url,'/api/subagent-runs/r/stop');assert(T.renderSubagentRuns().includes('正在停止'));
 A.reload=async()=>{};await click('stop');assert.equal(m.calls[1].url,'/api/sessions/parent/stop');
 // The parent graph is retained: even forged delete values cannot remove it.
 m=reset();A.state.agentRuns=[{id:'r',parentSessionId:'parent',status:'complete'}];A.form=async f=>{m.forms.push(f);return {title:'x',action:'delete'};};await click('more');assert(m.forms[0].description.includes('不可删除'));assert(!m.forms[0].fields.find(f=>f.name==='action').options.some(o=>o.value==='delete'));assert.equal(m.calls.length,0);
 m=reset();A.state.sessions=[{id:'child',kind:'subagent',parentSessionId:'parent',agentRunId:'r',messages:[{id:'answer',role:'assistant',status:'stopped',content:''}]}];A.currentSession='child';A.state.agentRuns=[{id:'r',childSessionId:'child',parentSessionId:'parent',status:'timed_out'}];assert(T.renderMessages().includes('已超时'));assert(!T.renderMessages().includes('stream-loading'));assert(!T.renderMessages().includes('data-action="regenerate"'));
 // Opening a child and returning to its parent only read sessions.
 m=reset();A.state.agentRuns=[{id:'r',parentSessionId:'parent',childSessionId:'child',status:'complete'}];let views=[];A.navigate=view=>{views.push(view);A.screen=view;};A.request=async(method,url)=>{m.calls.push({method,url});return url.endsWith('/child')?{id:'child',kind:'subagent',parentSessionId:'parent',agentRunId:'r',messages:[]}:{id:'parent',messages:[]};};await click('open-subagent',{runId:'r'});assert.equal(A.currentSession,'child');await click('return-parent');assert.equal(A.currentSession,'parent');assert(m.calls.every(c=>c.method==='GET'));assert.deepEqual(views,['chat','chat']);
 // Idle-parent task updates replace the run list, not role cards or the full workspace.
 m=reset();get('#workspace-content').innerHTML='role cards stay';A.request=async(method,url)=>{m.calls.push({method,url});return [{id:'r',agentId:'a',parentSessionId:'parent',status:'running',task:'background task',timeoutSeconds:60,remainingMillis:1000}];};await T.poll();assert(get('#subagent-runs').innerHTML.includes('background task'));assert.equal(get('#workspace-content').innerHTML,'role cards stay');assert.equal(m.calls.length,1);
 // A stable tick writes no visible chat/workspace subtree.
 m=reset();get('#workspace-content').innerHTML='stable';await T.poll();assert.equal(get('#workspace-content').innerHTML,'stable');assert.equal(m.calls[0].url,'/api/subagent-runs');
 // A GET admitted before a local start must not erase the confirmed POST result.
 m=reset();let releaseOld;const startedRuns=new Promise(resolve=>{releaseOld=resolve;});const realStart=A.request;
 A.request=async(method,url,body)=>url==='/api/subagent-runs'?startedRuns:realStart(method,url,body);
 const oldStartPoll=T.poll();await T.startSubagent('a');assert.equal(A.state.agentRuns[0].id,'r');
 const confirmedMarkup=get('#workspace-content').innerHTML;assert(confirmedMarkup.includes('explicit task'));
 releaseOld([]);await oldStartPoll;assert.equal(A.state.agentRuns[0]?.id,'r','old GET cannot erase new task');assert.equal(get('#workspace-content').innerHTML,confirmedMarkup,'old GET must not replace the rendered task list');
 A.request=async()=>[{id:'r',parentSessionId:'parent',status:'complete',task:'explicit task',timeoutSeconds:300}];await T.poll();assert.equal(A.state.agentRuns[0].status,'complete','next tick must still work');
 // A GET admitted before Stop cannot regress stopped history to running.
 m=reset();A.state.agentRuns=[{id:'r',parentSessionId:'parent',status:'running',task:'stop race',timeoutSeconds:30}];
 let releaseStop;const oldRuns=new Promise(resolve=>{releaseStop=resolve;});
 A.request=async(method,url)=>url==='/api/subagent-runs'?oldRuns:{id:'r',parentSessionId:'parent',status:'stopped',task:'stop race',timeoutSeconds:30};
 const oldStopPoll=T.poll();await T.stopSubagent('r');assert.equal(A.state.agentRuns[0].status,'stopped');
 releaseStop([{id:'r',parentSessionId:'parent',status:'running',task:'stop race'}]);await oldStopPoll;assert.equal(A.state.agentRuns[0].status,'stopped','old GET cannot resurrect stopped task');
 A.request=async()=>[{id:'r',parentSessionId:'parent',status:'stopped',task:'stop race',timeoutSeconds:30}];await T.poll();assert.equal(A.state.agentRuns[0].status,'stopped');
 // Full-state reloads also keep newer local results and invalidate older poll snapshots.
 m=reset();A.screen='settings';A.reload=realReload;let releaseState;const staleState=JSON.parse(JSON.stringify(A.state));const startRequest=A.request;
 A.request=async(method,url,body)=>url==='/api/state'?new Promise(resolve=>{releaseState=resolve;}):startRequest(method,url,body);
 const oldReload=A.reload({preserveSettings:true});await T.startSubagent('a');releaseState(staleState);await oldReload;
 assert.equal(A.state.agentRuns[0]?.id,'r','old full state cannot erase a newer confirmed task');
 m=reset();A.screen='settings';A.reload=realReload;A.state.agentRuns=[{id:'r',parentSessionId:'parent',status:'running'}];let releaseBeforeReload;
 A.request=async(method,url)=>url==='/api/subagent-runs'?new Promise(resolve=>{releaseBeforeReload=resolve;}):{...A.state,agentRuns:[{id:'r',parentSessionId:'parent',status:'complete'}]};
 const beforeReloadPoll=T.poll();await A.reload({preserveSettings:true});releaseBeforeReload([{id:'r',parentSessionId:'parent',status:'running'}]);await beforeReloadPoll;
 assert.equal(A.state.agentRuns[0].status,'complete','poll predating a newer full reload cannot regress it');
 m=reset();A.screen='settings';A.reload=realReload;A.state.agentRuns=[{id:'r',parentSessionId:'parent',status:'running'}];let releaseAfterPoll;
 const beforeTerminalState=JSON.parse(JSON.stringify(A.state));
 A.request=async(method,url)=>url==='/api/state'?new Promise(resolve=>{releaseAfterPoll=resolve;}):[{id:'r',parentSessionId:'parent',status:'complete'}];
 const reloadBeforePoll=A.reload({preserveSettings:true});await T.poll();assert.equal(A.state.agentRuns[0].status,'complete');
 releaseAfterPoll(beforeTerminalState);await reloadBeforePoll;assert.equal(A.state.agentRuns[0].status,'complete','full reload predating a new poll must not regress terminal state');
 m=reset();A.screen='settings';let releaseStartResponse;const postPending=new Promise(resolve=>{releaseStartResponse=resolve;});
 A.request=async(method,url)=>url==='/api/subagent-runs'?[{id:'late',parentSessionId:'parent',status:'complete',task:'explicit task'}]:postPending;
 const delayedStart=T.startSubagent('a');await Promise.resolve();await T.poll();assert.equal(A.state.agentRuns[0].status,'complete');
 releaseStartResponse({id:'late',parentSessionId:'parent',status:'running',task:'explicit task'});await delayedStart;
 assert.equal(A.state.agentRuns[0].status,'complete','late POST response cannot resurrect a terminal task');
 // A pre-create full reload must preserve the accepted parent, including while start POST waits.
 for(const pendingStart of [false,true]){
   m=reset();A.state.sessions=A.state.sessions.filter(s=>s.id!=='new-parent');A.currentSession='';A.screen='settings';A.reload=realReload;A.form=async()=>values({createParent:true,task:`created-parent-${pendingStart}`});
   const oldSnapshot=JSON.parse(JSON.stringify(A.state));let releaseGraph,releaseRun,runAdmitted;
   const runWaiting=new Promise(resolve=>{runAdmitted=resolve;});const initialRequest=A.request;
   A.request=async(method,url,body)=>{
     if(url==='/api/state')return new Promise(resolve=>{releaseGraph=resolve;});
     if(url.endsWith('/subagent-runs')&&pendingStart){runAdmitted();return new Promise(resolve=>{releaseRun=resolve;});}
     return initialRequest(method,url,body);
   };
   const staleGraph=A.reload({preserveSettings:true});const starting=T.startSubagent('a');
   if(pendingStart)await runWaiting;else await starting;
   const parent=A.state.sessions.find(s=>s.id==='new-parent');assert(parent,'parent POST accepted');
   if(!pendingStart){get('#message-input').value='parent unsent draft';T.saveDraft();}
   get('#settings-provider-key').value='unsaved graph secret';get('#main-view').innerHTML='settings unchanged';
   releaseGraph(JSON.parse(JSON.stringify(oldSnapshot)));await staleGraph;
   assert(A.state.sessions.some(s=>s.id==='new-parent'),`old state retains accepted parent (start pending=${pendingStart})`);
   assert.equal(get('#settings-provider-key').value,'unsaved graph secret');assert.equal(get('#main-view').innerHTML,'settings unchanged');
   if(pendingStart){releaseRun({id:'created-run',parentSessionId:'new-parent',childSessionId:'created-child',status:'running'});await starting;}
   else {assert.equal(A.currentSession,'new-parent');assert.equal(T.getSaved('new-parent').text,'parent unsent draft');assert.equal(A.state.agentRuns[0].id,'r');}
   // A subsequent authoritative response wins over the local creation payload.
   const newer={...A.state,sessions:[...oldSnapshot.sessions.filter(s=>s.id!=='new-parent'),{...parent,title:'server newer',messages:[{role:'assistant',content:'newer'}]}]};
   A.request=async()=>newer;await A.reload({preserveSettings:true});assert.equal(A.state.sessions.find(s=>s.id==='new-parent').title,'server newer');
   // Creation protection is request-scoped, not a permanent resurrection cache.
   A.request=async()=>({...oldSnapshot});await A.reload({preserveSettings:true});assert(!A.state.sessions.some(s=>s.id==='new-parent'));
 }
 console.log('PASS subagent UI: explicit payload, UUID retries/double-click guard, validation, parent creation, child read-only, scoped stops, idle-parent/settings polling, budgets, parent deletion guard, escaping, stable DOM, bidirectional stale start/stop/reload/poll rejection and recovery');
})().catch(e=>{console.error(e);process.exitCode=1;});
