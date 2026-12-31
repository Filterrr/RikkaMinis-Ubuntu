# Shared Kotlin core

`src/android` 和 `src/desktop` 都把 `:shared-core` 映射到这个目录，并通过 `implementation(project(":shared-core"))` 引用。包名保持不变，Android 侧没有第二份 `LLMModel.kt` 或 `ThinkingLevel.kt`。

## 允许的内容

- `com.openminis.app.data.model.LLMModel`：现有模型定义、目录、上下文与模态判断。
- `ThinkingLevel` 及 serializer：保持移动端原 wire 值和未知值回退语义。
- `com.openminis.core.design.PorcelainTokens`：品牌 ARGB；Android Compose 只做平台映射，Desktop CSS 由脚本生成。Desktop 特有语义色是同文件中显式别名，不偷偷覆盖移动端色值。
- `ProviderProtocol`、`SseDecoder`：没有网络客户端或 Android 依赖的桌面协议编解码。Android 目前仍用既有 provider 层，不能把“已放 shared”说成所有移动 provider 已完成迁移。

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

CI 的两端构建都验证该库。向 shared 下沉更多执行器之前，先拆平台接口，再迁移现有行为和回归测试，别复制两套继续各改各的。
