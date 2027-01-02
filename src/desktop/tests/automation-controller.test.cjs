/* Offline controller regression: generated automation transcripts cannot mutate or gain tools. */
'use strict';
const fs=require('node:fs'),vm=require('node:vm'),assert=require('node:assert/strict'),path=require('node:path');
let source=fs.readFileSync(path.join(__dirname,'../renderer/app.js'),'utf8');
source=source.replace("  init().catch(err=>{A.toast(err.message);render();});",'  window.automationController={composer,chatHeader,renderMessages,renderWorkspace,sendMessage,startSubagent,addDroppedFiles,toggleToolMode,selectContext,click,poll};');
assert(source.includes('window.automationController='));
const elements=new Map();
const get=selector=>{if(!elements.has(selector))elements.set(selector,{value:'never submit',innerHTML:'',outerHTML:'',scrollTop:0,scrollHeight:100,clientHeight:100,addEventListener(){},querySelectorAll:()=>[],classList:{add(){},remove(){},toggle(){}},focus(){}});return elements.get(selector);};
const context={window:{rikka:{},ReferenceUI:{icon:()=>''}},document:{querySelector:get,querySelectorAll:()=>[],addEventListener(){},activeElement:null},location:{search:'',hash:''},URLSearchParams,matchMedia:()=>({addEventListener(){}}),console,setTimeout,clearTimeout,requestAnimationFrame:fn=>fn()};
vm.runInNewContext(fs.readFileSync(path.join(__dirname,'../renderer/settings.js'),'utf8'),context,{filename:'settings.js'});
vm.runInNewContext(source,context,{filename:'app.js'});
const A=context.window.DesktopApp,T=context.window.automationController;
const calls=[];
A.currentSession='generated';A.currentProject='project';A.screen='chat';
A.state={providers:[],settings:{},projects:[{id:'project',name:'local',directory:''}],sessions:[{id:'generated',kind:'automation',automationRunId:'r',automationStepIndex:0,projectId:'',running:false,messages:[{id:'answer',role:'assistant',status:'complete',content:'<script>literal original</script>'}]}],agentRuns:[],automationRuns:[{id:'r',kind:'workflow',status:'complete',name:'<unsafe>'}],collections:{agents:[],groups:[],mcp:[],skills:[],memory:[]}};
A.toast=()=>{};A.render=()=>{};A.request=async(method,url,body)=>{calls.push({method,url,body});if(url==='/api/subagent-runs')return [];if(url==='/api/automation/runs/r')return A.state.automation?.runs[0]||A.state.automationRuns[0];if(url==='/api/state')return A.state;if(url.startsWith('/api/sessions/'))return A.state.sessions[0];return {};};
(async()=>{
  const composer=T.composer();assert(composer.includes('只读自动化步骤'));assert(composer.includes('返回运行记录'));assert(!composer.includes('message-input'));assert(!composer.includes('data-action="send"'));
  const header=T.chatHeader();assert(!header.includes('data-action="more"'));assert(header.includes('只读自动化步骤'));
  const messages=T.renderMessages();assert(!messages.includes('data-action="regenerate"'));assert(!messages.includes('<script>literal'));
  await T.sendMessage('blocked');await T.startSubagent('anything');await T.addDroppedFiles([{text(){throw Error('never read file');}}]);await T.toggleToolMode();await T.selectContext();
  assert.equal(calls.length,0);
  for(const action of ['stop','more','model','thinking','regenerate','attach','edit-project']){
    const button={dataset:{action},hasAttribute:()=>false,closest:()=>null,classList:{contains:()=>false}};
    await T.click({target:{closest:selector=>selector==='button'?button:null}});
  }
  assert.equal(calls.length,0);
  assert(!T.composer().includes('<unsafe>'));
  A.state.sessions[0].messages=[];assert(T.renderMessages().includes('尚未开始'));assert(!T.renderMessages().includes('stream-loading'));
  // Idle/pending generated steps continue fetching their own transcript, never replace settings secrets.
  A.screen='settings';get('#settings-provider-key').value='unsaved-key';get('#main-view').innerHTML='provider form';await T.poll();
  assert(calls.some(row=>row.url==='/api/sessions/generated'));assert.equal(get('#settings-provider-key').value,'unsaved-key');assert.equal(get('#main-view').innerHTML,'provider form');
  console.log('PASS automation transcript controller: read-only composer, forged controls, no tools/context/attachments/subagents, pending polling and settings draft protection');
})().catch(error=>{console.error(error);process.exitCode=1;});
