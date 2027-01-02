/* Host scopes offline renderer regression. No real host command, model, network or file mutation. */
'use strict';
const fs=require('node:fs'),path=require('node:path'),vm=require('node:vm'),assert=require('node:assert/strict');
const {parseFragment}=require('parse5');
const appPath=process.env.RIKKA_APP_JS||path.join(__dirname,'../renderer/app.js');
const init='  init().catch(err=>{A.toast(err.message);render();});';
const original=fs.readFileSync(appPath,'utf8');assert.equal(original.split(init).length,2);
const source=original.replace(init,`  window.testUI={toggleToolMode,decideTool,pendingTool,renderMessages,composer,sendMessage,saveDraft,switchContext,showForm,setAttachments:items=>{attachments=items;},getOpt:()=>toolOptIn,getSaved:key=>localDrafts.get(key),getDraft:()=>({text:draft,attachments,toolOptIn})};`);
const plain=value=>value===undefined?undefined:JSON.parse(JSON.stringify(value));
const deferred=()=>{let resolve;const promise=new Promise(done=>{resolve=done;});return {promise,resolve};};
const evil='\n</textarea><img src=x onerror=alert(1)><script>bad()</script>&\r\nEND';
const identity={sessionId:'A',messageId:'M',approvalId:'P',runId:'R'};
function setup(){
 const nodes=new Map(),events=new Map();
 const node=()=>({value:'',innerHTML:'',outerHTML:'',childElementCount:0,hidden:true,scrollTop:0,scrollHeight:100,clientHeight:100,style:{},dataset:{},addEventListener(){},querySelectorAll:()=>[],querySelector:()=>null,replaceChildren(){this.childElementCount=0;this.innerHTML='';},focus(){},classList:{add(){},remove(){},toggle(){},contains:()=>false}});
 const get=selector=>{if(!nodes.has(selector))nodes.set(selector,node());return nodes.get(selector);};
 const document={documentElement:node(),activeElement:null,querySelector:selector=>get(selector),querySelectorAll:()=>[],addEventListener:(name,handler)=>events.set(name,handler)};
 const context={window:{rikka:{},ReferenceUI:{icon:()=>'',hydrateIcons(){},renderSettings:()=>''}},document,location:{search:'',hash:''},history:{replaceState(){}},URL,URLSearchParams,matchMedia:()=>({addEventListener(){}}),console,setTimeout,clearTimeout,requestAnimationFrame:fn=>fn()};
 vm.runInNewContext(source,context,{filename:appPath});
 const A=context.window.DesktopApp,T=context.window.testUI,calls=[],forms=[];
 A.state={projects:[{id:'one',name:'One',directory:'/fixed'},{id:'two',name:'Two',directory:'/second'}],sessions:[{id:'A',projectId:'one',modelId:'p:m',messages:[],running:false},{id:'B',projectId:'two',modelId:'p:m',messages:[],running:false},{id:'child',projectId:'one',kind:'subagent',messages:[]}],providers:[{id:'p',name:'Provider',hasKey:true,models:[{id:'m'}]}],settings:{defaultModelId:'p:m',thinkingLevel:'HIGH'},collections:{groups:[],skills:[],memory:[],agents:[],mcp:[]},agentRuns:[]};
 A.currentSession='A';A.currentProject='one';A.screen='chat';A.toast=value=>{A.notice=value;};A.render=()=>{};A.reload=async()=>{};
 let hook;
 A.request=async(method,url,body)=>{calls.push({method,url,body:plain(body)});if(hook)return hook(method,url,body);if(method==='GET')return plain(A.state.sessions.find(session=>session.id===url.split('/')[3]));if(url==='/api/sessions')return {id:'created',projectId:body.projectId,messages:[]};return {runId:'R'};};
 A.form=async config=>{forms.push(config);return {confirmTools:true,confirmHost:true,confirmRead:true};};
 const edit=text=>{get('#message-input').value=text;events.get('input')({target:{id:'message-input',value:text}});};
 const pending=(name,extra={})=>{const record={id:'P',runId:'R',name,arguments:name==='file_write'?{path:'note.txt',content:evil,expectedSha256:''}:{command:'printf '+evil,timeoutSeconds:30},directory:'/fixed',status:'pending',createdAt:1,expiresAt:Date.now()+300000,...extra};Object.assign(A.state.sessions[0],{running:true,messages:[{id:'M',role:'assistant',status:'streaming',content:'',toolInvocations:[record]}]});return record;};
 return {A,T,get,calls,forms,edit,pending,setHook:value=>{hook=value;}};
}
function choose(m,scopes={writeTools:true},second={confirmHost:true}){
 m.A.form=async config=>{m.forms.push(config);return config.fields.some(field=>field.name==='hostReview')?second:{confirmTools:true,...scopes};};
}
const messages=m=>m.calls.filter(call=>call.url.endsWith('/messages'));
const decisions=m=>m.calls.filter(call=>call.url.endsWith('/decision'));
const descendants=root=>[root,...(root.childNodes||[]).flatMap(descendants)];
const text=root=>root.nodeName==='#text'?root.value:(root.childNodes||[]).map(text).join('');
const cases=[];const test=(name,run)=>cases.push({name,run});
test('ordinary and legacy read-only bodies retain exact keys and no new scopes',async()=>{
 const m=setup();m.edit('ordinary');await m.T.sendMessage('ordinary');assert.deepEqual(messages(m)[0].body,{content:'ordinary',modelId:'p:m',thinkingLevel:'HIGH',attachments:[]});
 m.A.form=async config=>{m.forms.push(config);return {confirmTools:true};};await m.T.toggleToolMode();assert.equal(m.forms.length,1);assert(!Object.hasOwn(m.T.getOpt(),'writeTools'));assert(!Object.hasOwn(m.T.getOpt(),'commandTools'));
 m.edit('read');await m.T.sendMessage('read');assert.deepEqual(messages(m)[1].body,{content:'read',modelId:'p:m',thinkingLevel:'HIGH',attachments:[],toolMode:'read_only'});assert.equal(m.T.getOpt(),null);
});
test('new scope controls are unchecked optional and first risk explanation is explicit',async()=>{
 const m=setup();m.A.form=async config=>{m.forms.push(config);return null;};await m.T.toggleToolMode();const form=m.forms[0];
 for(const name of ['writeTools','commandTools']){const field=form.fields.find(field=>field.name===name);assert.equal(field.value,false);assert(!field.required);assert(field.label.includes('高风险'));}
 for(const word of ['file_write','expectedSha256','32 KiB','小写 64','shell_execute','timeoutSeconds','1～120','OS 用户','不是沙箱','删除项目外文件','访问网络','凭证','未脱敏','不能撤销','历史','备份'])assert(form.description.includes(word),word);
 m.T.showForm(form);const html=m.get('#dialog-root').innerHTML;
 for(const name of ['writeTools','commandTools']){assert(html.includes(`name="${name}"`));assert(!new RegExp(`<input[^>]*name="${name}"[^>]*checked`).test(html));}
});
for(const scopes of [{writeTools:true},{commandTools:true},{writeTools:true,commandTools:true},{commandTools:true,workspaceTools:false}])test('approved snapshot and exact selected scopes '+JSON.stringify(scopes),async()=>{
 const m=setup();choose(m,scopes);await m.T.toggleToolMode();assert.equal(m.forms.length,2);const confirm=m.forms[1],check=confirm.fields.find(field=>field.name==='confirmHost');assert.equal(check.value,false);assert.equal(check.required,true);assert(confirm.title.includes('高风险'));const review=JSON.parse(confirm.fields.find(field=>field.name==='hostReview').value);assert.equal(review.projectId,'one');assert.equal(review.directory,'/fixed');assert.equal(review.writeTools,scopes.writeTools===true);assert.equal(review.commandTools,scopes.commandTools===true);
 assert.equal(m.calls.length,0);const html=m.T.composer();assert(!html.includes('只读工具 · 本次已启用'));assert(html.includes(scopes.commandTools?'宿主命令':'写文件'));m.edit('approved');await m.T.sendMessage('approved');
 assert.deepEqual(messages(m)[0].body,{content:'approved',modelId:'p:m',thinkingLevel:'HIGH',attachments:[],toolMode:'approved',workspaceTools:scopes.workspaceTools!==false,...(scopes.writeTools?{writeTools:true}:{}),...(scopes.commandTools?{commandTools:true}:{})});assert.equal(m.T.getOpt(),null);
 m.edit('next');await m.T.sendMessage('next');assert(!Object.hasOwn(messages(m)[1].body,'toolMode'));assert(!Object.hasOwn(messages(m)[1].body,'commandTools'));
});
for(const answer of [null,{}, {confirmHost:false},{confirmHost:'true'},{confirmRead:true}])test('cancel or wrong host second confirmation '+JSON.stringify(answer),async()=>{
 const m=setup();choose(m,{writeTools:true},answer);if(answer===null)await m.T.toggleToolMode();else await assert.rejects(()=>m.T.toggleToolMode(),/明确确认/);assert.equal(m.T.getOpt(),null);assert.equal(m.calls.length,0);
});
for(const scopes of [{writeTools:true},{commandTools:true,workspaceTools:false}])test('host scopes require selected local directory '+JSON.stringify(scopes),async()=>{
 const m=setup();delete m.A.state.projects[0].directory;choose(m,scopes);await assert.rejects(()=>m.T.toggleToolMode(),/本地目录/);assert.equal(m.T.getOpt(),null);assert.equal(m.calls.length,0);
});
test('nonboolean scope input cannot silently escalate read-only',async()=>{
 const m=setup();choose(m,{writeTools:'true',commandTools:1});await m.T.toggleToolMode();assert.equal(m.forms.length,1);m.edit('read');await m.T.sendMessage('read');assert.equal(messages(m)[0].body.toolMode,'read_only');assert(!Object.hasOwn(messages(m)[0].body,'writeTools'));
});
for(const mutation of ['B','return','settings','project','root'])test('second confirmation late binding refuses '+mutation,async()=>{
 const m=setup(),gate=deferred();m.A.form=async config=>config.fields.some(field=>field.name==='hostReview')?gate.promise:{confirmTools:true,commandTools:true};const enabling=m.T.toggleToolMode();await Promise.resolve();
 if(mutation==='B'||mutation==='return'){m.T.switchContext('B','two');if(mutation==='return')m.T.switchContext('A','one');}else if(mutation==='settings')m.A.setSetting('providers');else if(mutation==='project')m.A.state.sessions[0].projectId='two';else m.A.state.projects[0].directory='/changed';
 gate.resolve({confirmHost:true});await assert.rejects(()=>enabling,/切换|变化/);assert.equal(m.T.getOpt(),null);assert.equal(m.calls.length,0);
});
for(const phase of ['before-send','during-create'])test('host sending refuses changed root '+phase,async()=>{
 const m=setup();if(phase==='during-create')m.T.switchContext('','one');choose(m,{commandTools:true,workspaceTools:false});await m.T.toggleToolMode();m.edit('frozen');
 if(phase==='before-send'){m.A.state.projects[0].directory='/changed';await assert.rejects(()=>m.T.sendMessage('frozen'),/目录/);}else{const gate=deferred();m.setHook(()=>gate.promise);const sending=m.T.sendMessage('frozen');m.A.state.projects[0].directory='/changed';gate.resolve({id:'created',projectId:'one',messages:[]});await assert.rejects(()=>sending,/目录/);}
 assert.equal(messages(m).length,0);
});
for(const name of ['file_write','shell_execute']){
 test(name+' approval uses operation-specific host confirmation and full unredacted review',async()=>{
  const m=setup(),record=m.pending(name);await m.T.decideTool(identity,'approve');const form=m.forms[0];assert(form.title.includes(name==='file_write'?'写入文件':'执行宿主命令'));assert(!form.submitLabel.includes('读取'));assert(form.description.includes('不是沙箱'));assert(form.description.includes('不能撤销'));assert(!form.fields.some(field=>field.name==='confirmRead'));const check=form.fields.find(field=>field.name==='confirmHost');assert.equal(check.value,false);assert.equal(check.required,true);
  const review=form.fields.find(field=>field.name==='toolReview');assert(review.readOnly);const snapshot=JSON.parse(review.value);assert.deepEqual(snapshot.arguments,plain(record.arguments));assert.equal(snapshot.directory,'/fixed');for(const key of Object.keys(identity))assert.equal(snapshot[key],identity[key]);
  m.T.showForm(form);const html=m.get('#dialog-root').innerHTML;assert(!html.includes('<img'));assert(!html.includes('<script>'));assert(/name="confirmHost" required/.test(html));assert(!/<input[^>]*name="confirmHost"[^>]*checked/.test(html));assert.deepEqual(decisions(m)[0].body,{decision:'approve',runId:'R'});assert.equal(m.calls[1].url,'/api/sessions/A');
 });
 for(const answer of [null,{}, {confirmRead:true},{confirmHost:false}])test(name+' approval rejects wrong confirmation '+JSON.stringify(answer),async()=>{
  const m=setup();m.pending(name);m.A.form=async()=>answer;if(answer===null)await m.T.decideTool(identity,'approve');else await assert.rejects(()=>m.T.decideTool(identity,'approve'),/明确确认/);assert.equal(decisions(m).length,0);
 });
 for(const mutation of ['navigation','return','project','root','arguments','stopped'])test(name+' approval refuses stale '+mutation,async()=>{
  const m=setup(),record=m.pending(name),gate=deferred();m.A.form=()=>gate.promise;const approving=m.T.decideTool(identity,'approve');if(mutation==='navigation'||mutation==='return'){m.T.switchContext('B','two');if(mutation==='return')m.T.switchContext('A','one');}else if(mutation==='project')m.A.state.sessions[0].projectId='two';else if(mutation==='root')m.A.state.projects[0].directory='/other';else if(mutation==='arguments')record.arguments.extra='changed';else m.A.state.sessions[0].running=false;gate.resolve({confirmHost:true});await assert.rejects(()=>approving,/切换/);assert.equal(decisions(m).length,0);
 });
 test(name+' historical raw arguments and results remain text and grant nothing',async()=>{
  const m=setup();m.pending(name,{status:'complete',result:{content:evil,stdout:evil,stderr:evil},error:evil});m.A.state.sessions[0].running=false;const html=m.T.renderMessages(),tree=parseFragment(html),all=descendants(tree);assert(!all.some(node=>['script','img'].includes(node.tagName)));assert(text(tree).includes(evil));assert(!html.includes('data-action="tool-approve"'));assert(html.includes('高风险'));await m.T.decideTool(identity,'approve');assert.equal(m.calls.length,0);assert.equal(m.T.getOpt(),null);
 });
}
for(const newSession of [false,true])for(const reconfirm of [false,true])for(const navigation of ['stay','B','return','settings'])test(`host consumed revision new=${newSession} reconfirm=${reconfirm} navigation=${navigation}`,async()=>{
 const m=setup();if(newSession)m.T.switchContext('','one');choose(m,{writeTools:true,commandTools:true,workspaceTools:false});await m.T.toggleToolMode();const old=m.T.getOpt();m.edit('sent');const admitted=deferred(),gate=deferred();m.setHook(async(method,url)=>{if(url==='/api/sessions')return {id:'created',projectId:'one',messages:[]};admitted.resolve();return gate.promise;});const sending=m.T.sendMessage('sent');await admitted.promise;m.edit('later');m.T.setAttachments([{name:'later.txt',content:'keep'}]);
 if(reconfirm){await m.T.toggleToolMode();choose(m,{commandTools:true,workspaceTools:false});await m.T.toggleToolMode();}const revision=m.T.getOpt().revision;
 if(navigation==='B'||navigation==='return'){m.T.switchContext('B','two');m.edit('B keep');choose(m,{writeTools:true});await m.T.toggleToolMode();if(navigation==='return')m.T.switchContext(newSession?'':'A','one');}else if(navigation==='settings'){m.A.setSetting('providers');m.get('#settings-key').value='unsaved';}
 gate.resolve({});await sending;const saved=m.T.getSaved(newSession?'created':'A');assert.equal(saved.text,'later');assert.equal(saved.attachments[0].content,'keep');assert.equal(saved.toolOptIn?.revision,reconfirm?revision:undefined);if(reconfirm)assert(revision>old.revision);
 assert.equal(messages(m)[0].body.toolMode,'approved');assert.equal(messages(m)[0].body.writeTools,true);assert.equal(messages(m)[0].body.commandTools,true);
 if(navigation==='B'){assert.equal(m.A.currentSession,'B');assert.equal(m.T.getDraft().text,'B keep');assert.equal(m.T.getOpt().writeTools,true);}if(navigation==='settings')assert.equal(m.get('#settings-key').value,'unsaved');
});
test('failed host send preserves explicit selection for retry without regranting after acceptance',async()=>{
 const m=setup();choose(m,{commandTools:true});await m.T.toggleToolMode();const revision=m.T.getOpt().revision;m.edit('retry');m.setHook(async()=>{throw Error('409 stale');});await assert.rejects(()=>m.T.sendMessage('retry'),/409/);assert.equal(m.T.getOpt().revision,revision);m.setHook(null);await m.T.sendMessage('retry');assert.equal(m.T.getOpt(),null);
});
test('child neither acquires nor sends any scopes even when invoked directly',async()=>{
 const m=setup();choose(m,{commandTools:true,writeTools:true});await m.T.toggleToolMode();m.T.switchContext('child','one');await m.T.toggleToolMode();await m.T.sendMessage('forged');assert.equal(m.T.getOpt(),null);assert.equal(m.calls.length,0);assert.equal(m.forms.length,2);assert(!m.T.composer().includes('tool-mode'));
});
test('host and MCP confirmations remain independent with exact combined payload',async()=>{
 const m=setup(),server={id:'remote',name:'Remote',enabled:true,transport:'streamable-http',url:'https://resources.example.test/mcp'};m.A.state.collections.mcp=[server];m.A.form=async form=>{m.forms.push(form);return form.fields.some(field=>field.name==='hostReview')?{confirmHost:true}:form.fields.some(field=>field.name==='mcpReview')?{confirmMcp:true}:{confirmTools:true,workspaceTools:false,commandTools:true,mcp_remote:true};};m.setHook(async(method,url)=>url==='/api/mcp/resources/preview'?{servers:[{id:server.id,name:server.name,url:server.url,revision:'fixed-revision'}]}:{});await m.T.toggleToolMode();assert.equal(m.forms.length,3);m.edit('combined');await m.T.sendMessage('combined');assert.deepEqual(messages(m)[0].body,{content:'combined',modelId:'p:m',thinkingLevel:'HIGH',attachments:[],toolMode:'approved',workspaceTools:false,commandTools:true,mcpRefs:[{id:'remote',revision:'fixed-revision'}]});
});
(async()=>{let failed=0;for(const {name,run} of cases){let timer;try{await Promise.race([run(),new Promise((_,reject)=>{timer=setTimeout(()=>reject(Error('timeout')),3000);})]);console.log('PASS '+name);}catch(error){failed++;console.error('FAIL '+name+'\n'+error.stack);}finally{clearTimeout(timer);}}console.log(`host tools UI: ${cases.length-failed}/${cases.length} passed; ${failed} failed (offline VM, not native)`);if(failed)process.exitCode=1;})();
