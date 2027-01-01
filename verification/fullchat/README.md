# V37 full-chat offline verification

这是**完整聊天路径**验收：编译所有生产 `main` Kotlin（包括完整 `ChatScreen`、`ChatViewModel`、`ProjectSubmitViewModel`），由实际 composer → 实际 `ChatViewModelStore` owner → 生产 submit adapter/`ProjectActions` → 真实 `AppDatabase`/`ProjectDao` + lesson/reply Room stores。不是完整应用启动、系统服务、sandbox/native、provider 网络或真实模型验收。没有 HostPort、替代 ViewModel、fake provider 或复制生产源码。

## 集成条件

基线 `a146a7a6`，已整合到 `feat/v37-composer-integrity`。真实 `BasicTextField` 的 `chat-composer` tag、发送 Box 的 `chat-send` tag，以及同步 text/revision 的 IME 修复位于同一提交。完整 owner 的 process safe-mode listener 也在释放时退订，取消旧输入副作用。验收宿主本身不复制或替换生产 ChatScreen/owner。

显式 `-PfullChatVerification=true` 才生成 verification 变体，并禁用 debug/release。未设置时维持原日用变体。verification 独立 applicationId `com.rikkaminis.verification.fullchat`，忽略 app-id 和签名覆盖，targetSdk35 / x86_64，保留官方 Compose x86_64 库；main 的 arm64 jniLibs 不进入包。所有真实 main Java/Kotlin、Room KSP、依赖仍正常编译，没有裁剪源码绕过 full-chat 编译。

清单不运行 `MinisApp.onCreate`。基础清单使用平台 `android.app.Application`；高优先级清单删除所有权限、provider、service、receiver 和自动初始化 metadata。仅保留不可导出的测试 Activity；androidTest 清单也剥离权限。**打包后必须先运行 APK 门禁检查最终 merged manifest 与 ABI；门禁失败不准安装。**

## 父级远端 CI 命令

在干净 synthetic CI 依赖准备环境执行（保留项目原有真实 `rclone.aar` 构建流程，不造类/假 AAR）：

```sh
cd src/android
./gradlew --no-daemon -PfullChatVerification=true \
  :app:assembleVerification :app:assembleVerificationAndroidTest
cd ../..
python3 verification/fullchat/check_apks.py \
  --apkanalyzer "$ANDROID_SDK_ROOT/cmdline-tools/latest/bin/apkanalyzer" \
  --target src/android/app/build/outputs/apk/verification/app-verification.apk \
  --test src/android/app/build/outputs/apk/androidTest/verification/app-verification-androidTest.apk \
  --out verification/fullchat/reports/apk-check
```

只允许父级远端 CI 的**一次性 API35 AOSP x86_64 emulator**，no snapshot/no account/no imported data，进 emulator 前断网；不连接本机手机，不装日用 APK。APK 门禁通过后由父级既有 emulator CI 执行：

```sh
# 仓库根目录，前置冻结/编译/验签步骤全部成功后；仅专用 CI 环境可运行。
python3 verification/fullchat/run.py run --serial emulator-5554
```

`.github/workflows/verify-fullchat-android.yml` 按顺序执行：固定官方 graphics 缓存及 16 项宿主守卫 → `source_inputs.py before` 冻结完整真实生产输入 → 固定 gomobile 真实构建 rclone → Gradle verification/test 编译 → `source_inputs.py after` → `run.py preflight` 验最终清单、固定官方 graphics 与两包 v2 签名 → 一次性模拟器上的 `run.py run --serial emulator-5554`。运行器只接受 GitHub 该实验分支；显式拒绝物理设备、已有包身份、源变更、部分/跳过/重复方法。每项截图和 owner 见证均绑定本轮 UUID + nonce。归档保留成功及失败原始证据。

命令是复现契约，不是成功声明；通过与否由对应运行归档给出。

## 最小测试集与证据

1. 真实 editable semantic `performTextReplacement` 更新真实 owner text/revision；不写消息或学习。
2. 同一个 UI turn 真实 `SemanticsActions.SetText` burst → 短编辑/clear；立刻 owner 正确，真实墙钟 >150ms 后无旧 effects 覆盖。
3. 审批打开，选择合成 memory record；实际 editor SetText 导致失效，旧真实 OnClick 不得保存。
4. `/learn alias` 从 composer 保存选中 record，经 production stores 写 Room；独立新 Room handle 重开核对 approval/binding；独立 `AppDatabase` handle 核对 project/session。
5. 本地偏好提议经 composer 审批保存到 production reply Room，独立 Room handle 重开。
6. pause/resume 不重放打开/保存操作，无重复事件。
7. 普通发送进入真实 sendMessage，在真实无 provider gate 截断，恢复草稿、错误为 `No provider configured`，等待该错误且 busy/streaming 已回到 false 的终态，不得新增消息；发送前允许短暂占用 streaming 槽，没有建立 provider 流或模型回包。

收集编译任务结果、APK gate JSON、JUnit XML（全部测试数和失败数）、emulator API/ABI 与一次性隔离声明。单有 source scan、APK 构建或未执行测试不能称为 full-chat 运行验收通过。独立 handle 重开不是进程杀死/冷启动证据；没有宣称后者。

## 现阶段未证

本地缺 Android SDK、真实 rclone.aar，且不可靠/不允许运行设备完整构建。Kotlin/Gradle 完整编译、AGP manifest merger、官方 Compose x86_64 打包、运行时 UI 和全部 instrumentation 结果必须由父级远端 CI 提供。父级生产 tags/IME 补丁未集成时上述测试不会通过。不要把门禁脚本自测等同于 Android 编译或运行通过。
