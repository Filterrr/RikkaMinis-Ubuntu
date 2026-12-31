# RikkaMinis Desktop

同一仓库、同一 `src/shared/core` Kotlin 库、同一 [build-apk.yml](../../.github/workflows/build-apk.yml) 构建入口。桌面界面采用已确认的瓷羽设计，使用 Electron 提供窗口与受控 IPC，JVM 服务处理持久化和模型请求。不是把移动端截图套进窗口。

## 开发运行

需要 Node 22.12+、JDK 17；不需要 Android SDK。

```bash
cd src/desktop
bash ./gradlew :shared-core:test :service:test :service:installDist
npm ci
npm test
npm start
```

Windows 可用 Git Bash，或将 `bash ./gradlew` 换成 `gradlew.bat`。本机没有 Java 在 PATH 时，设置 `JAVA_HOME` 并把其 `bin` 加到 PATH，或指定 `RIKKA_JAVA` 为 Java 可执行文件。服务数据默认在 Electron 用户数据目录的 `service/`，不会读写移动端数据。

```bash
npm run runtime  # 用当前原生 JDK 生成内置 Java，不下载第三方 runtime
npm run dist    # 当前平台的安装包；其他平台需对应原生宿主
```

CI 默认 `target=all` 同时构建 mobile 和 Desktop；也可选 `mobile` 或 `desktop`。Windows x64、Linux x64、macOS ARM64 原生矩阵；Desktop 只发 Actions artifacts，不覆盖 Android release。详见 [统一构建说明](../../docs/desktop/BUILD-CI.md)。桌面包未配置发布者签名或 Apple 公证，不能把产物哈希当成发布者身份证明。

## 已实现与边界

| 模块 | 当前状态 |
| --- | --- |
| 主题 / 图标 / 三栏界面 | 日夜主题；使用移动端当前 B1 帆影图标。固定参考数据场景可做像素对照 |
| 共享库 | 模型定义、ThinkingLevel、品牌令牌单一来源；desktop wire codec 为平台无关模块 |
| 服务商与模型 | 真实增删改查、写入式密钥、读取模型列表的连接测试 |
| 对话 | OpenAI-compatible / Anthropic / Gemini 流式文本，会话持久化，用户停止 |
| 文件与命令 | 显式选择项目目录；文本读取和保存；显式命令控制台（不是 PTY） |
| 备份 | 原子合并、失败回滚、提交日志恢复；保留设置、正文与用量；凭证和目录绑定不默认导出 |
| Android ProviderConfig | 支持 API-key 类型模型与分组引用映射；不静默转换 OAuth / Azure / Responses 配置 |
| 子智能体 / MCP / 技能 / 定时任务 / 工作流 | **配置保存，尚未接入执行器**，不宣称已达到移动端执行能力 |
| 记忆 / 模型分组路由 | 条目和选择配置可管理；自动召回、fallback/轮询执行器待迁移 |
| Android 专有能力 | Shizuku、无障碍、设备权限不在 Desktop 伪造提供 |

移动端和桌面端当前并非全功能等价。共库不等于两个平台共享同一个正在写入的数据目录；数据导入合并有独立校验，不能把手机私有数据库直接交给桌面并发打开。

## 质量门禁

从仓库根目录运行：

```bash
python3 scripts/check_shared_core.py
python3 scripts/generate_desktop_tokens.py --check
python3 scripts/test_unified_build_workflow.py -v
```

`npm test` 覆盖宿主边界与设置交互。JVM 测试不连接付费模型，使用本地 mock 断言协议与存储语义。`tests/acceptance.py` 使用 Playwright、Pillow、NumPy 做设计对照和本地服务联调，像素对照需要项目旁原始 `desktop-design/renders/`；原生 Electron 验收与浏览器测试分开记录，后者不能代替 IPC 或安装包运行证明。

`?fixture=reference` 是开发视觉 fixture，不写工作区、不调用模型。正常启动使用真实状态；不要用 fixture 的示例运行数据冒充真实服务能力。

接口与安全约定见 [IMPLEMENTATION-CONTRACT.md](../../docs/desktop/IMPLEMENTATION-CONTRACT.md)，打包和许可证说明见 [resources/BUILD.md](resources/BUILD.md)。
