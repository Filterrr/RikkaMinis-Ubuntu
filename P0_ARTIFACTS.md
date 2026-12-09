# P0 成果底座 — 实现说明（feat/artifacts-p0-foundation）

> 基线 `main @ 48b5e29`。本批**只做底座**：DB v17、成果/版本/变更集四张表、
> 内容寻址 blob、路径策略、扫描 diff、单文件回滚决策、编辑草稿策略。
> 不接 UI，不做项目空间，不改工作流，不碰备份格式。

## 1. 交付物

### 新包 `artifacts/`（纯 JVM 优先）

| 文件 | 作用 | 是否 Android 依赖 |
|---|---|---|
| `ArtifactSchema.kt` | 四张表的 DDL **单一来源**，迁移与测试共用 | 无 |
| `ArtifactModels.kt` | 四个持久化枚举 + 版本链规划 | 无 |
| `ArtifactPathPolicy.kt` | 相对路径归一化 + 逐段符号链接检查 + 根内校验 | 无 |
| `ArtifactBlobStore.kt` | `blobs/<sha前2>/<sha>`，先写临时文件再原子改名 | 无 |
| `ArtifactTreeScan.kt` | 受管树清单 + SHA-256 diff，超预算标 PARTIAL | 无 |
| `VersionDiff.kt` | 文本行级 LCS diff + BOM/CRLF 还原 | 无 |
| `SelectiveRollback.kt` | 回滚决策纯函数（7 种拒绝理由） | 无 |
| `EditDraftPolicy.kt` | 草稿 base 哈希 + 选区替换 | 无 |
| `ArtifactMime.kt` | MIME 推断 + 展示名 | 无 |
| `ArtifactRecorder.kt` | 工具写成功后异步登记（Android Context） | `android.*` / Room |
| `ArtifactRepository.kt` | 三个来源统一写入口（Room） | Room |

### 数据层

- `data/db/ArtifactEntities.kt` 四张 Room 实体；
- `data/db/ArtifactDao.kt` 追加语义的 DAO（版本 insert 用 ABORT，绝不 REPLACE）；
- `AppDatabase` v16→v17，`MIGRATION_16_17` 直接从 `ArtifactSchema.statements` 执行。

### 接线（只加一行，不改主流程）

- `FileWriteTool` / `FileEditTool` / `ApplyPatchTool`：**commit 成功之后**调
  `ArtifactRecorder.recordToolWrite(...)`。dry-run 不登记。
- `ChatRepository.deleteSession`：按会话清理成果元数据（blob 不回收——内容寻址共享）。
- `MinisApp`：装配 `artifactDao`。

## 2. 为什么不假报

| 级别 | 来源 | 状态 | 何时可信 |
|---|---|---|---|
| A | 工具写成功 | `VERIFIED` | 有本次真实的 before/after 字节 |
| B | 子代理登记 | `UNVERIFIED` | 只确认路径存在+内容哈希 |
| C | 运行前后扫描 | `VERIFIED`/`PARTIAL` | blob 落盘才可信；预算不够明确标 PARTIAL |

硬规则：
- 版本 `(artifact_id, seq)` 唯一，重复 seq 抛异常，不覆盖历史；
- 超 256MB 不存 blob，版本标 `EXPIRED`，UI 不许显示"可回滚"；
- 扫描被预算截断 → `PARTIAL`，**不得**当成"没有其它变化"；
- 回滚前必须给当前文件哈希（`ABSENT` 哨兵显式区分"不存在"），无哈希一律拒绝；
- 编辑保存必须给 base 哈希，不匹配即 `StaleBase`，草稿保留。

## 3. 测试

新增 9 个测试类 61 项：

```text
ArtifactPathPolicyTest   10  穿越/链接/越界/超长/二进制判定
ArtifactBlobStoreTest     7  去重/超限/扇出/版本链规划
ArtifactTreeScanTest      8  同长同秒修改/增删/PARTIAL/链接
VersionDiffTest           8  行 diff/二进制/BOM+CRLF/超预算
SelectiveRollbackTest     9  七种拒绝理由 + verifyCurrent
EditCanvasDraftTest       5  stale base/编码/选区
ArtifactMigrationTest     4  真 SQLite：旧行保留/唯一约束
ArtifactMimeTest          4  MIME/枚举降级（未知值不抛）
ArtifactWiringTest        6  源码顺序守卫（commit 之后登记 / dry-run 排除）
```

全部进 `scripts/resolve_test_classes.py` 的 `EXTRA_TEST_NAMES`，否则本地不编译不执行。
`scripts/run_subagent_tests.sh` 的 PROD 清单补 9 个纯逻辑文件，classpath 补
`sqlite-jdbc` + `slf4j-api`（缺了迁移测试会假装"测试写错"）。

## 4. 明确没做

- 项目空间表/P2（`project_id` 列已留，全写 NULL）；
- 成果中心 UI、diff 界面、编辑画布 UI（P1/P4）；
- 子代理 artifacts 登记改走 `artifact_versions`（P1 接 B 级来源）；
- 备份 v2（新表不进 `minisbak/1`，按拍板结论保持不动）；
- blob 垃圾回收（孤儿 blob 清理是独立任务，P1 有 UI 后可加）。

## 5. 已知边界

1. **shell / 终端 / 后台 job 的写入不产生 A 级记录**。只有运行前后扫描（C 级）
   才能捕获，且受预算限制。UI 必须明确显示来源。
2. `FileTransactions` 的锁只协调同进程文件工具，不覆盖 shell；回滚执行前的
   `sessionBusy` 检查依赖 P1 的会话写入闸门，P0 只提供决策位。
3. `ArtifactRecorder` 登记是 `Dispatchers.IO` 异步的。工具返回时 DB 行可能还没
   落库；P1 的列表用 DAO Flow 刷新，不能假设"写完立刻可见"。
4. 扫描排除 `.git/node_modules/build/...`，**不**进版本历史；这是**故意**的，
   否则一次 `npm install` 就能把成果库打出几万个无意义条目。

---

## 6. P1 追加（同分支，commit bd36b4e 起）

P0 上线后产物验证发现：扫描/diff/回滚/编辑四层**没有调用点**，R8 把代码
连字符串一起裁了 —— CI 24 步全绿，APK 里查不到。P1 把真实入口做出来。

**入口**：聊天「...」菜单 →「成果」，与 Agent traces 并列。

**页面**：
- `ui/artifacts/ArtifactsScreen.kt` — 成果列表（只读 DB）+ 显式扫描按钮 +
  PARTIAL 横幅。扫描被截断时明确写「这份清单不是全部」。
- `ui/artifacts/ArtifactVersionsScreen.kt` — 版本链 + 与 head 的行级 diff +
  单文件回滚（二次确认）。二进制只比大小/哈希，BOM/CRLF 由渲染层还原。
- `ui/artifacts/ArtifactsViewModel.kt` — 两个 VM：列表/扫描、版本/diff/回滚。

**回滚规则**（`SelectiveRollback`，纯逻辑）：内容不可用、会话在写、路径不
安全、缺前置哈希 全部拒绝；执行前**再核一次**当前哈希。回滚登记成新版本，
历史不覆盖。

**已知边界**：删除只能从「库里登记过但现在文件没了」推出来；从未登记过的
文件被删不会被发现 —— `completeness` 字段就是为这种诚实结论留的。

**P1 期间踩的坑（都是真红过的）**：
1. `ChatRepository` 漏 `ArtifactDao` import → CI `Unresolved reference`。
2. `Icons.Outlined.Inventory2` 图标类存在但没 import → 两处 compile error。
3. 新增菜单项撞上 `SessionSearchMenuEntryTest` 里钉死「末尾三键」的断言。
   那条断言的真实意图是「旧顺序不丢新条目」，不是「某键永远最后」。改成
   断言"一条不丢 + footer 仍在最后 + 追加项相邻"，并给新项补同等契约测试。
4. 测试里直接读 `ChatActionCatalog.ALL` 会初始化 Compose ImageVector，
   纯 JVM 抛 `ClassNotFoundException: ui.unit.Dp`。改源码 grep 断言。

**验证**：本地菜单测试 6/6 真跑绿；scan 6/6；全量本地单测 1388 绿（P0 阶段）；
CI run 48222129339 success（27 步）。APK 68,776,166 B，
SHA256 `cebbd6ce…7033`，证书 `12242bd0…fbb`（同证书可覆盖安装）。
产物验证：dex 内 `skipped symbolic link` / `file budget` /
`version chain moved` / `index_artifact_changes_change_set_id` 全 FOUND；
`resources.arsc` 内 `artifacts_title` / `artifacts_scan_partial` /
`artifacts_rollback_body` / `artifacts_state_verified` / `chat_menu_artifacts`
与中文「成果」「扫描被预算截断」全 FOUND。
