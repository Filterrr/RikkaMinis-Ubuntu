/* Offline HTML5 parsing proof for the actual renderer output; no GUI or network. */
'use strict';
const fs=require('node:fs'),path=require('node:path'),vm=require('node:vm');
const assert=require('node:assert/strict'),{parseFragment}=require('parse5');
const appPath=process.env.RIKKA_APP_JS||path.join(__dirname,'../renderer/app.js');
const init='  init().catch(err=>{A.toast(err.message);render();});';
const original=fs.readFileSync(appPath,'utf8');assert.equal(original.split(init).length,2);
const source=original.replace(init,'  window.testUI={renderToolInvocations,renderMessages};');
const node={addEventListener(){},querySelectorAll:()=>[],classList:{add(){},remove(){}}};
const ctx={window:{ReferenceUI:{icon:()=>''}},document:{querySelector:()=>node,querySelectorAll:()=>[],addEventListener(){}},location:{search:'',hash:''},URLSearchParams,matchMedia:()=>({addEventListener(){}}),console};
vm.runInNewContext(source,ctx,{filename:appPath});
const A=ctx.window.DesktopApp,T=ctx.window.testUI;
A.currentSession='S';A.state.sessions=[{id:'S',messages:[]}];
const samples=[['leading LF','\nfirst\nlast'],['CRLF','\r\nfirst\r\nlast\r'],['HTML entities','</span></pre><script>x()</script><img src=x onerror=x>&<>"\'&#13;'],['literal zero width','\u200bfirst\u200b\n\u200d\ufeff'],['empty',''],['LF only','\n'],['long text','\n'+('完整原文<&>\r\n'.repeat(10000))]];
const cases=[];
for(const [name,text] of samples)for(const structured of [false,true]){
 const message={id:'M',role:'assistant',status:'complete',content:'answer',toolInvocations:[{id:'P',runId:'R',status:'complete',name:'file_read',directory:text,arguments:text,result:structured?{content:text}:text,error:text}]};
 A.state.sessions[0].messages=[message];
 const expected=['S / M / R / P',text,text,structured?JSON.stringify({content:text},null,2):text,...(structured?[text]:[]),text];
 for(const [route,html] of [['card',T.renderToolInvocations(message)],['messages',T.renderMessages()]])cases.push({name:`${name} structured=${structured} ${route}`,html,expected});
}
// parse5 implements the actual HTML5 PRE first-newline and input normalization rules.
const descendants=root=>[root,...(root.childNodes||[]).flatMap(descendants)];
const textContent=root=>root.nodeName==='#text'?root.value:(root.childNodes||[]).map(textContent).join('');
for(const item of cases){
 const nodes=descendants(parseFragment(item.html));
 assert.deepEqual(nodes.filter(n=>n.tagName==='pre').map(textContent),item.expected,item.name);
 assert(!nodes.some(n=>n.tagName==='script'||n.tagName==='img'),item.name+' injected markup');
 console.log('PASS HTML5 textContent '+item.name);
}
console.log(`tool raw text HTML5: ${cases.length}/${cases.length} passed; locked parse5; no native GUI`);
