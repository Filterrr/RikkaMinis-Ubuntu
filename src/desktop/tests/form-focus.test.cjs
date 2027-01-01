/* Real form code in an offline VM; deferred frames must never steal a user's focus. */
'use strict';
const fs=require('node:fs'),vm=require('node:vm'),path=require('node:path'),assert=require('node:assert/strict');
const file=path.join(__dirname,'../renderer/app.js');
const original=fs.readFileSync(file,'utf8');
const init='  init().catch(err=>{A.toast(err.message);render();});';
assert.equal(original.split(init).length,2,'inject once, do not silently test another implementation');
const source=original.replace(init,'  window.testUI={showForm,closeDialog,newChat};');

function setup(){
  const nodes=new Map(),frames=[],forms=[],focus=[];
  const document={activeElement:null,addEventListener(){},querySelectorAll:()=>[]};
  function control(name,type='text'){
    return {name,type,value:'',checked:false,focus(){document.activeElement=this;focus.push(name);}};
  }
  const composer=control('composer');
  function createForm(markup){
    const inputs=[];
    for(const match of markup.matchAll(/<(input|textarea|select)\b([^>]*)(?:>([\s\S]*?)<\/\1>)?/g)){
      const attrs=match[2],name=attrs.match(/\bname="([^"]*)"/)?.[1];
      if(!name)continue;
      const type=attrs.match(/\btype="([^"]*)"/)?.[1]||match[1];
      const item=control(name,type);item.value=attrs.match(/\bvalue="([^"]*)"/)?.[1]||match[3]||'';
      inputs.push(item);
    }
    const submit=control('submit','submit');
    const form={inputs,submit,handlers:{},elements:{namedItem:name=>inputs.find(i=>i.name===name)},
      querySelectorAll:selector=>selector==='textarea'?inputs.filter(i=>i.type==='textarea'):[],
      querySelector:()=>inputs[0]||submit,
      addEventListener:(name,fn)=>{form.handlers[name]=fn;},reportValidity:()=>true};
    forms.push(form);nodes.set('#desktop-dialog',form);return form;
  }
  const root={childElementCount:0,html:'',
    set innerHTML(markup){this.html=markup;this.childElementCount=1;createForm(markup);},
    get innerHTML(){return this.html;},
    replaceChildren(){this.html='';this.childElementCount=0;nodes.delete('#desktop-dialog');},
    querySelectorAll:()=>[],addEventListener(){}};
  const generic={hidden:true,value:'',innerHTML:'',addEventListener(){},classList:{add(){},remove(){},toggle(){}}};
  document.querySelector=selector=>selector==='#dialog-root'?root:selector==='#message-input'?composer:nodes.get(selector)||generic;
  const context={window:{rikka:{},ReferenceUI:{icon:()=>''}},document,location:{search:'',hash:''},URLSearchParams,
    matchMedia:()=>({addEventListener(){}}),setTimeout,clearTimeout,requestAnimationFrame:fn=>{frames.push(fn);},console};
  vm.runInNewContext(source,context,{filename:file});
  return {A:context.window.DesktopApp,T:context.window.testUI,composer,document,forms,focus,frames,flush(){while(frames.length)frames.shift()();}};
}
const cases=[];
const test=(name,run)=>cases.push({name,run});
test('new dialog focuses its first field synchronously, before another input can be selected',async()=>{
  const m=setup();m.T.showForm({title:'Task',fields:[{name:'task',type:'textarea'},{name:'timeoutSeconds',type:'number',value:60}]});
  assert.equal(m.document.activeElement?.name,'task','focus must be established before showForm returns');
  m.T.closeDialog();
});
test('delayed animation frames cannot append a budget digit to the task',async()=>{
  const m=setup();m.T.showForm({title:'Task',fields:[{name:'task',type:'textarea'},{name:'timeoutSeconds',type:'number',value:60}]});
  const form=m.forms[0],task=form.elements.namedItem('task'),budget=form.elements.namedItem('timeoutSeconds');
  task.value='native-child-timeout';budget.focus();budget.value='';
  m.flush();
  m.document.activeElement.value+='3';
  assert.equal(task.value,'native-child-timeout','typing budget must not mutate a different field');
  assert.equal(budget.value,'3');m.T.closeDialog();
});
test('frame from a replaced dialog cannot move focus out of its new numeric field',async()=>{
  const m=setup();const first=m.T.showForm({title:'First',fields:[{name:'old'}]});
  const second=m.T.showForm({title:'Second',fields:[{name:'task',type:'textarea'},{name:'seconds',type:'number'}]});
  assert.equal(await first,null);const seconds=m.forms[1].elements.namedItem('seconds');seconds.focus();m.flush();
  assert.equal(m.document.activeElement,seconds);m.T.closeDialog();assert.equal(await second,null);
});
test('fieldless confirm focuses submit immediately and a closed dialog cannot refocus',async()=>{
  const m=setup();const promise=m.T.showForm({title:'Confirm'});
  assert.equal(m.document.activeElement,m.forms[0].submit);m.T.closeDialog();m.flush();
  assert.equal(m.document.activeElement.name,'composer');assert.equal(await promise,null);
});
test('reviewed textarea bytes including a leading LF survive synchronous focus and submit',async()=>{
  const m=setup(),text='\n<script>not markup</script>\n';
  const promise=m.T.showForm({title:'Reviewed',fields:[{name:'review',type:'textarea',value:text,readOnly:true}]});
  assert.equal(m.forms[0].elements.namedItem('review').value,text);
  m.forms[0].handlers.submit({preventDefault(){}});assert.equal((await promise).review,text);
});
test('newChat reload cannot steal a live subtask budget field or type into chat',async()=>{
  const m=setup();let release,admitted;const waiting=new Promise(resolve=>{admitted=resolve;});
  m.A.render=()=>{};m.A.state={sessions:[],projects:[],providers:[],settings:{},collections:{}};
  m.A.request=async(method,url)=>{
    if(method==='POST'&&url==='/api/sessions')return {id:'created',messages:[]};
    assert.equal(url,'/api/state');admitted();return new Promise(resolve=>{release=resolve;});
  };
  const creating=m.T.newChat();await waiting;
  const dialog=m.T.showForm({title:'启动文本子任务',fields:[{name:'task',type:'textarea'},{name:'timeoutSeconds',type:'number',value:60}]});
  const form=m.forms.at(-1),budget=form.elements.namedItem('timeoutSeconds');
  form.elements.namedItem('task').value='explicit task';budget.focus();budget.value='';
  release({...m.A.state,sessions:[{id:'created',messages:[]}]});await creating;m.flush();
  assert.equal(m.document.activeElement,budget,'late newChat completion must leave focus on budget');
  m.document.activeElement.value+='3';assert.equal(budget.value,'3');assert.equal(m.composer.value,'','budget input must not enter a chat draft');
  form.handlers.submit({preventDefault(){}});assert.equal((await dialog).timeoutSeconds,3);
});
(async()=>{let failed=0;for(const {name,run} of cases){try{await run();console.log('PASS '+name);}catch(error){failed++;console.error('FAIL '+name+'\n'+error.stack);}}
 console.log(`form focus: ${cases.length-failed}/${cases.length} passed`);if(failed)process.exitCode=1;
})();
