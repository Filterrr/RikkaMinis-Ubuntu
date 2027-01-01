# Shared Kotlin core

`src/android` 和 `src/desktop` 都把 `:shared-core` 映射到这个目录，并通过 `implementation(project(":shared-core"))` 引用。包名保持不变，Android 侧没有第二份 `LLMModel.kt` 或 `ThinkingLevel.kt`。

## 允许的内容

- `com.openminis.app.data.model.LLMModel`：现有模型定义、目录、上下文与模态判断。
- `ThinkingLevel` 及 serializer：保持移动端原 wire 值和未知值回退语义。
- `com.openminis.core.design.PorcelainTokens`：品牌 ARGB；Android Compose 只做平台映射，Desktop CSS 由脚本生成。Desktop 特有语义色是同文件中显式别名，不偷偷覆盖移动端色值。
- `GroupRouting`：Android `GroupRouter` 与 Desktop `GroupTargets` 共用的纯组选取和回退排序，覆盖顺序回退、轮询、低成本优先。健康状态、凭证选择、HTTP 与持久化仍由平台适配层负责；共用排序不表示两个平台执行器功能已等价。
- `com.openminis.app.tools.SubagentBudgetClock` / `SubagentRoleLimits`：Android 原执行预算/角色上限原位迁入共享库，双端实际执行路径均调用同一实现；使用单调时钟，网络、工具及生命周期仍留在平台适配层。
- `ProviderProtocol`、`SseDecoder`：没有网络客户端或 Android 依赖的桌面协议编解码。Android 目前仍用既有 provider 层，不能把“已放 shared”说成所有移动 provider 已完成迁移。
- `WorkspaceToolPolicy`、`ToolProtocol`：只读工具定义、严格参数白名单、审批状态转换和三协议增量结构化调用编解码。平台持有审批队列、HTTP、目录句柄及存储；Android 仍保留原工具执行策略，不声称已迁到桌面审批模式。Anthropic 的工具启用/工具历史回传统一关闭 thinking，避免采集、重建或遗漏必需私有块；普通无工具历史聊天不变，Gemini 仅回传不透明签名。

## 约束

不导入 Android / Compose / Electron、不拥有磁盘数据库、不在库内发 HTTP 请求。Java 网络、存储、进程等平台实现留在 `desktop/service` 或 Android 对应适配层。两个 Gradle root 锁定相同 Kotlin / serialization / wrapper 版本。

```sh
cd src/desktop
bash ./gradlew :shared-core:test
# 或从 Android root 运行同一个任务
cd ../android
./gradlew :shared-core:test
```

改颜色后在仓库根目录：

```sh
python3 scripts/generate_desktop_tokens.py
python3 scripts/generate_desktop_tokens.py --check
python3 scripts/check_shared_core.py
```

CI 的两端构建都验证该库。独立 `kotlinc` 回归入口（P1、子代理、回合意图、无 token 回归）也必须直接列入共享模型源码，不能依赖 Gradle 接线替它补输入，更不能复制模型回 Android。`check_shared_core.py` 检查这四个入口，且在下载工具链之前执行 `p1-regression/run.py --check-sources`；`test_shared_regression_inputs.py` 覆盖旧路径、文件缺失和离线检查无输出目录等反例。

纯排序和 Android 健康 / 凭证适配器可在仓库根目录离线回归（JDK 17、已缓存项目 Gradle wrapper 或指定 `GRADLE_HOME`）：

```sh
python3 scripts/test_shared_group_routing.py
python3 scripts/test_shared_execution.py
```

此入口编译真实共享排序、Android `GroupRouter` 及对应测试；仅模型元数据用最小 fixture，不编译完整 Android ViewModel / APK。Desktop 服务路由、导入、取消与归因由 `:service:test` 的本地 HTTP mock 覆盖；原生窗口单独验收。

向 shared 下沉更多执行器之前，先拆平台接口，再迁移现有行为和回归测试，别复制两套继续各改各的。
