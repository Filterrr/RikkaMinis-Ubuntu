# P2 · 逸白（当前桌面图标）

用户选定的海鸥方案：**骨瓷白底、墨蓝灰飞行海鸥**。保留舒展长翼、向前尖喙与利落尾羽，不加卡通眼睛、金边或厚浮雕。P1、P3 不是选定方案。

> **当前活动变体：B1「帆影」**（`b1/README.md`）。在 P2 背景上加入平静海面与右下一叶小帆船；海鸥前景与主题单色层仍为原 P2，不改动。`manifest.json` 的 `active_variant` / `active_assets` 指向 B1 原件，生成器据此选择背景与旧版效果稿。

## 原稿与选定效果一致

- `p2_preview_1024.png`：用户选定的 1024px 效果稿原件，未重新绘制或重压缩；SHA-256 在 `manifest.json` 与纯 JVM 测试中固定。
- `p2_full_1536.png`：原生渲染 1536×1536、完整不透明的选定图标（72dp 可见画面，无 launcher 外框遮罩）。
- `p2_foreground_1536.png`：同尺寸透明海鸥和柔影，真实 RGBA；不是用白色阈值抠底。
- `p2_background_1536.png`：同尺寸不含海鸥的 RGB 背景，用同一确定性算法分离渲染。
- `p2_mono_1536.png`：同一三路径的白色 alpha 剪影，不含投影。
- `p2.svg`：选定的原始可编辑矢量与渐变。SVG 保留造型、比例和配色，PNG 另外渲染浅倒角、细微底噪与柔影；两者不宣称逐像素相同。
- `render_p2.py`：只渲染 P2，不混入 P1/P3；`--check` 可验证五张母版的完整解码像素。
- `manifest.json`：唯一源几何、配色、画布、原件摘要。
- `android_resources.json`：全部 34 项 Android 图层/图标的尺寸、颜色格式和 SHA-256。

PNG 采用无损编码；原生母版为 **1536px**，不把上采样包装成原生 2048px。各密度是从原生母版按目标像素重采样，不声称无限放大仍无损。

## Android 适配

自适应画布 **108dp**，选定效果是中央 **72dp** 可见画面；完整前景在 108dp 中居中缩放，避免直接把整个预览铺进 108dp 导致主体变小。海鸥实形半径约 **25.5dp**，位于半径 33dp 安全圆内，给翼尖、尾部、投影及系统动效留出余量。背景铺满画布，外沿只延展背景，不把预览底板塞进透明前景。

| 密度 | legacy 图标 | adaptive 前景 / 背景 |
|---|---:|---:|
| mdpi | 48px | 108px |
| hdpi | 72px | 162px |
| xhdpi | 96px | 216px |
| xxhdpi | 144px | 324px |
| xxxhdpi | 192px | 432px |

- **白天和夜间固定同一个 P2 图标**，五密度日夜资源及 adaptive XML 字节一致；不会因 `-night` 解析重新露出旧 M3，也没有未经选定的黑底重设计。
- adaptive XML 继续引用 canonical `@mipmap/ic_launcher_{foreground,background}` 和 `@drawable/ic_launcher_monochrome`。
- 单色矢量和位图一起替换为同一三路径海鸥。矢量把原图 `1.17` 缩放与位移精确映射到 108dp，避免位图和 XML 看起来不是同一只鸟。
- Android 13+ 主题图标会由系统自行着色，**不是骨瓷白底的彩色渲染**。缓存是否立即刷新由启动器决定。
- `@color/ic_launcher_background` 供快捷入口使用，与 adaptive 使用的 `@mipmap/ic_launcher_background` 不是一个资源；本次不改快捷入口。

## 复现 / 校验

```sh
# 导出与资源复核只需要 Pillow
python3 scripts/generate_p2_launcher.py
python3 scripts/generate_p2_launcher.py --check
python3 scripts/generate_p2_launcher.py --check --preview /tmp/p2-preview

# 完整母版重渲染需额外安装 NumPy、rsvg-convert
# Ubuntu/Debian: sudo apt-get install -y python3-pil python3-numpy librsvg2-bin
python3 assets/launcher-p2/render_p2.py --check
```

建议通常只运行 `--check`；原生原件摘要有意固定，无损重编码也会改变文件摘要。重渲染算法可用于审计复现，不需要为了导出密度资源反复重压原稿。

Android 构建只消费签入的 PNG/XML，**无需 Python/NumPy/rsvg**。仓库 `assets/launcher-p2/` 不在 Android app assets 路径里，不会把母版塞进 APK。

旧 `assets/launcher-m3/` 原稿保留为历史，不删除；其生成器已设置保护，不能误覆盖当前 P2。此次不改变包名、业务逻辑、签名或版本策略。
