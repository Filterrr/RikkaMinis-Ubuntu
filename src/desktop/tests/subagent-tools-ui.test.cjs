/* Explicit read-only child tools: offline VM regression, no model/network/IPC. */
'use strict';
const fs=require('node:fs'),path=require('node:path'),vm=require('node:vm'),assert=require('node:assert/strict');
const appPath=process.env.RIKKA_APP_JS||path.join(__dirname,'../renderer/app.js');
const init='  init().catch(err=>{A.toast(err.message);render();});';
const original=fs.readFileSync(appPath,'utf8');assert.equal(original.split(init).length,2);
const source=original.replace(init,'  window.testUI={startSubagent,decideTool,pendingTool,protectToolSession,renderMessages,renderSubagentRuns,composer,switchContext,sendMessage,click,poll,setOpt:value=>{toolOptIn=value;}};');
const plain=x=>x===undefined?undefined:JSON.parse(JSON.stringify(x));
const deferred=()=>{let resolve;const promise=new Promise(r=>resolve=r);return {promise,resolve};};
const revision='a'.repeat(64),identity={sessionId:'child',messageId:'M',approvalId:'P',runId:'tool-R'};
const server=(id='remote')=>({id,name:'Remote '+id,enabled:true,transport:'streamable-http',command:'',args:[],url:'https://'+id+'.example.test/mcp'});
const values=(extra={})=>({task:'read explicitly',modelId:'',thinkingLevel:'',timeoutSeconds:300,...extra});
function setup(){
 const nodes=new Map(),node=()=>({value:'draft',innerHTML:'',outerHTML:'',childElementCount:0,hidden:true,scrollTop:0,scrollHeight:100,clientHeight:100,style:{},dataset:{},addEventListener(){},querySelectorAll:()=>[],querySelector:()=>null,replaceChildren(){},focus(){},classList:{add(){},remove(){},toggle(){},contains:()=>false}});
 const get=s=>{if(!nodes.has(s))nodes.set(s,node());return nodes.get(s);};
 let seq=0;
 const context={window:{rikka:{},crypto:{randomUUID:()=>`uuid-${++seq}`},ReferenceUI:{icon:()=>'',hydrateIcons(){},renderSettings:()=>''}},document:{documentElement:node(),activeElement:null,querySelector:get,querySelectorAll:()=>[],addEventListener(){}},location:{search:'',hash:''},history:{replaceState(){}},URL,URLSearchParams,matchMedia:()=>({addEventListener(){}}),console,setTimeout,clearTimeout,requestAnimationFrame:f=>f()};
 vm.runInNewContext(source,context,{filename:appPath});
 const A=context.window.DesktopApp,T=context.window.testUI,calls=[],forms=[];
 A.state={projects:[{id:'one',directory:'/fixed'},{id:'two',directory:'/other'}],sessions:[{id:'parent',projectId:'one',modelId:'p:m',running:false,messages:[]},{id:'other',projectId:'two',messages:[]}],providers:[{id:'p',name:'Provider',hasKey:true,models:[{id:'m'}]}],settings:{defaultModelId:'p:m'},collections:{agents:[{id:'role',name:'Reader',enabled:true,maxMinutes:5}],groups:[],mcp:[server()]},agentRuns:[]};
 A.currentSession='parent';A.currentProject='one';A.screen='chat';A.toast=x=>A.notice=x;A.render=()=>{};A.reload=async()=>{};
 let hook=null,answer=values();
 function scope(body){return {...plain(body),parentSessionId:A.currentSession||'created',projectId:'one',directory:body.workspaceTools?'/fixed':'',servers:body.mcpRefs.map(ref=>({...plain(A.state.collections.mcp.find(s=>s.id===ref.id)),revision:ref.revision})),toolNames:[...(body.workspaceTools?['file_list','file_read']:[]),...(body.mcpRefs.length?['mcp_resources_list','mcp_resource_read']:[])],scopeRevision:revision};}
 const response=(method,url,body)=>{
  if(url==='/api/mcp/resources/preview')return {servers:body.serverIds.map(id=>({id,name:'Remote '+id,url:server(id).url,revision:'rev-'+id}))};
  if(url.endsWith('/subagent-tools/preview'))return scope(body);
  if(url==='/api/sessions')return {id:'created',projectId:'one',messages:[]};
  if(url.endsWith('/subagent-runs'))return {id:'agent-R',parentSessionId:url.split('/')[3],childSessionId:'child',status:'running',capability:body.toolMode?'read-only-tools':'text-only',task:body.task,timeoutSeconds:body.timeoutSeconds};
  if(method==='GET')return plain(A.state.sessions.find(s=>s.id===url.split('/')[3]));
  return {};
 };
 A.request=async(method,url,body)=>{calls.push({method,url,body:plain(body)});return hook?hook(method,url,body):response(method,url,body);};
 A.form=async f=>{forms.push(f);return f.fields.some(x=>x.name==='confirmSubagentTools')?{confirmSubagentTools:true}:f.fields.some(x=>x.name==='confirmRead')?{confirmRead:true}:plain(answer);};
 function pending(name='file_read'){
  const record={id:'P',runId:'tool-R',name,arguments:{path:'notes.md'},directory:'/fixed',status:'pending',expiresAt:Date.now()+300000,createdAt:1};
  if(name.startsWith('mcp_'))Object.assign(record,{arguments:name==='mcp_resources_list'?{serverId:'remote'}:{serverId:'remote',uri:'custom://full?x=1&y=2'},endpoint:server().url,serverId:'remote',serverName:'Remote'});
  const child={id:'child',kind:'subagent',agentRunId:'agent-R',parentSessionId:'parent',projectId:'one',running:true,messages:[{id:'M',role:'assistant',status:'streaming',toolMode:'read_only',toolInvocations:[record],content:''}]};
  A.state.sessions.push(child);A.state.agentRuns=[{id:'agent-R',childSessionId:'child',parentSessionId:'parent',status:'running',capability:'read-only-tools',remainingMillis:10000}];A.currentSession='child';return {child,message:child.messages[0],record,run:A.state.agentRuns[0]};
 }
 return {A,T,calls,forms,get,pending,scope,response,setAnswer:x=>answer=x,setHook:x=>hook=x};
}
const cases=[],test=(name,fn)=>cases.push({name,fn});
const starts=m=>m.calls.filter(c=>c.url.endsWith('/subagent-runs'));
const scopes=m=>m.calls.filter(c=>c.url.endsWith('/subagent-tools/preview'));
const decisions=m=>m.calls.filter(c=>c.url.endsWith('/decision'));
const enable=(m,extra={})=>m.setAnswer(values({subagentTools:true,workspaceTools:true,...extra}));
test('all child switches default off; ordinary chat tool opt-in is not inherited and default body stays exact',async()=>{
 const m=setup();m.T.setOpt({confirmed:true,workspaceTools:true,writeTools:true,commandTools:true,mcpRefs:[{id:'remote',revision:'rev-remote'}]});
 await m.T.startSubagent('role');assert.equal(m.calls.length,1);assert.deepEqual(Object.keys(starts(m)[0].body).sort(),['agentId','requestId','task','timeoutSeconds']);
 for(const name of ['subagentTools','workspaceTools','subagent_mcp_remote'])assert.equal(m.forms[0].fields.find(f=>f.name===name).value,false);
 assert(!m.forms[0].fields.some(f=>['writeTools','commandTools','attachments','contextRefs'].includes(f.name)));
 assert(m.forms[0].description.includes('默认 text-only'));assert(!m.forms[0].description.includes('不含文件、命令、MCP'));
});
for(const mode of ['file','mcp','combined'])test('exact '+mode+' selection previews scope then reviews unchecked mandatory confirmation before start',async()=>{
 const m=setup();enable(m,{workspaceTools:mode!=='mcp',subagent_mcp_remote:mode!=='file'});await m.T.startSubagent('role');
 const selected={toolMode:'read_only',workspaceTools:mode!=='mcp',mcpRefs:mode==='file'?[]:[{id:'remote',revision:'rev-remote'}]};
 assert.deepEqual(scopes(m)[0].body,selected);assert.deepEqual(starts(m)[0].body,{agentId:'role',task:'read explicitly',requestId:'uuid-1',timeoutSeconds:300,...selected,scopeRevision:revision});
 assert.equal(m.calls.length,mode==='file'?2:3);if(mode!=='file')assert.equal(m.calls[0].url,'/api/mcp/resources/preview');
 const f=m.forms[1],review=f.fields.find(f=>f.name==='subagentToolsReview'),confirm=f.fields.find(f=>f.name==='confirmSubagentTools');assert(review.readOnly);assert.equal(confirm.required,true);assert.equal(confirm.value,false);
 const parsed=JSON.parse(review.value);for(const key of ['parentSessionId','projectId','directory','servers','toolNames','scopeRevision'])assert(Object.hasOwn(parsed,key),key);
 for(const text of ['不是权限或文件内容快照','重启和导入不恢复','每次','固定目录','敏感','副作用'])assert(f.description.includes(text),text);
 assert(m.T.renderSubagentRuns().includes('read-only-tools'));assert(!m.T.renderSubagentRuns().includes('data-action="tool-approve"'));
 m.setAnswer(values({task:'next independent'}));await m.T.startSubagent('role');assert(!Object.hasOwn(starts(m)[1].body,'toolMode'));
});
test('MCP refs canonical ID sorting with no implicit MCP selection',async()=>{
 const m=setup();m.A.state.collections.mcp=[server('z'),server('a')];enable(m,{workspaceTools:false,subagent_mcp_z:true,subagent_mcp_a:true});await m.T.startSubagent('role');assert.deepEqual(m.calls[0].body,{serverIds:['a','z']});assert.deepEqual(starts(m)[0].body.mcpRefs,[{id:'a',revision:'rev-a'},{id:'z',revision:'rev-z'}]);
});
for(const answer of [null,{}, {confirmSubagentTools:false}])test('second confirmation cancel/fail closed '+JSON.stringify(answer),async()=>{
 const m=setup();enable(m);const form=m.A.form;m.A.form=async f=>f.fields.some(x=>x.name==='confirmSubagentTools')?answer:form(f);
 if(answer===null)await m.T.startSubagent('role');else await assert.rejects(()=>m.T.startSubagent('role'),/明确确认/);assert.equal(starts(m).length,0);
});
for(const extra of [{workspaceTools:true},{subagent_mcp_remote:true},{subagentTools:true},{subagentTools:true,workspaceTools:'true'}])test('empty or switched-off selection rejected '+JSON.stringify(extra),async()=>{
 const m=setup();m.setAnswer(values(extra));await assert.rejects(()=>m.T.startSubagent('role'),/显式开启|至少选择/);assert.equal(m.calls.length,0);
});
test('more than four refs rejected before previews',async()=>{
 const m=setup();m.A.state.collections.mcp=Array.from({length:5},(_,i)=>server('s'+i));enable(m,Object.fromEntries(m.A.state.collections.mcp.map(s=>['subagent_mcp_'+s.id,true])));await assert.rejects(()=>m.T.startSubagent('role'),/最多选择 4/);assert.equal(m.calls.length,0);
});
for(const phase of ['first','mcp','scope','second'])for(const mutation of ['B','A-B-A','settings','directory','mcp-url','mcp-revision','parent-project'])test(`stale ${phase} rejects ${mutation}`,async()=>{
 const m=setup(),gate=deferred(),entered=deferred();enable(m,{subagent_mcp_remote:true});
 const form=m.A.form;
 if(phase==='first'||phase==='second')m.A.form=async f=>{
  if(f.fields.some(x=>x.name===(phase==='first'?'task':'confirmSubagentTools'))){entered.resolve();return gate.promise;}
  return form(f);
 };
 else m.setHook(async(method,url,body)=>{
  if(url===(phase==='mcp'?'/api/mcp/resources/preview':'/api/sessions/parent/subagent-tools/preview')){entered.resolve();return gate.promise;}
  return m.response(method,url,body);
 });
 const task=m.T.startSubagent('role');await entered.promise;
 if(mutation==='B'||mutation==='A-B-A'){m.T.switchContext('other','two');if(mutation==='A-B-A')m.T.switchContext('parent','one');}
 else if(mutation==='settings')m.A.setSetting('providers');
 else if(mutation==='directory')m.A.state.projects[0].directory='/replacement';
 else if(mutation==='parent-project')m.A.state.sessions[0].projectId='two';
 else if(mutation==='mcp-url')m.A.state.collections.mcp[0].url='https://changed.example.test/mcp';
 else m.A.state.collections.mcp[0].revision='changed';
 gate.resolve(phase==='first'?values({subagentTools:true,workspaceTools:true,subagent_mcp_remote:true}):phase==='second'?{confirmSubagentTools:true}:phase==='mcp'?m.response('POST','/api/mcp/resources/preview',{serverIds:['remote']}):m.scope({toolMode:'read_only',workspaceTools:true,mcpRefs:[{id:'remote',revision:'rev-remote'}]}));
 await assert.rejects(()=>task,/切换|变化/);assert.equal(starts(m).length,0);
});
for(const [label,change] of [
 ['parent',s=>s.parentSessionId='other'],['project',s=>s.projectId='two'],['mode',s=>s.toolMode='approved'],['file scope',s=>s.workspaceTools=false],['refs',s=>s.mcpRefs=[]],['revision',s=>s.scopeRevision='BAD'],['directory',s=>s.directory=''],['servers',s=>s.servers=[]],['endpoint',s=>s.servers[0].url='https://evil.test/mcp'],['server revision',s=>s.servers[0].revision='different'],['extra host tool',s=>s.toolNames.push('shell_execute')],['missing tool',s=>s.toolNames.pop()],
])test('scope response rejects tampered '+label,async()=>{
 const m=setup();enable(m,{subagent_mcp_remote:true});m.setHook((method,url,body)=>{const out=m.response(method,url,body);if(url.endsWith('/subagent-tools/preview'))change(out);return out;});await assert.rejects(()=>m.T.startSubagent('role'),/预览身份或范围/);assert.equal(starts(m).length,0);
});
test('lost response retries exact requestId, refs and scopeRevision without re-preview; fresh accepted start gets new ID',async()=>{
 const m=setup();enable(m,{subagent_mcp_remote:true});let attempts=0;
 m.setHook((method,url,body)=>{if(url.endsWith('/subagent-runs')&&++attempts===1)throw Error('connection lost');return m.response(method,url,body);});
 await assert.rejects(()=>m.T.startSubagent('role'),/connection lost/);await m.T.startSubagent('role');assert.deepEqual(starts(m)[0].body,starts(m)[1].body);assert.equal(scopes(m).length,1);assert.equal(m.forms.filter(f=>f.fields.some(x=>x.name==='confirmSubagentTools')).length,2);
 await m.T.startSubagent('role');assert.notEqual(starts(m)[2].body.requestId,starts(m)[1].body.requestId);assert.equal(scopes(m).length,2);
});
test('cancelled preview is not an unknown submitted request and can review a changed directory',async()=>{
 const m=setup();enable(m);const form=m.A.form;let cancelled=false;
 m.A.form=async f=>{if(f.fields.some(x=>x.name==='confirmSubagentTools')&&!cancelled){cancelled=true;return null;}return form(f);};
 await m.T.startSubagent('role');assert.equal(starts(m).length,0);assert.equal(scopes(m).length,1);
 m.A.state.projects[0].directory='/new-directory';
 m.setHook((method,url,body)=>{const value=m.response(method,url,body);if(url.endsWith('/subagent-tools/preview')){value.directory='/new-directory';value.scopeRevision='b'.repeat(64);}return value;});
 await m.T.startSubagent('role');assert.equal(scopes(m).length,2);assert.equal(starts(m).length,1);assert.equal(starts(m)[0].body.scopeRevision,'b'.repeat(64));
});
test('definite local admission rejection releases stale revision for new review and request identity',async()=>{
 const m=setup();enable(m);let attempts=0,previews=0;
 m.setHook((method,url,body)=>{if(url.endsWith('/subagent-runs')&&++attempts===1)throw Object.assign(Error('Scope changed'),{httpStatus:409});const value=m.response(method,url,body);if(url.endsWith('/subagent-tools/preview')&&++previews===2)value.scopeRevision='c'.repeat(64);return value;});
 await assert.rejects(()=>m.T.startSubagent('role'),/Scope changed/);await m.T.startSubagent('role');
 assert.equal(scopes(m).length,2);assert.notEqual(starts(m)[0].body.requestId,starts(m)[1].body.requestId);assert.equal(starts(m)[1].body.scopeRevision,'c'.repeat(64));
});
for(const status of [undefined,500,503])test('transport or server uncertainty retains exact scope rather than silently renewing '+status,async()=>{
 const m=setup();enable(m);let attempts=0;
 m.setHook((method,url,body)=>{if(url.endsWith('/subagent-runs')&&++attempts===1)throw Object.assign(Error('uncertain'),status?{httpStatus:status}:{});return m.response(method,url,body);});
 await assert.rejects(()=>m.T.startSubagent('role'),/uncertain/);await m.T.startSubagent('role');assert.equal(scopes(m).length,1);assert.deepEqual(starts(m)[0].body,starts(m)[1].body);
});
test('unknown result retry cannot silently bind changed directory/MCP to same request',async()=>{
 const m=setup();enable(m,{subagent_mcp_remote:true});m.setHook((method,url,body)=>{if(url.endsWith('/subagent-runs'))throw Error('lost');return m.response(method,url,body);});await assert.rejects(()=>m.T.startSubagent('role'),/lost/);
 m.A.state.collections.mcp[0].url='https://replacement.test/mcp';await assert.rejects(()=>m.T.startSubagent('role'),/未知结果请求不能扩大/);assert.equal(starts(m).length,1);assert.equal(scopes(m).length,1);
});
test('changed explicit choice uses fresh request and reviewed revision, never reuses uncertain broader scope',async()=>{
 const m=setup();enable(m);m.setHook((method,url,body)=>{if(url.endsWith('/subagent-runs'))throw Error('lost');return m.response(method,url,body);});await assert.rejects(()=>m.T.startSubagent('role'),/lost/);enable(m,{workspaceTools:false,subagent_mcp_remote:true});await assert.rejects(()=>m.T.startSubagent('role'),/lost/);assert.notEqual(starts(m)[0].body.requestId,starts(m)[1].body.requestId);assert.equal(starts(m)[1].body.workspaceTools,false);assert.equal(scopes(m).length,2);
});
test('double-click lock extends through scope preview',async()=>{
 const m=setup(),gate=deferred(),entered=deferred();enable(m);m.setHook(async(method,url,body)=>{if(url.endsWith('/subagent-tools/preview')){entered.resolve();return gate.promise;}return m.response(method,url,body);});const task=m.T.startSubagent('role');await entered.promise;await m.T.startSubagent('role');assert.equal(m.forms.length,1);gate.resolve(m.scope({toolMode:'read_only',workspaceTools:true,mcpRefs:[]}));await task;assert.equal(starts(m).length,1);
});
test('explicit new parent is created before scope preview and remains tool-free itself',async()=>{
 const m=setup();m.A.currentSession='';enable(m,{createParent:true});await m.T.startSubagent('role');assert.equal(m.calls[0].url,'/api/sessions');assert.equal(m.calls[1].url,'/api/sessions/created/subagent-tools/preview');assert.equal(m.calls[2].url,'/api/sessions/created/subagent-runs');assert(!Object.hasOwn(m.calls[0].body,'toolMode'));
});
for(const tool of ['file_list','file_read','mcp_resources_list','mcp_resource_read'])test('real linked running read-only child approves '+tool+' once with full identity/parameters',async()=>{
 const m=setup(),p=m.pending(tool);assert(m.T.pendingTool(identity));assert(m.T.renderMessages().includes('data-action="tool-approve"'));assert(!m.T.composer().includes('message-input'));
 await m.T.decideTool(identity,'approve');assert.equal(decisions(m).length,1);assert.deepEqual(decisions(m)[0].body,{decision:'approve',runId:'tool-R'});
 const review=JSON.parse(m.forms[0].fields.find(f=>f.name==='toolReview').value);assert.deepEqual(review.arguments,plain(p.record.arguments));assert.equal(review.sessionId,'child');assert.equal(review.messageId,'M');assert.equal(review.approvalId,'P');assert.equal(review.runId,'tool-R');if(tool.startsWith('mcp_'))assert.equal(review.endpoint,server().url);
 const confirm=m.forms[0].fields.find(f=>f.name==='confirmRead');assert.equal(confirm.value,false);assert.equal(confirm.required,true);
 await m.T.decideTool(identity,'approve');assert.equal(decisions(m).length,1);assert(!m.T.renderMessages().includes('data-action="tool-approve"'));
});
for(const [label,mutate] of [
 ['text-only',p=>p.run.capability='text-only'],['complete',p=>p.run.status='complete'],['stopped',p=>p.run.status='stopped'],['interrupted',p=>p.run.status='interrupted'],['imported record',p=>p.record.imported=true],['imported message',p=>p.message.imported=true],['imported child',p=>p.child.imported=true],['imported run',p=>p.run.imported=true],['missing mode',p=>delete p.message.toolMode],['host mode',p=>p.message.toolMode='approved'],['mismatched run id',p=>p.run.id='fake'],['mismatched child agentRunId',p=>p.child.agentRunId='fake'],['mismatched child link',p=>p.run.childSessionId='other'],['mismatched parent link',p=>p.run.parentSessionId='other'],['missing parent link',p=>delete p.child.parentSessionId],['different parent project',p=>p.child.projectId='two'],['not running session',p=>p.child.running=false],['terminal message',p=>p.message.status='complete'],['expired',p=>p.record.expiresAt=1],['file_write',p=>p.record.name='file_write'],['shell_execute',p=>p.record.name='shell_execute'],['unknown tool',p=>p.record.name='terminal'],['automation',p=>p.child.kind='automation'],['bad mcp identity',p=>{p.record.name='mcp_resource_read';p.record.arguments={serverId:'remote',uri:'x'};}],
])test('cannot approve forged/stale child '+label,async()=>{
 const m=setup(),p=m.pending();mutate(p);assert.equal(m.T.pendingTool(identity),null);assert(!m.T.renderMessages().includes('data-action="tool-approve"'));await m.T.decideTool(identity,'approve');await m.T.decideTool(identity,'deny');assert.equal(decisions(m).length,0);
});
for(const what of ['arguments','directory','run-link','capability','terminal','mode','imported','project','mcp-config','A-B-A','settings'])test('approval modal rechecks '+what+' snapshot and navigation',async()=>{
 const m=setup(),p=m.pending(what==='mcp-config'?'mcp_resource_read':'file_read'),gate=deferred(),entered=deferred();m.A.form=async()=>{entered.resolve();return gate.promise;};const task=m.T.decideTool(identity,'approve');await entered.promise;
 if(what==='arguments')p.record.arguments.path='different';else if(what==='directory')p.record.directory='/replacement';else if(what==='run-link')p.run.childSessionId='other';else if(what==='capability')p.run.capability='text-only';else if(what==='terminal')p.run.status='complete';else if(what==='mode')p.message.toolMode='approved';else if(what==='imported')p.record.imported=true;else if(what==='project')m.A.state.projects[0].directory='/replacement';else if(what==='mcp-config')m.A.state.collections.mcp[0].url='https://replacement.test/mcp';else if(what==='settings')m.A.setSetting('providers');else {m.T.switchContext('other','two');m.T.switchContext('child','one');}
 gate.resolve({confirmRead:true});await assert.rejects(()=>task,/切换/);assert.equal(decisions(m).length,0);
});
test('countdown polling does not invalidate a stable reviewed identity',async()=>{
 const m=setup(),p=m.pending();m.A.form=async()=>{p.run.remainingMillis=9000;return {confirmRead:true};};await m.T.decideTool(identity,'approve');assert.equal(decisions(m).length,1);
});
test('409 decision and late GET never revive consumed child approval',async()=>{
 const m=setup(),p=m.pending(),stale=plain(p.child);m.setHook((method,url,body)=>{if(url.endsWith('/decision'))throw Error('409');if(method==='GET')return plain(stale);return m.response(method,url,body);});await assert.rejects(()=>m.T.decideTool(identity,'approve'),/409/);m.A.state.sessions[m.A.state.sessions.findIndex(s=>s.id==='child')]=m.T.protectToolSession(plain(stale));assert.equal(m.T.pendingTool(identity),null);await m.T.decideTool(identity,'approve');assert.equal(decisions(m).length,1);
});
test('deny is single-consumption without an approval dialog',async()=>{
 const m=setup();m.pending();await m.T.decideTool(identity,'deny');await m.T.decideTool(identity,'deny');assert.equal(m.forms.length,0);assert.equal(decisions(m).length,1);assert.equal(decisions(m)[0].body.decision,'deny');
});
test('parent card never approves child and generated child remains unable to send/start even with forged controls',async()=>{
 const m=setup();m.pending();m.A.currentSession='parent';assert(!m.T.renderSubagentRuns().includes('data-action="tool-approve"'));await m.T.decideTool(identity,'approve');assert.equal(m.calls.length,0);m.A.currentSession='child';await m.T.sendMessage('forged');await m.T.startSubagent('role');assert.equal(m.calls.length,0);
});
for(const change of ['status','capability','childSessionId'])test('run-only poll revokes visible child approval after '+change+' drift',async()=>{
 const m=setup(),p=m.pending();m.get('.messages-content').innerHTML=m.T.renderMessages();assert(m.get('.messages-content').innerHTML.includes('data-action="tool-approve"'));
 const next={...p.run,[change]:change==='status'?'complete':change==='capability'?'text-only':'other'};
 m.setHook((method,url,body)=>url==='/api/subagent-runs'?[next]:m.response(method,url,body));await m.T.poll();assert(!m.get('.messages-content').innerHTML.includes('data-action="tool-approve"'));
});
(async()=>{let failed=0;for(const {name,fn} of cases){try{await fn();console.log('PASS '+name);}catch(e){failed++;console.error('FAIL '+name,e);}}console.log(`subagent tools UI: ${cases.length-failed}/${cases.length} passed; ${failed} failed (offline VM, not native GUI)`);if(failed)process.exitCode=1;})();
