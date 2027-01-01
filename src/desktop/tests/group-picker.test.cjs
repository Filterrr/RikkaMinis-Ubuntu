/* Pure renderer tests: no IPC, network, model calls, DOM package, or fixture changes. */
const fs=require('node:fs'),vm=require('node:vm'),assert=require('node:assert/strict'),path=require('node:path');
let source=fs.readFileSync(path.join(__dirname,'../renderer/app.js'),'utf8');
source=source.replace("  init().catch(err=>{A.toast(err.message);render();});", "  window.testUI={modelOptions,selectedModel,selectedModelId,selectionLabel,sendMessage,newChat,renderModelAttempts,renderMessages,composer,click};");
assert(source.includes('window.testUI='));
const element={value:'hello',addEventListener(){},querySelectorAll:()=>[],classList:{add(){},remove(){}},focus(){}};
const document={querySelector:()=>element,querySelectorAll:()=>[],addEventListener(){}};
const context={window:{ReferenceUI:{icon:()=>''}},document,location:{search:'',hash:''},URLSearchParams,matchMedia:()=>({addEventListener(){}}),console,setTimeout,clearTimeout,requestAnimationFrame:fn=>fn()};
vm.runInNewContext(source,context,{filename:'app.js'});
const A=context.window.DesktopApp,T=context.window.testUI;
function reset(){
 A.state={providers:[{id:'p',name:'Provider',enabled:true,hasKey:true,models:[{id:'m',name:'Model',outputModalities:['text']}]}],settings:{defaultModelId:'p:m'},collections:{groups:[{id:'g',name:'Ordered',enabled:true,memberModelIds:['p:m']}]},sessions:[],projects:[]};
 A.currentSession='';A.currentProject='';A.reload=async()=>{};A.render=()=>{};A.toast=msg=>{A.notice=msg;};A.notice='';
 const calls=[];A.request=async(method,url,body)=>{calls.push({method,url,body});return url==='/api/sessions'?{id:'s',messages:[],modelId:body.modelId}:{runId:'run'};};return calls;
}
(async()=>{
 let calls=reset();assert(T.modelOptions().some(o=>o.value==='group:g'));assert.equal(T.selectedModel().value,'p:m');
 A.state.settings.defaultModelId='group:g';assert.equal(T.selectedModel().group.id,'g');assert(T.selectionLabel().includes('Ordered'));assert(T.composer().includes('多个配置的服务商'));
 await T.sendMessage('group test');assert.equal(calls.length,2);assert.equal(calls[0].body.modelId,'group:g');assert.equal(calls[1].body.modelId,'group:g');assert.equal(A.state.sessions[0].modelId,'group:g');
 calls=reset();A.state.providers=[];A.state.settings.defaultModelId='group:g';await T.sendMessage('server resolves members');assert.equal(calls.length,2);assert.equal(calls[1].body.modelId,'group:g');
 for(const id of ['gone:missing','group:missing','missing']){calls=reset();A.state.settings.defaultModelId=id;assert.equal(T.selectedModel(),undefined);await T.sendMessage('must not silently fallback');assert.equal(calls.length,0);assert(A.notice.includes('不会自动'));assert(T.selectionLabel().includes(id));}
 calls=reset();A.state.sessions=[{id:'s',modelId:'group:missing',messages:[]}];A.currentSession='s';assert.equal(T.selectedModel(),undefined);await T.sendMessage('invalid session overrides valid default');assert.equal(calls.length,0);
 calls=reset();A.state.settings.defaultModelId='';assert.equal(T.selectedModel().value,'p:m');A.state.settings.defaultModelId='m';assert.equal(T.selectedModel().value,'p:m');
 calls=reset();A.state.settings.defaultModelId='m';A.state.providers.push({...A.state.providers[0],id:'other'});assert.equal(T.selectedModel(),undefined);await T.sendMessage('ambiguous raw id');assert.equal(calls.length,0);
 calls=reset();A.state.providers[0].models.push({id:'namespace:chat',name:'Namespaced',outputModalities:['text']});A.state.settings.defaultModelId='namespace:chat';assert.equal(T.selectedModel().value,'p:namespace:chat');
 calls=reset();A.state.providers[0].hasKey=false;A.setSetting=()=>{};await T.sendMessage('missing direct key');assert.equal(calls.length,0);
 calls=reset();A.state.settings.defaultModelId='group:g';let form;A.form=async config=>{form=config;return {modelId:'group:g'};};await T.click({target:{closest:sel=>sel==='button'?{dataset:{action:'model'},hasAttribute:()=>false,closest:()=>null,classList:{contains:()=>false}}:null}});assert(form.description.includes('多个配置的服务商'));assert(form.fields[0].options.some(o=>o.value==='group:g'));assert.equal(calls[0].body.defaultModelId,'group:g');
 calls=reset();A.state.settings.defaultModelId='group:missing';A.form=async config=>{form=config;return null;};await T.click({target:{closest:sel=>sel==='button'?{dataset:{action:'model'},hasAttribute:()=>false,closest:()=>null,classList:{contains:()=>false}}:null}});assert.equal(form.fields[0].value,'group:missing');assert(form.fields[0].options.some(o=>o.value==='group:missing'));assert.equal(calls.length,0);
 const html=T.renderModelAttempts({groupId:'g',modelId:'p:m',status:'complete',attempts:[{modelId:'gone:model',status:'error',httpStatus:503,error:'<script>bad()</script>'},{modelId:'p:m',status:'complete'}]});assert(html.includes('实际命中'));assert(html.includes('Provider / Model'));assert(html.includes('503'));assert(html.includes('失败'));assert(html.includes('完成'));assert(!html.includes('<script>'));assert.equal(T.renderModelAttempts({modelId:'p:m'}),'');
 // These cases must agree with the service, not silently re-qualify a stale selection.
 calls=reset();A.state.providers.push({id:'q',name:'Collision',enabled:true,hasKey:true,models:[{id:'p:m',name:'Raw collision'}]});A.state.settings.defaultModelId='p:m';assert.equal(T.selectedModel().value,'p:m');
 A.state.providers[0].enabled=false;assert.equal(T.selectedModel(),undefined);await T.sendMessage('disabled qualified identity');assert.equal(calls.length,0);assert(A.notice.includes('不会自动'));
 calls=reset();A.state.providers[0].models[0].outputModalities=['image'];A.state.providers.push({id:'q',enabled:true,hasKey:true,models:[{id:'p:m'}]});assert.equal(T.selectedModel(),undefined);await T.sendMessage('non-text qualified identity');assert.equal(calls.length,0);
 calls=reset();A.state.settings.defaultModelId='m';A.state.providers.push({id:'disabled',enabled:false,hasKey:true,models:[{id:'m'}]});assert.equal(T.selectedModel(),undefined);await T.sendMessage('ambiguous raw identity includes disabled provider');assert.equal(calls.length,0);
 calls=reset();A.state.providers[0].models.push({id:'group:missing',name:'Reserved prefix'});A.state.settings.defaultModelId='group:missing';assert.equal(T.selectedModel(),undefined);await T.sendMessage('missing group cannot become a raw model');assert.equal(calls.length,0);
 // Group default wins over global, null inherits, and the picker patches only the group.
 for(const [groupThinking,globalThinking,wanted,label] of [['LOW','HIGH','LOW','轻量思考'],['OFF','HIGH','OFF','关闭思考'],[null,'MEDIUM','MEDIUM','标准思考'],['',undefined,'HIGH','深度思考']]){
   calls=reset();A.state.settings.defaultModelId='group:g';A.state.settings.thinkingLevel=globalThinking;A.state.collections.groups[0].defaultThinkingLevel=groupThinking;
   assert(T.composer().includes(label));await T.sendMessage('group thinking default');assert.equal(calls[1].body.thinkingLevel,wanted);
 }
 calls=reset();A.state.settings.defaultModelId='group:g';A.state.settings.thinkingLevel='HIGH';A.state.collections.groups[0].defaultThinkingLevel='LOW';let thinkingForm;
 A.form=async config=>{thinkingForm=config;return {thinkingLevel:'OFF'};};await T.click({target:{closest:sel=>sel==='button'?{dataset:{action:'thinking'},hasAttribute:()=>false,closest:()=>null,classList:{contains:()=>false}}:null}});
 assert(thinkingForm.description.includes('此模型组'));assert.equal(thinkingForm.fields[0].value,'LOW');assert.equal(calls.length,1);assert.equal(calls[0].url,'/api/collections/groups/g');assert.equal(calls[0].body.defaultThinkingLevel,'OFF');assert.equal(A.state.settings.thinkingLevel,'HIGH');
 calls=reset();A.form=async()=>({thinkingLevel:'MEDIUM'});await T.click({target:{closest:sel=>sel==='button'?{dataset:{action:'thinking'},hasAttribute:()=>false,closest:()=>null,classList:{contains:()=>false}}:null}});assert.equal(calls[0].url,'/api/settings');assert.equal(calls[0].body.thinkingLevel,'MEDIUM');
 console.log('PASS group chat/default picker, exact identity and disabled collisions, reserved group targets, group thinking defaults and targeted edits, invalid selections, actual model and escaped attempt metadata');
})().catch(e=>{console.error(e);process.exitCode=1;});
