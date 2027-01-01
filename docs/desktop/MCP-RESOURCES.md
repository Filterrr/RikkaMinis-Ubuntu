# MCP 资源执行 · 边界 v1

本轮把 Desktop MCP 从纯配置推进到逐次审批的资源执行。只实现 `resources/list` 和 `resources/read`；**不实现远端 `tools/call`**，也不信任 `readOnlyHint` 作为授权或无副作用证明。准确构建/验收状态见 [本轮验收记录](qa/MCP-RESOURCES-ACCEPTANCE.md)，不能用文档存在推定新包已生成。

## 使用

1. 设置 → MCP 集成，添加 `streamable-http`，填写完整 endpoint、名称。命令留空、参数为空数组，不配置 headers/auth/env/OAuth。新增默认停用，显式启用仅使其可供选择。
2. 地址只允许 HTTPS，或字面量回环 HTTP（例如 `127.0.0.1`、`[::1]`）。禁止 URL 内凭证、query、fragment、重定向、宿主代理继承。HTTP `localhost` 不作字面量回环放行；资源 URI 只作为 MCP 参数发送，绝不当作本机路径或另一个 URL 访问。
3. 当前草稿点工具开关。默认仍是文件工具；每个 MCP 服务默认不选择。可取消文件工具，只选 MCP，无需本地目录。最多选 4 个服务。
4. 首次风险确认后，纯配置预览返回固定 endpoint/serverId/revision；二次审阅、勾选确认才写入本次内存草稿。保存、加载、预览、确认本身都不连接远端。
5. 发送后，模型仅看到所选服务的 serverId 枚举和资源函数。每个完整函数调用仍需单独审批完整 endpoint、身份、URI/参数。拒绝不联网；没有永久放行、自动 discovery、后台重连或授权继承。

## 共享实现

- `src/shared/core/.../McpResourcePolicy.kt`：纯工具定义、严格平面字符串参数、UTF-8 和资源 URI 边界；与已有模型/流协议/时钟同处双端共用库。Android 自动依赖该库，不另复制桌面业务规则；**不声称已把 Android CLI MCP 执行器换成此适配器**。
- Desktop 的 `McpResources` 仅持有 HTTP/JSON-RPC、有界订阅和平台网络适配；`DesktopTools` 统一执行审批、身份/配置复查、状态机与停止排序。
- 文件工具和 MCP 共用每次运行 4 个响应轮、8 次调用、每批 8 个调用、每审批 300 秒；整批参数预检通过后才创建任何审批，观察到原生调用即禁止透明模型组 fallback。
- 三模型协议走现有 `ToolProtocol`，工具数据为普通 tool/result，不提升为 system；Anthropic 在工具运行及历史回放时禁用 thinking，不收集或重建私有块。

## 传输与资源限制

- 唯一连接传输：无认证 Streamable HTTP；接受 `application/json` 和有界 `text/event-stream` 响应。不实现旧 SSE discovery、stdio 进程、OAuth、自定义头、远端 tools/call、prompts、订阅或服务端发起请求。
- 每次已批准调用单独 `initialize → notifications/initialized → resources/list|resources/read`。只接受 `2025-03-26` / `2025-06-18`；握手要求 serverInfo/name/version 和 resources capability；严格 JSON-RPC 2.0、唯一对应响应 ID、对象结果，错误不回显远端原始正文。
- session id 仅存在本次调用内、始终发给同一个固定 endpoint，不保存到配置/历史/备份。无自动重试或退出时 DELETE 请求。
- 从调用开始共 **15 秒**截止，覆盖所有 HTTP 跳；每跳请求/响应各 **256 KiB**（不是整轮累计 256 KiB）。自定义 BodySubscriber 限量，不使用无界 `ofByteArray`。禁止压缩编码响应。
- SSE 匹配完整响应帧后取消订阅，不等无限流 EOF。只处理收到完成响应为止的数据；不声称能拒绝关闭后才到达的重复 ID 或尾随半帧。不运行服务端推送的请求。
- 列表最多 **100 项**，只取第一页，返回 nextCursor 供阅读但不自动翻页。文本读取总计 **64 KiB UTF-8**，拒绝 blob、二进制 MIME、非法编码和 C0 控制符（TAB/LF/CR 除外）/DEL，保留原始首 LF、CRLF、Unicode。绝不把资源结果解释为 HTML。
- 配置快照 revision 检测名称/地址/启停/额外字段/删除等变化；陈旧或被删除绑定 409，错误格式 400。复查发生于审批与每个 HTTP 提交，不拿旧授权访问新端点。

## 停止、历史与备份

- Store 生命周期锁仅用于验证/发起 sendAsync/登记取消句柄，不在锁内等待网络。停止设置 run 状态并取消暴露 future、网络 future 与订阅；停止返回后不再提交新 HTTP 请求。已经提交给网络或远端的请求无法撤销，也不能保证其副作用被回滚。
- 参数、返回原文、状态、错误在会话可见并持久化；完整原生调用/结果配对在以后普通对话仍可重发给模型。分享历史前自行检查敏感内容。
- 导出只清运行 endpoint/runId/目录绑定，不递归改写参数或结果中的 `serverId`/`path`/`token` 等用户数据。导入保留历史中的旧 serverId 原文，不将它映射成新配置授权；生成新的审批身份、清端点，活动记录变中断。
- 导入 MCP 配置强制 `enabled=false`；本次草稿 refs、待办审批、session id、网络句柄不恢复。重启只加载历史和配置，不发请求。

## 未完成

认证/OAuth、stdio、任意远端工具、写权限、工作流和定时执行、子任务工具循环、自动记忆召回/项目作用域仍是后续工作。本轮不等于 Mobile/Desktop 全功能等价。远端方法名是受限的，但远端服务器行为不由客户端保证；它不是远端或宿主 OS 沙箱。HTTPS 准入有测试，真实外部 TLS 服务未连接；本轮所有网络验收仅使用本地合成服务。
