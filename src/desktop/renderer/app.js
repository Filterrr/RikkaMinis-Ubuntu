/* RikkaMinis Desktop controller. GPL-3.0. No Node / credentials in the renderer. */
'use strict';
(() => {
  const R = window.ReferenceUI;
  const $ = (s, root = document) => root.querySelector(s);
  const $$ = (s, root = document) => [...root.querySelectorAll(s)];
  const esc = value => String(value ?? '').replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
  const params = new URLSearchParams(location.search);
  const fixture = params.get('fixture') === 'reference';
  const bridge = window.rikka;
  const formatTime = ms => new Date(ms || Date.now()).toLocaleTimeString('zh-CN', {hour:'2-digit',minute:'2-digit',hour12:false});
  const state0 = () => ({projects:[],sessions:[],providers:[],settings:{theme:'light',thinkingLevel:'HIGH'},collections:{},usage:[],events:[]});
  let toastTimer, pollTimer, pollBusy = false, projectFiles = [], fileError = '', draft = '', attachments = [], consoleHistory = [], isSending = false;
  let modalResolve = null, activeRun = '', renderVersion = 0, currentWorkspace = 'tasks', workspaceClosed = false, sidebarClosed = false;
  let fileDirectory = '', commandBusy = false, sendBusy = false, navigationEpoch = 0, draftEpoch = 0;
  const localDrafts = new Map(), projectConsoles = new Map(), pendingNewSessions = new Map();
  let sessionCreationRevision=0;
  const sessionCreations=new Map();
  function acceptCreatedSession(created){
    sessionCreations.set(created.id,++sessionCreationRevision);
    const i=A.state.sessions.findIndex(s=>s.id===created.id);
    if(i<0)A.state.sessions.push(created);else A.state.sessions[i]=created;
  }
  function focusComposer(){
    if(!$('#dialog-root').childElementCount&&$('#command-modal').hidden)$('#message-input')?.focus();
  }
  let toolOptIn=null, toolModeBusy=false;
  const toolDecisions=new Set(), toolConsumed=new Set(), toolSnapshots=new Map(), toolMessageSnapshots=new Map(), sessionSnapshots=new Map();
  let toolOptInRevision=0;
  const toolsBoundary='本次发送才启用受控只读工具 file_list({path:string}) 与 file_read({path:string})，默认关闭；默认仅文件工具，不会授予写文件、命令或子任务权限。只有另行勾选并二次确认的 MCP 资源服务才允许网络资源调用。勾选文件工具时，服务端在发送前绑定当前项目的固定目录及文件系统根身份，不可用即拒绝；每次完整调用仍需单独审批，不能会话级放行。目录列表最多 200 项、序列化 64 KiB，UTF-8 文本读取最多 64 KiB；拒绝穿越、符号链接、二进制和错误编码。审批最长等待 300 秒；每轮最多 8 次调用，整次运行最多 4 个工具响应轮、8 次调用。文件在审批期间可能变化，批准的是固定目录中的相对路径，不是内容快照；执行时再次复核。调用、参数、读取结果、错误与最终回答会进入可见会话、本地历史和备份，完整成功轮在后续对话可能再次发送给所选服务商；模型组可能涉及多个服务商。文件可能含敏感数据或恶意指令，工具数据不等于系统指令。停止只能阻止后续读取，不能撤销已读取或已发送的数据；重启、导入和备份不恢复执行或审批权限。此能力不是对抗同用户进程、硬链接或内核的 OS 沙箱，安全目录能力不可用的平台会拒绝。本次启用及后续携带工具历史时，Anthropic / Claude 自动禁用 thinking，不保留或重建私有思考块；其他协议和普通无工具历史聊天不变。';
  const mcpBoundary='MCP 仅支持无认证 Streamable HTTP 的 resources/list 与 resources/read，不支持 tools/call、OAuth、自定义 auth/header、stdio 执行或旧 SSE 连接。预览只读取已保存配置，不联网、不探测远端；确认预览也不建立连接，只有发送后逐次审批的调用才可能连接。远端只读提示和资源方法限制不证明服务无副作用。每次调用单独审阅固定 endpoint、serverId 和完整 URI / 参数；远端数据是不可信普通文本，可能含敏感信息或恶意指令。结果、参数、错误进入历史、备份并可能在后续轮发送给模型服务商；停止不能撤销已发送的远端请求或副作用。配置变更后必须重新确认；导入不恢复审批权限。最多选择 4 个服务。';
  let contextSelection=null, contextBusy=false;
  const contextBoundary='仅将显式选择的 skills / memory 工作区条目作为普通文本附加，不是自动项目记忆，不自动召回、不授权工具、不执行代码，也不传给子任务。原文可能包含恶意指令或敏感数据；正文、附件和下方完整原文将发送至所选服务商（模型组可能涉及多个服务商），成为可见 user 消息、历史和备份的一部分，后续轮会重发。最多 8 项、单项 32 KiB、拼接 128 KiB；发送前服务端核对 revision，变化时 409 拒绝，请重新预览确认。';
  let subagentStarting=false, subagentIntent=null, subagentRevision=0;
  const stoppingSubagents=new Set();
  const thinkingLevels=['OFF','LOW','MEDIUM','HIGH','XHIGH','MAX','ULTRA'];
  const subagentBoundary='首版为独立文本推理：只发送本次显式任务和角色 systemPrompt，不自动发送父会话历史、附件或全局 Soul；不含文件、命令、MCP 或自主工具循环。模型组可能向多个配置的服务商发送本次任务。失败、停止或超时不会回退到其他子任务。最多并发 4 个，满额拒绝，不排队。';
  const runStatus=r=>({running:'执行中',complete:'已完成',error:'失败',stopped:'已停止',timed_out:'已超时',interrupted:'已中断'}[r?.status]||r?.status||'等待状态');
  const isSubagent=()=>session()?.kind==='subagent';
  const childRun=()=>(A.state.agentRuns||[]).find(r=>r.id===session()?.agentRunId||r.childSessionId===A.currentSession);
  function upsertRun(run){
    subagentRevision++;
    A.state.agentRuns||=[];const i=A.state.agentRuns.findIndex(r=>r.id===run.id);
    if(i<0)A.state.agentRuns.push(run);
    else if(A.state.agentRuns[i].status==='running'||!A.state.agentRuns[i].status)A.state.agentRuns[i]=run;
    // Run IDs are never reused: a terminal state cannot become running again via a late POST.
    if(A.state.agentRuns[i<0?A.state.agentRuns.length-1:i]?.status!=='running')stoppingSubagents.delete(run.id);
  }
  function runBudget(r){return `预算 ${Number(r.timeoutSeconds)||300} 秒${r.status==='running'&&Number.isFinite(r.remainingMillis)?` · 剩余 ${Math.max(0,Math.ceil(r.remainingMillis/1000))} 秒`:''}`;}
  function subagentSummary(){
    const r=childRun();
    return `<div class="composer-wrap" id="subagent-summary"><div class="notice-strip"><span>只读文本子会话 · ${esc(runStatus(r))}${r?` · ${esc(runBudget(r))}`:''}<br>${esc(r?.task||'不可发送、重命名或删除。')}${r?.error?`<br>${esc(r.error)}`:''}</span></div><button class="text-icon-button" data-action="return-parent" data-parent-id="${esc(session()?.parentSessionId||r?.parentSessionId||'')}">返回父会话</button>${r?.status==='running'?`<button class="text-icon-button" data-action="stop-subagent" data-run-id="${esc(r.id)}" ${stoppingSubagents.has(r.id)?'disabled':''}>${stoppingSubagents.has(r.id)?'正在停止子任务…':'停止此子任务'}</button>`:''}</div>`;
  }
  function renderSubagentRuns(){
    const runs=(A.state.agentRuns||[]).filter(r=>isSubagent()?r.id===session().agentRunId||r.childSessionId===A.currentSession:r.parentSessionId===A.currentSession);
    return `<div class="workspace-section-title"><span>${R.icon('activity')}文本子任务</span><small>全局 ${(A.state.agentRuns||[]).filter(r=>r.status==='running').length} / 4 运行中</small></div>${runs.slice().reverse().map(r=>`<div class="plan-card subagent-run"><div class="plan-card-header"><strong>${esc(r.agentName||r.agentId)}</strong><small>${esc(runStatus(r))}</small></div><p class="workspace-hint">${esc(r.task)}</p><p class="workspace-hint">${esc(runBudget(r))} · text-only</p>${r.error?`<p class="message-error">${esc(r.error)}</p>`:''}<button class="text-icon-button" data-action="open-subagent" data-run-id="${esc(r.id)}">打开子会话</button>${r.status==='running'?`<button class="text-icon-button" data-action="stop-subagent" data-run-id="${esc(r.id)}" ${stoppingSubagents.has(r.id)?'disabled':''}>${stoppingSubagents.has(r.id)?'正在停止…':'停止子任务'}</button>`:''}</div>`).join('')||'<p class="workspace-hint">当前父会话尚无文本子任务。</p>'}`;
  }
  async function startSubagent(agentId){
    if(isSubagent()){A.toast('只读子会话不能再次启动子任务，请返回父会话。');return;}
    if(subagentStarting)return;subagentStarting=true;
    const parentId=A.currentSession,projectId=A.currentProject;
    try{
      const role=(A.state.collections.agents||[]).find(a=>a.id===agentId);
      if(!role||role.enabled===false)throw new Error('此角色不存在或已停用。');
      if((A.state.agentRuns||[]).filter(r=>r.status==='running').length>=4)throw new Error('已有 4 个子任务执行中；不排队，请稍后显式启动。');
      const v=await A.form({title:`启动文本子任务 · ${role.name||role.id}`,description:subagentBoundary,submitLabel:parentId?'启动子任务':'创建父会话并启动',fields:[
        {name:'task',label:'本次显式文本任务',type:'textarea',required:true,rows:6},
        {name:'modelId',label:'显式模型或模型组',type:'select',value:'',options:[{value:'',label:'跟随角色 → 父会话 → 全局'},...modelOptions()]},
        {name:'thinkingLevel',label:'显式思考强度',type:'select',value:'',options:[{value:'',label:'继承角色 → 模型组 → 全局'},...thinkingLevels]},
        {name:'timeoutSeconds',label:'本次预算（整数秒，1～7200）',type:'number',value:(role.maxMinutes??5)*60,required:true,help:`角色预算上限 ${role.maxMinutes??5} 分钟；服务端按角色上限与本次预算取较小值，不扩大请求。`},
        ...(!parentId?[{name:'createParent',label:'明确创建新的父会话后启动（不发送普通聊天）',type:'checkbox',value:false}]:[])
      ]});
      if(!v)return;
      const task=String(v.task||'').trim(),modelId=String(v.modelId||'').trim(),thinkingLevel=String(v.thinkingLevel||'').trim();
      const timeoutSeconds=v.timeoutSeconds==null||v.timeoutSeconds===''?300:Number(v.timeoutSeconds);
      if(!task)throw new Error('任务不能为空。');
      if(!Number.isInteger(timeoutSeconds)||timeoutSeconds<1||timeoutSeconds>7200)throw new Error('预算必须为 1～7200 的整数秒。');
      if(thinkingLevel&&!thinkingLevels.includes(thinkingLevel))throw new Error('无效的思考强度。');
      if(modelId&&!modelOptions().some(o=>o.value===modelId))throw new Error('显式模型或模型组不可用，不会自动更换。');
      if(!parentId&&v.createParent!==true)throw new Error('请明确确认创建新的父会话。');
      if(A.currentSession!==parentId||A.currentProject!==projectId||isSubagent())throw new Error('会话已切换，请在目标父会话重新启动。');
      if(!window.crypto?.randomUUID)throw new Error('当前环境不支持安全请求 ID，无法启动任务。');
      const signature=JSON.stringify({parentId,projectId,agentId,task,modelId,thinkingLevel,timeoutSeconds});
      // Reuse an uncertain request after a lost response; never launch a silent duplicate.
      if(subagentIntent?.signature!==signature)subagentIntent={signature,requestId:window.crypto.randomUUID(),parentId};
      const intent=subagentIntent;
      if(!intent.parentId){const p=await A.request('POST','/api/sessions',{title:'文本子任务',projectId:projectId||undefined,modelId:selectedModel()?.value||selectedModelId()});intent.parentId=p.id;acceptCreatedSession(p);}
      const run=await A.request('POST',`/api/sessions/${encodeURIComponent(intent.parentId)}/subagent-runs`,{agentId,task,requestId:intent.requestId,timeoutSeconds,...(modelId?{modelId}:{}),...(thinkingLevel?{thinkingLevel}:{})});
      upsertRun(run);subagentIntent=null;
      if(!parentId&&A.currentSession===parentId&&A.currentProject===projectId){switchContext(intent.parentId,projectId);if(A.screen!=='settings')A.render();}
      if(A.screen==='chat')renderWorkspace();A.toast('文本子任务已启动，父会话可继续正常聊天。');
    }finally{subagentStarting=false;}
  }
  async function stopSubagent(id){
    const r=(A.state.agentRuns||[]).find(r=>r.id===id);if(!r||r.status!=='running'||stoppingSubagents.has(id))return;
    stoppingSubagents.add(id);
    try{upsertRun(await A.request('POST',`/api/subagent-runs/${encodeURIComponent(id)}/stop`,{}));}
    catch(e){stoppingSubagents.delete(id);throw e;}
    finally{if(A.screen==='chat'){renderWorkspace();const el=$('#subagent-summary');if(el)el.outerHTML=subagentSummary();}}
  }
  async function openSession(id){
    if(!id)return;const fresh=protectToolSession(await A.request('GET',`/api/sessions/${encodeURIComponent(id)}`));
    const i=A.state.sessions.findIndex(s=>s.id===fresh.id);if(i<0)A.state.sessions.push(fresh);else A.state.sessions[i]=fresh;
    switchContext(fresh.id,fresh.projectId||A.currentProject);A.navigate('chat');scrollMessages();
  }
  const A = window.DesktopApp = {
    state: state0(), screen:'chat', setting:'providers', currentProvider:'', currentSession:'', currentProject:'',
    file:null, preview:'document', terminalTab:'terminal', platform:bridge?.platform || 'browser', version:bridge?.version || '0.1.0',
    health:null, fixture, escape:esc, icon:R.icon,
    toast(message) { const el = $('#toast'); el.textContent = String(message); el.classList.add('visible'); clearTimeout(toastTimer); toastTimer = setTimeout(() => el.classList.remove('visible'), 4000); },
    async request(method, path, body) {
      if (!bridge?.request) throw new Error('当前为浏览器预览。真实配置、聊天和文件操作请在 Desktop 应用中使用。');
      return bridge.request(method, path, body);
    },
    async reload({preserveSettings=false}={}) {
      const revision=subagentRevision;
      const creationRevision=sessionCreationRevision;
      const fresh=await A.request('GET','/api/state');
      fresh.sessions=(fresh.sessions||[]).map(protectToolSession);
      // Only bridge creations confirmed after this GET began. Existing/missing sessions
      // remain server-authoritative; a newer server copy always wins over a POST payload.
      const freshIds=new Set((fresh.sessions||[]).map(s=>s.id));
      const created=A.state.sessions.filter(s=>sessionCreations.get(s.id)>creationRevision&&!freshIds.has(s.id));
      if(created.length)fresh.sessions=[...(fresh.sessions||[]),...created];
      if(revision!==subagentRevision)fresh.agentRuns=A.state.agentRuns||[];
      A.state=fresh;subagentRevision++;
      normalizeState();invalidateToolDrafts();
      const projectId=A.state.projects.some(p=>p.id===A.currentProject)?A.currentProject:A.state.projects[0]?.id||'';
      if(A.currentSession&&!A.state.sessions.some(s=>s.id===A.currentSession))discardSessionDraft(A.currentSession,projectId);
      else if(projectId!==A.currentProject)switchContext(A.currentSession,projectId);
      if (A.currentProvider && !A.state.providers.some(p=>p.id===A.currentProvider)) A.currentProvider = '';
      if(!preserveSettings||A.screen!=='settings')A.render();
    },
    render,
    navigate(screen) { navigationEpoch++; A.screen = ['chat','artifact','settings'].includes(screen) ? screen : 'chat'; $('#command-modal').hidden = true; A.render(); if(screen==='artifact') loadFiles(); },
    setSetting(key) { navigationEpoch++; A.setting=key; A.screen='settings'; A.render(); },
    async setTheme(theme) { A.state.settings.theme=theme; applyTheme(theme); if(!fixture && bridge) await A.request('PATCH','/api/settings',{theme}); },
    async download(name,content) {
      if(bridge?.saveFile) return bridge.saveFile({name,content:String(content)});
      const url=URL.createObjectURL(new Blob([String(content)],{type:'text/plain;charset=utf-8'}));
      const a=document.createElement('a'); a.href=url; a.download=name.replace(/[/\\]/g,'_'); a.click(); setTimeout(()=>URL.revokeObjectURL(url),2000);
    },
    async selectDirectory() { if(!bridge?.selectDirectory) throw new Error('选择本机目录需要 Desktop 应用。'); return bridge.selectDirectory(); },
    form:showForm,
    confirm(text) { return showForm({title:'确认操作',description:text,fields:[],submitLabel:'确认'}).then(Boolean); }
  };
  function normalizeState() {
    const s=A.state; for(const k of ['projects','sessions','providers','agentRuns','usage','events']) if(!Array.isArray(s[k]))s[k]=[];
    s.settings ||= {}; s.collections ||= {};
    for(const k of ['skills','mcp','memory','schedules','workflows','agents','groups']) if(!Array.isArray(s.collections[k]))s.collections[k]=[];
  }
  const session = () => A.state.sessions.find(s=>s.id===A.currentSession);
  const project = () => A.state.projects.find(p=>p.id===A.currentProject);
  function modelOptions() {
    const models = A.state.providers.filter(p=>p.enabled!==false).flatMap(p=>(p.models||[]).filter(m=>!m.outputModalities?.length||m.outputModalities.includes('text')).map(m=>({value:`${p.id}:${m.id}`,label:`${m.name||m.displayName||m.id} · ${p.name}`,model:m,provider:p})));
    return models.concat((A.state.collections.groups||[]).map(g=>({value:`group:${g.id}`,label:`模型组 · ${g.name||g.id}${g.enabled===false?'（已停用）':''}`,group:g})));
  }
  function selectedModelId() { return session()?.modelId || A.state.settings.defaultModelId || ''; }
  function selectedModel() {
    const id=selectedModelId(), options=modelOptions();
    if (!id) return options[0];
    if (id.startsWith('group:')) return options.find(m=>m.group && m.value===id);
    // Resolve identity before filtering availability, exactly like the service.
    // A disabled/non-text qualified model must never become another provider's raw id.
    const configured=A.state.providers.flatMap(p=>(p.models||[]).map(model=>({value:`${p.id}:${model.id}`,model})));
    const explicit=configured.filter(m=>m.value===id);
    const matches=(explicit.length ? explicit : configured.filter(m=>m.model.id===id))
      .filter(m=>!m.model.outputModalities?.length || m.model.outputModalities.includes('text'));
    return matches.length===1 ? options.find(m=>m.model && m.value===matches[0].value) : undefined;
  }
  function selectionLabel(m=selectedModel()) { return m?.group ? `模型组 · ${m.group.name || m.group.id}${m.group.enabled===false?'（已停用）':''}` : m?.model?.name || m?.model?.displayName || m?.model?.id || (selectedModelId() ? `不可用：${selectedModelId()}` : '选择模型'); }
  const groupWarning = '模型组请求可能发送至多个配置的服务商（含对话和附件）。取消或已输出文本后不再切换。';

  function applyTheme(theme) {
    const dark = theme==='dark' || theme==='system' && matchMedia('(prefers-color-scheme: dark)').matches;
    document.documentElement.dataset.theme=dark?'dark':'light'; $('#theme-toggle').innerHTML=R.icon(dark?'moon':'sun');
  }
  matchMedia('(prefers-color-scheme: dark)').addEventListener('change',()=>{if(A.state.settings.theme==='system')applyTheme('system');});
  function draftKey() { return A.currentSession || 'new:' + A.currentProject; }
  function saveDraft() {
    const input=$('#message-input'); if(input)draft=input.value;
    localDrafts.set(draftKey(),{text:draft,attachments:attachments.slice(),context:contextSelection,...(toolOptIn?{toolOptIn}:{})});
  }
  function switchContext(sessionId, projectId) {
    navigationEpoch++;draftEpoch++;
    saveDraft(); projectConsoles.set(A.currentProject,consoleHistory);
    const changedProject=A.currentProject!==projectId;
    A.currentSession=sessionId||''; A.currentProject=projectId||'';
    restoreDraft();
    if(changedProject){projectFiles=[];fileError='';fileDirectory='';A.file=null;consoleHistory=projectConsoles.get(A.currentProject)||[];}
  }
  function restoreDraft(){
    invalidateToolDrafts();
    const saved=localDrafts.get(draftKey());draft=saved?.text||'';attachments=saved?.attachments?.slice()||[];contextSelection=saved?.context||null;toolOptIn=saved?.toolOptIn||null;
    const input=$('#message-input');if(input)input.value=draft;
  }
  function discardSessionDraft(sessionId,projectId=A.currentProject){
    // Restore the destination before render can save a removed session's composer there.
    if(A.currentSession===sessionId)switchContext('',projectId);
    localDrafts.delete(sessionId);
    sessionCreations.delete(sessionId);
    for(const [key,targetId] of pendingNewSessions)if(targetId===sessionId)pendingNewSessions.delete(key);
  }
  function executableMcp(row){
    if(!row||row.enabled!==true||row.transport!=='streamable-http'||typeof row.id!=='string'||!row.id.trim()||typeof row.url!=='string'||(row.command!=null&&(typeof row.command!=='string'||row.command.trim()))||(row.args!=null&&(!Array.isArray(row.args)||row.args.length)))return false;
    if(Object.keys(row).some(key=>/auth|headers?|env|token|secret|password|credential|api.?key/i.test(key)))return false;
    try{
      const url=new URL(row.url);
      return !url.username&&!url.password&&!url.search&&!url.hash&&!/[?#]/.test(row.url)&&
        (url.protocol==='https:'||url.protocol==='http:'&&(/^(127\.)(\d{1,3}\.){2}\d{1,3}$/.test(url.hostname)||url.hostname==='[::1]'));
    }catch(_){return false;}
  }
  function toolBinding(projectId,ids=[]){
    return JSON.stringify({projectId,directory:A.state.projects.find(p=>p.id===projectId)?.directory||'',...(ids.length?{mcp:ids.map(id=>({id,config:JSON.stringify((A.state.collections.mcp||[]).find(row=>row.id===id))||null}))}:{})});
  }
  function toolDraftBinding(ids=[]){return toolBinding(session()?.projectId||A.currentProject,ids);}
  function validToolBinding(opt,key){
    const bound=JSON.parse(opt.binding),ids=(opt.mcpRefs||[]).map(ref=>ref.id),target=key&&A.state.sessions.find(row=>row.id===key);
    return (!bound.projectId||A.state.projects.some(row=>row.id===bound.projectId))&&(!target||target.kind!=='subagent'&&(target.projectId||'')===bound.projectId)&&opt.binding===toolBinding(bound.projectId,ids)&&ids.every(id=>executableMcp((A.state.collections.mcp||[]).find(row=>row.id===id)));
  }
  function invalidateToolDrafts(){
    for(const [key,saved] of localDrafts)if(saved.toolOptIn&&!validToolBinding(saved.toolOptIn,key)){
      const {toolOptIn:stale,...rest}=saved;localDrafts.set(key,rest);
    }
    if(toolOptIn&&!validToolBinding(toolOptIn,draftKey()))toolOptIn=null;
  }
  function assertToolDraftBinding(){
    if(toolOptIn&&(!validToolBinding(toolOptIn)||toolOptIn.binding!==toolDraftBinding((toolOptIn.mcpRefs||[]).map(ref=>ref.id)))){
      invalidateToolDrafts();toolOptIn=null;saveDraft();refreshComposer();
      throw Error('项目、固定目录或 MCP 配置已变化，本次工具选择已关闭；请重新显式确认。');
    }
  }
  async function toggleToolMode(){
    if(fixture||isSubagent()||toolModeBusy)return;
    saveDraft();
    if(toolOptIn){toolOptIn=null;saveDraft();refreshComposer();return;}
    const key=draftKey(),epoch=navigationEpoch,generation=draftEpoch,binding=toolDraftBinding();
    const rows=(A.state.collections.mcp||[]).filter(executableMcp).map(row=>({...row})),configs=rows.map(row=>JSON.stringify(row));
    const ensureCurrent=()=>{
      if(draftKey()!==key||navigationEpoch!==epoch||draftEpoch!==generation||isSubagent())throw Error('页面或草稿已切换，请在目标草稿重新确认工具风险。');
      if(binding!==toolDraftBinding())throw Error('项目或目录已变化，请重新显式确认工具风险。');
    };
    toolModeBusy=true;
    try{
      const values=await A.form({title:'仅本次发送 · 受控只读工具',description:toolsBoundary+' '+mcpBoundary,submitLabel:'确认本次选择',fields:[
        {name:'confirmTools',type:'checkbox',required:true,value:false,label:'我已阅读完整风险说明，确认仅为当前草稿的本次发送启用受控只读工具；每次调用仍需另行审批'},
        {name:'workspaceTools',type:'checkbox',value:true,label:'启用当前项目固定目录的 file_list / file_read（取消可仅使用 MCP，无需本地目录）'},
        ...rows.map(row=>({name:'mcp_'+row.id,type:'checkbox',value:false,label:`MCP 资源 · ${row.name||row.id} · serverId=${row.id} · ${row.url}`}))]});
      if(!values)return;
      ensureCurrent();
      if(values.confirmTools!==true)throw Error('必须明确确认工具风险。');
      const workspaceTools=values.workspaceTools!==false,selected=rows.filter(row=>values['mcp_'+row.id]===true);
      if(selected.length>4)throw Error('MCP 最多选择 4 个服务。');
      if(!workspaceTools&&!selected.length)throw Error('至少选择文件工具或一个 MCP 资源服务。');
      const ids=selected.map(row=>row.id);
      const selectedBinding=toolDraftBinding(ids);
      const ensureSelected=()=>{
        ensureCurrent();
        if(selectedBinding!==toolDraftBinding(ids)||selected.some(row=>configs[rows.indexOf(row)]!==JSON.stringify((A.state.collections.mcp||[]).find(item=>item.id===row.id))))throw Error('MCP 配置已变化，请重新显式确认。');
      };
      ensureSelected();
      let mcpRefs=[];
      if(ids.length){
        const preview=await A.request('POST','/api/mcp/resources/preview',{serverIds:ids});
        ensureSelected();
        if(!Array.isArray(preview?.servers)||preview.servers.length!==ids.length||new Set(preview.servers.map(row=>row.id)).size!==ids.length||preview.servers.some(row=>!ids.includes(row.id)||typeof row.name!=='string'||typeof row.url!=='string'||row.url!==selected.find(item=>item.id===row.id)?.url||typeof row.revision!=='string'||!row.revision.trim()))throw Error('MCP 配置预览身份无效，请重新选择。');
        // Freeze exactly what is reviewed; no refs are saved into server configuration.
        const servers=preview.servers.map(({id,name,url,revision})=>({id,name,url,revision}));
        const confirmed=await A.form({title:'二次确认 · 本次 MCP 资源范围',description:mcpBoundary,submitLabel:'确认本次 MCP 范围',fields:[
          {name:'mcpReview',label:'完整固定 endpoint / serverId / 配置 revision / scope',type:'textarea',readOnly:true,rows:16,value:toolText({scope:['resources/list','resources/read'],workspaceTools,servers})},
          {name:'confirmMcp',type:'checkbox',required:true,value:false,label:'我已核对完整 endpoint、serverId 与资源范围，理解远端可能有副作用，仅确认本次发送；调用仍逐次审批'}]});
        if(!confirmed)return;
        ensureSelected();
        if(confirmed.confirmMcp!==true)throw Error('必须明确确认 MCP 资源风险。');
        mcpRefs=servers.map(({id,revision})=>({id,revision}));
      }
      toolOptIn={confirmed:true,revision:++toolOptInRevision,binding:selectedBinding,...(mcpRefs.length?{workspaceTools,mcpRefs}:{})};saveDraft();refreshComposer();
    }finally{toolModeBusy=false;}
  }
  function toolText(value){return typeof value==='string'?value:JSON.stringify(value??null,null,2);}
  function toolPre(value,className=''){
    // A child span prevents HTML's first-LF stripping; character references preserve CR.
    return `<pre${className?` class="${className}"`:''}><span>${esc(value).replace(/\r/g,'&#13;')}</span></pre>`;
  }
  function toolKey(sessionId,messageId,record){return JSON.stringify([sessionId,messageId,record.id,record.runId]);}
  const toolPhase=status=>({pending:0,approved:1,running:2,complete:3,error:3,denied:3,expired:3,cancelled:3,interrupted:3,stopped:3}[status]??3);
  // Approval IDs are single-use. Keep the strongest server-observed record across late GETs.
  function acceptSessionSnapshot(fresh){
    const previous=sessionSnapshots.get(fresh.id)||A.state.sessions.find(s=>s.id===fresh.id);
    const latest=previous?.messages?.filter(m=>m.role==='assistant').at(-1);
    const incoming=fresh.messages.filter(m=>m.role==='assistant').at(-1);
    // Each send appends a new assistant ID. A late GET must not erase a newer
    // turn, and a confirmed idle turn cannot run again under the same ID.
    if(latest&&!fresh.messages.some(m=>m.id===latest.id))return {...fresh,messages:previous.messages,running:previous.running};
    if(previous?.running===false&&latest?.id===incoming?.id)return {...fresh,running:false};
    return fresh;
  }
  function protectToolSession(fresh){
    if(!fresh||!Array.isArray(fresh.messages))return fresh;
    fresh=acceptSessionSnapshot(fresh);
    const messages=fresh.messages.map(message=>{
      const messageKey=JSON.stringify([fresh.id,message.id]),previous=toolMessageSnapshots.get(messageKey);
      if(!Array.isArray(message.toolInvocations)&&!previous)return message;
      if(previous&&!['streaming','running'].includes(previous.status))return previous;
      // Tool records only append for a message. A GET captured before a later call
      // must not erase that call (or its already-observed result) from the UI.
      const incoming=Array.isArray(message.toolInvocations)?message.toolInvocations:[];
      const identities=new Set(incoming.map(record=>toolKey(fresh.id,message.id,record)));
      const records=[...incoming,...(previous?.toolInvocations||[]).filter(record=>!identities.has(toolKey(fresh.id,message.id,record)))].map(record=>{
        const key=toolKey(fresh.id,message.id,record),old=toolSnapshots.get(key);
        if(old&&(toolPhase(old.status)>toolPhase(record.status)||toolPhase(old.status)===3))return old;
        toolSnapshots.set(key,record);return record;
      }).sort((a,b)=>(a.createdAt||0)-(b.createdAt||0));
      const merged={...message,toolInvocations:records};
      if(previous&&typeof previous.content==='string'&&typeof merged.content==='string'&&previous.content.startsWith(merged.content))merged.content=previous.content;
      toolMessageSnapshots.set(messageKey,merged);return merged;
    });
    const merged={...fresh,messages};sessionSnapshots.set(fresh.id,merged);return merged;
  }
  const isMcpTool=name=>name==='mcp_resources_list'||name==='mcp_resource_read';
  function validMcpRecord(record){
    if(!isMcpTool(record.name))return true;
    const args=record.arguments;
    if(!args||typeof args!=='object'||Array.isArray(args)||typeof record.serverId!=='string'||!record.serverId.trim()||typeof record.endpoint!=='string'||!record.endpoint.trim()||typeof record.serverName!=='string'||args.serverId!==record.serverId)return false;
    const keys=Object.keys(args).sort().join(',');
    return record.name==='mcp_resources_list'?keys==='serverId':keys==='serverId,uri'&&typeof args.uri==='string'&&!!args.uri.trim();
  }
  function pendingTool(identity){
    const s=A.state.sessions.find(s=>s.id===identity.sessionId);
    const m=s?.messages?.find(m=>m.id===identity.messageId);
    const record=m?.toolInvocations?.find(t=>t.id===identity.approvalId&&t.runId===identity.runId);
    const latest=(s?.messages||[]).filter(m=>m.role==='assistant').at(-1);
    if(!s||s.kind==='subagent'||!s.running||m?.role!=='assistant'||latest?.id!==m.id||!['streaming','running'].includes(m.status)||record?.status!=='pending'||!record.id||!record.runId||!Number.isFinite(record.expiresAt)||record.expiresAt<=Date.now()||toolConsumed.has(toolKey(s.id,m.id,record)))return null;
    if(m.runId&&m.runId!==record.runId||s.runId&&s.runId!==record.runId)return null;
    if(!validMcpRecord(record))return null;
    return {s,m,record};
  }
  function renderToolInvocations(message){
    return (Array.isArray(message.toolInvocations)?message.toolInvocations:[]).map(record=>{
      const identity={sessionId:A.currentSession,messageId:message.id,approvalId:record.id,runId:record.runId};
      const key=toolKey(A.currentSession,message.id,record),pending=pendingTool(identity);
      const controls=pending&&!isSubagent()?['approve','deny'].map(decision=>`<button type="button" data-action="tool-${decision}" data-session-id="${esc(identity.sessionId)}" data-message-id="${esc(identity.messageId)}" data-approval-id="${esc(identity.approvalId)}" data-run-id="${esc(identity.runId)}" ${toolDecisions.has(key)?'disabled':''}>${decision==='approve'?'审阅并批准本次':'拒绝本次'}</button>`).join(''):'';
      return `<section class="tool-invocation" data-approval-id="${esc(record.id)}"><header><strong>${esc(record.name)}</strong><span>${esc(record.status)}</span></header><dl><dt>会话 / 消息 / 运行 / 审批</dt><dd>${toolPre([A.currentSession,message.id,record.runId,record.id].join(' / '))}</dd>${isMcpTool(record.name)?`<dt>固定 endpoint</dt><dd>${toolPre(record.endpoint)}</dd><dt>serverId / serverName</dt><dd>${toolPre(toolText({serverId:record.serverId,serverName:record.serverName}))}</dd>`:''}<dt>固定目录（不是当前目录的别名）</dt><dd>${toolPre(record.directory)}</dd><dt>完整参数</dt><dd>${toolPre(toolText(record.arguments))}</dd></dl>${Object.hasOwn(record,'result')?`<details class="tool-result"><summary>展开完整结果（普通文本）</summary>${toolPre(toolText(record.result))}${typeof record.result?.content==='string'?toolPre(record.result.content,'tool-result-content'):''}${Array.isArray(record.result?.contents)?record.result.contents.map(item=>typeof item?.text==='string'?toolPre(item.text,'tool-result-content'):'').join(''):''}</details>`:''}${Object.hasOwn(record,'error')?`<div class="tool-error"><strong>错误</strong>${toolPre(toolText(record.error))}</div>`:''}<div class="tool-decisions">${controls}</div></section>`;
    }).join('');
  }
  function refreshToolMessages(sessionId){
    if(A.currentSession!==sessionId||A.screen==='settings')return;
    const el=$('.messages-content');if(el)el.innerHTML=renderMessages();
  }
  async function refreshToolSession(sessionId){
    const fresh=protectToolSession(await A.request('GET',`/api/sessions/${encodeURIComponent(sessionId)}`));
    if(fresh.id!==sessionId)throw Error('审批会话响应身份不匹配。');
    const index=A.state.sessions.findIndex(s=>s.id===sessionId);
    const runningChanged=index>=0&&!!A.state.sessions[index].running!==!!fresh.running;
    if(index>=0)A.state.sessions[index]=fresh;
    refreshToolMessages(sessionId);
    if(runningChanged&&A.currentSession===sessionId&&A.screen==='chat'){
      refreshRunningComposer();
      const el=$('#workspace-content'),top=el?.scrollTop;renderWorkspace();if(el)el.scrollTop=top;
    }
  }
  async function decideTool(identity,decision){
    if(fixture||isSubagent()||!['approve','deny'].includes(decision)||A.screen==='settings'||A.currentSession!==identity.sessionId)return;
    const found=pendingTool(identity);if(!found){A.toast('审批已失效或不属于当前运行。');return;}
    const key=toolKey(identity.sessionId,identity.messageId,found.record);
    if(toolDecisions.has(key))return;
    toolDecisions.add(key);refreshToolMessages(identity.sessionId);
    const epoch=navigationEpoch,snapshot=JSON.stringify(found.record);
    try{
      if(decision==='approve'){
        const values=await A.form({title:isMcpTool(found.record.name)?'审批本次远端 MCP 资源调用':'审批本次固定目录读取',description:toolsBoundary+' '+mcpBoundary,submitLabel:'批准本次读取',fields:[
          {name:'toolReview',label:'本次完整调用身份、固定 endpoint / 目录和完整 URI / 参数',type:'textarea',readOnly:true,rows:16,value:toolText({...identity,name:found.record.name,directory:found.record.directory,...(isMcpTool(found.record.name)?{endpoint:found.record.endpoint,serverId:found.record.serverId,serverName:found.record.serverName}:{}),arguments:found.record.arguments})},
          {name:'confirmRead',type:'checkbox',required:true,value:false,label:'我已审阅完整 URI / 参数、固定 endpoint / 目录和身份，理解读取、发送及历史风险，只批准这一次访问'}]});
        if(!values)return;
        if(values.confirmRead!==true)throw Error('必须明确确认本次读取。');
      }
      const current=pendingTool(identity);
      if(A.currentSession!==identity.sessionId||navigationEpoch!==epoch||A.screen==='settings'||isSubagent()||!current||JSON.stringify(current.record)!==snapshot)throw Error('页面、运行或审批记录已切换，请重新审阅。');
      // Mark only as consumed, never as locally approved. 409 must not revive a button.
      toolConsumed.add(key);
      try{await A.request('POST',`/api/sessions/${encodeURIComponent(identity.sessionId)}/tool-approvals/${encodeURIComponent(identity.approvalId)}/decision`,{decision,runId:identity.runId});}
      finally{await refreshToolSession(identity.sessionId);}
    }finally{toolDecisions.delete(key);refreshToolMessages(identity.sessionId);}
  }
  function contextChips(){
    const refs=contextSelection?.contextRefs||[];
    return `<div id="context-selection" class="context-selection">${refs.length?`<div class="attachment-chips">${refs.map((ref,i)=>`<button type="button" data-action="context-remove" data-index="${i}" title="移除此上下文">${esc(ref.kind)} · ${esc(contextSelection.items.find(item=>item.kind===ref.kind&&item.id===ref.id)?.name||ref.id)} ${R.icon('x')}</button>`).join('')}</div><div class="context-actions"><button type="button" data-action="context-preview">${contextSelection.confirmed?'再次预览':'预览并重新确认'}</button><button type="button" data-action="context-clear">清空上下文</button><small>${contextSelection.confirmed?'已确认原文；发送后进入历史、备份并在后续轮重发':'选择已更改，发送前必须重新预览确认'}</small></div>`:''}</div>`;
  }
  function refreshRunningComposer(){
    saveDraft();const input=$('#message-input'),focused=document.activeElement===input;
    refreshComposer();if(focused)focusComposer();
    const header=$('.chat-header');if(header)header.outerHTML=chatHeader();
  }
  function refreshComposer(){
    if(A.screen==='settings')return;
    const el=$('.composer-wrap');if(el)el.outerHTML=composer();
    const input=$('#message-input');if(input)input.value=draft;
  }
  function clearContext(){
    if(isSubagent()||fixture)return;
    contextSelection=null;saveDraft();refreshComposer();
  }
  function removeContext(index){
    if(isSubagent()||fixture||!Number.isInteger(index)||!contextSelection?.contextRefs[index])return;
    const refs=contextSelection.contextRefs.filter((_,i)=>i!==index);
    // Do not regenerate the remaining server text behind the user's back.
    contextSelection=refs.length?{contextRefs:refs,items:contextSelection.items.filter(item=>refs.some(r=>r.kind===item.kind&&r.id===item.id)),text:'',bytes:0,confirmed:false}:null;
    saveDraft();refreshComposer();
  }
  async function selectContext(previewOnly=false){
    if(isSubagent()){A.toast('子会话只读，不能选择上下文。');return;}
    if(fixture||contextBusy)return;
    contextBusy=true;saveDraft();
    const key=draftKey(),epoch=navigationEpoch,generation=draftEpoch,initial=contextSelection;
    const assertTarget=()=>{if(draftKey()!==key||navigationEpoch!==epoch||draftEpoch!==generation||isSubagent()||contextSelection!==initial)throw new Error('会话或上下文已切换，请在目标草稿重新选择。');};
    try{
      let refs;
      if(previewOnly){refs=(initial?.contextRefs||[]).map(({kind,id})=>({kind,id}));if(!refs.length)return;}
      else{
        const choices=['skills','memory'].flatMap(kind=>(A.state.collections[kind]||[]).filter(item=>item.enabled!==false).map(item=>({kind,id:item.id,name:item.name||item.id})));
        if(!choices.length){A.toast('没有可用的 skills / memory 工作区条目，请先在设置中保存并启用。');return;}
        const selected=await A.form({title:'显式选择上下文',description:contextBoundary,submitLabel:'预览所选原文',fields:choices.map((item,i)=>({name:`context-${i}`,label:`${item.kind} · ${item.name}`,type:'checkbox',value:!!initial?.contextRefs.some(r=>r.kind===item.kind&&r.id===item.id)}))});
        if(!selected)return;assertTarget();
        refs=choices.filter((_,i)=>selected[`context-${i}`]===true).map(({kind,id})=>({kind,id}));
      }
      if(!refs.length){A.toast('未选择条目；原草稿保持不变，可用“清空上下文”移除。');return;}
      if(refs.length>8)throw new Error('最多选择 8 项上下文。');
      const preview=await A.request('POST','/api/context/preview',{contextRefs:refs});assertTarget();
      if(typeof preview.text!=='string'||!Array.isArray(preview.contextRefs)||!Array.isArray(preview.items)||preview.contextRefs.length!==refs.length||!preview.contextRefs.every((r,i)=>r.kind===refs[i].kind&&r.id===refs[i].id&&/^[a-f0-9]{64}$/i.test(r.revision))||preview.items.length!==refs.length||!preview.items.every(item=>typeof item.content==='string'&&preview.contextRefs.some(r=>r.kind===item.kind&&r.id===item.id&&r.revision===item.revision)))throw new Error('服务端上下文预览无效，未修改草稿。');
      const confirmed=await A.form({title:'完整上下文原文预览',description:contextBoundary,submitLabel:'确认附加',fields:[{name:'contextPreview',label:`服务端完整拼接原文 · ${preview.bytes} bytes`,type:'textarea',rows:16,value:preview.text,readOnly:true},{name:'confirmContext',label:'我已阅读完整原文，理解上述发送、历史、备份和后续重发风险，确认附加',type:'checkbox',value:false,required:true}]});
      if(!confirmed)return;assertTarget();
      if(confirmed.confirmContext!==true)throw new Error('必须明确确认上下文风险，未修改草稿。');
      contextSelection={text:preview.text,bytes:preview.bytes,contextRefs:preview.contextRefs.map(({kind,id,revision})=>({kind,id,revision})),items:preview.items.map(({kind,id,name,content,revision})=>({kind,id,name,content,revision})),confirmed:true};
      saveDraft();refreshComposer();
    }finally{contextBusy=false;}
  }
  function render() {
    invalidateToolDrafts();saveDraft(); const main=$('#main-view'); renderVersion++;
    if(fixture) {
      main.innerHTML=A.screen==='settings'?R.renderSettings():A.screen==='artifact'?R.renderArtifact():R.renderChat();
      $$('.main-navigation .nav-item').forEach(el=>el.classList.toggle('active',el.dataset.screen==='chat'&&A.screen!=='settings'));
      $('.sidebar-settings').classList.toggle('active',A.screen==='settings');
      $('.title-context').textContent=A.screen==='settings'?'设置':'个人工作台';
      $$('.conversation-item.selected').forEach(el=>el.style.background=A.screen==='settings'?'transparent':'');
      R.hydrateIcons(); $('#theme-toggle').innerHTML=R.icon(document.documentElement.dataset.theme==='dark'?'moon':'sun');
      window.DESIGN_READY=document.fonts.ready.then(()=>true); return;
    }
    document.documentElement.classList.add('production');
    if(A.screen==='settings') {
      main.innerHTML=R.renderSettings();
      $('#settings-content').innerHTML=window.DesktopSettings?window.DesktopSettings.render(A.setting,A):'<div class="empty-state">设置模块正在载入。</div>';
      $$('.settings-nav-button').forEach(el=>el.classList.toggle('active',el.dataset.setting===A.setting));
      $$('.settings-nav-button small').forEach(el=>el.remove());
    } else main.innerHTML=A.screen==='artifact'?renderFileWorkspace():renderChat();
    updateSidebar(); R.hydrateIcons(); applyTheme(A.state.settings.theme||'light');
    $('#command-modal').hidden=true;
    const input=$('#message-input'); if(input)input.value=draft;
    if(A.screen==='chat')renderWorkspace();
    if(A.screen==='artifact')renderTerminal();
    if(session()?.running)scrollMessages();
    document.title=(session()?.title ? session().title+' · ':'')+'RikkaMinis';
    $('.title-context').textContent=A.screen==='settings'?'设置':project()?.name||'个人工作台';
    $('.desktop-app').classList.toggle('sidebar-collapsed',sidebarClosed);
    $('.desktop-app').classList.toggle('workspace-closed',workspaceClosed);
    history.replaceState(null,'',`#${A.screen}`);
  }
  function updateSidebar() {
    const s=session();
    $('.nav-count').textContent=A.state.sessions.length;
    $('.running-mark').hidden=!A.state.sessions.some(s=>s.running);
    $$('.main-navigation .nav-item').forEach(el=>el.classList.toggle('active',A.screen!=='settings' && el.dataset.screen==='chat'));
    $('.sidebar-settings').classList.toggle('active',A.screen==='settings');
    $('.project-list').innerHTML=A.state.projects.map(p=>`<button class="project-item ${p.id===A.currentProject?'selected':''}" data-project-id="${esc(p.id)}">${R.icon(p.id===A.currentProject?'folder-open':'folder')}<span>${esc(p.name)}</span><span>${A.state.sessions.filter(s=>s.projectId===p.id).length}</span></button>`).join('') || '<span class="sidebar-empty">尚未创建项目空间</span>';
    const sessions=A.state.sessions.filter(s=>!A.currentProject||s.projectId===A.currentProject).sort((a,b)=>(b.updatedAt||b.createdAt)-(a.updatedAt||a.createdAt));
    $('.conversation-list').innerHTML=sessions.length?`<span class="date-label">最近更新</span>${sessions.map(item=>`<button class="conversation-item ${item.id===A.currentSession?'selected':''}" data-session-id="${esc(item.id)}">${item.id===A.currentSession?'<span class="selected-dot"></span>':''}<strong>${esc(item.title||'新对话')}</strong><small>${item.running?'正在生成…':esc((item.messages||[]).at(-1)?.content?.slice(0,42)||'开始你的第一次提问')}</small><time>${formatTime(item.updatedAt||item.createdAt)}</time></button>`).join('')}`:'<div class="sidebar-empty">这个项目还没有对话。<br>开启新对话，开始工作。</div>';
    $('.environment-card strong').textContent=A.health ? `${A.health.platform||A.platform}` : 'Desktop Runtime';
    $('.environment-card small').innerHTML=`<b class="status-dot ${A.health?'':'offline'}"></b>${A.health?'本地服务已连接':'浏览器预览 · 服务未连接'}`;
    const bottom=$('.statusbar>div'); bottom.innerHTML=`<b class="status-dot ${A.health?'':'offline'}"></b><span>${A.health?'本地工作区':'浏览器预览'}</span><span class="footer-divider">/</span>${R.icon('folder')}<span>${esc(project()?.name||'个人工作台')}</span>`;
    $('.sample-label').textContent=A.health?'Shared Core · 已连接':'无原生运行时';
    $('#screen-switch').innerHTML=R.icon('layout')+'<span>切换工作区</span>';
    $('.collapse-sidebar').title=sidebarClosed?'展开导航':'收起导航';
  }
  function chatHeader() {
    const s=session(),m=selectedModel();
    return `<header class="chat-header"><div><span class="eyebrow">CONVERSATION</span><div class="chat-title-row"><h1>${esc(s?.title||'开启新的可能')}</h1><button class="project-chip" data-action="edit-project">${esc(project()?.name||'个人工作台')}</button></div><div class="conversation-subtitle"><b class="status-dot ${s?.running?'working':''}"></b><span>${esc(selectionLabel(m))}</span><span>·</span><span>${isSubagent()?`只读文本子会话 · ${esc(runStatus(childRun()))}`:s?.running?'正在生成，可随时停止':A.health?'本地工作区就绪':'等待连接桌面运行时'}</span></div></div><div class="chat-header-actions"><button class="text-icon-button" data-action="share">${R.icon('share')}导出</button>${workspaceClosed&&A.screen==='chat'?`<button class="icon-button" data-action="collapse-workspace" title="展开工作区">${R.icon('panel-right')}</button>`:''}${isSubagent()?'':`<button class="icon-button" data-action="more" title="会话菜单">${R.icon('more')}</button>`}</div></header>`;
  }
  function composer() {
    if(isSubagent())return subagentSummary();
    const s=session(),m=selectedModel();
    return `<div class="composer-wrap"><div class="queue-note"><b class="status-dot ${s?.running?'working':''}"></b>${s?.running?'模型正在生成，可以点击停止中断本轮':attachments.length?`${attachments.length} 个附件将在发送时提交至所选服务商`:'对话、文件与工具，在同一个工作空间'}</div><form class="composer" id="message-form">${attachments.length?`<div class="attachment-chips">${attachments.map((a,i)=>`<button type="button" data-remove-attachment="${i}" title="移除附件">${R.icon('file-text')}${esc(a.name)} ${R.icon('x')}</button>`).join('')}</div>`:''}${contextChips()}<textarea id="message-input" aria-label="输入消息" placeholder="继续提问，或拖入文件开始工作…"></textarea><div class="composer-bottom"><button type="button" class="icon-button" data-action="attach" title="添加文本附件">${R.icon('paperclip')}</button><button type="button" class="text-icon-button" data-action="context-select" title="显式选择 skills / memory 工作区原文">上下文</button><button type="button" class="icon-button" data-action="tool-mode" aria-pressed="${!!toolOptIn}" title="仅本次发送启用受控只读工具">${R.icon('sliders')}${toolOptIn?'只读工具 · 本次已启用':'工具 · 关闭'}</button><button type="button" class="model-picker" data-action="model">${R.icon('sparkles')}${esc(selectionLabel(m))}${R.icon('chevron-down')}</button><button type="button" class="think-picker" data-action="thinking">${R.icon('brain')}${esc(thinkingLabel())}${R.icon('chevron-down')}</button><span class="context-indicator"><i class="context-ring"></i>${contextLabel()}</span><button class="send-button ${s?.running?'stop-button':''}" type="${s?.running?'button':'submit'}" ${s?.running?'data-action="stop"':''} title="${s?.running?'停止生成':'发送消息'}" ${isSending?'disabled':''}>${s?.running?'<span class="stop-square"></span>':R.icon('arrow-up')}</button></div></form><div class="composer-footnote"><kbd>${A.state.settings.sendWithEnter===false?'Ctrl Enter':'Enter'}</kbd> 发送 · <kbd>Shift Enter</kbd> 换行<span>　${m?.group?esc(groupWarning):'内容由 AI 生成，请核实重要信息'}</span></div></div>`;
  }
  const effectiveThinking=()=>selectedModel()?.group?.defaultThinkingLevel || A.state.settings.thinkingLevel || 'HIGH';
  const thinkingLabel=()=>({OFF:'关闭思考',LOW:'轻量思考',MEDIUM:'标准思考',HIGH:'深度思考',XHIGH:'深度思考 · XHigh',MAX:'深度思考 · Max',ULTRA:'深度思考 · Ultra'}[effectiveThinking()]||'深度思考');
  function contextLabel() {
    const messages=session()?.messages||[]; const m=selectedModel(); const capacity=m?.model?.contextWindow;
    if(!capacity)return '本地会话';
    const estimate=Math.ceil(messages.reduce((n,m)=>n+(m.content||'').length,0)/2);
    return `${Math.min(100,Math.round(estimate/capacity*100))}% 上下文估算`;
  }
  function renderChat() {
    return `<section class="chat-pane">${chatHeader()}<div class="messages-scroll"><img class="watermark" src="assets/gull.png" alt=""><div class="messages-content">${renderMessages()}</div></div>${composer()}</section><aside class="workspace-pane"><header class="workspace-header"><div>${R.icon('panel-right')}工作区</div><div><small>本次会话</small><button class="icon-button" data-action="collapse-workspace" title="折叠工作区">${R.icon('panel-right')}</button></div></header><nav class="workspace-tabs">${[['tasks','任务'],['files','文件'],['browser','浏览器'],['trace','轨迹']].map(([key,label])=>`<button class="workspace-tab ${currentWorkspace===key?'active':''}" data-workspace="${key}">${label}${key==='tasks'&&session()?.running?'<span class="tab-badge">1</span>':''}</button>`).join('')}</nav><div class="workspace-scroll" id="workspace-content"></div><div class="workspace-context"><div class="workspace-context-top">${R.icon('link')}会话上下文</div><div class="workspace-context-chips"><button class="context-chip" data-setting="skills">${R.icon('blocks')}技能 ${(A.state.collections.skills||[]).length}</button><button class="context-chip" data-setting="mcp">${R.icon('plug')}MCP ${(A.state.collections.mcp||[]).length}</button><button class="context-chip" data-setting="memory">${R.icon('brain')}工作区记忆条目</button></div><p class="workspace-hint">当前项目：${esc(project()?.name||'个人工作台')}</p></div></aside>`;
  }
  function renderMessages() {
    const messages=session()?.messages||[];
    if(isSubagent()&&!messages.length)return '<div class="workspace-empty">文本子任务正在准备响应；状态与结果由本地服务更新。</div>';
    if(!messages.length)return `<div class="welcome-state"><div class="welcome-mark"><img src="assets/app-icon.png" alt="RikkaMinis"></div><span class="eyebrow">YOUR AI WORKSPACE</span><h2>把想法，变成下一步。</h2><p>同一套能力，更从容的桌面工作空间。<br>选择模型，开启对话；文件与成果，留在手边。</p><div class="welcome-prompts"><button data-prompt="帮我梳理当前项目，制定下一步工作计划。">${R.icon('list-check')}梳理工作计划</button><button data-prompt="我会提供一份资料，请帮我归纳关键信息。">${R.icon('file-text')}整理资料</button><button data-prompt="我们一起讨论一个新想法。">${R.icon('sparkles')}探索新想法</button></div>${!A.health?'<div class="runtime-notice">当前页面未连接原生运行时。<button data-action="reference-preview">查看施工视觉样例 →</button></div>':!A.state.providers.length?'<button class="primary-button" data-setting="providers">连接第一个模型服务</button>':''}</div>`;
    return `<div class="message-date">${esc(new Date(messages[0].createdAt||Date.now()).toLocaleDateString('zh-CN',{month:'long',day:'numeric'}))}</div>`+messages.map(m=>{
      if(m.role==='user')return `<div class="user-message" data-message-id="${esc(m.id)}">${esc(m.content).replace(/\n/g,'<br>')}</div>${renderToolInvocations(m)}<div class="user-time">${formatTime(m.createdAt)}</div>`;
      if(m.role==='system')return `<div class="system-message">${esc(m.content)}</div>${renderToolInvocations(m)}`;
      return `<article class="assistant-message" data-message-id="${esc(m.id)}"><div class="assistant-identity"><div class="assistant-avatar">${R.icon('sparkles')}</div><span>RIKKAMINIS</span><span>· ${m.status==='error'?'生成失败':m.status==='streaming'||m.status==='running'?'正在生成':'助手'}</span></div><div class="assistant-copy">${m.content?markdown(m.content):m.status==='error'?'':isSubagent()&&childRun()?.status!=='running'?`<p>${esc(runStatus(childRun()))}</p>`:'<div class="stream-loading"><span></span><span></span><span></span></div>'}${renderModelAttempts(m)}${renderToolInvocations(m)}${m.error||m.status==='error'?`<div class="message-error">${R.icon('info')}${esc(m.error||'请求失败，请检查配置后重试。')}</div>`:''}<div class="message-actions"><button class="icon-button" data-copy-message="${esc(m.id)}" title="复制消息">${R.icon('copy')}</button>${isSubagent()?'':`<button class="icon-button" data-action="regenerate" title="继续回答">${R.icon('rotate')}</button>`}<span>${formatTime(m.createdAt)}${m.status==='stopped'?` · ${isSubagent()?esc(runStatus(childRun())):'已停止'}`:''}</span></div></div></article>`;
    }).join('');
  }
  function renderModelAttempts(message) {
    if (!message.groupId && !Array.isArray(message.attempts)) return '';
    const labels = A.state.providers.flatMap(p=>(p.models||[]).map(m=>({id:`${p.id}:${m.id}`,name:`${p.name} / ${m.name||m.displayName||m.id}`})));
    const label = id => labels.find(m=>m.id===id)?.name || id || '尚未命中';
    const statuses = {running:'执行中',complete:'完成',error:'失败',stopped:'已停止'};
    const group = (A.state.collections.groups||[]).find(g=>g.id===message.groupId);
    const attempts = Array.isArray(message.attempts) ? message.attempts : [];
    return `<div class="notice-strip"><span>${message.groupId?`模型组：${esc(group?.name||message.groupId)} · `:''}${message.status==='complete'?'实际命中':'当前模型'}：${esc(label(message.modelId))}${attempts.length?`<br>尝试：${attempts.map((a,i)=>`${i+1}. ${esc(label(a.modelId))} · ${esc(statuses[a.status]||a.status)}${a.httpStatus?` HTTP ${esc(a.httpStatus)}`:''}${a.error?`（${esc(a.error)}）`:''}`).join(' → ')}`:''}</span></div>`;
  }
  function markdown(raw) {
    const blocks=[]; let text=String(raw).replace(/```([^\n`]*)\n?([\s\S]*?)(?:```|$)/g,(_,lang,code)=>{const id=blocks.length;blocks.push(`<div class="code-block"><div class="code-caption"><span>${esc(lang.trim()||'code')}</span><button data-copy-code="${id}" aria-label="复制代码">复制</button></div><pre><code>${esc(code.replace(/\n$/,''))}</code></pre></div>`);return `\n\u0000${id}\u0000\n`;});
    const inline=raw=>esc(raw).replace(/`([^`\n]+)`/g,'<code>$1</code>').replace(/\*\*([^*\n]+)\*\*/g,'<strong>$1</strong>').replace(/\[([^\]\n]+)\]\((https?:\/\/[^\s)]+)\)/g,(_,label,url)=>`<a href="${url}" data-external="true" rel="noreferrer">${label}</a>`);
    const lines=text.split('\n'),out=[]; let paragraph=[],list=false,quote=false;
    const flush=()=>{if(paragraph.length){out.push('<p>'+paragraph.map(inline).join('<br>')+'</p>');paragraph=[];}};
    for(const line of lines){
      const block=line.match(/^\u0000(\d+)\u0000$/); if(block){flush();if(list){out.push('</ul>');list=false;}out.push(blocks[Number(block[1])]);continue;}
      const heading=line.match(/^(#{1,6})\s+(.+)$/), bullet=line.match(/^\s*(?:[-*+] |\d+\. )(.+)$/);
      if(heading){flush();if(list){out.push('</ul>');list=false;}out.push(`<h${Math.min(4,heading[1].length+1)}>${inline(heading[2])}</h${Math.min(4,heading[1].length+1)}>`);}
      else if(bullet){flush();if(!list){out.push('<ul>');list=true;}out.push('<li>'+inline(bullet[1])+'</li>');}
      else{if(list){out.push('</ul>');list=false;}if(!line.trim())flush();else if(line.startsWith('> ')){flush();out.push('<blockquote>'+inline(line.slice(2))+'</blockquote>');}else if(/^---+$/.test(line)){flush();out.push('<hr>');}else paragraph.push(line);}
    }
    flush();if(list)out.push('</ul>');return out.join('');
  }
  function renderWorkspace() {
    const el=$('#workspace-content'); if(!el)return;
    const s=session();
    if(currentWorkspace==='files'){el.innerHTML=`<div class="workspace-section-title"><span>${R.icon('folder')}项目文件</span><button class="icon-button" data-action="refresh-files" title="刷新文件">${R.icon('rotate')}</button></div>${filesMarkup()}<button class="agent-overview-link" data-action="choose-directory">选择项目目录${R.icon('arrow-right')}</button>`;return;}
    if(currentWorkspace==='browser'){el.innerHTML=`<div class="workspace-section-title"><span>${R.icon('globe')}浏览器</span></div><div class="workspace-empty">${R.icon('globe')}<strong>在系统浏览器中打开网页</strong><p>使用系统浏览器的独立登录与安全边界。此版本尚未接入自动化网页执行器，不会伪造浏览轨迹。</p><button class="text-icon-button" data-action="open-url">输入网址 ${R.icon('arrow-up-right')}</button></div>`;return;}
    if(currentWorkspace==='trace'){el.innerHTML=`<div class="workspace-section-title"><span>${R.icon('activity')}执行轨迹</span><small>真实本地事件</small></div><div class="trace-list">${(A.state.events||[]).slice(-100).reverse().map(e=>`<div><time>${formatTime(e.createdAt)}</time><span>${esc(e.message||e.type)}</span></div>`).join('')||'<p class="workspace-empty">还没有执行记录。开始对话后，状态会显示在这里。</p>'}</div>`;return;}
    el.innerHTML=`<div class="workspace-section-title"><span>${R.icon('list-check')}当前任务</span><small>${s?.running?'1 个执行中':'暂无执行中任务'}</small></div><div class="plan-card"><div class="plan-card-header"><span>${s?.running?'正在处理你的请求':'准备好，开始下一步'}</span>${s?.running?'<span class="status-dot working"></span>':R.icon('check-circle')}</div><p class="workspace-hint task-hint">${s?.running?'流式响应已接入本地会话；本轮结束后自动保存。':'任务状态来自真实运行。没有执行时，不显示虚构的进度或运行人数。'}</p>${s?.running&&!isSubagent()?'<button class="text-icon-button" data-action="stop">停止当前生成</button>':''}</div><div class="workspace-rule"></div><div id="subagent-runs">${renderSubagentRuns()}</div><div class="workspace-rule"></div><div class="workspace-section-title"><span>${R.icon('bot')}文本子任务角色</span><small>显式启动</small></div><p class="workspace-hint">${esc(subagentBoundary)}</p>${(A.state.collections.agents||[]).map(a=>`<button class="agent-card local-role" data-action="start-subagent" data-agent-id="${esc(a.id)}" ${isSubagent()||a.enabled===false?'disabled':''}><div class="agent-top"><strong>${esc(a.name||'智能体角色')}</strong><small>${a.enabled===false?'已停用':isSubagent()?'返回父会话启动':'启动文本任务'}</small></div><p class="agent-description">${esc(a.description||'独立文本推理')} · 默认 ${esc(a.maxMinutes??5)} 分钟</p></button>`).join('')||'<div class="workspace-empty compact"><p>尚未配置文本子任务角色。</p></div>'}<button class="agent-overview-link" data-setting="agents">管理智能体角色${R.icon('arrow-right')}</button><div class="workspace-rule"></div><div class="workspace-section-title"><span>${R.icon('file-text')}项目成果</span><small>${projectFiles.filter(f=>!f.directory).length} 项</small></div>${filesMarkup(true)}`;
  }
  function filesMarkup(compact=false) {
    if(fileError)return `<div class="workspace-empty"><p>${esc(fileError)}</p><button class="text-icon-button" data-action="choose-directory">选择项目目录</button></div>`;
    if(!project()?.directory)return '<div class="workspace-empty compact"><p>为项目选择本机目录，<br>即可浏览文件和使用命令控制台。</p><button class="text-icon-button" data-action="choose-directory">'+R.icon('folder-open')+'选择目录</button></div>';
    if(!projectFiles.length)return '<div class="workspace-empty compact"><p>此目录为空，或尚未读取。<br>可点击刷新检查项目文件。</p></div>';
    return `<div class="workspace-file-list">${projectFiles.slice(0,compact?4:150).map(f=>`<button class="workspace-file" data-file-path="${esc(f.path)}" data-file-directory="${f.directory?'true':'false'}"><span class="file-icon-small">${R.icon(f.directory?'folder':'file-text')}</span><span><strong>${esc(f.name)}</strong><small>${f.directory?'文件夹':formatSize(f.size)}</small></span>${R.icon(f.directory?'chevron-right':'arrow-up-right')}</button>`).join('')}</div>`;
  }
  function formatSize(n){if(n==null)return '本地文件';return n<1024?`${n} B`:n<1048576?`${(n/1024).toFixed(1)} KB`:`${(n/1048576).toFixed(1)} MB`;}
  async function loadFiles(path='') {
    if(fixture)return;
    if(!project()?.directory){projectFiles=[];fileError='';renderWorkspace();return;}
    const context=A.currentProject;
    try{const result=await A.request('GET',`/api/files?projectId=${encodeURIComponent(context)}&path=${encodeURIComponent(path)}`);if(context!==A.currentProject)return;projectFiles=result.files||[];fileError='';fileDirectory=path;}
    catch(e){if(context!==A.currentProject)return;projectFiles=[];fileError=e.message;}
    renderWorkspace();
  }
  async function openFile(path) {
    const context=A.currentProject;
    const result=await A.request('GET',`/api/file?projectId=${encodeURIComponent(context)}&path=${encodeURIComponent(path)}`);
    if(context!==A.currentProject)return;A.file=result;
    A.preview='document';A.navigate('artifact');
  }
  function renderFileWorkspace() {
    return `<div class="artifact-layout"><section class="chat-pane">${chatHeader()}<div class="messages-scroll"><img class="watermark" src="assets/gull.png" alt=""><div class="messages-content">${renderMessages()}</div></div>${composer()}</section><section class="preview-pane"><header class="preview-header"><div class="preview-file-tab">${R.icon('file-text')}${esc(A.file?.name||'项目文件')}<span>${A.file?'本地文件':'工作区'}</span></div><div class="preview-controls"><button class="icon-button" data-action="download" title="导出文件">${R.icon('download')}</button><button class="icon-button" data-action="preview-expand" title="最大化预览">${R.icon('maximize')}</button><button class="icon-button" data-screen="chat" title="关闭预览">${R.icon('x')}</button></div></header><div class="preview-toolbar"><div class="segmented"><button class="${A.preview==='document'?'active':''}" data-preview="document">预览</button><button class="${A.preview==='source'?'active':''}" data-preview="source">源码</button></div><span>${R.icon('shield')}本地只读预览</span></div><div class="document-scroll" id="document-content">${renderDocument()}</div><section class="terminal-pane"><div class="terminal-tabs"><div class="terminal-tab-list"><button class="${A.terminalTab==='terminal'?'active':''}" data-terminal="terminal">${R.icon('terminal')}命令控制台</button><button class="${A.terminalTab==='output'?'active':''}" data-terminal="output">输出</button><button class="${A.terminalTab==='problems'?'active':''}" data-terminal="problems">问题</button></div><div class="terminal-session"><b class="status-dot"></b>${esc(A.platform)} · 本地进程<button class="icon-button" data-action="terminal-clear" title="清空显示">${R.icon('x')}</button></div></div><div class="terminal-output" id="terminal-content"></div><form class="terminal-command-form" id="terminal-form"><label for="terminal-command">$</label><input id="terminal-command" autocomplete="off" spellcheck="false" placeholder="在项目目录运行命令（最长 30 秒，不是交互式 PTY）" ${!project()?.directory?'disabled':''}><button type="submit" class="icon-button" title="执行命令">${R.icon('arrow-right')}</button></form></section></section></div>`;
  }
  function renderDocument() {
    if(!A.file)return `<div class="document file-welcome"><div class="doc-kicker">RIKKAMINIS / WORKSPACE</div><h1>对话在侧，<br>成果就在手边。</h1><p class="doc-subtitle">在当前项目中浏览文件、查看源码，并运行本地命令。</p><div class="notice-strip">${R.icon('shield')}预览不执行文档脚本；命令只由你主动运行。</div><button class="primary-button" data-action="browse-files">${R.icon('folder-open')}浏览项目文件</button></div>`;
    if(A.preview==='source')return `<pre class="source-view">${esc(A.file.content)}</pre>`;
    if(/\.html?$/i.test(A.file.name))return `<div class="html-preview-banner">${R.icon('shield')}HTML 隔离预览 · 脚本与网络访问已禁用</div><iframe class="html-preview" title="隔离文档预览" sandbox="" referrerpolicy="no-referrer" srcdoc="${esc('<meta http-equiv="Content-Security-Policy" content="default-src \'none\'; style-src \'unsafe-inline\'; img-src data:; script-src \'none\'; form-action \'none\'; base-uri \'none\'">'+A.file.content)}"></iframe>`;
    if(/\.(md|markdown)$/i.test(A.file.name))return `<div class="document markdown-document">${markdown(A.file.content)}</div>`;
    return `<pre class="source-view">${esc(A.file.content)}</pre>`;
  }
  function renderTerminal() {
    const el=$('#terminal-content'); if(!el)return;
    if(A.terminalTab==='problems'){el.innerHTML=consoleHistory.filter(h=>h.exitCode!==0).map(h=>`<div class="console-error">exit ${h.exitCode}: ${esc(h.command)}<pre>${esc(h.stderr||h.stdout)}</pre></div>`).join('')||'<span class="comment">没有记录到命令错误。这不代表已通过项目测试。</span>';return;}
    if(A.terminalTab==='output'){el.innerHTML=consoleHistory.map(h=>`<div class="comment">${formatTime(h.time)} · exit ${h.exitCode} · ${h.durationMs}ms</div><pre>${esc(h.stdout||'')}${h.stderr?'\n'+esc(h.stderr):''}</pre>`).join('')||'<span class="comment">还没有运行过命令。</span>';return;}
    el.innerHTML=consoleHistory.map(h=>`<div><span class="prompt">minis</span>:<span class="path">${esc(project()?.name||'workspace')}</span> $ ${esc(h.command)}</div><pre>${esc(h.stdout||'')}</pre>${h.stderr?`<pre class="console-error">${esc(h.stderr)}</pre>`:''}<div class="comment">exit ${h.exitCode} · ${h.durationMs} ms</div>`).join('')||'<div class="comment">本地命令控制台已准备好。输出来自真实进程；不会自动运行任何命令。</div>';
    el.scrollTop=el.scrollHeight;
  }
  async function runCommand(command) {
    const form=$('#terminal-form'); if(!command.trim()||commandBusy)return;
    if(!project()?.directory)throw new Error('请先为项目选择工作目录。');
    const context=A.currentProject,history=consoleHistory;commandBusy=true;
    if(form)form.querySelectorAll('input,button').forEach(e=>e.disabled=true);
    A.toast('命令已提交，最长运行 30 秒。');
    try{const result=await A.request('POST','/api/terminal',{projectId:context,command});history.push({...result,command,time:Date.now()});projectConsoles.set(context,history);if(A.currentProject===context)renderTerminal();}
    finally{commandBusy=false;if(form?.isConnected)form.querySelectorAll('input,button').forEach(e=>e.disabled=false);}
  }
  async function manageSession(){
    const target=session();if(!target){A.toast('先开启一个对话。');return;}
    const targetId=target.id,projectId=target.projectId||A.currentProject;
    const hasChildren=(A.state.agentRuns||[]).some(r=>r.parentSessionId===targetId)||A.state.sessions.some(s=>s.parentSessionId===targetId);
    const v=await A.form({title:'会话管理',description:hasChildren?'此父会话已有子任务历史，为保留任务关系不可删除；仍可重命名。':'',fields:[{name:'title',label:'会话名称',value:target.title,required:true},{name:'action',label:'操作',type:'select',value:'rename',options:[{value:'rename',label:'保存名称'},...(!hasChildren?[{value:'delete',label:'删除此会话（不删除项目文件）'}]:[])]}]});
    if(!v)return;
    if(v.action==='delete'){
      if(hasChildren){A.toast('父会话已有子任务历史，不可删除。');return;}
      if(!await A.confirm(`删除会话“${target.title||'新对话'}”及消息？项目文件不受影响。`))return;
      await A.request('DELETE',`/api/sessions/${encodeURIComponent(targetId)}`);
      discardSessionDraft(targetId,projectId);
    }else await A.request('PATCH',`/api/sessions/${encodeURIComponent(targetId)}`,{title:v.title});
    await A.reload({preserveSettings:true});
  }
  async function newChat() {
    if(sendBusy||isSending)return;sendBusy=true;
    try{
      saveDraft();const sourceKey=draftKey(),projectId=A.currentProject,epoch=navigationEpoch,m=selectedModel();
      const s=await A.request('POST','/api/sessions',{title:'新对话',projectId:projectId||undefined,modelId:m?.value||selectedModelId()});
      acceptCreatedSession(s);
      if(draftKey()===sourceKey&&navigationEpoch===epoch){switchContext(s.id,s.projectId||projectId);A.screen='chat';}
      await A.reload({preserveSettings:true});if(A.screen==='chat'&&A.currentSession===s.id)focusComposer();
    }finally{sendBusy=false;}
  }
  async function sendMessage(content) {
    if(isSubagent()){A.toast('子会话只读，不能发送消息。');return;}
    content=content.trim();if(!content||isSending||sendBusy)return;if(session()?.running){A.toast('当前对话仍在生成，请先停止或等待完成。');return;}
    const m=selectedModel();if(!m){A.toast(selectedModelId()?'所选模型或模型组当前不可用，请重新选择；不会自动改用其他模型。':'先添加服务商与文本模型，再发送消息。');return;}
    if(!m.group && !m.provider.hasKey && m.provider.requiresKey!==false){A.setSetting('providers');A.currentProvider=m.provider.id;A.render();A.toast('请先保存这个服务商的 API 密钥。');return;}
    if(contextSelection&&!contextSelection.confirmed){A.toast('上下文选择已更改，请先重新预览确认。');return;}
    assertToolDraftBinding();
    // Freeze every send input before the first await; navigation must not retarget it.
    saveDraft();
    const sourceKey=draftKey(),projectId=A.currentProject,modelId=m.value,thinkingLevel=effectiveThinking();
    const frozen={text:draft,attachments:attachments.map(({name,content})=>({name,content})),context:contextSelection,...(toolOptIn?{toolOptIn}:{})};
    localDrafts.set(sourceKey,frozen);
    const signature=JSON.stringify(frozen);
    let targetId=A.currentSession||pendingNewSessions.get(sourceKey)||'';
    const wasNew=!A.currentSession;
    isSending=true;
    try{
      if(!targetId){
        const s=await A.request('POST','/api/sessions',{title:content.slice(0,24),projectId:projectId||undefined,modelId});
        targetId=s.id;pendingNewSessions.set(sourceKey,targetId);acceptCreatedSession(s);
      }
      if(frozen.toolOptIn){const bound=JSON.parse(frozen.toolOptIn.binding),target=A.state.sessions.find(s=>s.id===targetId);if(!validToolBinding(frozen.toolOptIn)||(target?.projectId&&target.projectId!==bound.projectId)){invalidateToolDrafts();throw Error('项目、固定目录或 MCP 配置已变化，未发送工具请求；请重新显式确认。');}}
      const result=await A.request('POST',`/api/sessions/${encodeURIComponent(targetId)}/messages`,{content,modelId,thinkingLevel,attachments:frozen.attachments,...(frozen.toolOptIn?.confirmed?{toolMode:'read_only',...(frozen.toolOptIn.mcpRefs?.length?{workspaceTools:frozen.toolOptIn.workspaceTools,mcpRefs:frozen.toolOptIn.mcpRefs.map(({id,revision})=>({id,revision}))}:{})}:{}),...(frozen.context?.contextRefs.length?{contextRefs:frozen.context.contextRefs.map(({kind,id,revision})=>({kind,id,revision}))}:{})});
      activeRun=result.runId||'';
      // Save the currently visible editor, then clean/migrate only the frozen source.
      saveDraft();
      const saved=localDrafts.get(sourceKey),unchanged=JSON.stringify(saved)===signature,stillSource=draftKey()===sourceKey;
      const targetDraft=wasNew?localDrafts.get(targetId):null;
      const conflict=wasNew&&!unchanged&&targetDraft&&(targetDraft.text||targetDraft.attachments?.length||targetDraft.context||targetDraft.toolOptIn)&&JSON.stringify(targetDraft)!==JSON.stringify(saved);
      if(conflict){
        // Keep both drafts and retain the accepted target for the next explicit retry.
        A.toast('消息已发送；新会话已有另一份草稿，未覆盖任一内容。当前新草稿再次发送仍沿用该会话。');
      }else{
        if(unchanged||wasNew)localDrafts.delete(sourceKey);
        if(wasNew&&!unchanged&&saved)localDrafts.set(targetId,saved);
        if(stillSource){
          draftEpoch++;
          if(wasNew){navigationEpoch++;A.currentSession=targetId;A.currentProject=projectId;restoreDraft();}
          else if(unchanged){draft='';attachments=[];contextSelection=null;toolOptIn=null;const input=$('#message-input');if(input)input.value='';}
        }
        pendingNewSessions.delete(sourceKey);
        if(wasNew&&!stillSource&&draftKey()===targetId)restoreDraft();
      }
      // Acceptance consumes this confirmation, not later edits or a newer confirmation.
      // Run after migration/conflict detection so body/files/context keep their existing rules.
      if(frozen.toolOptIn?.confirmed){
        const revision=frozen.toolOptIn.revision;
        for(const key of new Set([sourceKey,targetId])){
          const saved=localDrafts.get(key);
          if(saved?.toolOptIn?.revision===revision){
            const {toolOptIn:consumed,...rest}=saved;localDrafts.set(key,rest);
          }
        }
        if((draftKey()===sourceKey||draftKey()===targetId)&&toolOptIn?.revision===revision)toolOptIn=null;
      }
      // Never reload/render settings: doing so would overwrite an unsaved API key.
      await A.reload({preserveSettings:true});
      if(A.screen!=='settings'&&A.currentSession===targetId)scrollMessages();
    }finally{isSending=false;const button=$('.send-button');if(button)button.disabled=false;}
  }
  async function poll() {
    if(fixture||!bridge||pollBusy)return;
    pollBusy=true;
    const selectedId=A.currentSession, oldSession=session();
    try{
      // Poll independently of ordinary chat. A parent can be idle while its children run.
      const revision=subagentRevision;
      const runs=await A.request('GET','/api/subagent-runs');
      // A late GET predating a confirmed start/stop must not erase or resurrect that task.
      const runsChanged=revision===subagentRevision&&JSON.stringify(A.state.agentRuns||[])!==JSON.stringify(runs);
      if(revision===subagentRevision){A.state.agentRuns=Array.isArray(runs)?runs:[];subagentRevision++;}
      for(const r of A.state.agentRuns)if(r.status!=='running')stoppingSubagents.delete(r.id);
      let fresh, chatChanged=false, runningChanged=false;
      if(oldSession&&(oldSession.running||oldSession.kind==='subagent')){
        fresh=protectToolSession(await A.request('GET',`/api/sessions/${encodeURIComponent(selectedId)}`));
        const current=A.state.sessions.find(s=>s.id===selectedId);
        chatChanged=JSON.stringify(current)!==JSON.stringify(fresh);
        runningChanged=!!current?.running!==!!fresh.running;
        const i=A.state.sessions.findIndex(v=>v.id===fresh.id);if(i>=0)A.state.sessions[i]=fresh;
      }
      // Never render settings on a polling tick: unsaved provider secrets/forms must survive.
      if(A.screen==='settings'||A.currentSession!==selectedId)return;
      if(chatChanged){
        const scroller=$('.messages-scroll'),atEnd=scroller&&scroller.scrollTop+scroller.clientHeight>=scroller.scrollHeight-100;
        const messages=$('.messages-content');if(messages)messages.innerHTML=renderMessages();
        if(runningChanged&&!isSubagent()){
          refreshRunningComposer();
        }
        if(atEnd)scrollMessages();
      }
      if(isSubagent()&&(runsChanged||chatChanged)){const el=$('#subagent-summary');if(el)el.outerHTML=subagentSummary();const header=$('.chat-header');if(header)header.outerHTML=chatHeader();}
      if(A.screen==='chat'&&runningChanged){
        const el=$('#workspace-content'),top=el?.scrollTop;renderWorkspace();if(el)el.scrollTop=top;
      }else if(A.screen==='chat'&&runsChanged){
        const el=$('#subagent-runs');if(el)el.innerHTML=renderSubagentRuns();
      }
    }catch(e){A.toast(e.message);}finally{pollBusy=false;}
  }
  function scrollMessages(){requestAnimationFrame(()=>{const el=$('.messages-scroll');if(el)el.scrollTop=el.scrollHeight;});}
  async function chooseDirectory(){
    const path=await A.selectDirectory();if(!path)return;
    if(!A.currentProject){const p=await A.request('POST','/api/projects',{name:path.split(/[/\\]/).filter(Boolean).at(-1)||'项目空间',directory:path});A.currentProject=p.id;}
    else await A.request('PATCH',`/api/projects/${encodeURIComponent(A.currentProject)}`,{directory:path});
    await A.reload();await loadFiles();
  }
  function attachmentTarget(){return {key:draftKey(),navigationEpoch,draftEpoch};}
  function commitAttachments(items,target){
    if(isSubagent()||draftKey()!==target.key||navigationEpoch!==target.navigationEpoch||draftEpoch!==target.draftEpoch){A.toast('草稿或页面已切换，本次附件未添加；请在目标草稿重新选择。');return;}
    if(!items.length)return;
    attachments.push(...items);saveDraft();refreshComposer();
  }
  async function attachFiles(){
    if(isSubagent())return;
    const target=attachmentTarget();
    if(bridge?.selectFiles){
      const files=await bridge.selectFiles(),items=[];
      for(const f of files||[]){if(typeof f.content!=='string'){A.toast(`${f.name} 未附加：目前只支持 1 MiB 以内的文本文件。`);continue;}items.push({name:f.name,content:f.content});}
      commitAttachments(items,target);return;
    }
    const input=document.createElement('input');input.type='file';input.multiple=true;input.accept='.txt,.md,.json,.js,.ts,.py,.kt,.java,.css,.html,.csv,.xml,.yaml,.yml,.log';input.onchange=()=>addDroppedFiles(input.files,target).catch(err=>A.toast(err.message));input.click();
  }
  async function addDroppedFiles(files,target=attachmentTarget()){
    if(isSubagent()){A.toast('子会话只读，不能添加附件。');return;}
    const items=[];
    for(const file of files){if(file.size>1048576){A.toast(`${file.name} 超过 1 MiB，未添加。`);continue;}const text=await file.text();if(text.includes('\u0000')||text.includes('\uFFFD')){A.toast(`${file.name} 不是有效 UTF-8 文本，未添加。`);continue;}items.push({name:file.name,content:text});}
    commitAttachments(items,target);
  }
  function closeDialog(value=null){const root=$('#dialog-root');if(!root.childElementCount)return;root.querySelectorAll('input[type=password]').forEach(e=>e.value='');root.replaceChildren();const resolve=modalResolve;modalResolve=null;resolve?.(value);focusComposer();}
  function showForm({title,description='',fields=[],submitLabel='保存'}){
    closeDialog();
    return new Promise(resolve=>{
      modalResolve=resolve;
      $('#dialog-root').innerHTML=`<div class="modal-overlay form-overlay"><form class="desktop-dialog" id="desktop-dialog"><header><h2>${esc(title)}</h2><button type="button" class="icon-button" data-dialog-cancel title="关闭">${R.icon('x')}</button></header>${description?`<p class="dialog-description">${esc(description)}</p>`:''}<div class="dialog-fields">${fields.map(f=>{
        const id='field-'+f.name, attrs=`id="${esc(id)}" name="${esc(f.name)}" ${f.required?'required':''} ${f.readOnly?'readonly':''} ${f.placeholder?`placeholder="${esc(f.placeholder)}"`:''}`;
        let control=f.type==='textarea'?`<textarea ${attrs} rows="${Number(f.rows)||5}">${esc(f.value||'')}</textarea>`:f.type==='select'?`<select ${attrs}>${(f.options||[]).map(o=>`<option value="${esc(typeof o==='string'?o:o.value)}" ${String(typeof o==='string'?o:o.value)===String(f.value)?'selected':''}>${esc(typeof o==='string'?o:o.label)}</option>`).join('')}</select>`:f.type==='checkbox'?`<input ${attrs} type="checkbox" ${f.value?'checked':''}>`:`<input ${attrs} type="${['password','number','url','email'].includes(f.type)?f.type:'text'}" value="${esc(f.value??'')}" autocomplete="off" ${f.type==='password'?'data-secret="true"':''}>`;
        return `<label class="dialog-field ${f.type==='checkbox'?'checkbox-field':''}" for="${esc(id)}"><span>${esc(f.label||f.name)}</span>${control}${f.help?`<small>${esc(f.help)}</small>`:''}</label>`;
      }).join('')}</div><footer><button type="button" class="text-icon-button" data-dialog-cancel>取消</button><button type="submit" class="primary-button">${esc(submitLabel)}</button></footer></form></div>`;
      const form=$('#desktop-dialog');
      // HTML parsing drops a textarea's first LF; assign .value so reviewed bytes stay exact.
      for(const el of form.querySelectorAll('textarea')){const field=fields.find(f=>f.name===el.name);if(field)el.value=String(field.value??'');}
      form.addEventListener('submit',e=>{e.preventDefault();if(!form.reportValidity())return;const result={};for(const field of fields){const el=form.elements.namedItem(field.name);result[field.name]=field.type==='checkbox'?el.checked:field.type==='number'?(el.value===''?null:Number(el.value)):el.value;}closeDialog(result);});
      // Focus while mounting; a delayed frame can steal focus between a later field's click and input.
      form.querySelector('input,textarea,select,button[type=submit]')?.focus();
    });
  }
  function openCommands(){
    const modal=$('#command-modal');
    if(!fixture){$('.modal-label').textContent='工作区 · 快速跳转';$('.command-modal>p').textContent='查找当前项目会话、工作区和设置。';const entries=[['chat','messages','对话工作台'],['artifact','file-text','文件与命令控制台'],['settings','settings','设置 · 服务商与模型']];
      $$('.command-modal>button').forEach(el=>el.remove());
      const footer=$('.command-modal>p');for(const [view,ic,label] of entries){const b=document.createElement('button');b.dataset.screen=view;b.innerHTML=R.icon(ic)+`<span>${esc(label)}</span>`;footer.before(b);}
      for(const s of A.state.sessions.slice(0,30)){const b=document.createElement('button');b.dataset.sessionId=s.id;b.innerHTML=R.icon('messages')+`<span>${esc(s.title)}</span>`;footer.before(b);}
    }
    modal.hidden=false;$('#global-search').value='';$$('.command-modal>button').forEach(el=>el.hidden=false);$('#global-search').focus();
  }
  async function fixtureClick(b){
    if(b.dataset.screen){A.screen=b.dataset.screen;applyTheme(b.dataset.screen==='artifact'?'dark':b.dataset.screen==='chat'?'light':document.documentElement.dataset.theme);render();return;}
    if(b.id==='theme-toggle'){applyTheme(document.documentElement.dataset.theme==='dark'?'light':'dark');return;}
    if(b.id==='screen-switch'){A.screen=A.screen==='chat'?'artifact':A.screen==='artifact'?'settings':'chat';applyTheme(A.screen==='artifact'?'dark':'light');render();return;}
    if(b.id==='search-command'||b.dataset.action==='search'){openCommands();return;}
    if(b.dataset.themeChoice){applyTheme(b.dataset.themeChoice);return;}
    if(b.dataset.setting){$('#settings-content').innerHTML=R.genericSettings(b.dataset.setting);$$('.settings-nav-button').forEach(el=>el.classList.toggle('active',el.dataset.setting===b.dataset.setting));return;}
    if(b.dataset.provider){const p=b.dataset.provider;const fn=window.ReferenceUI.fixtureProvider;if(fn)$('#provider-detail').innerHTML=fn(p);else A.toast('视觉样例：服务商切换不修改真实配置。');return;}
    if(b.dataset.workspace){$$('.workspace-tab').forEach(el=>el.classList.toggle('active',el===b));$('#workspace-content').innerHTML=b.dataset.workspace==='tasks'?R.workspaceTasks():b.dataset.workspace==='files'?`<div class="workspace-section-title"><span>${R.icon('folder')}项目文件</span><small>3 项</small></div>${R.workspaceFiles(true)}`:`<div class="prototype-empty">视觉验收样例 · 不连接真实${b.dataset.workspace==='trace'?'运行轨迹':'浏览器'}</div>`;return;}
    if(b.dataset.preview){$$('[data-preview]').forEach(el=>el.classList.toggle('active',el===b));$('#document-content').innerHTML=b.dataset.preview==='document'?R.documentView():'<pre class="source-view"># Desktop 视觉验收样例\n\n此页面为隔离的参考场景，不读取或写入本机工作区。</pre>';return;}
    if(b.dataset.terminal){A.toast('视觉验收样例中不运行命令。请使用正式工作区。');return;}
    if(b.dataset.action==='preview-expand'){const el=$('.artifact-layout .chat-pane');if(el)el.hidden=!el.hidden;return;}
    if(b.dataset.action==='toggle-provider'){b.setAttribute('aria-pressed',b.getAttribute('aria-pressed')==='true'?'false':'true');return;}
    A.toast('视觉验收样例 · 示例数据，不修改真实工作区。');
  }
  async function click(e){
    const external=e.target.closest('a[data-external]');if(external){e.preventDefault();await openExternal(external.getAttribute('href'));return;}
    const b=e.target.closest('button');if(!b)return;
    if(b.hasAttribute('data-dialog-cancel')){closeDialog();return;}
    const control=b.closest('.window-actions');if(control&&b.classList.contains('window-control')){const action=b.title==='最小化'?'minimize':b.title==='最大化'?'maximize':'close';if(bridge?.window)await bridge.window(action);else A.toast('窗口控制需要 Desktop 应用。');return;}
    if(fixture){await fixtureClick(b);return;}
    if(b.dataset.saction&&window.DesktopSettings){await window.DesktopSettings.handleClick(b,A);return;}
    if(b.dataset.screen){A.navigate(b.dataset.screen);return;}
    if(b.dataset.setting){A.setSetting(b.dataset.setting);return;}
    if(['tool-approve','tool-deny'].includes(b.dataset.action)){await decideTool({sessionId:b.dataset.sessionId,messageId:b.dataset.messageId,approvalId:b.dataset.approvalId,runId:b.dataset.runId},b.dataset.action==='tool-approve'?'approve':'deny');return;}
    if(b.dataset.action==='tool-mode'){await toggleToolMode();return;}
    if(b.dataset.sessionId){const target=A.state.sessions.find(s=>s.id===b.dataset.sessionId);switchContext(b.dataset.sessionId,target?.projectId||A.currentProject);A.navigate('chat');scrollMessages();await loadFiles();return;}
    if(b.dataset.projectId){const target=A.state.sessions.filter(s=>s.projectId===b.dataset.projectId).sort((a,b)=>b.updatedAt-a.updatedAt)[0];switchContext(target?.id||'',b.dataset.projectId);A.navigate('chat');await loadFiles();return;}
    if(b.dataset.filePath!==undefined){if(b.dataset.fileDirectory==='true')await loadFiles(b.dataset.filePath);else await openFile(b.dataset.filePath);return;}
    if(b.dataset.prompt){$('#message-input').value=b.dataset.prompt;$('#message-input').focus();return;}
    if(b.dataset.removeAttachment!==undefined){attachments.splice(Number(b.dataset.removeAttachment),1);A.render();return;}
    if(b.dataset.copyMessage){const m=session()?.messages.find(m=>m.id===b.dataset.copyMessage);await navigator.clipboard.writeText(m?.content||'');A.toast('已复制消息。');return;}
    if(b.dataset.copyCode!==undefined){const code=b.closest('.code-block')?.querySelector('code')?.textContent||'';await navigator.clipboard.writeText(code);A.toast('已复制代码。');return;}
    if(b.id==='theme-toggle'){await A.setTheme(document.documentElement.dataset.theme==='dark'?'light':'dark');return;}
    if(b.dataset.themeChoice){await A.setTheme(b.dataset.themeChoice);return;}
    if(b.id==='search-command'||b.dataset.action==='search'){openCommands();return;}
    if(b.id==='screen-switch'){A.navigate(A.screen==='artifact'?'chat':'artifact');return;}
    if(b.classList.contains('collapse-sidebar')){sidebarClosed=!sidebarClosed;A.render();return;}
    if(b.dataset.workspace){currentWorkspace=b.dataset.workspace;$$('.workspace-tab').forEach(el=>el.classList.toggle('active',el===b));if(currentWorkspace==='files')await loadFiles();renderWorkspace();return;}
    if(b.dataset.preview){A.preview=b.dataset.preview;$$('[data-preview]').forEach(el=>el.classList.toggle('active',el===b));$('#document-content').innerHTML=renderDocument();return;}
    if(b.dataset.terminal){A.terminalTab=b.dataset.terminal;$$('[data-terminal]').forEach(el=>el.classList.toggle('active',el===b));renderTerminal();return;}
    const action=b.dataset.action;
    if(action==='start-subagent'){await startSubagent(b.dataset.agentId);return;}
    if(action==='stop-subagent'){await stopSubagent(b.dataset.runId);return;}
    if(action==='open-subagent'){const r=(A.state.agentRuns||[]).find(r=>r.id===b.dataset.runId);if(r)await openSession(r.childSessionId);return;}
    if(action==='return-parent'){await openSession(session()?.parentSessionId||childRun()?.parentSessionId);return;}
    if(isSubagent()&&['stop','more','model','thinking','regenerate','attach'].includes(action)){A.toast('子会话只读；请返回父会话操作。');return;}
    if(action==='context-select'){await selectContext();return;}
    if(action==='context-preview'){await selectContext(true);return;}
    if(action==='context-remove'){removeContext(Number(b.dataset.index));return;}
    if(action==='context-clear'){clearContext();return;}
    if(action==='new-chat'){await newChat();return;}
    if(action==='agents'||action==='agent-detail'){A.setSetting('agents');return;}
    if(action==='tools'){A.setSetting('skills');return;}
    if(action==='schedule'){A.setSetting('schedules');return;}
    if(action==='workflow'){A.setSetting('workflows');return;}
    if(action==='mcp'||action==='memory'){A.setSetting(action);return;}
    if(action==='attach'){await attachFiles();return;}
    if(action==='stop'){if(A.currentSession)await A.request('POST',`/api/sessions/${encodeURIComponent(A.currentSession)}/stop`,{});await A.reload();return;}
    if(action==='collapse-workspace'){workspaceClosed=!workspaceClosed;A.render();return;}
    if(action==='choose-directory'){await chooseDirectory();return;}
    if(action==='refresh-files'){await loadFiles();return;}
    if(action==='browse-files'){A.navigate('chat');currentWorkspace='files';renderWorkspace();await loadFiles();return;}
    if(action==='project'){const values=await A.form({title:'新建项目空间',description:'项目独立组织会话与工作目录，不会更改原有文件。',fields:[{name:'name',label:'项目名称',required:true}]});if(values){const p=await A.request('POST','/api/projects',values);switchContext('',p.id);await A.reload();}return;}
    if(action==='edit-project'){if(!project())return;const values=await A.form({title:'项目空间',fields:[{name:'name',label:'项目名称',value:project().name,required:true}]});if(values){await A.request('PATCH',`/api/projects/${encodeURIComponent(A.currentProject)}`,values);await A.reload();}return;}
    if(action==='model'){const options=modelOptions(), id=selectedModelId();if(id&&!options.some(o=>o.value===id)&&!selectedModel())options.push({value:id,label:`当前配置（不可用）：${id}`});if(!options.length){A.setSetting('providers');return;}const value=await A.form({title:'选择模型或模型组',description:groupWarning,fields:[{name:'modelId',label:'本轮对话模型或模型组',type:'select',value:selectedModel()?.value||id,options}]});if(value){if(A.currentSession)await A.request('PATCH',`/api/sessions/${encodeURIComponent(A.currentSession)}`,value);else await A.request('PATCH','/api/settings',{defaultModelId:value.modelId});await A.reload();}return;}
    if(action==='thinking'){const g=selectedModel()?.group;const value=await A.form({title:'思考强度',description:g?'当前修改此模型组的默认思考档位；是否生效取决于服务商协议。':'是否生效取决于所选模型和服务商的协议能力。',fields:[{name:'thinkingLevel',label:'强度',type:'select',value:effectiveThinking(),options:['OFF','LOW','MEDIUM','HIGH','XHIGH','MAX','ULTRA']}]});if(value){if(g)await A.request('PATCH',`/api/collections/groups/${encodeURIComponent(g.id)}`,{defaultThinkingLevel:value.thinkingLevel});else await A.request('PATCH','/api/settings',value);await A.reload();}return;}
    if(action==='share'){const s=session();if(!s){A.toast('当前没有可导出的会话。');return;}await A.download((s.title||'conversation')+'.md',`# ${s.title}\n\n`+(s.messages||[]).map(m=>`## ${m.role==='user'?'你':'RikkaMinis'}\n\n${m.content}`).join('\n\n'));return;}
    if(action==='more'){await manageSession();return;}
    if(action==='regenerate'){if(session()?.running){A.toast('请先停止当前生成。');return;}draft='请继续补充并完善上一条回答。';$('#message-input').value=draft;$('#message-input').focus();return;}
    if(action==='download'){if(!A.file){A.toast('先打开一个文件。');return;}await A.download(A.file.name,A.file.content);return;}
    if(action==='preview-expand'){const pane=$('.artifact-layout .chat-pane');pane.classList.toggle('is-hidden');return;}
    if(action==='terminal-clear'){consoleHistory=[];renderTerminal();return;}
    if(action==='open-url'){const v=await A.form({title:'打开网页',description:'网址将在系统浏览器中打开，不会将登录凭据交给网页预览。',fields:[{name:'url',label:'网页地址',type:'url',required:true,placeholder:'https://example.com'}],submitLabel:'在浏览器打开'});if(v)await openExternal(v.url);return;}
    if(action==='reference-preview'){location.search='?fixture=reference&view=chat&theme=light';return;}
    if(action)A.toast('该操作当前不可用，请检查运行时连接。');
  }
  async function openExternal(url){const parsed=new URL(url);if(!['http:','https:'].includes(parsed.protocol))throw new Error('只允许打开 HTTP / HTTPS 网页。');if(bridge?.openExternal)await bridge.openExternal(parsed.href);else window.open(parsed.href,'_blank','noopener,noreferrer');}
  document.addEventListener('click',e=>{click(e).catch(err=>A.toast(err.message||'操作失败。'));});
  document.addEventListener('submit',e=>{if(e.target.id==='message-form'){e.preventDefault();if(fixture){A.toast('视觉样例不会发送模型请求。');return;}sendMessage($('#message-input').value).catch(err=>A.toast(err.message));}if(e.target.id==='terminal-form'){e.preventDefault();const input=$('#terminal-command'),command=input.value;input.value='';runCommand(command).catch(err=>A.toast(err.message));}});
  document.addEventListener('input',e=>{if(e.target.id==='message-input')draft=e.target.value;});
  document.addEventListener('keydown',e=>{
    const meta=e.ctrlKey||e.metaKey;
    if(e.key==='Escape'){if($('#dialog-root').childElementCount){closeDialog();return;}$('#command-modal').hidden=true;}
    if($('#dialog-root').childElementCount)return;
    if(meta&&e.key.toLowerCase()==='k'){e.preventDefault();openCommands();return;}
    if(meta&&e.key===','){e.preventDefault();A.navigate('settings');return;}
    if(meta&&e.key.toLowerCase()==='n'){e.preventDefault();if(fixture)A.toast('视觉样例 · 不创建真实会话。');else newChat().catch(err=>A.toast(err.message));return;}
    if(meta&&['1','2','3'].includes(e.key)){e.preventDefault();const screen=['chat','artifact','settings'][Number(e.key)-1];if(fixture)applyTheme(screen==='artifact'?'dark':'light');A.navigate(screen);return;}
    if(e.target.id==='message-input'&&e.key==='Enter'&&!e.shiftKey&&(A.state.settings.sendWithEnter!==false||meta)){e.preventDefault();$('#message-form').requestSubmit();}
    if(e.target.id==='global-search'&&e.key==='Enter'){e.preventDefault();$('.command-modal>button:not([hidden])')?.click();}
  });
  $('#command-modal').addEventListener('click',e=>{if(e.target.id==='command-modal')e.currentTarget.hidden=true;});
  $('#global-search').addEventListener('input',e=>{const q=e.target.value.toLowerCase();$$('.command-modal>button').forEach(el=>el.hidden=!el.textContent.toLowerCase().includes(q));});
  $('#dialog-root').addEventListener('click',e=>{if(e.target.classList.contains('form-overlay'))closeDialog();});
  document.addEventListener('dragover',e=>{if(e.dataTransfer?.types.includes('Files')){e.preventDefault();$('.composer')?.classList.add('drag-over');}});
  document.addEventListener('dragleave',e=>{if(!e.relatedTarget) $('.composer')?.classList.remove('drag-over');});
  document.addEventListener('drop',e=>{if(!e.dataTransfer?.files.length)return;e.preventDefault();$('.composer')?.classList.remove('drag-over');if(!fixture)addDroppedFiles(e.dataTransfer.files).catch(err=>A.toast(err.message));});
  async function init(){
    const first=params.get('view')||location.hash.slice(1)||'chat';A.screen=['chat','artifact','settings'].includes(first)?first:'chat';
    applyTheme(params.get('theme')||(A.screen==='artifact'?'dark':'light'));
    if(fixture){render();window.APP_READY=Promise.resolve(true);return;}
    if(bridge){try{A.health=await A.request('GET','/api/health');A.state=await A.request('GET','/api/state');normalizeState();A.currentProject=A.state.projects[0]?.id||'';A.currentSession=A.state.sessions.sort((a,b)=>b.updatedAt-a.updatedAt)[0]?.id||'';if(session()?.projectId)A.currentProject=session().projectId;}catch(err){A.toast('本地服务连接失败：'+err.message);}}
    if(params.has('theme'))A.state.settings.theme=params.get('theme');
    render();await loadFiles();pollTimer=setInterval(poll,650);window.APP_READY=Promise.resolve(true);
  }
  init().catch(err=>{A.toast(err.message);render();});
})();
