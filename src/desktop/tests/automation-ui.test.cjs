/* Run: node automation-ui.test.cjs [path/to/settings.js]; VM-only, no network. */
'use strict';
const fs=require('node:fs'),vm=require('node:vm'),assert=require('node:assert/strict'),path=require('node:path');
const source=fs.readFileSync(process.argv[2]||(fs.existsSync(path.join(__dirname,'settings.js'))?path.join(__dirname,'settings.js'):path.join(__dirname,'../renderer/settings.js')),'utf8');
const context={window:{},URL,Intl,console};
vm.runInNewContext(source,context,{filename:'settings.js'});
const S=context.window.DesktopSettings;
const original='\n\r\n  原样 prompt </textarea><script>provider()</script>  \r\n';
const input='\n  显式 input \r\n';
const esc=v=>String(v??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const clone=v=>JSON.parse(JSON.stringify(v));
const statuses=['running','complete','error','stopped','timed_out','interrupted'];
function mock(){
 const A={state:{providers:[{id:'p',name:'<svg onload=evil()>',models:[{id:'m',name:'<img src=x>'}]}],settings:{},collections:{groups:[{id:'g',name:'<group>'}],schedules:[{id:'s',name:'<script>schedule</script>',prompt:original,modelId:'group:g',timezone:'UTC',cron:'* * * * *',triggerAtMillis:0,maxMinutes:10,enabled:true}],workflows:[{id:'w',name:'Flow',modelId:'group:g',maxMinutes:10,enabled:true,steps:[{name:'First',prompt:original},{name:'Second',prompt:'\n second \r\n',modelId:'p:m'}]}]},automation:{armed:[],runs:[],available:true,mode:'text-only-app-open',maxActive:4}},setting:'schedules',escape:esc,icon:()=>'<svg></svg>',calls:[],forms:[],answers:[{input},{confirmAutomation:true}],renders:0,reloads:0,opened:[],revision:'frozen-revision',runOutcome:null,previewCount:0,toast:()=>{}};
 A.render=()=>{A.renders++;};A.reload=async()=>{A.reloads++;};A.openSession=async id=>{A.opened.push(id);};
 A.form=async config=>{A.forms.push(config);return A.answers.shift()??null;};
 A.request=async(method,url,body)=>{
   A.calls.push([method,url,clone(body??null)]);
   if(url==='/api/automation/preview'){
     A.previewCount++;
     const cfg=A.state.collections[body.kind==='schedule'?'schedules':'workflows'].find(x=>x.id===body.sourceId);
     return {kind:body.kind,sourceId:body.sourceId,name:cfg.name,revision:A.revision,modelIds:['p:m','other:m</textarea>'],...(body.kind==='schedule'?{prompt:cfg.prompt}:{steps:cfg.steps.map((x,i)=>({...x,name:x.name||`Step ${i+1}`,modelId:x.modelId||cfg.modelId}))}),input:body.input,timeoutSeconds:(cfg.maxMinutes??10)*60,capability:'text-only',nextRunAtMillis:A.previewCount};
   }
   if(url==='/api/automation/status')return clone(A.state.automation);
   if(url==='/api/automation/runs'&&A.runOutcome)throw A.runOutcome;
   return {id:'run-1'};
 };
 return A;
}
function b(action,extra={}){return {dataset:{saction:'automation-'+action,id:'s',collection:'schedules',...extra},disabled:false};}
const click=(A,action,extra)=>S.handleClick(b(action,extra),A);
const posts=(A,url)=>A.calls.filter(c=>c[0]==='POST'&&c[1]===url);
const resetAnswers=(A,value=input)=>{A.answers=[{input:value},{confirmAutomation:true}];};
(async()=>{
 // The live settings sidebar must expose the pages; rendering settings.js alone missed this.
 const navigationContext={window:{}};
 vm.runInNewContext(fs.readFileSync(path.join(__dirname,'../renderer/reference-ui.js'),'utf8'),navigationContext,{filename:'reference-ui.js'});
 const navigation=navigationContext.window.ReferenceUI.settingsNavigation();
 for(const key of ['schedules','workflows'])assert.equal((navigation.match(new RegExp(`data-setting="${key}"`,'g'))||[]).length,1,`Missing or duplicated automation settings navigation: ${key}`);
 // Render is inert, optional status is safe, content and attribute text are escaped.
 let A=mock();delete A.state.automation;assert(S.render('schedules',A).includes('未确认可用'));assert.equal(A.calls.length,0);
 A=mock();A.state.automation.armed=[{sourceId:'s',revision:'<armed>',nextRunAtMillis:1234}];
 A.state.automation.runs=statuses.map((status,i)=>({id:'r'+i,sourceId:'s',kind:'schedule',name:'<script>run</script>',status,createdAt:i,finishedAt:10,error:'<img onerror=bad()>',steps:[{sessionId:'session" onclick="evil',name:'<b>step</b>',status:'<pending>'}]}));
 let html=S.render('schedules',A);for(const status of statuses)assert(html.includes('状态：'+status));
 for(const raw of ['<script>run','<script>schedule','<img onerror','<b>step','<pending>','" onclick="evil'])assert(!html.includes(raw),raw);
 assert(html.includes('&lt;img onerror=bad()&gt;'));assert(html.includes('&lt;armed&gt;'));assert(html.includes('1234'));assert(html.includes('data-saction="automation-stop"'));
 assert(!S.render('workflows',A).includes('状态：running'));assert.equal(A.calls.length,0);
 // Cancel before preview and after preview cannot run/arm; preview-only never executes.
 A=mock();A.answers=[null];await click(A,'run');assert.equal(A.calls.length,0);
 A=mock();A.answers=[{input},null];await click(A,'run');assert.equal(posts(A,'/api/automation/preview').length,1);assert.equal(posts(A,'/api/automation/runs').length,0);
 A=mock();A.answers=[null];await click(A,'arm');assert.equal(posts(A,'/api/automation/arms').length,0);
 A=mock();await click(A,'preview');assert.equal(posts(A,'/api/automation/runs').length,0);assert.equal(posts(A,'/api/automation/arms').length,0);
 // Exact bytes, revision, provider scope and all effective model references are reviewed read-only.
 A=mock();await click(A,'run');
 let review=A.forms[1];for(const name of ['models','scope','inputReview','promptReview']){const f=review.fields.find(x=>x.name===name);assert(f);assert.equal(f.type,'raw');assert.equal(f.readOnly,true);}
 assert.equal(review.fields.find(x=>x.name==='promptReview').value,original);assert.equal(review.fields.find(x=>x.name==='inputReview').value,input);
 assert.equal(review.fields.find(x=>x.name==='models').value,'p:m\nother:m</textarea>');
 assert(review.description.includes('付费'));assert(review.description.includes('多个已配置服务商'));assert(review.description.includes('不使用工具'));assert(review.description.includes('不唤醒系统'));
 const scope=JSON.parse(review.fields.find(x=>x.name==='scope').value);assert.equal(scope.revision,'frozen-revision');assert.equal(scope.timeoutSeconds,600);assert.equal(scope.mode,'text-only-app-open');
 let run=posts(A,'/api/automation/runs')[0][2];assert.equal(run.revision,'frozen-revision');assert.equal(run.input,input);assert.equal(run.kind,'schedule');assert.equal(run.sourceId,'s');assert.equal(typeof run.requestId,'string');assert(run.requestId.length>10);assert(!('prompt' in run));assert(A.calls.some(c=>c[0]==='GET'&&c[1]==='/api/automation/status'));
 // A completed acknowledgement clears intent; another explicit start gets a fresh request ID.
 const completedId=run.requestId;resetAnswers(A);await click(A,'run');assert.notEqual(posts(A,'/api/automation/runs').at(-1)[2].requestId,completedId);
 // Workflow original prompts, sequential models, initial input and default picker groups.
 A=mock();A.setting='workflows';await click(A,'run',{id:'w',collection:'workflows'});review=A.forms[1];
 assert.equal(review.fields.find(f=>f.name==='stepPrompt0').value,original);assert.equal(review.fields.find(f=>f.name==='stepPrompt1').value,'\n second \r\n');assert.equal(review.fields.find(f=>f.name==='stepModel0').value,'group:g');assert.equal(posts(A,'/api/automation/runs')[0][2].kind,'workflow');
 // Stale rejection is surfaced safely and never silently retried.
 A=mock();A.runOutcome=new Error('409 stale revision <script>rejected</script>');await assert.rejects(()=>click(A,'run'),/409 stale revision/);assert.equal(posts(A,'/api/automation/runs').length,1);html=S.render('schedules',A);assert(html.includes('409 stale revision &lt;script&gt;'));assert(!html.includes('<script>rejected'));
 // Ambiguous transport retries preserve ID even when server next-run timestamp changes.
 A=mock();A.runOutcome=new Error('transport response lost');await assert.rejects(()=>click(A,'run'),/transport/);const ambiguous=posts(A,'/api/automation/runs')[0][2].requestId;
 resetAnswers(A);await assert.rejects(()=>click(A,'run'),/transport/);assert.equal(posts(A,'/api/automation/runs')[1][2].requestId,ambiguous);
 resetAnswers(A,input+'changed');await assert.rejects(()=>click(A,'run'),/transport/);const changed=posts(A,'/api/automation/runs').at(-1)[2].requestId;assert.notEqual(changed,ambiguous);
 resetAnswers(A,input+'changed');A.revision='changed-revision';await assert.rejects(()=>click(A,'run'),/transport/);assert.notEqual(posts(A,'/api/automation/runs').at(-1)[2].requestId,changed);
 // UUID path and fallback both work; duplicate operation per source is ignored while modal waits.
 let uuid=0;context.window.crypto={randomUUID:()=>`uuid-${++uuid}`};A=mock();await click(A,'run');assert.equal(posts(A,'/api/automation/runs')[0][2].requestId,'uuid-1');delete context.window.crypto;
 A=mock();let release;A.form=async config=>{A.forms.push(config);return new Promise(resolve=>{release=resolve;});};const button=b('run');const pending=S.handleClick(button,A);assert.equal(button.disabled,true);await click(A,'run');await click(A,'arm');assert.equal(A.forms.length,1);assert.equal(A.calls.length,0);assert(S.render('schedules',A).includes('data-saction="automation-run" data-collection="schedules" data-id="s" disabled'));release(null);await pending;assert.equal(button.disabled,false);
 // Mutation while confirming invalidates locally before admission.
 A=mock();const form=A.form;A.form=async config=>{const value=await form(config);if(config.fields.some(f=>f.name==='confirmAutomation'))A.state.collections.schedules[0].prompt='changed';return value;};await assert.rejects(()=>click(A,'run'),/配置已变化/);assert.equal(posts(A,'/api/automation/runs').length,0);
 // Runnable typing rejects metadata placeholders and malformed steps before any network.
 for(const [key,value,pattern] of [['enabled',false,/启用/],['maxMinutes',31,/预算/],['maxMinutes','10',/预算/],['triggerAtMillis',-1,/epoch/],['triggerAtMillis',1.5,/epoch/],['cron','* * *',/五字段/],['timezone','not/a/zone',/时区/],['prompt',' ',/提示词/],['modelId','',/模型/]]){A=mock();A.state.collections.schedules[0][key]=value;await assert.rejects(()=>click(A,'run'),pattern);assert.equal(A.calls.length,0);}
 for(const steps of [[],Array.from({length:17},()=>({prompt:'x'})),[{prompt:123}],[{name:5,prompt:'x'}],[{prompt:'x',modelId:4}],[{prompt:'x',extra:true}],[{prompt:' '}],[null]]){A=mock();A.state.collections.workflows[0].steps=steps;await assert.rejects(()=>click(A,'run',{id:'w',collection:'workflows'}),/步骤/);assert.equal(A.calls.length,0);}
 A=mock();A.state.collections.schedules[0].cron='';await assert.rejects(()=>click(A,'arm'),/触发时间/);assert.equal(A.calls.length,0);
 // Invalid preview data cannot authorize any execution.
 for(const mutate of [p=>{p.revision='';},p=>{p.sourceId='other';},p=>{p.input='changed';},p=>{p.modelIds=[5];},p=>{p.timeoutSeconds=1801;},p=>{p.capability='tools';}]){A=mock();const req=A.request;A.request=async(...args)=>{const p=await req(...args);if(args[1]==='/api/automation/preview')mutate(p);return p;};await assert.rejects(()=>click(A,'run'),/预览响应无效/);assert.equal(posts(A,'/api/automation/runs').length,0);}
 // Arm uses only preview revision and no run POST; disabling config doesn't hide disarm.
 A=mock();A.answers=[{confirmAutomation:true}];await click(A,'arm');assert.equal(posts(A,'/api/automation/arms')[0][2].revision,'frozen-revision');assert.equal(posts(A,'/api/automation/runs').length,0);
 A.state.collections.schedules[0].enabled=false;A.state.automation.armed=[{sourceId:'s',revision:'r',nextRunAtMillis:99}];html=S.render('schedules',A);assert(html.includes('data-saction="automation-disarm" data-collection="schedules" data-id="s" '));await click(A,'disarm');assert(A.calls.some(c=>c[0]==='DELETE'&&c[1]==='/api/automation/arms/s'));
 A=mock();A.state.automation.runs=[{id:'run/id',sourceId:'s',kind:'schedule',status:'running',steps:[]}];await click(A,'stop',{runId:'run/id'});assert(A.calls.some(c=>c[0]==='POST'&&c[1]==='/api/automation/runs/run%2Fid/stop'));
 A=mock();await click(A,'refresh',{id:''});assert.equal(A.calls.length,1);assert.equal(A.calls[0][1],'/api/automation/status');await click(A,'transcript',{sessionId:'transcript/id'});assert.deepEqual(A.opened,['transcript/id']);
 // Finishing after navigation never repaints provider form/password input; no polling exists.
 A=mock();A.setting='providers';await click(A,'refresh',{id:''});assert.equal(A.renders,0);assert.equal(A.reloads,0);
 // Save is inert, numeric fields are typed, prompt bytes stay untouched and groups are selectable.
 A=mock();A.answers=[null];await S.handleClick({dataset:{saction:'collection-add',collection:'schedules'}},A);let fields=A.forms[0].fields;assert.equal(fields.find(f=>f.name==='enabled').value,false);assert.equal(fields.find(f=>f.name==='maxMinutes').value,10);assert.equal(fields.find(f=>f.name==='cron').required,undefined);assert(fields.find(f=>f.name==='cron').help.includes('五字段'));assert(fields.find(f=>f.name==='modelId').options.some(o=>o.value==='group:g'));
 const saveValues={name:'Saved',cron:'',timezone:'UTC',prompt:original,modelId:'group:g',maxMinutes:'30',triggerAtMillis:'0',enabled:true};
 A=mock();A.answers=[saveValues];await S.handleClick({dataset:{saction:'collection-add',collection:'schedules'}},A);assert.equal(A.calls.length,1);assert.equal(A.calls[0][1],'/api/collections/schedules');assert.equal(A.calls[0][2].prompt,original);assert.equal(A.calls[0][2].maxMinutes,30);assert.equal(A.calls[0][2].triggerAtMillis,0);
 A=mock();A.answers=[{name:'Flow',modelId:'group:g',maxMinutes:'',steps:JSON.stringify([{name:'a',prompt:original}]),enabled:false}];await S.handleClick({dataset:{saction:'collection-add',collection:'workflows'}},A);assert.equal(A.calls[0][2].steps[0].prompt,original);assert.equal(A.calls[0][2].maxMinutes,10);assert.equal(A.calls.length,1);
 for(const extra of [{maxMinutes:'31'},{maxMinutes:'0'},{maxMinutes:'1.5'},{triggerAtMillis:'-1'},{triggerAtMillis:'abc'}]){A=mock();A.answers=[{...saveValues,...extra}];await assert.rejects(()=>S.handleClick({dataset:{saction:'collection-add',collection:'schedules'}},A),/预算|一次性/);assert.equal(A.calls.length,0);}
 // Export preserves original automation prompts/history while removing new grant/idempotency state.
 A=mock();const data={state:{automation:{armed:[{sourceId:'s'}],arms:[1],grants:[1],executionGrants:[1],requestIds:['hidden'],idempotencyKeys:['hidden']},collections:{schedules:[{prompt:original,apiKey:'CONFIG_SECRET',requestId:'hidden'}],workflows:[{steps:[{prompt:original}]}]}}};let exported;A.request=async()=>clone(data);A.download=async(_name,text)=>{exported=JSON.parse(text);};await S.handleClick({dataset:{saction:'backup-export'}},A);assert.equal(exported.state.collections.schedules[0].prompt,original);assert.equal(exported.state.collections.workflows[0].steps[0].prompt,original);assert(!JSON.stringify(exported).includes('CONFIG_SECRET'));assert(!JSON.stringify(exported).includes('hidden'));assert.deepEqual(exported.state.automation,{});
 console.log('PASS automation UI: inert render/save/preview, exact prompt/input review, model refs/scope/budget, cancel, revision/stale rejection, stable ambiguous retries, changed-input IDs, duplicate lock, typed validation, arm/disarm/stop/refresh/transcript, escaping, no provider repaint, safe export');
})().catch(e=>{console.error(e);process.exitCode=1;});
