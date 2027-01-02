# Desktop 显式子任务只读工具

## 能做什么

默认子任务仍是 **text-only**：只发送显式任务与所选角色的 systemPrompt，不继承父会话历史、附件、Soul、技能/记忆选择，或普通聊天的工具选择。

本次启动可另行开启只读工具，并单独选择：

- 固定项目目录中的 `file_list({path})` / `file_read({path})`。
- 已选无认证 Streamable HTTP MCP 服务的 `mcp_resources_list({serverId})` / `mcp_resource_read({serverId,uri})`。

文件、MCP 与总开关初始均关闭。角色配置不保存工具授权；本次选择不能扩大为写文件、宿主命令、任意 MCP tools/call、浏览器、递归子任务或自动唤醒父模型。最多并发4个，满额明确拒绝，没有隐式队列。

## 使用步骤

1. 在普通父会话右侧选择一个已启用角色，填写本次任务、模型/模型组、预算。
2. 如需工具，单独勾选“仅本次子任务启用只读工具”及文件和/或MCP服务；MCP-only可不绑定本地目录。
3. 查看服务端预览的真实父会话、projectId、固定目录、MCP完整 endpoint/serverId/配置revision与工具名单。二次确认必须另行勾选，预览本身不读取文件内容、不建立MCP连接。
4. 启动后打开该**子会话**。每个完整调用都要在其卡片中审阅完整参数、固定目录/endpoint与会话/消息/运行/审批身份，再单独批准或拒绝。父卡片仅用于导航与停止，不替代子调用审批。
5. 生成会话仍只读，不能发送后续聊天、重命名、删除、派生子任务或打开普通工具选择。可以返回父会话继续正常聊天。

## 公共API

`POST /api/sessions/{parentId}/subagent-tools/preview`：

```json
{"toolMode":"read_only","workspaceTools":true,"mcpRefs":[]}
```

`workspaceTools`必须是显式布尔值；MCP refs精确为 `{id,revision}`，最多4个、无重复，revision为小写64hex。没有选择本地工具且MCP为空会拒绝。preview不接受scopeRevision；返回：

```json
{
  "toolMode":"read_only","workspaceTools":true,"mcpRefs":[],
  "parentSessionId":"...","projectId":"...","directory":"...",
  "servers":[],"toolNames":["file_list","file_read"],"scopeRevision":"64hex"
}
```

`POST /api/sessions/{parentId}/subagent-runs`在原 `{agentId,task,requestId,modelId?,thinkingLevel?,timeoutSeconds?}` 上可附加同一规范化选择与scopeRevision。缺省/显式off均规范为text-only，不能夹带任何scope字段。read_only必须携带已审scopeRevision。`approved`、writeTools/commandTools（即使false）、attachments/contextRefs、继承/递归选项均拒绝。

scopeRevision绑定父会话/projectId、真实目录与安全文件系统身份、精确MCP配置版本。它是变更检测值，**不是授权令牌、内容快照或人类已阅读的证明**。准入在Store生命周期锁内验证并直接安装同一次取得的Binding，不验证后另行绑定替换目录。

run.capability为`text-only`或`read-only-tools`，只描述本次能力/历史，不持有可恢复授权。工具调用使用原`POST /api/sessions/{childId}/tool-approvals/{approvalId}/decision`，只接受`{decision:"approve"|"deny",runId}`，不能替换参数或绑定。

## 执行与撤销边界

- 实际复用普通聊天的三协议工具回合、整批参数预检、单次审批、停止、历史和预算；不是复制第二套执行器。所有调用先完成整批校验，夹带host/未知工具整批拒绝，不先执行合法子集。
- 每个运行最多4个工具响应轮、8次调用；审批等待最多300秒并暂停原共享单调执行预算。超时与主动停止区分为timed_out/stopped，已输出文本与用量保留；观察到工具数据后禁止模型组透明回退重放。
- Desktop schema和执行门调用与Android相同的共享`SubagentAllowedTools.isAllowed`；Desktop单次选择另外使用共享`ExplicitSubagentToolPolicy`。本轮并未把Android调度器/审批执行器替换成Desktop适配器，也不声称全功能等价。
- 每次批准、实际文件操作、MCP网络提交均在Store生命周期锁内重验当前范围和停止状态。父项目或固定目录/MCP配置改变时拒绝后续访问；停止返回后不启动新读取/提交，但不能撤回已读/已发数据或远端副作用。
- 文件访问复用安全目录句柄/NOFOLLOW_LINKS，拒绝穿越、符号链接、二进制、非法UTF-8；读取64KiB，目录200项/64KiB。安全目录能力不可用即拒绝。这不是抵御同用户进程、硬链接或内核的OS沙箱。
- MCP仅资源方法，不支持认证/OAuth、stdio、自定义header、任意tools/call、自动重连或分页。只读方法名不能保证远端无副作用。
- 内容、参数、结果和错误进入可见子会话、历史及备份，并发送至所选服务商；模型组可能涉及多个服务商。工具结果是不可信普通数据，不是新授权。

## 重试、取消与恢复

预览与“已发起但结果未知”严格区分：二次确认取消、发送前范围失效可以重新预览；一旦start已提交而断线/超时/服务端5xx导致结果不确定，则保留同requestId和精确已审范围，不能静默重新绑定。收到明确本地4xx准入拒绝后才可换新requestId重新审阅。状态码经原生桥仅透传有界整数，不向渲染器开放任意网络。

同父requestId与规范化参数返回同一个已提交运行，不新增子会话或网络请求；参数冲突返回409。配置之后变化不使已成功提交的幂等重试变成重新执行。

重启/导入只保留可读图关联与成对工具历史；运行中记录转interrupted，审批取消/中断，目录、运行绑定、refs、幂等键和执行授权不恢复。导入历史不能重新批准，完成历史不能复用审批。共库不代表两端并发写同一数据目录。

## 验收范围

本轮结果以 [子任务工具验收说明](qa/SUBAGENT-TOOLS-ACCEPTANCE.md) 的新冻结来源为准；历史automation/host-tools包不包含本次功能，不能替代本次构建证据。当前源码、VM回归或loopback集成通过不自动等于新包/跨平台/完整APK验收。
