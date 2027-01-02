/* Isolated fixture: real production renderer, no model requests or user files. */
(() => {
  'use strict';
  const now=Date.now();
  const state={
    projects:[{id:'one',name:'RikkaMinis 项目',directory:''},{id:'two',name:'这是一个很长很长的项目名称，用来确认编辑与删除按钮一直可见',directory:''}],
    sessions:[{id:'session-one',title:'让双端回到同一套视觉语言',projectId:'one',modelId:'preview:local',createdAt:now,updatedAt:now,messages:[
      {id:'m1',role:'user',content:'统一手机和桌面的界面气质，保留各自舒服的操作密度。',createdAt:now-60000,status:'complete'},
      {id:'m2',role:'assistant',content:'## 同一套瓷羽，不是同一个屏幕\n\n骨瓷白与青黛夜釉，沿用相同的色温和层级。正文回到清晰的深墨，卡片、输入区和气泡用一致的圆角阶梯。\n\n- 页面标题保留衬线，正文与按钮使用无衬线。\n- 手机保留 48dp 触控区，桌面保留紧凑的工作台。\n- 删除态使用成对的前景与容器颜色，不靠低透明度。\n\n> 这是一组隔离的验收内容，不会访问你的对话或文件。\n\n`ui-parity` 只改变呈现，不替换业务流程。',createdAt:now-30000,status:'complete'}]}],
    providers:[{id:'preview',name:'本地验收 · 无外部请求',enabled:true,hasKey:false,requiresKey:false,models:[{id:'local',name:'离线界面验收'}]}],
    settings:{theme:'light',thinkingLevel:'HIGH',defaultModelId:'preview:local'},collections:{skills:[],memory:[],mcp:[],agents:[],groups:[]},agentRuns:[],usage:[],events:[]
  };
  window.browserEvidence={calls:[],errors:[],state};
  addEventListener('error',e=>browserEvidence.errors.push(String(e.message)));
  addEventListener('unhandledrejection',e=>browserEvidence.errors.push(String(e.reason)));
  window.rikka={platform:'隔离 UI 验收',version:'test',request:async(method,url,body)=>{
    browserEvidence.calls.push({method,url,body});
    if(url==='/api/health')return {platform:'隔离 UI 验收'};
    if(url==='/api/state')return structuredClone(state);
    if(url==='/api/subagent-runs')return [];
    if(url==='/api/sessions/session-one')return structuredClone(state.sessions[0]);
    if(url.startsWith('/api/files?'))return {files:[]};
    if(method==='PATCH'&&url==='/api/settings'){Object.assign(state.settings,body);return {};}
    if(url.startsWith('/api/projects/')){
      const id=decodeURIComponent(url.split('/').pop());
      if(method==='PATCH'){Object.assign(state.projects.find(p=>p.id===id),body);return {};}
      if(method==='DELETE'){state.projects=state.projects.filter(p=>p.id!==id);state.sessions.forEach(s=>{if(s.projectId===id)s.projectId=null;});return {};}
    }
    throw Error('Unexpected fixture request: '+method+' '+url);
  }};
})();
