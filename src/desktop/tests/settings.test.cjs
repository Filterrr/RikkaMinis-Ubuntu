/* Run: node settings.test.cjs [path/to/settings.js] */
const fs=require('node:fs'), vm=require('node:vm'), assert=require('node:assert/strict');
const source=fs.readFileSync(process.argv[2] || (fs.existsSync(require('node:path').join(__dirname,'settings.js')) ? require('node:path').join(__dirname,'settings.js') : require('node:path').join(__dirname,'../renderer/settings.js')),'utf8');
const context={window:{},URL,console,document:{getElementById:()=>({value:'saved soul'})}};
vm.runInNewContext(source,context,{filename:'settings.js'});
const S=context.window.DesktopSettings;
const esc=v=>String(v??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
function mock(){const calls=[], forms=[], confirms=[];return {state:{providers:[{id:'p',name:'<img src=x onerror=alert(1)>',type:'openAI',baseUrl:'https://example.com/v1',hasKey:true,enabled:true,models:[{id:'m',name:'Model',inputModalities:['text'],outputModalities:['text']}]}],settings:{theme:'light',sendWithEnter:true,soul:'</textarea><script>bad()</script>'},collections:{groups:[],agents:[],skills:[],mcp:[],memory:[],schedules:[],workflows:[]},projects:[{id:'project',name:'Local',directory:'/tmp'}],usage:[{id:'u',modelId:'m',inputTokens:3,outputTokens:5,createdAt:1}]},health:{version:'1.2.3',sharedCore:true,capabilities:{files:true,terminal:false}},platform:'linux',currentProvider:'p',escape:esc,icon:()=>'<svg></svg>',toast:()=>{},request:async(...args)=>{calls.push(args);return {id:'new',ok:true,latencyMs:42,models:[]};},reload:async()=>{},render:()=>{},form:async config=>{forms.push(config);return null;},confirm:async text=>{confirms.push(text);return true;},setTheme:async()=>{},download:async()=>{},selectDirectory:async()=>'/chosen',calls,forms,confirms};}
function b(action,extra={}) {return {dataset:{saction:action,...extra},disabled:false};}
(async()=>{
 let A=mock();
 for(const key of ['providers','general','appearance','soul','groups','agents','skills','mcp','memory','schedules','workflows','usage','env','backup','storage','permissions','about']){
   const html=S.render(key,A);assert.equal(typeof html,'string');assert(html.length>100,key);assert(!html.includes('<img src=x'),key);assert(!html.includes('<script>bad()'),key);assert(!html.includes('data-action='),key);
 }
 assert(S.render('providers',A).includes('尚未测试连接'));
 assert(S.render('providers',A).includes('type="password" value=""'));
 assert(S.render('usage',A).includes('3'));
 assert(S.render('schedules',A).includes('启用配置不等于已布防'));
 assert(S.render('env',A).includes('未提供环境变量'));
 assert(S.render('permissions',A).includes('不可用'));
 assert.equal(await S.handleClick(b('not-owned'),A),false);
 await S.handleClick(b('provider-add'),A);assert(A.forms.at(-1).fields.some(f=>f.name==='apiKey'&&f.value===''));
 A.form=async()=>({name:'New',type:'openAI',baseUrl:'',apiKey:'',enabled:true});
 await S.handleClick(b('provider-add'),A);assert.equal(A.calls.at(-1)[1],'/api/providers');assert(!('apiKey' in A.calls.at(-1)[2]));assert.equal(A.calls.at(-1)[2].baseUrl,'https://api.openai.com/v1');
 A=mock();await S.handleClick(b('provider-toggle'),A);assert.equal(A.calls[0][2].enabled,false);
 A=mock();await S.handleClick(b('provider-delete'),A);assert.equal(A.calls[0][0],'DELETE');assert.equal(A.calls[0][1],'/api/providers/p');
 A=mock();let keyInput={value:''}, urlInput={value:'https://example.com/v1'};
 let save=b('provider-save');save.closest=()=>({querySelector:s=>s.includes('-key')?keyInput:urlInput});
 await S.handleClick(save,A);assert(!('apiKey' in A.calls[0][2]));
 keyInput.value=' new-secret ';await S.handleClick(save,A);assert.equal(A.calls.at(-1)[2].apiKey,'new-secret');assert.equal(keyInput.value,'');
 A=mock();A.request=async()=>{throw new Error('auth denied');};await assert.rejects(()=>S.handleClick(b('provider-test'),A),/auth denied/);assert(S.render('providers',A).includes('测试失败'));
 A=mock();await S.handleClick(b('provider-test'),A);assert.equal(A.calls[0][0],'POST');assert.equal(A.calls[0][1],'/api/providers/p/test');assert(S.render('providers',A).includes('42 ms'));
 A=mock();A.form=async()=>({id:'new-model',name:'New Model',contextWindow:'123',inputModalities:'text,image',outputModalities:'text'});await S.handleClick(b('model-add'),A);assert.equal(A.calls[0][2].models.length,2);assert.equal(A.calls[0][2].models[1].contextWindow,123);
 A=mock();A.form=async()=>({id:'m',contextWindow:0});await assert.rejects(()=>S.handleClick(b('model-add'),A),/相同模型/);
 A=mock();await S.handleClick(b('model-delete',{index:'0'}),A);assert.equal(A.calls[0][2].models.length,0);
 for(const name of ['groups','agents','skills','mcp','memory','schedules','workflows']){
   A=mock();await S.handleClick(b('collection-add',{collection:name}),A);const config=A.forms[0];assert(config.fields.length>1);assert(!config.fields.some(f=>f.type==='model'));
 }
 A=mock();A.form=async()=>({name:'MCP',transport:'stdio',command:'server',args:'["--arg"]',url:'',enabled:false});await S.handleClick(b('collection-add',{collection:'mcp'}),A);assert.equal(A.calls[0][1],'/api/collections/mcp');assert.equal(A.calls[0][2].args[0],'--arg');
 A=mock();A.form=async()=>({name:'MCP',transport:'stdio',command:'server',args:'[1]',url:''});await assert.rejects(()=>S.handleClick(b('collection-add',{collection:'mcp'}),A),/格式不正确/);
 A=mock();A.form=async()=>({name:'Memory',content:'hello',tags:'one, two',enabled:true});await S.handleClick(b('collection-add',{collection:'memory'}),A);assert.equal(A.calls[0][2].tags.length,2);
 A=mock();A.form=async()=>({name:'Flow',steps:'[{"name":"step"}]',enabled:false});await S.handleClick(b('collection-add',{collection:'workflows'}),A);assert.equal(A.calls[0][2].steps[0].name,'step');
 A=mock();await S.handleClick(b('collection-delete',{collection:'skills',id:'s'}),A);assert.equal(A.calls[0][1],'/api/collections/skills/s');
 A=mock();A.form=async()=>({sendWithEnter:false,defaultModelId:'p:m'});await S.handleClick(b('general-edit'),A);assert.equal(A.calls[0][2].sendWithEnter,false);
 A=mock();await S.handleClick(b('soul-save'),A);assert.equal(A.calls[0][2].soul,'saved soul');
 A=mock();await S.handleClick(b('project-directory',{id:'project'}),A);assert.equal(A.calls[0][2].directory,'/chosen');
 A=mock();let downloaded='';A.request=async()=>({providers:[{id:'p',apiKey:'SECRET',models:[]}],password:'SECRET',nested:{accessToken:'SECRET'}});A.download=async(name,content)=>{downloaded=content;};await S.handleClick(b('backup-export'),A);assert(!downloaded.includes('SECRET'));
 // The service has already validated/scrubbed these two opaque history subtrees.
 // Their business-data keys must survive the renderer download, not get scrubbed again.
 const opaque={secret:'business secret label',password:'not a credential field',authorization:'a resource heading',apiKey:'literal business key',token:'opaque resource token',path:'/a/resource/path',serverId:'original-server',text:'\n中文 🐧\r\n<script>literal text</script>',nested:[{accessToken:'literal content',credentials:{cookie:'not browser state'}}]};
 const backup={format:'rikka-desktop',version:1,state:{providers:[{id:'p',apiKey:'CONFIG_SECRET'}],settings:{nested:{password:'CONFIG_SECRET'}},sessions:[{id:'s',secret:'CONFIG_SECRET',messages:[{role:'assistant',content:'Visible original text',password:'CONFIG_SECRET',toolInvocations:[{id:'approval',name:'mcp_resource_read',arguments:{serverId:'original-server',uri:'custom://resource'},result:opaque}],toolTranscript:[{role:'tool',result:opaque}]}]}],collections:{mcp:[{id:'remote',secret:'CONFIG_SECRET'}]},unrelated:{toolInvocations:[{secret:'CONFIG_SECRET'}],toolTranscript:[{password:'CONFIG_SECRET'}]}}};
 const originalBackup=JSON.stringify(backup);A=mock();let portable;A.request=async()=>JSON.parse(originalBackup);A.download=async(name,content)=>{portable=JSON.parse(content);};await S.handleClick(b('backup-export'),A);
 assert.deepEqual(portable.state.sessions[0].messages[0].toolInvocations,backup.state.sessions[0].messages[0].toolInvocations);
 assert.deepEqual(portable.state.sessions[0].messages[0].toolTranscript,backup.state.sessions[0].messages[0].toolTranscript);
 assert(!JSON.stringify(portable).includes('CONFIG_SECRET'));assert.equal(JSON.stringify(backup),originalBackup);
 assert(S.render('backup',A).includes('工具参数与结果原文'));
 A=mock();A.form=async()=>({json:'{'});await assert.rejects(()=>S.handleClick(b('backup-import'),A),/有效 JSON/);
 A=mock();A.form=async()=>({json:'{"version":1,"providers":[]}'});await S.handleClick(b('backup-import'),A);assert.equal(A.calls[0][1],'/api/import');
 A=mock();let notice='';A.form=async()=>({json:'{"format":"rikka-desktop","version":1,"state":{}}'});A.toast=message=>{notice=message;};A.request=async()=>({ok:true,warnings:[{code:'group-aliases-collapsed',message:'<unsafe provider text>'}]});await S.handleClick(b('backup-import'),A);assert(notice.includes('1 个模型组'));assert(notice.includes('首个成员的成本'));assert(!notice.includes('unsafe'));
 A=mock();A.form=async()=>({json:JSON.stringify([{name:'One',type:'openAI',baseUrl:'https://example.com/v1',models:[]},{name:'Two',type:'gemini',baseUrl:'https://example.com/v1beta',models:[]}])});await S.handleClick(b('provider-import'),A);assert.equal(A.calls.length,1);assert.equal(A.calls[0][1],'/api/import');assert.equal(A.calls[0][2].data.format,'rikka-providers');assert.equal(A.calls[0][2].data.providers.length,2);
 A=mock();A.form=async()=>({json:JSON.stringify([{name:'Good',type:'openAI',baseUrl:'https://example.com/v1'},{name:'Bad',type:'invalid',baseUrl:'https://example.com'}])});await assert.rejects(()=>S.handleClick(b('provider-import'),A),/有效 type/);assert.equal(A.calls.length,0);
 const groupValues=(extra={})=>({name:'Group',description:'ordered',memberModelIds:'p:m\np:other',strategy:'fallback',fallbackStrategy:'default',enabled:true,memberCosts:'{"p:m":1}',defaultModelId:'p:m',agentModelId:'old:agent',subAgentModelId:'old:sub',...extra});
 A=mock();A.state.collections.groups=[{id:'g',name:'<script>group</script>',defaultModelId:'p:m',agentModelId:'gone:agent'}];
 let html=S.render('groups',A);assert(html.includes('group:g'));assert(html.includes('<ol>'));assert(!html.includes('<script>group'));assert(html.includes('多个配置的服务商'));
 await S.handleClick(b('collection-edit',{collection:'groups',id:'g'}),A);
 let groupForm=A.forms.at(-1);assert.equal(groupForm.fields.find(f=>f.name==='memberModelIds').value,'p:m');assert(groupForm.fields.find(f=>f.name==='modelReferenceCatalog').value.includes('p:m'));assert.equal(groupForm.fields.find(f=>f.name==='modelReferenceCatalog').readOnly,true);assert.equal(groupForm.fields.find(f=>f.name==='agentModelId').value,'gone:agent');assert(groupForm.fields.find(f=>f.name==='agentModelId').options.some(o=>o.value==='gone:agent'));
 A.state.collections.groups[0].memberModelIds=[];await S.handleClick(b('collection-edit',{collection:'groups',id:'g'}),A);assert.equal(A.forms.at(-1).fields.find(f=>f.name==='memberModelIds').value,'');assert(S.render('groups',A).includes('空组'));
 A=mock();A.form=async()=>groupValues();await S.handleClick(b('collection-add',{collection:'groups'}),A);assert.equal(A.calls[0][1],'/api/collections/groups');assert.deepEqual(Array.from(A.calls[0][2].memberModelIds),['p:m','p:other']);assert.equal(A.calls[0][2].memberCosts['p:m'],1);assert.equal(A.calls[0][2].enabled,true);assert.equal(A.calls[0][2].agentModelId,'old:agent');assert(!('modelReferenceCatalog' in A.calls[0][2]));
 for(const strategy of ['fallback','loadBalance','cheapestFirst']) {A=mock();A.form=async()=>groupValues({strategy,fallbackStrategy:'always',enabled:false,memberModelIds:'',memberCosts:'{}'});await S.handleClick(b('collection-add',{collection:'groups'}),A);assert.equal(A.calls[0][2].strategy,strategy);assert.equal(A.calls[0][2].fallbackStrategy,'always');assert.equal(A.calls[0][2].enabled,false);assert.equal(A.calls[0][2].memberModelIds.length,0);}
 for(const [values,pattern] of [[{memberModelIds:'p:m\np:m'},/不可重复/],[{memberModelIds:Array.from({length:65},(_,i)=>`p:m${i}`).join('\n')},/64/],[{memberModelIds:'group:g'},/具体模型引用/],[{memberModelIds:'missing-colon'},/具体模型引用/],[{strategy:'bogus'},/策略/],[{fallbackStrategy:'bogus'},/切换范围/],[{memberCosts:'{"p:m":0.5}'},/成员成本/],[{memberCosts:'{"p:gone":1}'},/成员成本/],[{memberCosts:'{"p:m":-1}'},/成员成本/],[{memberCosts:'{"p:m":1000001}'},/成员成本/],[{memberCosts:'{"p:m":"1"}'},/成员成本/],[{memberCosts:'[]'},/成员成本/]]) {A=mock();A.form=async()=>groupValues(values);await assert.rejects(()=>S.handleClick(b('collection-add',{collection:'groups'}),A),pattern);assert.equal(A.calls.length,0);}
 A=mock();A.state.collections.groups=[{id:'g',name:'Group',enabled:false}];A.state.settings.defaultModelId='group:g';await S.handleClick(b('general-edit'),A);assert(A.forms.at(-1).description.includes('多个配置的服务商'));assert(A.forms.at(-1).fields.find(f=>f.name==='defaultModelId').options.some(o=>o.value==='group:g'));assert(S.render('general',A).includes('模型组 · Group'));A.form=async()=>({defaultModelId:'group:g',sendWithEnter:true});await S.handleClick(b('general-edit'),A);assert.equal(A.calls.at(-1)[2].defaultModelId,'group:g');
 A=mock();A.state.settings.defaultModelId='group:missing';await S.handleClick(b('general-edit'),A);assert(A.forms.at(-1).fields.find(f=>f.name==='defaultModelId').options.some(o=>o.value==='group:missing'));
 A=mock();A.state.collections.groups=[{id:'g',name:'Thinking',memberModelIds:['p:m'],defaultThinkingLevel:'LOW'}];await S.handleClick(b('collection-edit',{collection:'groups',id:'g'}),A);assert.equal(A.forms.at(-1).fields.find(f=>f.name==='defaultThinkingLevel').value,'LOW');assert(A.forms.at(-1).fields.find(f=>f.name==='defaultThinkingLevel').options.some(o=>o.value===''));
 for(const thinking of ['',...['OFF','LOW','MEDIUM','HIGH','XHIGH','MAX','ULTRA']]){A=mock();A.form=async()=>groupValues({defaultThinkingLevel:thinking});await S.handleClick(b('collection-add',{collection:'groups'}),A);assert.equal(A.calls[0][2].defaultThinkingLevel,thinking||null);}
 A=mock();A.form=async()=>groupValues({defaultThinkingLevel:'bogus'});await assert.rejects(()=>S.handleClick(b('collection-add',{collection:'groups'}),A),/思考强度/);assert.equal(A.calls.length,0);
 const roleValues=(extra={})=>({name:'Role',description:'text role',modelId:'group:g',maxMinutes:5,thinkingLevel:'',systemPrompt:'role only',enabled:true,...extra});
 A=mock();A.state.collections.groups=[{id:'g',name:'Group'}];await S.handleClick(b('collection-add',{collection:'agents'}),A);let roleForm=A.forms.at(-1);assert(roleForm.description.includes('独立文本推理'));assert(roleForm.description.includes('不含文件'));assert(roleForm.fields.find(f=>f.name==='modelId').options.some(o=>o.value==='group:g'));assert.equal(roleForm.fields.find(f=>f.name==='maxMinutes').value,5);
 A.state.collections.agents=[{id:'a',name:'Old role',modelId:'group:missing'}];await S.handleClick(b('collection-edit',{collection:'agents',id:'a'}),A);assert.equal(A.forms.at(-1).fields.find(f=>f.name==='maxMinutes').value,5);assert(A.forms.at(-1).fields.find(f=>f.name==='modelId').options.some(o=>o.value==='group:missing'));
 for(const thinkingLevel of ['',null,'OFF','LOW','MEDIUM','HIGH','XHIGH','MAX','ULTRA']){A=mock();A.form=async()=>roleValues({maxMinutes:'120',thinkingLevel});await S.handleClick(b('collection-add',{collection:'agents'}),A);assert.equal(A.calls[0][2].maxMinutes,120);assert.equal(typeof A.calls[0][2].maxMinutes,'number');assert.equal(A.calls[0][2].thinkingLevel,thinkingLevel||null);assert.equal(A.calls[0][2].modelId,'group:g');}
 for(const [extra,pattern] of [[{maxMinutes:0},/整数分钟/],[{maxMinutes:121},/整数分钟/],[{maxMinutes:1.5},/整数分钟/],[{maxMinutes:'bad'},/整数分钟/],[{thinkingLevel:'bad'},/思考强度/]]){A=mock();A.form=async()=>roleValues(extra);await assert.rejects(()=>S.handleClick(b('collection-add',{collection:'agents'}),A),pattern);assert.equal(A.calls.length,0);}
 console.log('PASS settings render, escaping, CRUD, typed collections, honest connection, blank-key preservation, secret-free export, ordered groups, legacy/empty groups, strategies, costs, group thinking defaults and inheritance, group default picker; text roles group model, numeric budget and nullable thinking');
})().catch(e=>{console.error(e);process.exitCode=1;});
