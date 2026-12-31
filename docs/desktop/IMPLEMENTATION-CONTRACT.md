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

All JSON dates are Unix epoch milliseconds. Errors: non-2xx `{"error":"human readable, sanitized"}`. JSON responses, ordinary request bodies are limited to 4 MiB; the explicit `/api/import` route accepts up to 64 MiB and portable exports are capped at 30 MiB (under the host's 32 MiB response/save limit). Secrets never appear in responses. A provider key is supplied only when user explicitly saves it. File and terminal paths must resolve inside the selected project directory, checking symlinks. Service data dir `RIKKA_DESKTOP_DATA` (otherwise platform user data directory). Service must not touch mobile data.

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
A new workspace has no providers/sessions; one default personal project may be created. `modelId` may be the unique composite `providerId:modelId` (split on the first colon), or raw ID if unambiguous. Agent/session connection statuses are derived from actual runs.

- `POST /api/projects` `{name,directory?}` -> project
- `PATCH /api/projects/{id}` `{name?,directory?}` -> project
- `DELETE /api/projects/{id}` (remove record only; never delete user files)
- `POST /api/sessions` `{title?,projectId?,modelId?}` -> full session
- `GET /api/sessions/{id}` -> full session
- `PATCH /api/sessions/{id}` `{title?,modelId?,projectId?}` -> session
- `DELETE /api/sessions/{id}` -> `{ok:true}`
- `POST /api/sessions/{id}/messages` `{content,modelId?,thinkingLevel?,attachments?:[{name,content}]}` -> `{runId}`. Validate model/key/ongoing run BEFORE persisting the user message. Start asynchronous streaming upstream; update session assistant content incrementally in memory. Persist final state. Renderer polls this session while `running` is true. Support OpenAI Chat Completions SSE, Anthropic Messages SSE, Gemini streaming; no fake responses. Surface errors and support stop.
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
- `POST /api/import` `{data:...}` -> `{ok:true}`. Atomically merge validated desktop export / Android ProviderConfig JSON (`instances`, `entries`/`modelEntries`, `groups`/`modelGroups`) / `{format:'rikka-providers',providers:[...]}` into records. Settings, usage and events restore, identities and their known references are remapped, and historical approvals are invalidated (never authorize execution by importing). Credentials only import when explicitly present. Validation failure leaves both memory and disk unchanged; a private atomic commit journal recovers a completed import across process crashes. Never erase existing records implicitly. Directory bindings must be explicitly selected again. OAuth, Azure and Responses-only mobile adapters are rejected rather than silently altered.

## Layout / assets

Renderer base is copied from `desktop-design/{app.html,styles.css,app.js}`. Keep selectors and exact CSS geometry as visual baseline. Split pure reference templates from real renderer controllers. Correct ONLY the brand icon in reference snapshots: use `assets/launcher-p2/manifest.json -> active_assets.full` (B1), same image for light/dark. Render canonical 1600x1000 (DPR 2) screenshots and pixel diff against supplied references with only known icon rectangles / fixture label changes masked. No external font/CDN requests. Production text outside font subset should fall back to full local fonts bundled with licenses.
