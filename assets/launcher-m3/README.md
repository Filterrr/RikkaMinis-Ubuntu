# M3 · 冷暖陶瓷地图（历史存档）

> 当前桌面图标已改为 **P2「逸白」**，见 `../launcher-p2/README.md`。
> 本目录仅保留先前原稿；下文 M3 复现命令是历史记录，不代表当前资源。
> `scripts/generate_m3_launcher.py` 会拒绝覆盖 P2，请用 `scripts/generate_p2_launcher.py`。

曾选定的 Minis 图标。冷蓝外弧、暖米内弧，每弧 8 种近色；外弧色块按水平位置左浅右深，内弧相反。光源在左侧，整体投影和接缝微阴影向右。颜色交界采用同一条不规则地图型共享边界，相邻色块互相咬合，不挖穿透明裂缝。

## 无损素材

- `m3_day_2048.png` / `m3_night_2048.png`：**原生渲染 2048 × 2048、8-bit RGBA 无损 PNG 母版**，不是由 1024 预览放大。
- `m3_{day,night}_foreground_2048.png`：仅双弧和投影，保留真实 alpha，无底板；不能用“去白底/去黑底阈值”替代。
- `m3_{day,night}_background_2048.png`：不含双弧的完整 RGB 方形背景，供自适应图标使用。
- `m3_day_1024.png` / `m3_night_1024.png`：便于查看的无损降采样副本，与选定的 M3 概念预览逐像素一致。
- `m3_day.svg` / `m3_night.svg`：可编辑色块、地图边界和简化阴影；**SVG 不等于 PNG 的完整高度场/法线材质效果**。完整材质以 2048 PNG 为准。
- `manifest.json`：设计参数、色卡、检查结果与母版 SHA-256。
- `android_resources.json`：Android 导出参数、文件尺寸与 SHA-256。

PNG 编码与 ZIP 压缩均无损；Android 各密度资源从母版按目标像素重采样，避免运行时缩放模糊，但不能把“无损编码”误解为任意倍数放大都无限清晰。需要更大尺寸时从渲染源重新采样。

## Android 资源

108dp 自适应画布。实体双弧半径 **29.5dp**，处在官方 66dp 直径的居中安全圆内（半径 33dp），右侧柔影留有余量；圆形、方圆形和圆角矩形遮罩下主体完整。背景铺满画布，前景不携带预览卡片。

| density | legacy 图标 | adaptive 前景 / 背景 |
|---|---:|---:|
| mdpi | 48 px | 108 px |
| hdpi | 72 px | 162 px |
| xhdpi | 96 px | 216 px |
| xxhdpi | 144 px | 324 px |
| xxxhdpi | 192 px | 432 px |

昼夜靠 `mipmap-night-*` 同名资源切换；实际启动器是否立即刷新取决于系统主题和启动器缓存。Android 13+ 主题图标使用对应双弧的单色剪影，系统会自行着色，**不会显示陶瓷色块或彩色光影**。同名矢量和位图单色层均同步更新，避免旧 M 剪影被资源优先级选中。

本轮只修改桌面图标资源和相关原稿/生成器/测试，不改通知逻辑、应用 ID、版本号或业务功能。

## 复现 / 验证

需要 Python 3、Pillow、numpy。字体、联网服务、生成式图像模型均不是渲染依赖。

```sh
# 仓库根目录；沙箱是 Ubuntu 24.04，缺依赖用 apt-get install -y python3-pil python3-numpy
python3 assets/launcher-m3/render_m3.py
python3 scripts/generate_m3_launcher.py
python3 scripts/generate_m3_launcher.py --check
# 可选：导出圆形/方圆形/圆角矩形三种真实遮罩预览
python3 scripts/generate_m3_launcher.py --check --preview /tmp/m3-preview
```

Android 构建使用已经签入的 PNG，不需要运行 Python，也不把 assets/launcher-m3 这个仓库原稿目录打进 APK。APK 内为 Android 标准密度资源；2048 母版留在仓库与单独交付包中，避免无意义增肥。
