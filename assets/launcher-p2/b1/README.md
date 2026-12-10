# P2 · B1「帆影」（当前活动变体）

在已选 P2「逸白」基础上，加入**平静海面 + 右下一叶小帆船**。用户选定的是 B1「帆影」；B2「归航」和薄云方案均未采用。

## 与 P2 的关系

- **海鸥前景完全不动**：`../p2_foreground_1536.png` 与 `../p2_mono_1536.png` 及原三路径几何按字节复用，`original_bird_sha256` 记录并校验。船、海只出现在背景层。
- 单色主题图标继续是**原海鸥剪影**，不把船和海塞进单色层。
- 白天与夜间仍是**同一套固定图**；`-night` 资源与日间字节一致，不会翻出旧图。

## 原生素材

- `b1_preview_1024.png`：用户选定的 1024px 效果稿原件，`source_preview_sha256` 固定。
- `b1_full_1536.png`：1536px 完整合成（P2 背景 + 海 + 船 + 海鸥）。
- `b1_background_1536.png`：环境层，不含海鸥的 RGB 背景（自适应图标背景用）。
- `b1_boat_1536.png` / `b1_boat_mask_1536.png`：独立帆船及其实形遮罩，供审计船体不越界、不重叠海鸥。
- `b1.svg`：可编辑矢量。`approved-p2-bird` 分组保持原始 `transform` 与三条路径，`vessel` 分组为六条船体路径。
- `render_b1.py`：从 `manifest.json` 重建上面素材，`--check` 逐像素比对；与已选效果一致。
- `manifest.json`：船只几何、海面叠层、阴影参数、原件 SHA 与几何检查。

## Android 适配

船的实形半径约 **30.36dp**，在半径 33dp 安全圆内；船与海鸥**零实形重叠**，圆形遮罩下**零裁切**（见 `manifest.json` 的 `checks`）。背景层沿用 P2 的 108dp 画布与中央 72dp 可见区映射，密度资源从其原生 1536px 重采样。

| 密度 | legacy 图标 | adaptive 前景 / 背景 |
|---|---:|---:|
| mdpi | 48px | 108px |
| hdpi | 72px | 162px |
| xhdpi | 96px | 216px |
| xxhdpi | 144px | 324px |
| xxxhdpi | 192px | 432px |

## 复现 / 校验

```sh
# 生成/检查 Android 资源（只用 Pillow）
python3 scripts/generate_p2_launcher.py
python3 scripts/generate_p2_launcher.py --check

# 完整母版重渲染需另装 NumPy、rsvg-convert
# Ubuntu/Debian: sudo apt-get install -y python3-pil python3-numpy librsvg2-bin
python3 assets/launcher-p2/b1/render_b1.py --check
```

Android 构建只消费签入的 PNG/XML，**无需 Python/NumPy/rsvg**；`assets/launcher-p2/` 不在 APK 资源路径内，不会增肥。纯 JVM 回归测试 `LauncherB1ResourceTest` 锁定活动变体、原件摘要、SVG 几何与 34 项资源清单。
