/* Desktop settings controller. Loaded before app.js; no network access outside A.request. */
(function () {
  'use strict';
  const types = [
    ['anthropic', 'Anthropic Messages API'], ['openAI', 'OpenAI API'],
    ['gemini', 'Google Generative AI API'], ['openRouter', 'OpenRouter'],
    ['xAI', 'xAI'], ['compatible', 'OpenAI Compatible API']
  ];
  const defaults = {anthropic:'https://api.anthropic.com/v1',openAI:'https://api.openai.com/v1',gemini:'https://generativelanguage.googleapis.com/v1beta',openRouter:'https://openrouter.ai/api/v1',xAI:'https://api.x.ai/v1',compatible:''};
  const tests = new Map();
  const arr = value => Array.isArray(value) ? value : [];
  const enc = value => encodeURIComponent(String(value));
  const field = (name, label, value = '', extra = {}) => ({name, label, value, ...extra});
  const bool = value => value === true || value === 'true' || value === 'on';
  function escape(A, value) { return A.escape(String(value == null ? '' : value)); }
  function button(A, action, label, icon, attrs = '', cls = 'text-icon-button') {
    return `<button type="button" class="${cls}" data-saction="${action}" ${attrs}>${icon ? A.icon(icon) : ''}${label}</button>`;
  }
  function heading(A, title, description, action = '') {
    return `<div class="section-heading"><div><h2>${escape(A,title)}</h2><p>${escape(A,description)}</p></div>${action}</div>`;
  }
  function notice(A, text, icon = 'info') { return `<div class="notice-strip">${A.icon(icon)}<span>${escape(A,text)}</span></div>`; }
  function empty(text) { return `<div class="settings-empty">${text}</div>`; }
  function card(A, title, description, action = '', icon = 'sliders') {
    return `<div class="settings-bottom-card"><span class="setting-feature-icon">${A.icon(icon)}</span><div><strong>${escape(A,title)}</strong><p>${escape(A,description)}</p></div>${action}</div>`;
  }
  function provider(A) { return arr(A.state.providers).find(p => p.id === A.currentProvider) || arr(A.state.providers)[0]; }
  function logo(A, type) { return type === 'anthropic' ? 'A' : type === 'gemini' ? '✧' : A.icon(type === 'openAI' ? 'sparkles' : 'globe'); }
  function logoClass(type) { return type === 'openAI' ? 'openai' : ['anthropic','gemini'].includes(type) ? type : 'compatible'; }
  function modelOptions(A, includeEmpty = true, includeGroups = false) {
    return (includeEmpty ? [{value:'',label:'未指定'}] : []).concat(arr(A.state.providers).flatMap(p => arr(p.models).map(m => ({value:`${p.id}:${m.id}`,label:`${p.name} / ${m.name || m.id} [${p.id}:${m.id}]`}))).concat(includeGroups ? arr(A.state.collections?.groups).map(g=>({value:`group:${g.id}`,label:`模型组 · ${g.name || g.id}${g.enabled === false ? '（已停用）' : ''}`})) : []));
  }
  const groupMembers = group => Array.isArray(group.memberModelIds) ? group.memberModelIds : group.defaultModelId ? [group.defaultModelId] : [];
  const groupStrategies = [{value:'fallback',label:'顺序回退（按成员顺序）'},{value:'loadBalance',label:'轮询负载均衡（重启后重置）'},{value:'cheapestFirst',label:'低成本优先'}];
  const groupWarning = '模型组请求可能依次发送至多个配置的服务商（含对话和附件）。默认对 HTTP 错误、连接错误、空响应切换；始终切换还包含协议 / 解码异常。取消或已输出文本后不再切换。';
  function providersPage(A) {
    const ps = arr(A.state.providers), p = provider(A);
    if (p) A.currentProvider = p.id;
    return heading(A,'服务商与模型','连接你信任的模型服务，自由选择每一次对话的能力。',button(A,'provider-add','添加服务商','plus','','primary-button')) +
      `<div class="notice-strip">${A.icon('layers')}<span>延续移动端的配置结构，桌面端不再维护第二套模型定义。</span><span>本地持久化配置</span></div><div class="settings-grid"><div class="providers-column"><div class="card-section-title"><span>服务商</span><small>${ps.length}</small></div>${ps.map(item => `<button type="button" class="provider-item ${p && p.id === item.id ? 'active' : ''}" data-saction="provider-select" data-id="${escape(A,item.id)}"><span class="provider-logo ${logoClass(item.type)}">${logo(A,item.type)}</span><span><strong>${escape(A,item.name)}</strong><small><b class="status-dot ${item.enabled === false ? 'settings-dot-off' : ''}"></b>${arr(item.models).length} 个模型 · ${item.enabled === false ? '已停用' : '已启用'}</small></span>${p && p.id === item.id ? A.icon('chevron-right') : ''}</button>`).join('')}${!ps.length ? empty('尚未添加服务商') : ''}<div class="providers-import">${button(A,'provider-import','导入服务商配置','download','','')}</div></div><div class="provider-detail" id="provider-detail">${p ? providerDetail(A,p) : empty('添加服务商后，配置 API 地址与模型。')}</div></div>` +
      `<div class="settings-bottom-card"><span class="setting-feature-icon">${A.icon('layers')}</span><div><strong>让合适的模型，处理合适的任务</strong><p>在模型分组中设置默认聊天、Agent Loop 与子智能体模型。</p></div><button type="button" data-setting="groups">管理模型分组${A.icon('arrow-right')}</button></div><div class="settings-page-footer"><span>${A.icon('shield')}模型请求仅发送至你配置的服务商</span><span>连接测试只读取模型列表，不调用付费推理</span></div>`;
  }
  function providerDetail(A,p) {
    const t = tests.get(p.id);
    const status = t ? (t.ok ? `上次测试可访问模型列表${Number.isFinite(Number(t.latencyMs)) && t.latencyMs != null ? ' · '+Number(t.latencyMs)+' ms' : ''}` : '测试失败，请检查配置') : '尚未测试连接';
    return `<div class="provider-detail-header"><span class="provider-logo ${logoClass(p.type)}">${logo(A,p.type)}</span><div><strong>${escape(A,p.name)}</strong><small>${escape(A,(types.find(t => t[0] === p.type) || ['',p.type])[1])}</small></div><span class="enabled-label">${p.enabled === false ? '已停用' : '已启用'}<button type="button" class="toggle" data-saction="provider-toggle" aria-label="切换服务商启用状态" aria-pressed="${p.enabled !== false}"></button></span>${button(A,'provider-edit',A.icon('more'),null,'title="编辑服务商" aria-label="编辑服务商"','icon-button')}${button(A,'provider-delete','×',null,'title="删除服务商" aria-label="删除服务商"','icon-button')}</div><div class="provider-fields"><label class="field-label" for="settings-provider-url">API 地址</label><div class="input-field"><input id="settings-provider-url" type="url" value="${escape(A,p.baseUrl)}" spellcheck="false" autocomplete="off" aria-label="API 地址">${A.icon('link')}</div><label class="field-label" for="settings-provider-key">API 密钥${A.icon('key')}</label><div class="input-field masked"><input id="settings-provider-key" type="password" value="" autocomplete="new-password" placeholder="${p.hasKey ? '已保存密钥；留空不修改' : '输入新的 API 密钥'}" aria-label="新的 API 密钥">${A.icon('key')}</div><p class="field-help">${A.icon('shield')}密钥不会回显或导出；仅在保存新输入时提交。</p><div class="provider-field-actions"><span class="connection-status ${t && t.ok ? '' : 'settings-status-neutral'}" role="status">${A.icon(t && t.ok ? 'check-circle' : 'activity')}${escape(A,status)}</span><div class="settings-inline-actions">${button(A,'provider-save','保存',null)}${button(A,'provider-test','测试连接','activity')}</div></div></div><div class="provider-models"><div class="models-title"><span>已添加的模型<small>${arr(p.models).length}</small></span>${button(A,'model-add','＋ 添加模型',null,'','')}</div>${arr(p.models).map((m,index) => `<div class="model-row">${A.icon('sparkles')}<div><strong>${escape(A,m.name || m.id)}</strong><small>${escape(A,m.id)}</small></div><span class="model-tags">${arr(m.inputModalities).map(v => `<span>${escape(A,v)}</span>`).join('')}</span>${button(A,'model-edit',A.icon('more'),null,`data-index="${index}" title="编辑模型" aria-label="编辑模型"`,'icon-button')}${button(A,'model-delete','×',null,`data-index="${index}" title="删除模型" aria-label="删除模型"`,'icon-button')}</div>`).join('')}${!arr(p.models).length ? empty('尚未添加模型，可手动添加或测试连接后导入返回的模型。') : ''}</div>`;
  }
  const schemas = {
    groups: {title:'模型分组',icon:'layers',description:'有序模型组可用于聊天、通用默认模型和显式文本子任务。Agent Loop 字段仅保留配置，未执行。',fields:[field('name','分组名称','',{required:true}),field('description','用途说明'),field('memberModelIds','有序成员引用（每行一个，调整行序即可排序）','',{type:'textarea',rows:7,help:'从参考列表复制 providerId:modelId。最多 64 个，不可重复；清空保存显式空组，不会退回旧默认模型。'}),field('strategy','选择策略','fallback',{type:'select',options:groupStrategies}),field('fallbackStrategy','失败切换范围','default',{type:'select',options:[{value:'default',label:'默认：HTTP / 连接错误 / 空响应'},{value:'always',label:'始终：另含协议 / 解码异常（取消与已输出文本除外）'}]}),field('enabled','启用模型组',true,{type:'checkbox'}),field('defaultThinkingLevel','组默认思考强度（留空跟随全局）','',{type:'select',options:[{value:'',label:'跟随全局'},...['OFF','LOW','MEDIUM','HIGH','XHIGH','MAX','ULTRA'].map(value=>({value,label:value}))]}),field('memberCosts','成员相对成本（JSON 对象，可选）','{}',{type:'textarea',rows:3,help:'例如 {"providerId:modelId": 1}；整数范围 0～1000000，供低成本优先策略使用。'}),field('defaultModelId','旧默认聊天模型（仅旧组缺少成员字段时兼容）','',{type:'model'}),field('agentModelId','Agent Loop 模型（保留，未执行）','',{type:'model'}),field('subAgentModelId','子智能体模型（保留，未执行）','',{type:'model'})]},
    agents: {title:'子智能体',icon:'bot',description:'首版支持显式启动独立文本推理；不发送父历史、附件或全局 Soul，不含文件、命令、MCP 或移动端自主工具执行。模型组可能向多个服务商发送任务。',fields:[field('name','名称','',{required:true}),field('description','职责说明'),field('modelId','模型或模型组（留空跟随父会话 → 全局）','',{type:'model'}),field('maxMinutes','默认预算（整数分钟，1～120）',5,{type:'number',required:true}),field('thinkingLevel','思考强度（留空继承模型组 → 全局）','',{type:'select',options:[{value:'',label:'继承模型组 → 全局'},...['OFF','LOW','MEDIUM','HIGH','XHIGH','MAX','ULTRA']]}),field('systemPrompt','角色 systemPrompt','',{type:'textarea',rows:6}),field('enabled','启用配置',true,{type:'checkbox'})]},
    skills: {title:'技能',icon:'blocks',description:'工作区技能原文条目；启用仅表示可供选择。在聊天输入框显式选择、预览并确认后才发送，不自动召回、不授权工具、不执行代码，也不传给子任务。原文进入可见消息、历史和备份，后续轮会重发。',fields:[field('name','技能名称','',{required:true}),field('description','说明'),field('content','技能内容','',{type:'textarea',rows:8,required:true}),field('enabled','启用配置',true,{type:'checkbox'})]},
    mcp: {title:'MCP 集成',icon:'plug',description:'仅支持无认证 Streamable HTTP 的 resources/list / resources/read：聊天中显式选择、预览并二次确认范围，每次调用仍需逐次审批。保存、加载及预览配置均不联网，不自动连接；stdio 与旧 SSE 仅保存配置、不执行。不支持 OAuth / auth、自定义 headers 或 tools/call。远端只读提示不证明服务无副作用；结果进入历史与备份并可能在后续轮发送给模型服务商。',fields:[field('name','服务名称','',{required:true}),field('transport','传输方式','streamable-http',{type:'select',options:[{value:'stdio',label:'标准输入输出（stdio，仅配置）'},{value:'sse',label:'旧 SSE（仅配置）'},{value:'streamable-http',label:'Streamable HTTP'}]}),field('command','启动命令（stdio）'),field('args','参数（JSON 字符串数组）','[]',{type:'textarea',rows:3,help:'仅保存配置，不执行命令。'}),field('url','服务地址（完整 endpoint）','',{help:'资源调用仅允许 HTTPS 或字面量回环 HTTP；无认证、query、fragment。HTTP 资源配置需清空 stdio 命令与参数。'}),field('enabled','启用配置',false,{type:'checkbox'})]},
    memory: {title:'工作区记忆条目',icon:'brain',description:'工作区 memory 原文条目，不是自动项目记忆。启用仅表示可供选择；在聊天输入框显式选择、预览确认后才发送。原文进入可见消息、历史和备份，后续轮会重发；不自动召回、不授权工具、不执行代码，也不传给子任务。',fields:[field('name','标题','',{required:true}),field('content','记忆内容','',{type:'textarea',rows:7,required:true}),field('tags','标签（逗号分隔）'),field('enabled','启用配置',true,{type:'checkbox'})]},
    schedules: {title:'定时任务',icon:'activity',description:'仅保存定时任务元数据；未接入执行器，不会自动运行。',fields:[field('name','任务名称','',{required:true}),field('cron','Cron 表达式','',{required:true,help:'保存表达式，不代表任务已排程。'}),field('timezone','时区','Asia/Shanghai'),field('prompt','任务提示词','',{type:'textarea',rows:5}),field('modelId','模型','',{type:'model'}),field('enabled','启用配置（非运行状态）',false,{type:'checkbox'})]},
    workflows: {title:'工作流',icon:'layers',description:'仅保存工作流步骤元数据；未接入执行器，不会自动运行。',fields:[field('name','工作流名称','',{required:true}),field('description','说明'),field('steps','步骤（JSON 对象数组）','[]',{type:'textarea',rows:8,required:true,help:'例如 [{"name":"分析","prompt":"分析输入"}]；仅保存配置。'}),field('enabled','启用配置（非运行状态）',false,{type:'checkbox'})]}
  };
  function collectionsPage(A,key) {
    const s = schemas[key], items = arr((A.state.collections || {})[key]);
    if (key === 'groups') {
      const labels = modelOptions(A,false), label = ref => labels.find(o=>o.value===ref)?.label || `${ref}（当前不可用）`;
      return heading(A,s.title,s.description,button(A,'collection-add','新增','plus','data-collection="groups"','primary-button')) + notice(A,groupWarning) + notice(A,'Desktop 首版不包含移动端同凭据三次退避、多 key 或健康熔断。') + (items.length ? items.map(item => `<div class="settings-form-card"><div class="section-heading"><div><h2>${escape(A,item.name || '未命名')}</h2><p>${escape(A,item.description || '')}</p><p>${item.enabled === false ? '已停用' : '已启用'} · ${escape(A,groupStrategies.find(s=>s.value===(item.strategy || 'fallback'))?.label || item.strategy)} · ${item.fallbackStrategy === 'always' ? '始终切换' : '默认切换'}</p></div><div class="settings-row-actions">${button(A,'collection-edit','编辑',null,`data-collection="groups" data-id="${escape(A,item.id)}"`)}${button(A,'collection-delete','删除',null,`data-collection="groups" data-id="${escape(A,item.id)}"`)}</div></div><p class="settings-help">组引用：${escape(A,`group:${item.id}`)}</p>${groupMembers(item).length ? `<ol>${groupMembers(item).map(ref=>`<li>${escape(A,label(ref))}</li>`).join('')}</ol>` : empty('空组：发送将被拒绝，不会自动选择其他模型。')}<p class="settings-help">Agent Loop / 旧子智能体默认字段仅保留；显式文本子任务通过角色选择具体模型或 group:id。</p></div>`).join('') : empty('暂无模型分组，点击“新增”配置有序成员。'));
    }
    return heading(A,s.title,s.description,button(A,'collection-add','新增','plus',`data-collection="${key}"`,'primary-button')) + notice(A,s.description,s.icon) + (items.length ? items.map(item => card(A,item.name || item.title || '未命名',item.description || (key === 'memory' ? item.content : '') || (item.enabled === false ? '已停用配置' : '已保存本地配置'),`<div class="settings-row-actions">${button(A,'collection-edit','编辑',null,`data-collection="${key}" data-id="${escape(A,item.id)}"`)}${button(A,'collection-delete','删除',null,`data-collection="${key}" data-id="${escape(A,item.id)}"`)}</div>`,s.icon)).join('') : empty(`暂无${escape(A,s.title)}，点击“新增”保存本地配置。`));
  }
  function genericPage(A,key) {
    const settings = A.state.settings || {};
    if (schemas[key]) return collectionsPage(A,key);
    if (key === 'general') {
      const id = settings.defaultModelId || '', option = modelOptions(A,true,true).find(m => m.value === id);
      return heading(A,'通用','设置对话输入方式与默认模型。') + card(A,'发送方式',settings.sendWithEnter === false ? 'Ctrl / ⌘ + Enter 发送，Enter 换行' : 'Enter 发送，Shift + Enter 换行',button(A,'general-edit','修改','sliders')) + card(A,'默认模型',option ? option.label : id || '未指定',button(A,'general-edit','选择模型','sparkles'),'sparkles');
    }
    if (key === 'appearance') return heading(A,'外观','两种光线，一样的瓷羽质感。') + notice(A,'瓷羽 / Porcelain Feather · 与移动端共用语义色板','palette') + [['light','骨瓷白 · 日间','暖白底色、墨青强调色与衬线标题。','sun'],['dark','青黛 · 夜间','青黛底色、潮青点缀，降低长时间阅读的视觉负担。','moon'],['system','跟随系统','随系统的浅色 / 深色偏好自动切换。','palette']].map(([value,title,desc,icon]) => card(A,title,desc,button(A,'theme',settings.theme === value ? '当前主题' : '切换主题','arrow-right',`data-value="${value}" ${settings.theme === value ? 'disabled' : ''}`,''),icon)).join('');
    if (key === 'soul') return heading(A,'Soul 人格','此内容保存为对话的系统人格提示词。') + `<div class="settings-form-card"><label class="field-label" for="settings-soul">人格提示词</label><textarea id="settings-soul" rows="12" class="settings-textarea" placeholder="描述你希望的说话方式、习惯与边界…">${escape(A,settings.soul)}</textarea><div class="settings-form-footer">${button(A,'soul-save','保存人格','user','','primary-button')}</div></div>`;
    if (key === 'usage') {
      const rows = arr(A.state.usage), totals = rows.reduce((s,r) => ({input:s.input+(Number(r.inputTokens)||0),output:s.output+(Number(r.outputTokens)||0)}),{input:0,output:0});
      return heading(A,'用量统计','仅汇总服务记录的真实 token 用量；不估算费用。') + `<div class="settings-stat-grid">${[['调用记录',rows.length],['输入 tokens',totals.input],['输出 tokens',totals.output]].map(([n,v])=>`<div class="settings-stat"><small>${n}</small><strong>${escape(A,v.toLocaleString())}</strong></div>`).join('')}</div>` + (rows.length ? `<table class="doc-table"><thead><tr><th>时间</th><th>模型</th><th>输入</th><th>输出</th></tr></thead><tbody>${rows.slice().reverse().slice(0,100).map(r=>`<tr><td>${escape(A,date(r.createdAt))}</td><td>${escape(A,r.modelId)}</td><td>${escape(A,r.inputTokens || 0)}</td><td>${escape(A,r.outputTokens || 0)}</td></tr>`).join('')}</tbody></table><p class="settings-help">显示最近 100 条记录，汇总包含全部记录。</p>` : empty('暂无实际调用用量。'));
    }
    if (key === 'env') return heading(A,'环境变量','凭证与进程环境需要专用的安全服务接口。') + notice(A,'当前服务未提供环境变量的安全存储与注入 API。此页不保存 secret，也不声称变量已注入系统。','shield') + card(A,'系统环境变量','未接入；请在启动应用前由操作系统配置非敏感环境变量。','<button type="button" data-saction="env-unavailable" disabled aria-disabled="true">暂不可配置</button>','key');
    if (key === 'backup') return heading(A,'备份与恢复','导出桌面工作区或显式导入配置；导入合并已有数据。') + notice(A,'导出不包含配置凭证字段或项目目录绑定；对话正文、工具参数与结果原文保留，内容本身可能含敏感信息，分享前自行检查。导入只处理你显式提交的配置字段。','shield') + card(A,'导出工作区','保存 JSON 备份（最大 30 MiB）；不导出 API 密钥字段。',button(A,'backup-export','导出备份','download'),'database') + card(A,'导入工作区','原子合并桌面导出或 Android ProviderConfig JSON；恢复设置与记录，目录需重新选择。',button(A,'backup-import','导入备份','plus'),'database');
    if (key === 'storage') return heading(A,'存储与挂载','选择项目目录；访问权限由桌面宿主和项目边界共同限制。',button(A,'project-add','新增项目','plus','','primary-button')) + notice(A,'修改或删除项目记录不会移动、删除你的磁盘文件。','hard-drive') + (arr(A.state.projects).map(p=>card(A,p.name,p.directory || '尚未选择本地目录',`<div class="settings-row-actions">${button(A,'project-directory','选择目录','hard-drive',`data-id="${escape(A,p.id)}"`)}${button(A,'project-edit','编辑',null,`data-id="${escape(A,p.id)}"`)}${button(A,'project-delete','删除',null,`data-id="${escape(A,p.id)}"`)}</div>`,'hard-drive')).join('') || empty('暂无项目，新增项目后可选择目录。'));
    if (key === 'permissions') {
      const caps = (A.health || {}).capabilities || {};
      const state = name => caps[name] === true ? '宿主已提供' : caps[name] === false ? '不可用' : '未报告';
      return heading(A,'权限与平台适配','功能对齐，不意味着所有平台实现都相同。') + notice(A,`当前平台：${typeof A.platform === 'string' ? A.platform : '未知'}；能力来自 /api/health，目录与命令仍需用户显式操作。`,'shield') + `<table class="doc-table"><thead><tr><th>能力</th><th>桌面实现</th><th>状态</th></tr></thead><tbody>${[['文件访问','项目目录内读取与显式保存',state('files')],['终端执行','非 PTY 命令控制台；不自动运行',state('terminal')],['桌面通知','由本地宿主提供',state('notifications')],['Android 设备','不等同于桌面系统权限',state('androidDevice')],['Shizuku / 无障碍','Android 专有能力','不直接移植']].map(r=>`<tr>${r.map(v=>`<td>${escape(A,v)}</td>`).join('')}</tr>`).join('')}</tbody></table>`;
    }
    if (key === 'about') return heading(A,'关于','Rikka / Minis Desktop') + card(A,'桌面版本',(A.health || {}).version || '服务尚未报告版本','','info') + card(A,'共享核心',(A.health || {}).sharedCore === true ? '已连接共享核心服务' : '共享核心状态未确认','','layers') + card(A,'开源许可证','GNU General Public License v3.0（GPL-3.0）；完整条款见项目 LICENSE。','','info');
    return heading(A,'设置','选择左侧设置分类。');
  }
  function date(value) { const d = new Date(Number(value)); return Number.isNaN(d.getTime()) ? '—' : d.toLocaleString(); }
  function json(text,label) { try { return JSON.parse(text); } catch (_) { throw new Error(`${label}不是有效 JSON`); } }
  function validateUrl(value,required = false) {
    const text = String(value || '').trim();
    if (!text && !required) return '';
    let u; try { u = new URL(text); } catch (_) { throw new Error('请输入有效的 HTTP / HTTPS 地址'); }
    if (!['http:','https:'].includes(u.protocol) || u.username || u.password) throw new Error('地址仅允许 HTTP / HTTPS，且不能包含凭证');
    return text.replace(/\/+$/, '');
  }
  function noSecrets(value, path = []) {
    if (Array.isArray(value)) return value.map((item,index) => noSecrets(item,[...path,index]));
    if (!value || typeof value !== 'object') return value;
    // /api/export already validates/scrubs tool history. Only these exact message
    // subtrees are opaque user data; matching keys elsewhere remain metadata.
    const message = path.length === 5 && path[0] === 'state' && path[1] === 'sessions' &&
      Number.isInteger(path[2]) && path[3] === 'messages' && Number.isInteger(path[4]);
    return Object.fromEntries(Object.entries(value).filter(([key]) =>
      !/api.?key|secret|password|authorization|access.?token|refresh.?token|credential/i.test(key)
    ).map(([key,child]) => [key,message && ['toolInvocations','toolTranscript'].includes(key) ? child : noSecrets(child,[...path,key])]));
  }
  async function providerForm(A,p) {
    const v = await A.form({title:p ? '编辑服务商' : '添加服务商',description:'密钥仅保存新输入，空值保留原密钥。',fields:[field('name','名称',p ? p.name : '',{required:true}),field('type','API 类型',p ? p.type : 'openAI',{type:'select',options:types.map(([value,label])=>({value,label}))}),field('baseUrl','API 地址',p ? p.baseUrl : '',{help:'新增时留空使用所选类型的官方地址；自定义兼容服务必须填写。'}),field('apiKey','新 API 密钥','',{type:'password',help:'留空不修改已有密钥。'}),field('enabled','启用',p ? p.enabled !== false : true,{type:'checkbox'}),...(p ? [field('clearKey','明确移除已保存密钥',false,{type:'checkbox'})] : [])],submitLabel:'保存'});
    if (!v) return;
    const name = String(v.name || '').trim();
    if (!name) throw new Error('服务商名称不能为空');
    if (!types.some(t=>t[0]===v.type)) throw new Error('不支持的 API 类型');
    const body = {name,type:v.type,baseUrl:validateUrl(v.baseUrl || (!p ? defaults[v.type] : ''),true),enabled:bool(v.enabled)};
    if (v.apiKey && String(v.apiKey).trim()) body.apiKey = String(v.apiKey).trim();
    if (p && bool(v.clearKey)) { if (body.apiKey) throw new Error('不能同时设置和移除密钥'); body.clearKey = true; }
    const result = await A.request(p ? 'PATCH' : 'POST',p ? `/api/providers/${enc(p.id)}` : '/api/providers',body);
    if (p) tests.delete(p.id);
    if (!p && result && result.id) A.currentProvider = result.id;
    await A.reload();
  }
  async function editModel(A,p,index) {
    const models = arr(p.models), m = index == null ? {} : models[index];
    if (!m) throw new Error('模型已不存在，请刷新');
    const v = await A.form({title:index == null ? '添加模型' : '编辑模型',fields:[field('id','模型 ID',m.id || '',{required:true}),field('name','显示名称',m.name || ''),field('contextWindow','上下文窗口（tokens）',m.contextWindow || 0,{type:'number'}),field('inputModalities','输入模态（逗号分隔）',arr(m.inputModalities).join(',') || 'text'),field('outputModalities','输出模态（逗号分隔）',arr(m.outputModalities).join(',') || 'text')],submitLabel:'保存模型'});
    if (!v) return;
    const id = String(v.id || '').trim(), size = Number(v.contextWindow || 0);
    if (!id) throw new Error('模型 ID 不能为空');
    if (!Number.isSafeInteger(size) || size < 0) throw new Error('上下文窗口必须是非负整数');
    if (models.some((it,i)=>it.id===id && i!==index)) throw new Error('此服务商已存在相同模型 ID');
    const list = value => String(value || '').split(/[,，]/).map(s=>s.trim()).filter(Boolean);
    const model = {...m,id,name:String(v.name || '').trim() || id,contextWindow:size,inputModalities:list(v.inputModalities),outputModalities:list(v.outputModalities)};
    const next = models.slice(); if (index == null) next.push(model); else next[index] = model;
    await A.request('PATCH',`/api/providers/${enc(p.id)}`,{models:next}); await A.reload();
  }
  async function collectionForm(A,key,id) {
    const schema = schemas[key]; if (!schema) throw new Error('不支持的配置分类');
    const current = id ? arr((A.state.collections || {})[key]).find(i=>i.id===id) : null;
    if (id && !current) throw new Error('配置已不存在，请刷新');
    const fields = schema.fields.map(f=>{
      let value = current && current[f.name] != null ? current[f.name] : f.value;
      if (key === 'groups' && f.name === 'memberModelIds') value = current ? groupMembers(current).join('\n') : '';
      if (key === 'groups' && f.name === 'memberCosts') value = JSON.stringify(current?.memberCosts || {},null,2);
      if (['args','steps'].includes(f.name) && typeof value !== 'string') value = JSON.stringify(value,null,2);
      if (f.name === 'tags' && Array.isArray(value)) value = value.join(', ');
      const options = f.type === 'model' ? modelOptions(A,true,key==='agents') : null;
      if (options && value && !options.some(o=>o.value===value)) options.push({value,label:`当前配置（不可用）：${value}`});
      return {...f,value,...(options ? {type:'select',options} : {})};
    });
    if (key === 'groups') fields.splice(3,0,field('modelReferenceCatalog','可复制模型参考（只读；复制每行方括号前的引用到成员框）',modelOptions(A,false).map(o=>`${o.value}  [${o.label}]`).join('\n'),{type:'textarea',rows:5,readOnly:true,help:groupWarning}));
    const v = await A.form({title:`${id ? '编辑' : '新增'}${schema.title}`,description:schema.description,fields,submitLabel:'保存配置'});
    if (!v) return;
    const body = {};
    for (const f of schema.fields) {
      let val = f.type === 'checkbox' ? bool(v[f.name]) : String(v[f.name] == null ? '' : v[f.name]).trim();
      if (f.required && !val) throw new Error(`${f.label}不能为空`);
      if (['args','steps'].includes(f.name)) {
        val = json(val || '[]',f.label);
        if (!Array.isArray(val) || (f.name==='args' && val.some(x=>typeof x!=='string')) || (f.name==='steps' && val.some(x=>!x || typeof x!=='object' || Array.isArray(x)))) throw new Error(`${f.label}格式不正确`);
      }
      if (f.name === 'tags') val = val.split(/[,，]/).map(x=>x.trim()).filter(Boolean);
      body[f.name] = val;
    }
    if (key === 'agents') {
      body.maxMinutes=Number(body.maxMinutes);
      if(!Number.isInteger(body.maxMinutes)||body.maxMinutes<1||body.maxMinutes>120)throw new Error('默认预算必须为 1～120 的整数分钟');
      if(body.thinkingLevel&&!['OFF','LOW','MEDIUM','HIGH','XHIGH','MAX','ULTRA'].includes(body.thinkingLevel))throw new Error('无效的角色思考强度');
      body.thinkingLevel ||= null;
    }
    if (key === 'mcp') {
      if (body.transport === 'stdio' && !body.command) throw new Error('stdio 配置需要启动命令');
      if (body.transport !== 'stdio') body.url = validateUrl(body.url,true);
    }
    if (key === 'groups') {
      if (body.defaultThinkingLevel && !['OFF','LOW','MEDIUM','HIGH','XHIGH','MAX','ULTRA'].includes(body.defaultThinkingLevel)) throw new Error('无效的组默认思考强度');
      body.defaultThinkingLevel ||= null;
      body.memberModelIds = body.memberModelIds.split(/\r?\n/).map(s=>s.trim()).filter(Boolean);
      if (body.memberModelIds.length > 64) throw new Error('模型组最多包含 64 个成员');
      if (new Set(body.memberModelIds).size !== body.memberModelIds.length) throw new Error('模型组成员不可重复');
      if (body.memberModelIds.some(ref=>!ref.includes(':') || ref.startsWith('group:') || !ref.split(':')[0] || !ref.slice(ref.indexOf(':')+1))) throw new Error('成员必须是具体模型引用 providerId:modelId，不能嵌套模型组');
      if (!groupStrategies.some(s=>s.value===body.strategy)) throw new Error('无效的模型组策略');
      if (!['default','always'].includes(body.fallbackStrategy)) throw new Error('无效的失败切换范围');
      body.memberCosts = json(body.memberCosts || '{}','成员成本');
      if (!body.memberCosts || typeof body.memberCosts !== 'object' || Array.isArray(body.memberCosts) || Object.values(body.memberCosts).some(n=>!Number.isSafeInteger(n) || n<0 || n>1000000) || Object.keys(body.memberCosts).some(ref=>!body.memberModelIds.includes(ref))) throw new Error('成员成本必须是当前成员对应的 0～1000000 整数 JSON 对象');
    }
    await A.request(id ? 'PATCH' : 'POST',`/api/collections/${key}${id ? '/'+enc(id) : ''}`,body); await A.reload();
  }
  async function importJson(A,providerOnly) {
    const v = await A.form({title:providerOnly ? '导入服务商配置' : '导入备份',description:'显式粘贴 JSON 后确认导入；仅合并，不清空现有数据。请仅导入信任的配置。',fields:[field('json','配置 JSON','',{type:'textarea',rows:14,required:true})],submitLabel:'确认导入'});
    if (!v) return;
    const data = json(String(v.json || ''),'配置');
    if (!data || typeof data !== 'object') throw new Error('配置必须为 JSON 对象或数组');
    if (!await A.confirm('确认合并导入此配置？其中显式提供的密钥也会导入。')) return;
    let imported;
    if (providerOnly && (Array.isArray(data) || (data.providers && !data.version && !data.settings))) {
      const providers = Array.isArray(data) ? data : data.providers;
      if (!Array.isArray(providers)) throw new Error('providers 必须为数组');
      const prepared = providers.map(p=>{
        if (!p || !p.name || !types.some(t=>t[0]===p.type)) throw new Error('服务商需要 name 与有效 type');
        if (p.models != null && !Array.isArray(p.models)) throw new Error('models 必须为数组');
        return {name:String(p.name),type:p.type,baseUrl:validateUrl(p.baseUrl,true),enabled:p.enabled!==false,models:arr(p.models).map(m=>{if (!m || !m.id) throw new Error('每个模型需要 id'); return {id:String(m.id),name:String(m.name || m.id),contextWindow:Number(m.contextWindow)||0,inputModalities:arr(m.inputModalities),outputModalities:arr(m.outputModalities)};}),...(typeof p.apiKey === 'string' && p.apiKey.trim() ? {apiKey:p.apiKey.trim()} : {})};
      });
      imported = await A.request('POST','/api/import',{data:{format:'rikka-providers',providers:prepared}});
    } else imported = await A.request('POST','/api/import',{data});
    await A.reload();
    const aliases = arr(imported?.warnings).filter(w=>w?.code==='group-aliases-collapsed').length;
    A.toast(aliases ? `配置已合并导入；${aliases} 个模型组的等价成员引用已合并，保留首个成员的成本。` : '配置已合并导入');
  }
  async function handleClick(b,A) {
    const action = b.dataset.saction; if (!action) return false;
    const p = provider(A), id = b.dataset.id, key = b.dataset.collection;
    if (action === 'provider-select') { A.currentProvider = id; A.render(); }
    else if (action === 'provider-add') await providerForm(A,null);
    else if (action === 'provider-import') await importJson(A,true);
    else if (action.startsWith('provider-') || action.startsWith('model-')) {
      if (!p) throw new Error('请先添加服务商');
      const path = `/api/providers/${enc(p.id)}`;
      if (action === 'provider-edit') await providerForm(A,p);
      else if (action === 'provider-delete') { if (await A.confirm(`删除服务商“${p.name}”及其模型配置？已有聊天不会被删除。`)) { await A.request('DELETE',path); tests.delete(p.id); await A.reload(); } }
      else if (action === 'provider-toggle') { await A.request('PATCH',path,{enabled:p.enabled===false}); await A.reload(); }
      else if (action === 'provider-save') {
        const root = b.closest('.provider-detail'), url = root.querySelector('#settings-provider-url'), input = root.querySelector('#settings-provider-key');
        const body = {baseUrl:validateUrl(url.value,true)};
        if (input.value.trim()) body.apiKey = input.value.trim();
        await A.request('PATCH',path,body); input.value = ''; tests.delete(p.id); await A.reload(); A.toast('服务商配置已保存');
      } else if (action === 'provider-test') {
        const detail = b.closest ? b.closest('.provider-detail') : null;
        if (detail) {
          const url = detail.querySelector('#settings-provider-url'), key = detail.querySelector('#settings-provider-key');
          if ((url && url.value.trim() !== String(p.baseUrl || '').trim()) || (key && key.value.trim())) throw new Error('请先保存 API 地址或新密钥，再测试已保存的连接配置');
        }
        b.disabled = true;
        try {
          const result = await A.request('POST',`${path}/test`);
          if (!result || result.ok !== true) throw new Error('服务商未返回成功的模型列表响应');
          tests.set(p.id,{ok:true,latencyMs:result.latencyMs}); A.render();
          const known = new Set(arr(p.models).map(m=>m.id));
          const found = arr(result.models).filter(m=>m && typeof m.id === 'string' && !known.has(m.id));
          if (found.length && await A.confirm(`连接测试通过，发现 ${found.length} 个新模型。是否添加到此服务商？`)) {
            await A.request('PATCH',path,{models:arr(p.models).concat(found.map(m=>({id:m.id,name:m.name || m.id,contextWindow:Number(m.contextWindow)||0,inputModalities:arr(m.inputModalities),outputModalities:arr(m.outputModalities)})))}); await A.reload();
          } else A.toast('模型列表可访问；未调用推理接口');
        } catch (error) { tests.set(p.id,{ok:false}); A.render(); throw error; }
        finally { b.disabled = false; }
      } else if (action === 'model-add') await editModel(A,p,null);
      else if (action === 'model-edit') await editModel(A,p,Number(b.dataset.index));
      else if (action === 'model-delete') {
        const index = Number(b.dataset.index), model = arr(p.models)[index]; if (!model) throw new Error('模型已不存在');
        if (await A.confirm(`删除模型“${model.name || model.id}”？`)) { await A.request('PATCH',path,{models:arr(p.models).filter((_,i)=>i!==index)}); await A.reload(); }
      } else return false;
    } else if (action === 'general-edit') {
      const s = A.state.settings || {}, options = modelOptions(A,true,true);
      if (s.defaultModelId && !options.some(o=>o.value===s.defaultModelId)) options.push({value:s.defaultModelId,label:`当前配置（不可用）：${s.defaultModelId}`});
      const v = await A.form({title:'通用设置',description:groupWarning,fields:[field('sendWithEnter','Enter 发送（关闭后 Ctrl / ⌘ + Enter 发送）',s.sendWithEnter!==false,{type:'checkbox'}),field('defaultModelId','默认模型',s.defaultModelId || '',{type:'select',options})],submitLabel:'保存'});
      if (v) { await A.request('PATCH','/api/settings',{sendWithEnter:bool(v.sendWithEnter),defaultModelId:v.defaultModelId || ''}); await A.reload(); }
    } else if (action === 'theme') { await A.setTheme(b.dataset.value); A.render(); }
    else if (action === 'soul-save') { await A.request('PATCH','/api/settings',{soul:document.getElementById('settings-soul').value}); await A.reload(); A.toast('人格提示词已保存'); }
    else if (action === 'collection-add' || action === 'collection-edit') await collectionForm(A,key,action==='collection-edit' ? id : null);
    else if (action === 'collection-delete') {
      if (!schemas[key]) throw new Error('不支持的配置分类');
      if (await A.confirm('删除此本地配置？此操作不可撤销。')) { await A.request('DELETE',`/api/collections/${key}/${enc(id)}`); await A.reload(); }
    } else if (action === 'backup-export') { const data = await A.request('GET','/api/export'); await A.download(`minis-desktop-${new Date().toISOString().slice(0,10)}.json`,JSON.stringify(noSecrets(data))); }
    else if (action === 'backup-import') await importJson(A,false);
    else if (action === 'project-add' || action === 'project-edit') {
      const p = action === 'project-edit' ? arr(A.state.projects).find(x=>x.id===id) : null;
      const v = await A.form({title:p ? '编辑项目' : '新增项目',description:'保存项目记录后，可通过系统目录选择器设置本地目录。',fields:[field('name','项目名称',p ? p.name : '',{required:true})],submitLabel:'保存'});
      if (v) { if (!String(v.name || '').trim()) throw new Error('项目名称不能为空'); await A.request(p ? 'PATCH' : 'POST',p ? `/api/projects/${enc(id)}` : '/api/projects',{name:String(v.name).trim()}); await A.reload(); }
    } else if (action === 'project-directory') { const directory = await A.selectDirectory(); if (directory) { await A.request('PATCH',`/api/projects/${enc(id)}`,{directory}); await A.reload(); } }
    else if (action === 'project-delete') { if (await A.confirm('只删除项目记录，不删除磁盘文件。是否继续？')) { await A.request('DELETE',`/api/projects/${enc(id)}`); await A.reload(); } }
    else return false;
    return true;
  }
  window.DesktopSettings = {render:(key,A)=>key==='providers' ? providersPage(A) : genericPage(A,key),handleClick};
})();
