# 内置 curl / wget

## 行为

- APK 附带 Ubuntu 24.04 noble arm64 的 `curl`、`wget` 与原始 rootfs 缺失的 14 个依赖，16 个 deb 共 **2,508,178 字节（约 2.39 MiB）**。这不是最终 APK 增量，最终大小以构建产物为准。
- 本地 deb 来源、版本、尺寸与 SHA-256 记录在 `src/android/app/src/main/assets/deb-offline/download-tools/manifest.json`。采集时使用已通过签名校验的 Ubuntu apt 元数据校验尺寸及摘要；依赖求解以原始 `ubuntu-base.tar.gz` 的 dpkg status 为基准，不依赖开发机装了哪些包。
- **新装、rootfs 重置/重建**：在 `installIfNeededUnlocked()` 持有 aptMutex 时先完成 CA 与下载工具的本地安装，再排队用户包的联网恢复。因此运行中重置也不依赖 `PRootKernel.isBooted` 被清零。
- **旧环境升级**：boot 在现有 CA/Python 引导之后调用 `ensureDownloadTools()`。已可运行时不安装；缺少二进制或动态库时尝试从 APK 补装。
- 健康检查执行绝对路径 `/usr/bin/curl --version` 和 `/usr/bin/wget --version`，不是仅检查文件存在，也不会误把 PATH 里的同名 wrapper 当作 Ubuntu 原生工具。
- dpkg 不绕过依赖、不运行全局 `--configure -a`，拒绝降级，保留用户配置。工具和内置依赖不记作用户 apt 安装意图。
- 失败记录 `DownloadBootstrap` 日志，不设置成功标记、不删除用户 dpkg 锁，下次启动重试；终端仍可使用。已安装的新版本如果自身损坏而 APK 只有旧版本，不会为了自动修复而强行降级。

“下载工具安装不联网”不等于“整个启动流程不联网”：原有镜像探测、用户包恢复等流程保持原行为。工具可执行和 HTTPS 证书可用也分别验证，CA 仍由既有离线 CA 引导负责。

## 本地检查

```sh
python3 scripts/test_bundled_download_tools.py
python3 scripts/check_bundled_download_tools.py
python3 scripts/check_bundled_download_tools.py \
  --apk src/android/app/build/outputs/apk/release/app-release.apk
```

门禁比较精确 deb 集合、尺寸与 SHA-256，拒绝缺包、额外包、重复 manifest 条目、路径越界、错误架构、APK 重复 ZIP entry；APK 内 manifest 必须与源码逐字节一致，rootfs 哈希亦须匹配。CI 在编译前和发布产物前各执行一次。

## 原始 rootfs 真执行实测

在 **arm64** Linux 上运行（需要 root chroot 或 PRoot 的 chroot 仿真）；脚本只操作新建临时目录，绝不在宿主 `/` 安装包：

```sh
python3 scripts/smoke_bundled_download_tools.py
# 如需保留现场，目录必须尚不存在：
python3 scripts/smoke_bundled_download_tools.py --keep /tmp/minis-download-smoke
```

脚本解包仓库原始 rootfs，先断言两个工具均不存在，只通过本地 dpkg 安装 CA 与本次 deb，再验证：

1. curl / wget 版本检查成功。
2. `dpkg --audit` 无输出。
3. 人为删除 `libcurl.so.4`，二进制仍在但运行探针必须失败。
4. 相同版本 deb 重装后恢复运行。
5. 重复安装无损，`/etc/wgetrc` 中用户标记不丢失。

这是真实 Ubuntu arm64 二进制与 dpkg 实测，不是 Android 真机 instrumentation；App 启动接线还有 `BundledDownloadToolsTest` 16 项 JUnit 回归，Android 编译及整包构建由 GitHub Actions 验证。

## 刷新离线包

1. 从仓库出厂 rootfs 解出 `var/lib/dpkg/status`，给 apt 指定 `Dir::State::status`，以 `--no-install-recommends install curl wget` 求缺失依赖。
2. 只从经签名校验的 Ubuntu apt 元数据取得包 URL / 版本 / 架构 / SHA-256 / Size，下载后逐个匹配。
3. 更新 manifest 和 deb 集合；必要时同步 `BundledDownloadTools.PACKAGE_NAMES`（JUnit 校验清单一致）。
4. 运行门禁、否定测试、arm64 实测以及完整 CI，不能只看到压缩包在 APK 里就算验收。
