# Desktop implementation contract (v1)

Desktop uses the supplied Porcelain Feather HTML/CSS, Electron as the native host, and a JVM service using the same `:shared-core` Kotlin module as Android. Native-only Android features are capability-gated, not silently faked. A query `?fixture=reference` is an isolated, in-memory visual acceptance fixture; normal launch has real persisted state and no invented running agents or model connection status.

## Native bridge

`window.rikka` (contextBridge, no Node in renderer):
- `request(method, path, body?) -> Promise<JSON>` (path starts `/api/`)
- `window(action)` (`minimize`, `maximize`, `close`)
- `selectFiles() -> [{name,path,size,content?}]` (text limited to 1 MiB; never upload without Send)
- `selectDirectory() -> path | null`
- `saveFile({name,content}) -> path | null`
- `openExternal(url)` (http/https only, confirm user action)
- `platform`, `version`

The main process launches the JVM service on a loopback ephemeral port, passes `RIKKA_DESKTOP_TOKEN` by environment, parses a single `RIKKA_READY {"port":N}` line on stdout, and proxies allow-listed `/api/` requests adding `Authorization: Bearer <token>`. Do not log the token, keys, or upstream bodies. A Java 17+ runtime is necessary in development; packaged JVM service is `service/build/install/rikka-service/` (main jar + lib dependencies). The host honors `RIKKA_JAVA` and `RIKKA_SERVICE_HOME`, otherwise finds the installed service relative to desktop root / resources. Electron main does not expose arbitrary shell or filesystem IPC.

## HTTP API

All JSON dates are Unix epoch milliseconds. Errors: non-2xx `{"error":"human readable, sanitized"}`. JSON responses, ordinary request bodies are limited to 4 MiB; the explicit `/api/import` route accepts up to 64 MiB and portable exports are capped at 30 MiB (under the host's 32 MiB response/save limit). Secrets never appear in responses. A provider key is supplied only when user explicitly saves it. Project file APIs must resolve paths inside the selected directory, checking symlinks; approved host-command cwd is only a starting directory and is not a filesystem sandbox. Service data dir `RIKKA_DESKTOP_DATA` (otherwise platform user data directory). Service must not touch mobile data.

`GET /api/health`: `{version,platform,capabilities:{terminal:true,files:true,notifications:boolean,androidDevice:false},sharedCore:true}`.

`GET /api/state`:
```
{
  projects: [{id,name,directory,createdAt}],
  sessions: [{id,title,projectId,modelId,updatedAt,createdAt,running,messages:[{id,role,content,createdAt,status,error?}]}],
  providers: [{id,name,type,baseUrl,enabled,hasKey,models:[{id,name,contextWindow,inputModalities,outputModalities}]}],
  settings: {theme:'light'|'dark'|'system',thinkingLevel:'HIGH',defaultModelId:'',soul:'',sendWithEnter:true,...},
  collections: {skills:[],mcp:[],memory:[],schedules:[],workflows:[],agents:[],groups:[]},
  usage: [{id,sessionId,modelId,inputTokens,outputTokens,createdAt}],
  events: [{id,type,message,createdAt}],
  approvals: []
}
```
A new workspace has no providers/sessions; one default personal project may be created. `modelId` may be the unique composite `providerId:modelId` (split on the first colon), a raw ID if unambiguous, or `group:<groupId>`. Qualified identities are resolved before filtering availability; a disabled or non-text exact target never becomes another provider's coincidentally matching raw ID. The `group:` prefix is reserved. Agent/session connection statuses are derived from actual runs.

### Executable model groups

Groups contain ordered `memberModelIds` (maximum 64 unique strings), `strategy` (`fallback`, `loadBalance`, `cheapestFirst`), `fallbackStrategy` (`default`, `always`), `enabled`, optional integer `memberCosts` and `defaultThinkingLevel`. A legacy group without a member array uses `defaultModelId` as its single member; an explicit empty array stays empty. Unknown fields, nested groups, invalid costs or thinking values are rejected; old secret fields are never returned. Explicit text-subagent roles also resolve these group targets.

Android and Desktop call the same pure `GroupRouting` ordering library; health, credential rotation, network and persistence remain platform adapters. Desktop filters unavailable members, advances a round-robin anchor only after admission, and resets that process-local anchor on restart. HTTP/network/upstream errors and empty responses can fall back; `always` additionally includes protocol errors. Cancellation, local event/text limits and any already-published text prohibit switching. A fallback may disclose the submitted conversation and attachments to multiple configured providers; the UI warns explicitly. Thinking precedence is request override, then group default, then global.

The session retains its requested target. Assistant messages record `requestedModelId`, optional `groupId`, actual `modelId`, and `attempts:[{modelId,status,error?,httpStatus?}]`. Usage is recorded per attempt with the same requested/group attribution. No success is claimed on a truncated stream without a completion marker. Stop finalization and visible content use the same store lifecycle lock; stale streaming runs become interrupted on restart.

### Controlled read-only chat tools

`capabilities.agentToolMode` also accepts the explicitly approved host scopes documented below; `read_only` sends remain read-only. Ordinary sends omit `toolMode` (or explicitly use `off`). A normal chat may opt in for one send with `toolMode:"read_only"`; text children reject any toolMode. Admission binds the selected project's real directory identity using secure descriptor-relative access. Each complete, allowlisted native `file_list({path})` or `file_read({path})` receives a distinct message.toolInvocations record containing id/runId/callId/name/arguments/directory/projectId/status/timestamps and eventual result/error. The card is plain escaped data, never HTML or an authorization prompt supplied by a model. Renderer opt-in is in-memory and draft-scoped; every approval requires separate explicit human confirmation.

`POST /api/sessions/{sessionId}/tool-approvals/{approvalId}/decision` accepts exactly `{decision:"approve"|"deny",runId}`. It cannot replace arguments, directory or identity. Wrong/expired/replayed/stopped/restarted decisions fail; no session-wide grants exist. Human waiting pauses execution budget but expires after 300 seconds. A run permits at most four tool response rounds/eight calls. Validate an entire batch before creating any approval. Observed native tool data (even a malformed first fragment) prohibits transparent provider fallback. Preserve result/call pairing in native protocol continuations; a later ordinary send may replay complete historical data but cannot execute a new tool without new opt-in and approval.

SecureDirectoryStream and fileKey are mandatory; otherwise fail closed. Resolve each component with NOFOLLOW_LINKS, reject traversal/links/binary/invalid UTF-8, limit reads to 64 KiB and listings to 200 entries/64 KiB. Stop and actual access share Store lifecycle ordering: after stop returns no new read starts, but already completed reads/network disclosures cannot be revoked. This is not an OS sandbox against hardlinks, same-user processes or the kernel. Anthropic tool mode/tool history disables thinking rather than retaining, reconstructing or silently omitting required private blocks; unexpected thinking blocks in these streams fail closed. Ordinary no-tool-history chats retain their settings. Gemini signatures are opaque protocol metadata, not exposed reasoning.

Backups preserve readable validated tool history only, with no executable grants, pending queue, run bindings or automatic resend. Active approvals recover as interrupted/cancelled history. See [CONTROLLED-TOOLS.md](CONTROLLED-TOOLS.md) for exact execution and acceptance scope.

### Explicitly approved host write and command tools

`capabilities.approvedHostTools=true`, `hostToolMode=explicit-scopes-per-call-approval`, `hostToolsRequireSecureDirectory=true` and `hostCommandSandbox=false` advertise this separate executor. The existing `agentToolMode=read-only-per-call-approval` remains the file-read capability label. Ordinary/read_only sends reject any `writeTools` or `commandTools` field. Only `toolMode:"approved"` with explicitly selected booleans may bind these scopes, and at least one must be true. `workspaceTools:false` may select write-only or command-only; definitions contain only selected tools. Text children reject every tool-mode/scope field. Renderer host scopes default off and require a second project/directory/scope confirmation before sending; each complete call then requires its own full, unredacted parameter review and host confirmation.

`file_write({path,content,expectedSha256})` accepts project-relative UTF-8 text up to 32 KiB. Empty hash means CREATE_NEW only; a lowercase SHA-256 is required to replace matching readable content. Secure descriptor-relative traversal rejects links and unavailable identities. Stage replacements in a private same-directory file, recheck hash, and move the directory entry rather than modifying hardlinked original bytes. This is an optimistic content precondition, not a same-user OS compare-and-swap or rollback transaction.

`shell_execute({command,timeoutSeconds})` runs the exact current-user host shell command, at most 16 KiB UTF-8 and 1–120 integer seconds. **Project cwd is not a sandbox**: approved commands may access the network, secrets and files outside the project. Rebuild a narrow environment, close stdin, concurrently bound each output stream to 64 KiB, and include pipe draining in the deadline. Registration/process creation shares Store lifecycle ordering with Stop; execution/output waiting does not hold Store. Cancellation is best effort, cannot revoke side effects, and cannot guarantee detached descendants are killed. No new process may start after Stop returns.

Canonical host argument batches and explicitly opted-in collectors allow at most 256 KiB of encoded arguments to accommodate JSON escaping; ordinary/read-only batches and collectors retain 64 KiB. Raw host policy limits remain unchanged. History/backup supports paired host calls and opaque result data without restoring scopes, pending decisions or run/directory bindings. The shared `HostToolPolicy` is a single source; this does not migrate Android's existing executor or imply feature parity. See [HOST-TOOLS.md](HOST-TOOLS.md).

### Approved MCP resource calls

`capabilities.mcpResources=true`, `mcpRemoteTools=false`, and `mcpResourceMode=unauthenticated-streamable-http-per-call-approval` advertise only the resource adapter. `POST /api/mcp/resources/preview` accepts exactly `{serverIds:[id,...]}` (1–4 distinct IDs), performs no network I/O, and returns `{servers:[{id,name,url,revision}]}`. Configurations must be explicitly enabled unauthenticated `streamable-http`, with no process command/arguments, custom headers, credentials or unknown execution options; HTTP requires a literal loopback host, otherwise HTTPS. No redirects, proxy inheritance, query/userinfo/fragment or URI-following.

An explicitly confirmed `toolMode:"read_only"` send may add `workspaceTools:false` and `mcpRefs:[{id,revision}]`; omitted workspaceTools retains the old file-only default. At least one scope is required. Child requests and tools-off requests reject all selection fields. Admission freezes the configured endpoint/revision; the advertised schema contains only selected server IDs. `mcp_resources_list({serverId})` and `mcp_resource_read({serverId,uri})` each enter the existing once-only approval flow with full endpoint/serverId/serverName and immutable arguments. A complete batch is validated before the first approval. `readOnlyHint` never authorizes arbitrary remote tools/call.

Only after approval does each call initialize a fresh local MCP session, notify initialized, and submit resources/list or resources/read. Accept negotiated versions 2025-03-26/2025-06-18, require resource capability and serverInfo. Entire call deadline is 15 seconds; wire request and each response <=256 KiB; list first page <=100 resources; aggregate read text <=64 KiB UTF-8. Strict bounded JSON/SSE rejects malformed/duplicate keys, binary/control text and server requests; complete matching SSE response cancels subscription without waiting for stream EOF. Data after completion/cancellation is not processed. No stdio, legacy SSE discovery, OAuth, arbitrary tools, subscriptions, automatic reconnect, pagination or cleanup DELETE is implemented.

Every HTTP submission is checked and registered under Store lifecycle ordering, network waiting stays outside that lock. Stop cancels the active future/network/subscriber and prevents later submissions, but cannot undo requests already sent or guarantee the remote server has no side effects. Recheck the frozen configuration at approval and every submission; stale/deleted/disabled configurations return 409. Restore preserves paired historical data without rewriting opaque resource arguments/results, strips runtime endpoint/runId/directory, regenerates approval IDs, interrupts active history, and disables imported MCP configurations. It never restores refs, connections or approval authority. See [MCP-RESOURCES.md](MCP-RESOURCES.md).

### Explicit text subagents

`capabilities.textSubagents` is true; `capabilities.agentTools` advertises the separate read-only-per-call-approval chat executor, not child permissions. Roles store only name, description, target, system prompt, enabled, maxMinutes (1–120), and optional thinkingLevel. No arbitrary tool capability is accepted. Start tasks explicitly with `POST /api/sessions/{parentId}/subagent-runs` `{agentId,task,requestId,modelId?,thinkingLevel?,timeoutSeconds?}`. The task is nonblank and at most 262144 characters; requestId matches `[A-Za-z0-9._-]{1,128}`. The same parent/requestId/options returns the same run; conflicting options and a fifth active task return 409 without ghost sessions. There is no implicit queue or nested delegation.

Model precedence is request, role, parent, default. Thinking precedence is request, role, group, global. A child sends only the frozen role prompt and explicit task: no parent history, attachments, global Soul, or tools. It uses the shared monotonic budget clock and role ceiling (requested seconds 1–7200, default 300). Stop and timed_out are distinct run outcomes; preserve streamed text and usage, never fall back after visible text. Children are read-only and not independently deleted; parents with child history cannot be deleted. GET `/api/subagent-runs` and `/api/subagent-runs/{id}` expose sanitized live runs including remainingMillis, but not requestId/requestHash; POST `/api/subagent-runs/{id}/stop` stops only that child. `/api/state` includes agentRuns. Import remaps the complete parent/child/run graph atomically; imported or restarted running tasks become interrupted history, never automatically resubmitted. No autonomous tool loop or automatic parent wake-up is implemented.

Ordinary provider create/patch/delete and imports all bind endpoint, authentication protocol and credential in one `Store.transaction`; the import owns its outer transaction, so provider helpers must not nest it. A failed journal installation rolls back memory and leaves both files unchanged. A successful atomic journal commit is acknowledged even if later mirror writes fail: the private pending journal is authoritative and restart restores its complete version. Never log or export it. Before using a candidate, the network adapter checks its endpoint/type against the current provider under the same store lock used to read its key. A changed/deleted/disabled provider or removed credential aborts rather than using a new endpoint's credential for an old plan.

- `POST /api/projects` `{name,directory?}` -> project
- `PATCH /api/projects/{id}` `{name?,directory?}` -> project
- `DELETE /api/projects/{id}` (remove record only; never delete user files)
- `POST /api/sessions` `{title?,projectId?,modelId?}` -> full session
- `GET /api/sessions/{id}` -> full session
- `PATCH /api/sessions/{id}` `{title?,modelId?,projectId?}` -> session
- `DELETE /api/sessions/{id}` -> `{ok:true}`
- `POST /api/context/preview` `{contextRefs:[{kind:'skills'|'memory',id}]}` -> `{text,bytes,contextRefs:[{kind,id,revision}],items:[{kind,id,name,content,revision}]}`. Explicit selection only; no enabled record is automatically loaded. The read-only preview validates 1–8 selected records (an explicit empty array returns empty text), strict strings/flags, title <=512 UTF-8 bytes, body <=32 KiB each, and complete JSON-quoted rendered text <=128 KiB. A missing enabled flag remains enabled for legacy compatibility; malformed flags fail. Only kind/id/name/content is quoted, never arbitrary record metadata or provider secrets.
- `POST /api/sessions/{id}/messages` `{content,modelId?,thinkingLevel?,attachments?:[{name,content}],contextRefs?:[{kind,id,revision}]}` -> `{runId}`. Context requires a 64-hex content-revision fingerprint returned by preview; changed/removed/disabled records fail before message persistence and should be selected, previewed and confirmed again. The fingerprint detects edits, not a security authorization token or proof that a human read a preview. Freeze the exact reviewed text as ordinary user content after attachments; the visible persisted message, all three provider protocols, and all model-group attempts use the same immutable bytes. No Soul injection, automatic recall, filesystem access or tool authority is granted. The quoted text becomes conversation history and backup content and can be resent on subsequent rounds; disabling/deleting the source cannot retract prior history. Child tasks reject references and never inherit them. Validate model/key/ongoing run BEFORE persisting the user message. Start asynchronous streaming upstream; update session assistant content incrementally in memory. Persist final state. Renderer polls this session while `running` is true. Support OpenAI Chat Completions SSE, Anthropic Messages SSE, Gemini streaming; no fake responses. Surface errors and support stop.
- `POST /api/sessions/{id}/stop` -> `{ok:true}`
- `POST /api/providers` `{name,type,baseUrl,apiKey?,enabled?,models?}` -> sanitized provider. Types: `anthropic`, `openAI`, `gemini`, `openRouter`, `xAI`, `compatible`.
- `PATCH /api/providers/{id}` same fields, absent key or blank key preserves existing key; explicit `clearKey:true` removes key
- `DELETE /api/providers/{id}` -> `{ok:true}`
- `POST /api/providers/{id}/test` -> `{ok:true,latencyMs,models:[{id,name,...}]}`. Use GET models API, not billable inference. Fail honestly for auth/network/error; do not claim success on any body.
- `PATCH /api/settings` merges allowed settings and persists -> settings
- `GET /api/collections/{name}` -> array
- `POST /api/collections/{name}` item JSON -> item with UUID id and createdAt
- `PATCH /api/collections/{name}/{id}` patch -> item
- `DELETE /api/collections/{name}/{id}` -> `{ok:true}`
- `GET /api/files?projectId=...&path=...` -> `{files:[{name,path,directory,size}],directory}` (relative path default empty)
- `GET /api/file?projectId=...&path=...` -> `{name,path,content,size,mime}` (text max 1 MiB; binary error, safe HTML preview sandboxed)
- `POST /api/file` `{projectId,path,content}` -> `{ok:true}` (explicit UI action only)
- `POST /api/terminal` `{projectId,command}` -> `{stdout,stderr,exitCode,durationMs}`; explicit UI action only, 30 sec timeout, truncate output, strip inherited app credentials from env. Not a PTY, label as command console.
- `GET /api/export` -> versioned desktop workspace export without credential metadata or external directory bindings. Author-written content, prompts and message strings (even if they resemble paths) are preserved. Users must still review conversation text before sharing a backup; an intentionally pasted secret in free text is not magically recognized. Exports above 30 MiB fail explicitly, rather than creating a backup the importer cannot restore. UI uses native save.
- `POST /api/import` `{data:...}` -> `{ok:true,warnings?:[{code,groupId,costPolicy,message}]}`. Atomically merge validated desktop export / Android ProviderConfig JSON (`instances`, `entries`/`modelEntries`, `groups`/`modelGroups`) / `{format:'rikka-providers',providers:[...]}` into records. Settings, usage and events restore, identities and their known references are remapped, and historical approvals are invalidated (never authorize execution by importing). Unique raw model IDs are resolved against the source providers before merging, not the destination; ambiguous source references fail atomically. Equivalent group aliases collapse in source member order, retaining the first member's effective cost (including no cost). This is reported as `group-aliases-collapsed` / `costPolicy:first-member`, and the settings UI explicitly shows the warning. Invalid literal duplicates and unknown group fields still fail validation before normalization. Credentials only import when explicitly present. Validation failure leaves both memory and disk unchanged; a private atomic commit journal recovers a completed import across process crashes. Never erase existing records implicitly. Directory bindings must be explicitly selected again. OAuth, Azure and Responses-only mobile adapters and Android duplicate provider/model entries are rejected rather than silently altered.

Android and Desktop both call `PromptContext.append` from `:shared-core` for ordered fragments and the authoritative memory gate; Android retains its original assembler API, fragment order, null/empty behavior and runtime suffix. Desktop uses explicit ordinary-user text quoting rather than invoking Android's tool/runtime preamble. Selection and confirmation are scoped to each in-memory session/new-project draft, start empty, survive send errors, and are cleared only for the unchanged sent draft. Async navigation must not retarget sends, erase other drafts, or rerender settings with unsaved secrets. Imported/enabled entries do not grant selection or background execution.

## Layout / assets

Renderer base is copied from `desktop-design/{app.html,styles.css,app.js}`. Keep selectors and exact CSS geometry as visual baseline. Split pure reference templates from real renderer controllers. Correct ONLY the brand icon in reference snapshots: use `assets/launcher-p2/manifest.json -> active_assets.full` (B1), same image for light/dark. Render canonical 1600x1000 (DPR 2) screenshots and pixel diff against supplied references with only known icon rectangles / fixture label changes masked. No external font/CDN requests. Production text outside font subset should fall back to full local fonts bundled with licenses.
