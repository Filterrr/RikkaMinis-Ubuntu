/* MCP resources offline renderer regression. Node 22 + locked parse5; no real service or network. */
'use strict';
const fs=require('node:fs'),path=require('node:path'),vm=require('node:vm'),assert=require('node:assert/strict');
const appPath=process.env.RIKKA_APP_JS||path.join(__dirname,'../renderer/app.js');
const init='  init().catch(err=>{A.toast(err.message);render();});';
const original=fs.readFileSync(appPath,'utf8');assert.equal(original.split(init).length,2);
const source=original.replace(init,`  window.testUI={toggleToolMode,decideTool,pendingTool,protectToolSession,assertToolDraftBinding,invalidateToolDrafts,restoreDraft,renderMessages,renderToolInvocations,composer,sendMessage,saveDraft,switchContext,click,poll,showForm,closeDialog,setAttachments:items=>{attachments=items;},setContext:value=>{contextSelection=value;},getOpt:()=>toolOptIn,getSaved:key=>localDrafts.get(key),getDraft:()=>({text:draft,attachments,context:contextSelection,toolOptIn})};`);
const plain=x=>x===undefined?undefined:JSON.parse(JSON.stringify(x));
const deferred=()=>{let resolve,reject;const promise=new Promise((a,b)=>{resolve=a;reject=b;});return {promise,resolve,reject};};
const {parseFragment}=require('parse5');
const evil='</textarea><img src=x onerror=alert(1)><script>bad()</script>&\nEND';
function setup(){
 const nodes=new Map(),events=new Map();
 const node=()=>({value:'',innerHTML:'',outerHTML:'',childElementCount:0,hidden:true,scrollTop:0,scrollHeight:100,clientHeight:100,style:{},dataset:{},addEventListener(){},querySelectorAll:()=>[],querySelector:()=>null,replaceChildren(){this.childElementCount=0;this.innerHTML='';},focusCount:0,focus(){this.focusCount++;},classList:{add(){},remove(){},toggle(){},contains:()=>false}});
 const get=s=>{if(!nodes.has(s))nodes.set(s,node());return nodes.get(s);};
 const document={documentElement:node(),activeElement:null,querySelector:s=>get(s),querySelectorAll:()=>[],addEventListener:(n,f)=>events.set(n,f)};
 const context={window:{rikka:{},ReferenceUI:{icon:()=>'',hydrateIcons(){},renderSettings:()=>''}},document,location:{search:'',hash:''},history:{replaceState(){}},URL,URLSearchParams,matchMedia:()=>({addEventListener(){}}),console,setTimeout,clearTimeout,requestAnimationFrame:f=>f()};
 vm.runInNewContext(source,context,{filename:appPath});
 const A=context.window.DesktopApp,T=context.window.testUI,calls=[],forms=[];
 A.state={projects:[{id:'one',name:'One',directory:'/fixed'},{id:'two',name:'Two'}],sessions:[{id:'A',projectId:'one',modelId:'p:m',messages:[],running:false},{id:'B',projectId:'two',modelId:'p:m',messages:[]},{id:'child',projectId:'one',kind:'subagent',messages:[]}],providers:[{id:'p',name:'Provider',hasKey:true,models:[{id:'m'}]}],settings:{defaultModelId:'p:m',thinkingLevel:'HIGH'},collections:{groups:[],skills:[],memory:[],agents:[],mcp:[]},agentRuns:[]};
 A.currentSession='A';A.currentProject='one';A.screen='chat';A.toast=x=>A.notice=x;A.render=()=>{};A.realReload=A.reload;A.reload=async()=>{};
 let backend=null,hook;
 A.request=async(method,url,body)=>{calls.push({method,url,body:plain(body)});if(hook)return hook(method,url,body);if(method==='GET'&&url==='/api/subagent-runs')return [];if(method==='GET'&&url.startsWith('/api/sessions/'))return plain(backend||A.state.sessions.find(s=>s.id===decodeURIComponent(url.split('/')[3])));if(url==='/api/sessions')return {id:'created',projectId:body.projectId,messages:[]};return {runId:'R'};};
 A.form=async config=>{forms.push(config);return {confirmTools:true,confirmRead:true};};
 const click=async(action,identity={})=>T.click({target:{closest:s=>s==='button'?{dataset:{action,...identity},hasAttribute:()=>false,closest:()=>null,classList:{contains:()=>false}}:null}});
 const edit=text=>{get('#message-input').value=text;events.get('input')({target:{id:'message-input',value:text}});};
 function pending(overrides={}){const record={id:'P',runId:'R',name:'file_read',arguments:{path:'readme.md'},directory:'/fixed',status:'pending',createdAt:1,expiresAt:Date.now()+300000,...overrides};const s=A.state.sessions.find(s=>s.id==='A');Object.assign(s,{running:true,messages:[{id:'M',role:'assistant',status:'streaming',content:'',toolInvocations:[record]}]});return record;}
 return {A,T,document,get,edit,calls,forms,click,pending,setHook:x=>hook=x,setBackend:x=>backend=x};
}
const identity={sessionId:'A',messageId:'M',approvalId:'P',runId:'R'};
const cases=[];const test=(name,fn)=>cases.push({name,fn});
const posts=m=>m.calls.filter(c=>c.method==='POST'&&c.url.includes('/decision'));
const server=(extra={})=>({id:'remote-id',name:'Remote',enabled:true,transport:'streamable-http',command:'',args:[],url:'https://resources.example.test/mcp',...extra});
const previewFor=rows=>({servers:rows.map(row=>({id:row.id,name:row.name,url:row.url,revision:'rev-'+row.id}))});
function mcpSetup(rows=[server()]){
 const m=setup();m.A.state.collections.mcp=rows;
 m.setHook(async(method,url,body)=>{
  if(url==='/api/mcp/resources/preview')return previewFor(rows.filter(row=>body.serverIds.includes(row.id)));
  if(method==='GET')return plain(m.A.state.sessions.find(row=>row.id===url.split('/')[3]));
  if(url==='/api/sessions')return {id:'created',projectId:body.projectId,messages:[]};
  return {};
 });
 return m;
}
function choose(m,{workspaceTools=false,ids=['remote-id'],first,second}={}){
 m.A.form=async config=>{m.forms.push(config);return config.fields.some(f=>f.name==='confirmMcp')?(second===undefined?{confirmMcp:true}:second):(first===undefined?{confirmTools:true,workspaceTools,...Object.fromEntries(ids.map(id=>['mcp_'+id,true]))}:first);};
}
const messages=m=>m.calls.filter(c=>c.url.endsWith('/messages'));
const previews=m=>m.calls.filter(c=>c.url==='/api/mcp/resources/preview');
const descendants=root=>[root,...(root.childNodes||[]).flatMap(descendants)];
const textContent=root=>root.nodeName==='#text'?root.value:(root.childNodes||[]).map(textContent).join('');
function remotePending(m,extra={}){return m.pending({name:'mcp_resource_read',directory:undefined,serverId:'remote-id',serverName:'Remote',endpoint:'https://resources.example.test/mcp',arguments:{serverId:'remote-id',uri:'custom://resource/full?x=1&y=2'},...extra});}

test('default ordinary send has no MCP, workspaceTools, tools or preview',async()=>{
 const m=mcpSetup();m.edit('legacy');await m.T.sendMessage('legacy');assert.deepEqual(Object.keys(messages(m)[0].body).sort(),['content','modelId','thinkingLevel','attachments'].sort());assert.equal(previews(m).length,0);
});
test('legacy confirmTools stub never implicitly selects configured MCP; file-only payload unchanged',async()=>{
 const m=mcpSetup();await m.T.toggleToolMode();assert.equal(m.forms.length,1);assert.equal(previews(m).length,0);m.edit('file only');await m.T.sendMessage('file only');assert.equal(messages(m)[0].body.toolMode,'read_only');assert(!Object.hasOwn(messages(m)[0].body,'mcpRefs'));assert(!Object.hasOwn(messages(m)[0].body,'workspaceTools'));
});
test('risk fields stable serverId, unchecked MCP and required confirmTools; preview describes no connection not remote safety',async()=>{
 const m=mcpSetup();m.A.form=async config=>{m.forms.push(config);return null;};await m.T.toggleToolMode();const f=m.forms[0];assert.equal(f.fields[0].name,'confirmTools');assert.equal(f.fields[0].required,true);assert.equal(f.fields[0].value,false);const workspace=f.fields.find(f=>f.name==='workspaceTools');assert.equal(workspace.value,true);assert(!workspace.required);const remote=f.fields.find(f=>f.name==='mcp_remote-id');assert.equal(remote.value,false);assert(!remote.required);assert(remote.label.includes(server().url));assert(remote.label.includes('remote-id'));
 for(const text of ['预览只读取已保存配置','不联网','确认预览也不建立连接','副作用','resources/list','resources/read','不支持 tools/call','OAuth','历史','备份','后续','停止'])assert(f.description.includes(text),text);
 assert.equal(m.calls.length,0);
});
test('explicit MCP-only previews exact ids, reviews endpoint revision scope; sends only confirmed refs without local directory',async()=>{
 const m=mcpSetup();delete m.A.state.projects[0].directory;choose(m);await m.T.toggleToolMode();assert.deepEqual(previews(m)[0].body,{serverIds:['remote-id']});assert.equal(m.calls.length,1,'only local preview before send');assert.equal(m.forms.length,2);const f=m.forms[1],check=f.fields.find(f=>f.name==='confirmMcp'),review=f.fields.find(f=>f.name==='mcpReview');assert.equal(check.required,true);assert.equal(check.value,false);assert(review.readOnly);for(const text of ['remote-id',server().url,'rev-remote-id','resources/list','resources/read','"workspaceTools": false'])assert(review.value.includes(text),text);const opt=m.T.getOpt();assert.equal(opt.workspaceTools,false);assert.deepEqual(plain(opt.mcpRefs),[{id:'remote-id',revision:'rev-remote-id'}]);assert(opt.binding.includes(server().url));assert(!Object.hasOwn(m.A.state.collections.mcp[0],'mcpRefs'));
 m.edit('remote');await m.T.sendMessage('remote');assert.deepEqual(messages(m)[0].body,{content:'remote',modelId:'p:m',thinkingLevel:'HIGH',attachments:[],toolMode:'read_only',workspaceTools:false,mcpRefs:[{id:'remote-id',revision:'rev-remote-id'}]});assert.equal(m.T.getOpt(),null);m.edit('next');await m.T.sendMessage('next');assert(!Object.hasOwn(messages(m)[1].body,'mcpRefs'));assert(!Object.hasOwn(messages(m)[1].body,'toolMode'));
});
test('explicit combined files and MCP sends workspaceTools true, maps preview refs only',async()=>{
 const m=mcpSetup([server(),server({id:'second-id',name:'Second',url:'http://127.0.0.1:8080/mcp'})]);choose(m,{workspaceTools:true,ids:['remote-id','second-id']});await m.T.toggleToolMode();m.edit('both');await m.T.sendMessage('both');assert.equal(messages(m)[0].body.workspaceTools,true);assert.deepEqual(messages(m)[0].body.mcpRefs,[{id:'remote-id',revision:'rev-remote-id'},{id:'second-id',revision:'rev-second-id'}]);
});
for(const answer of [null,{}, {confirmTools:false}])test('first risk cancel/unconfirmed '+JSON.stringify(answer),async()=>{
 const m=mcpSetup();choose(m,{first:answer});if(answer===null)await m.T.toggleToolMode();else await assert.rejects(()=>m.T.toggleToolMode(),/明确确认/);assert.equal(m.T.getOpt(),null);assert.equal(previews(m).length,0);
});
for(const answer of [null,{}, {confirmMcp:false}])test('MCP second risk cancel/unconfirmed '+JSON.stringify(answer),async()=>{
 const m=mcpSetup();choose(m,{second:answer});if(answer===null)await m.T.toggleToolMode();else await assert.rejects(()=>m.T.toggleToolMode(),/明确确认/);assert.equal(m.T.getOpt(),null);assert.equal(m.calls.length,1);assert.equal(messages(m).length,0);
});
test('empty selection and five MCP selections fail closed before preview',async()=>{
 for(const count of [0,5]){const rows=Array.from({length:count},(_,i)=>server({id:'id-'+i})),m=mcpSetup(rows);choose(m,{ids:rows.map(row=>row.id)});await assert.rejects(()=>m.T.toggleToolMode(),count?/4/:/至少/);assert.equal(m.calls.length,0);assert.equal(m.T.getOpt(),null);}
});
for(const [name,extra] of [
 ['disabled',{enabled:false}],['missing enabled',{enabled:undefined}],['truthy enabled',{enabled:'true'}],['stdio',{transport:'stdio'}],['old sse',{transport:'sse'}],['command',{command:'exec'}],['args',{args:['arg']}],['bad args',{args:'[]'}],['auth',{auth:{}}],['headers',{headers:{}}],['env',{env:{}}],['http remote',{url:'http://example.test/mcp'}],['localhost',{url:'http://localhost/mcp'}],['userinfo',{url:'https://user@example.test/mcp'}],['query',{url:'https://example.test/mcp?x=y'}],['fragment',{url:'https://example.test/mcp#x'}],['malformed',{url:'not a url'}]
])test('ineligible configuration not selectable: '+name,async()=>{
 const m=mcpSetup([server(extra)]);m.A.form=async f=>{m.forms.push(f);return null;};await m.T.toggleToolMode();assert(!m.forms[0].fields.some(f=>f.name==='mcp_remote-id'));assert.equal(m.calls.length,0);
});
for(const url of ['https://resources.example.test/mcp','http://127.0.0.1:8080/mcp','http://[::1]:8080/mcp'])test('supported saved endpoint selectable '+url,async()=>{
 const m=mcpSetup([server({url})]);m.A.form=async f=>{m.forms.push(f);return null;};await m.T.toggleToolMode();assert(m.forms[0].fields.some(f=>f.name==='mcp_remote-id'));
});
for(const phase of ['first-form','preview','second-form'])for(const nav of ['B','A-B-A','settings'])test(`late ${phase} rejects navigation ${nav}`,async()=>{
 const m=mcpSetup(),gate=deferred(),started=deferred();choose(m);const normalForm=m.A.form;
 if(phase==='preview')m.setHook(async()=>{started.resolve();return gate.promise;});
 else m.A.form=async config=>{if(config.fields.some(f=>f.name=== (phase==='first-form'?'confirmTools':'confirmMcp'))){started.resolve();return gate.promise;}return normalForm(config);};
 const task=m.T.toggleToolMode();await started.promise;
 if(nav==='settings')m.A.setSetting('providers');else {m.T.switchContext('B','two');if(nav==='A-B-A')m.T.switchContext('A','one');}
 gate.resolve(phase==='preview'?previewFor([server()]):phase==='first-form'?{confirmTools:true,workspaceTools:false,'mcp_remote-id':true}:{confirmMcp:true});await assert.rejects(()=>task,/切换/);assert.equal(m.T.getOpt(),null);assert.equal(messages(m).length,0);
});
for(const phase of ['first-form','preview','second-form','before-send','during-create','restore'])for(const mutation of ['url','name','id','enabled','deleted','revision'])test(`binding invalidation ${phase} ${mutation}`,async()=>{
 const m=mcpSetup();if(phase==='during-create')m.T.switchContext('','one');choose(m);
 const change=()=>{const row=m.A.state.collections.mcp[0];if(mutation==='deleted')m.A.state.collections.mcp=[];else if(mutation==='enabled')row.enabled=false;else row[mutation]=mutation==='url'?'https://other.example.test/mcp':'changed';};
 if(['first-form','preview','second-form'].includes(phase)){
  const gate=deferred(),started=deferred(),normalForm=m.A.form;
  if(phase==='preview')m.setHook(async()=>{started.resolve();return gate.promise;});
  else m.A.form=async config=>{if(config.fields.some(f=>f.name===(phase==='first-form'?'confirmTools':'confirmMcp'))){started.resolve();return gate.promise;}return normalForm(config);};
  const task=m.T.toggleToolMode();await started.promise;change();gate.resolve(phase==='preview'?previewFor([server()]):phase==='first-form'?{confirmTools:true,workspaceTools:false,'mcp_remote-id':true}:{confirmMcp:true});await assert.rejects(()=>task,/配置已变化/);
 }else{
  await m.T.toggleToolMode();m.edit('send');
  if(phase==='before-send'){change();await assert.rejects(()=>m.T.sendMessage('send'),/配置已变化/);}
  if(phase==='restore'){m.T.switchContext('B','two');change();m.T.switchContext('A','one');assert.equal(m.T.getSaved('A').toolOptIn,undefined);}
  if(phase==='during-create'){const gate=deferred();m.setHook(()=>gate.promise);const task=m.T.sendMessage('send');change();gate.resolve({id:'created',projectId:'one',messages:[]});await assert.rejects(()=>task,/配置已变化/);}
 }
 assert.equal(m.T.getOpt(),null);assert.equal(messages(m).length,0);
});
for(const bad of [null,{}, {servers:[]},{servers:[{id:'wrong',name:'R',url:server().url,revision:'r'}]},{servers:[{id:'remote-id',name:'R',url:'https://other.test',revision:'r'}]},{servers:[{id:'remote-id',name:'R',url:server().url,revision:''}]}])test('malformed or mismatched preview never authorizes '+JSON.stringify(bad),async()=>{
 const m=mcpSetup();choose(m);m.setHook(async()=>bad);await assert.rejects(()=>m.T.toggleToolMode(),/预览身份无效/);assert.equal(m.T.getOpt(),null);assert.equal(m.forms.length,1);
});
test('failed send retains explicit refs but accepted request consumes them without touching later draft edits',async()=>{
 const m=mcpSetup();choose(m);await m.T.toggleToolMode();m.edit('remote');m.setHook(async()=>{throw Error('409 stale revision');});await assert.rejects(()=>m.T.sendMessage('remote'),/409/);assert(m.T.getOpt());const gate=deferred();m.setHook(()=>gate.promise);const task=m.T.sendMessage('remote');m.edit('later');gate.resolve({});await task;assert.equal(m.T.getOpt(),null);assert.equal(m.T.getDraft().text,'later');assert.equal(m.T.getSaved('A').toolOptIn,undefined);
});
for(const reconfirm of [false,true])test('late creation navigated away consumes frozen MCP only, newer consent preserved '+reconfirm,async()=>{
 const m=mcpSetup();m.T.switchContext('','one');choose(m);await m.T.toggleToolMode();m.edit('source');const gate=deferred();m.setHook(async(method,url)=>url==='/api/sessions'?gate.promise:url==='/api/mcp/resources/preview'?previewFor([server()]):{});const task=m.T.sendMessage('source');m.edit('later source');if(reconfirm){await m.T.toggleToolMode();await m.T.toggleToolMode();}m.T.switchContext('B','two');choose(m);await m.T.toggleToolMode();const independent=m.T.getOpt();m.edit('B');gate.resolve({id:'created',projectId:'one',messages:[]});await task;assert.equal(m.A.currentSession,'B');assert.equal(m.T.getOpt().revision,independent.revision);assert.equal(messages(m)[0].body.workspaceTools,false);assert.equal(messages(m)[0].body.mcpRefs[0].id,'remote-id');m.T.switchContext('created','one');assert.equal(!!m.T.getOpt(),reconfirm);assert.equal(m.T.getDraft().text,'later source');
});
test('project selection change clears saved consent on restoration and requires confirmation again',async()=>{
 const m=mcpSetup();choose(m);await m.T.toggleToolMode();m.T.switchContext('B','two');m.A.state.sessions[0].projectId='two';m.T.switchContext('A','two');assert.equal(m.T.getOpt(),null);assert.equal(m.T.getSaved('A').toolOptIn,undefined);await m.T.sendMessage('changed');assert(!Object.hasOwn(messages(m)[0].body,'toolMode'));assert(!Object.hasOwn(messages(m)[0].body,'mcpRefs'));
});
test('MCP approval review has complete endpoint metadata and full URI; only exact fixed decision posted',async()=>{
 const m=mcpSetup();remotePending(m);await m.T.decideTool(identity,'approve');assert.equal(posts(m).length,1);assert.deepEqual(posts(m)[0].body,{decision:'approve',runId:'R'});const form=m.forms[0],review=form.fields.find(f=>f.name==='toolReview'),check=form.fields.find(f=>f.name==='confirmRead');assert(review.readOnly);for(const text of ['endpoint','serverId','serverName',server().url,'custom://resource/full?x=1&y=2'])assert(review.value.includes(text));assert.equal(check.value,false);assert.equal(check.required,true);assert(form.description.includes('副作用'));
});
for(const field of ['endpoint','serverId','serverName','arguments'])test('approval metadata snapshot rejects mutation '+field,async()=>{
 const m=mcpSetup(),record=remotePending(m),gate=deferred();m.A.form=()=>gate.promise;const task=m.T.decideTool(identity,'approve');if(field==='arguments')record.arguments.uri='custom://changed';else record[field]='changed';gate.resolve({confirmRead:true});await assert.rejects(()=>task,/切换/);assert.equal(posts(m).length,0);
});
for(const args of [{},{serverId:'other'},{serverId:'remote-id',uri:'custom://a',extra:'bad'},{serverId:'remote-id',uri:[]},{serverId:'remote-id',uri:''}])test('malformed remote read arguments not actionable '+JSON.stringify(args),async()=>{
 const m=mcpSetup();remotePending(m,{arguments:args});await m.T.decideTool(identity,'approve');await m.T.decideTool(identity,'deny');assert.equal(posts(m).length,0);assert(!m.T.renderMessages().includes('tool-approve'));
});
test('list approval accepts exactly serverId only and denies exact identity without form',async()=>{
 const m=mcpSetup();remotePending(m,{name:'mcp_resources_list',arguments:{serverId:'remote-id'}});await m.T.decideTool(identity,'deny');assert.equal(m.forms.length,0);assert.deepEqual(posts(m)[0].body,{decision:'deny',runId:'R'});
 const bad=mcpSetup();remotePending(bad,{name:'mcp_resources_list',arguments:{serverId:'remote-id',uri:'custom://a'}});await bad.T.decideTool(identity,'approve');assert.equal(posts(bad).length,0);
});
test('cleared endpoint in imported history remains visible but cannot approve',async()=>{
 const m=mcpSetup();remotePending(m,{endpoint:'',status:'interrupted',result:{contents:[{uri:'custom://x',text:'history'}]}});m.A.state.sessions[0].running=false;assert(m.T.renderMessages().includes('history'));assert(!m.T.renderMessages().includes('tool-approve'));await m.T.decideTool(identity,'approve');assert.equal(posts(m).length,0);
 const forged=mcpSetup();remotePending(forged,{endpoint:''});await forged.T.decideTool(identity,'approve');assert.equal(posts(forged).length,0);
});
for(const sample of ['\nfirst\nlast','\r\nfirst\r\nlast\r',evil,'\n'+('全文<&>\r\n'.repeat(12000))])test('HTML5 resource result raw text no trimming truncation markup promotion '+sample.length,async()=>{
 const m=mcpSetup(),uri='custom://full/'+evil;remotePending(m,{serverName:evil,endpoint:evil,arguments:{serverId:'remote-id',uri},result:{contents:[{uri,text:sample,mimeType:'text/html'}]},error:evil});const html=m.T.renderMessages(),nodes=descendants(parseFragment(html));assert(!nodes.some(n=>n.tagName==='script'||n.tagName==='img'));const texts=nodes.filter(n=>n.tagName==='pre').map(textContent);assert(texts.includes(sample));assert(texts.includes(evil));assert(texts.includes(JSON.stringify({serverId:'remote-id',uri},null,2)));assert(texts.includes(JSON.stringify({contents:[{uri,text:sample,mimeType:'text/html'}]},null,2)));
 await m.T.decideTool(identity,'approve');m.T.showForm(m.forms[0]);const formNodes=descendants(parseFragment(m.get('#dialog-root').innerHTML));assert(!formNodes.some(n=>n.tagName==='script'||n.tagName==='img'));assert(formNodes.filter(n=>n.tagName==='textarea').map(textContent).some(text=>text.includes(JSON.stringify(uri).slice(1,-1))));
});
test('resource list JSON markup is opaque text and full URI is retained',async()=>{
 const m=mcpSetup();remotePending(m,{name:'mcp_resources_list',arguments:{serverId:'remote-id'},result:{resources:[{uri:'custom://'+evil,name:evil,title:evil,description:evil,mimeType:'text/html'}]}});const record=m.A.state.sessions[0].messages[0].toolInvocations[0],nodes=descendants(parseFragment(m.T.renderMessages()));assert(!nodes.some(n=>n.tagName==='script'||n.tagName==='img'));assert(nodes.filter(n=>n.tagName==='pre').map(textContent).includes(JSON.stringify(record.result,null,2)));
});
test('subagent cannot opt in preview send approve even forged MCP card',async()=>{
 const m=mcpSetup();remotePending(m);m.T.switchContext('child','one');choose(m);await m.T.toggleToolMode();await m.T.sendMessage('no');await m.T.decideTool(identity,'approve');assert.equal(m.calls.length,0);assert.equal(m.forms.length,0);assert(!m.T.composer().includes('tool-mode'));
});
test('MCP-only project deletion with no directory invalidates the binding',async()=>{
 const m=mcpSetup();delete m.A.state.projects[0].directory;choose(m);await m.T.toggleToolMode();m.A.state.projects=m.A.state.projects.filter(row=>row.id!=='one');await assert.rejects(()=>m.T.sendMessage('deleted project'),/项目/);assert.equal(m.T.getOpt(),null);assert.equal(messages(m).length,0);
});
for(const answer of [null,{}, {confirmRead:false}])test('remote per-call approval cancel or missing confirmation '+JSON.stringify(answer),async()=>{
 const m=mcpSetup();remotePending(m);m.A.form=async()=>answer;if(answer===null)await m.T.decideTool(identity,'approve');else await assert.rejects(()=>m.T.decideTool(identity,'approve'),/明确确认/);assert.equal(posts(m).length,0);
});
test('late remote session snapshot cannot regress terminal resource data or restore approval',async()=>{
 const m=mcpSetup();remotePending(m);const old=plain(m.A.state.sessions[0]),terminal=plain(old);terminal.running=false;terminal.messages[0].status='stopped';Object.assign(terminal.messages[0].toolInvocations[0],{status:'complete',result:{contents:[{uri:'custom://x',text:'\r\nfull result'}]}});m.A.state.sessions[0]=m.T.protectToolSession(terminal);m.A.state.sessions[0]=m.T.protectToolSession(old);assert.equal(m.A.state.sessions[0].messages[0].toolInvocations[0].result.contents[0].text,'\r\nfull result');assert(!m.T.renderMessages().includes('tool-approve'));
});
test('MCP settings state supported boundary and default disabled HTTP config; no automatic requests',async()=>{
 const ctx={window:{},URL,console};vm.runInNewContext(fs.readFileSync(path.join(path.dirname(appPath),'settings.js'),'utf8'),ctx);const S=ctx.window.DesktopSettings,m=mcpSetup();m.A.escape=x=>String(x??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));m.A.icon=()=>'';const html=S.render('mcp',m.A);for(const text of ['resources/list','resources/read','逐次审批','不自动连接','stdio','旧 SSE','OAuth','auth','tools/call','副作用'])assert(html.includes(text),text);m.A.form=async config=>{m.forms.push(config);return null;};await S.handleClick({dataset:{saction:'collection-add',collection:'mcp'}},m.A);const fields=m.forms[0].fields;assert.equal(fields.find(f=>f.name==='transport').value,'streamable-http');assert.equal(fields.find(f=>f.name==='enabled').value,false);assert.equal(m.calls.length,0);
});
test('regression terminal decision refresh leaves rendered composer stop button indefinitely',async()=>{
 const m=mcpSetup();remotePending(m);m.get('.composer-wrap').outerHTML=m.T.composer();assert(m.get('.composer-wrap').outerHTML.includes('stop-button'));
 const terminal=plain(m.A.state.sessions[0]);terminal.running=false;terminal.messages[0].status='complete';terminal.messages[0].toolInvocations[0].status='denied';
 m.setHook(async(method,url)=>method==='GET'&&url==='/api/subagent-runs'?[]:method==='GET'?plain(terminal):{});
 await m.T.decideTool(identity,'deny');await m.T.poll();await m.T.poll();
 console.log('OBSERVED decision refresh session.running='+m.A.state.sessions[0].running+' renderedStop='+m.get('.composer-wrap').outerHTML.includes('stop-button')+' desiredStop='+m.T.composer().includes('stop-button'));
 assert.equal(m.A.state.sessions[0].running,false);assert(!m.get('.composer-wrap').outerHTML.includes('stop-button'));assert(!m.T.composer().includes('stop-button'));
});
test('regression in-flight poll resurrects session.running after confirmed stop',async()=>{
 const m=mcpSetup();remotePending(m);const old=plain(m.A.state.sessions[0]),terminal=plain(old);terminal.running=false;terminal.messages[0].status='stopped';terminal.messages[0].toolInvocations[0].status='cancelled';
 const gate=deferred(),started=deferred();m.A.reload=m.A.realReload;
 m.setHook(async(method,url)=>{if(url==='/api/subagent-runs')return [];if(url==='/api/state')return {...plain(m.A.state),sessions:[plain(terminal),...plain(m.A.state.sessions.slice(1))]};if(method==='GET'){started.resolve();return gate.promise;}return {};});
 const polling=m.T.poll();await started.promise;await m.click('stop');assert.equal(m.A.state.sessions[0].running,false);gate.resolve(old);await polling;
 console.log('OBSERVED stopped session after stale poll running='+m.A.state.sessions[0].running+' messageStatus='+m.A.state.sessions[0].messages[0].status+' recordStatus='+m.A.state.sessions[0].messages[0].toolInvocations[0].status+' composerStop='+m.T.composer().includes('stop-button'));
 assert.equal(m.A.state.sessions[0].running,false);assert(!m.T.composer().includes('stop-button'));assert.equal(m.A.state.sessions[0].messages[0].status,'stopped');assert(!m.T.renderMessages().includes('tool-approve'));
});
for(const late of ['decision','reload'])test('confirmed stop rejects late '+late+' GET for the same turn',async()=>{
 const m=mcpSetup();remotePending(m);const old=plain(m.A.state.sessions[0]),terminal=plain(old);terminal.running=false;terminal.messages[0].status='stopped';terminal.messages[0].toolInvocations[0].status='cancelled';
 m.A.reload=m.A.realReload;const gate=deferred(),started=deferred();let stateReads=0;
 m.setHook(async(method,url)=>{if(url==='/api/state'){if(late==='reload'&&stateReads++===0){started.resolve();return gate.promise;}return {...plain(m.A.state),sessions:[plain(terminal),...plain(m.A.state.sessions.slice(1))]};}if(method==='GET'&&url==='/api/sessions/A'){started.resolve();return gate.promise;}return {};});
 const task=late==='decision'?m.T.decideTool(identity,'deny'):m.A.reload();await started.promise;await m.click('stop');assert.equal(m.A.state.sessions[0].running,false);gate.resolve(late==='decision'?old:{...plain(m.A.state),sessions:[old,...plain(m.A.state.sessions.slice(1))]});await task;
 assert.equal(m.A.state.sessions[0].running,false);assert.equal(m.A.state.sessions[0].messages[0].status,'stopped');assert(!m.T.composer().includes('stop-button'));assert(!m.T.renderMessages().includes('tool-approve'));
});
test('terminal same session accepts next real send, polls it, and rejects a prior-turn reload',async()=>{
 const m=mcpSetup();remotePending(m);const terminal=plain(m.A.state.sessions[0]);terminal.running=false;terminal.messages[0].status='stopped';terminal.messages[0].toolInvocations[0].status='cancelled';m.A.state.sessions[0]=m.T.protectToolSession(terminal);m.A.reload=m.A.realReload;
 const gate=deferred(),started=deferred();let stateReads=0,next,backend=plain(terminal);
 m.setHook(async(method,url)=>{if(url==='/api/subagent-runs')return [];if(url==='/api/state'){if(stateReads++===0){started.resolve();return gate.promise;}return {...plain(m.A.state),sessions:[plain(backend),...plain(m.A.state.sessions.slice(1))]};}if(url==='/api/sessions/A/messages'){next=plain(terminal);next.running=true;next.messages.push({id:'U2',role:'user',content:'next'},{id:'M2',role:'assistant',status:'streaming',content:''});backend=next;return {runId:'R2'};}if(url==='/api/sessions/A')return plain(backend);return {};});
 const reload=m.A.reload();await started.promise;m.edit('next');await m.T.sendMessage('next');assert.equal(messages(m).length,1);assert.equal(m.A.state.sessions[0].running,true);assert.equal(m.A.state.sessions[0].messages.at(-1).id,'M2');
 gate.resolve({...plain(m.A.state),sessions:[terminal,...plain(m.A.state.sessions.slice(1))]});await reload;assert.equal(m.A.state.sessions[0].running,true);assert.equal(m.A.state.sessions[0].messages.at(-1).id,'M2');
 backend=plain(next);backend.running=false;Object.assign(backend.messages.at(-1),{status:'complete',content:'done'});await m.T.poll();assert.equal(m.A.state.sessions[0].running,false);assert.equal(m.A.state.sessions[0].messages.at(-1).content,'done');
});
for(const mode of ['focused','blurred','dialog','command','settings'])test('terminal decision refresh preserves draft and focus boundary '+mode,async()=>{
 const m=mcpSetup();remotePending(m);m.edit('next draft');m.T.setAttachments([{name:'draft.txt',content:'body'}]);m.T.setContext({confirmed:true,contextRefs:[],items:[]});m.T.saveDraft();const input=m.get('#message-input');input.focusCount=0;
 // The VM node getter is the document implementation used by the renderer.
 const terminal=plain(m.A.state.sessions[0]);terminal.running=false;terminal.messages[0].status='complete';terminal.messages[0].toolInvocations[0].status='denied';
 m.document.activeElement=mode==='blurred'?null:input;m.get('#command-modal').hidden=mode!=='command';m.get('#dialog-root').childElementCount=mode==='dialog'?1:0;m.get('#dialog-root').innerHTML='keep dialog';m.get('.composer-wrap').outerHTML=m.T.composer();
 const gate=deferred(),started=deferred();m.setHook(async(method,url)=>{if(method==='GET'){started.resolve();return gate.promise;}return {};});const task=m.T.decideTool(identity,'deny');await started.promise;if(mode==='settings')m.A.setSetting('providers');gate.resolve(terminal);await task;
 assert.equal(m.T.getDraft().text,'next draft');assert.equal(input.value,'next draft');assert.equal(m.T.getDraft().attachments[0].name,'draft.txt');assert.equal(m.T.getDraft().context.confirmed,true);assert.equal(m.get('#dialog-root').innerHTML,'keep dialog');assert.equal(input.focusCount,mode==='focused'?1:0);
 if(mode!=='settings')assert(!m.get('.composer-wrap').outerHTML.includes('stop-button'));else assert(m.get('.composer-wrap').outerHTML.includes('stop-button'),'settings avoids replacing hidden chat DOM');
});

(async()=>{let failed=0;for(const {name,fn} of cases){let timer;try{await Promise.race([fn(),new Promise((_,reject)=>timer=setTimeout(()=>reject(Error('timeout')),3000))]);console.log('PASS '+name);}catch(error){failed++;console.error('FAIL '+name+'\n'+error.stack);}finally{clearTimeout(timer);}}console.log(`MCP resources UI: ${cases.length-failed}/${cases.length} passed; ${failed} failed (offline VM + HTML5 parser, not native)`);if(failed)process.exitCode=1;})();
