/* Run: node settings.test.cjs [path/to/settings.js] */
const fs=require('node:fs'), vm=require('node:vm'), assert=require('node:assert/strict');
const source=fs.readFileSync(process.argv[2] || require('node:path').join(__dirname,'../renderer/settings.js'),'utf8');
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
 assert(S.render('schedules',A).includes('未接入执行器'));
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
 A=mock();A.form=async()=>({json:'{'});await assert.rejects(()=>S.handleClick(b('backup-import'),A),/有效 JSON/);
 A=mock();A.form=async()=>({json:'{"version":1,"providers":[]}'});await S.handleClick(b('backup-import'),A);assert.equal(A.calls[0][1],'/api/import');
 A=mock();A.form=async()=>({json:JSON.stringify([{name:'One',type:'openAI',baseUrl:'https://example.com/v1',models:[]},{name:'Two',type:'gemini',baseUrl:'https://example.com/v1beta',models:[]}])});await S.handleClick(b('provider-import'),A);assert.equal(A.calls.length,1);assert.equal(A.calls[0][1],'/api/import');assert.equal(A.calls[0][2].data.format,'rikka-providers');assert.equal(A.calls[0][2].data.providers.length,2);
 A=mock();A.form=async()=>({json:JSON.stringify([{name:'Good',type:'openAI',baseUrl:'https://example.com/v1'},{name:'Bad',type:'invalid',baseUrl:'https://example.com'}])});await assert.rejects(()=>S.handleClick(b('provider-import'),A),/有效 type/);assert.equal(A.calls.length,0);
 console.log('PASS settings render, escaping, CRUD, typed collections, honest connection, blank-key preservation, secret-free export');
})().catch(e=>{console.error(e);process.exitCode=1;});
