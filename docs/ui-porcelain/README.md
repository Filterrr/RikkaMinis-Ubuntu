# 瓷羽 / Porcelain Feather

海鸥主题。灵感来自已定稿的 P2「逸白」图标（骨瓷白底 + 墨蓝灰飞鸟，当前活动变体为
B1「帆影」）。**只改呈现层**：导航结构、数据层、子智能体逻辑一行没动。

设计稿（本目录直接打开，不需要起服务器）：

- `index.html` — 交付总览，日间三屏 + 夜间三屏
- `c_porcelain.html` — 日间单页
- `c_porcelain_night.html` — 夜间单页
- `a_tidal_white.html` / `b_deep_tide.html` — 落选的两版，留作比较
- `SPEC.md` — 色板、排版、组件、Compose 接入点的完整规格

## 两轴模型

`theme_mode` 只回答「亮还是暗」。材质回答「用哪套皮」。两者**正交**：

| theme_mode | surface_style | 结果 |
|---|---|---|
| 0/1/2 | `default` | 原来的青绿 + iOS 灰，行为与旧版逐像素一致 |
| 0/1/2 | `porcelain` | 瓷羽日间 / 或瓷羽夜釉 |

为什么不做成「theme_mode = 3」：那会让「瓷羽 + 夜间」变成不可表达的组合，并且所有
`themeMode == 2` 的暗色判断都会失效。材质单独存一个字符串键 `surface_style`，
将来加第三种材质是纯增量改动。

## 代码位置

| 文件 | 作用 |
|---|---|
| `ui/theme/PorcelainPalette.kt` | 两套 `ChatPalette` + M3 `ColorScheme` 映射 + 所有色值常量 |
| `ui/theme/PorcelainStyle.kt` | 材质枚举与非法值归一 |
| `ui/theme/Theme.kt` | `MinisTheme(surfaceStyle = …)` 选择色板 |
| `ui/settings/AppearanceScreen.kt` | 主题下方的「材质」选择区；`KEY_SURFACE_STYLE` |
| `ui/settings/SettingsComponents.kt` | `SettingsChoiceRow` 增加可选 `subtitle` |
| `MainActivity.kt` | 读取偏好并传给 `MinisTheme` |

## 色板要点

- 日间底 `#F4F2EC` 骨瓷白，卡面 `#FBFAF6`，描边 `#E9E5D9`
- 夜间底 `#101719` 青黛，卡面 `#182124`（比底亮一档，T153 的教训）
- 强调色：日 `#2E7A82` 墨青 / 夜 `#6FC7C9` 潮青
- 主文字：日 `#16343F` 深墨（**不是纯黑**，纯黑压暖白像塑料膜）
- `sendButtonFill` 与 `sendButton` 保持分离 —— 这两个槽位合成一个 token 会打穿文字对比度

对比度（实测）：

| | 日间（对 #F4F2EC） | 夜间（对 #101719） |
|---|---|---|
| 主文字 | 11.75:1 | 15.55:1 |
| 正文 | 9.11:1 | 11.88:1 |
| 强调 | 4.44:1 | 9.23:1 |
| 次要 | 4.78:1 | 5.55:1 |
| 三级 | 2.39:1 ⚠️ | 4.5:1 |

⚠️ 日间三级色只能用于 ≤10sp 的占位符和分组微标，绝不能承载正文。
这个下限由 `PorcelainPaletteTest` 守着。

## 测试

`PorcelainPaletteTest`（9 例）：

1. 日夜字段集必须一致（漏填字段会静默落到默认值）
2. `isDark` 标记正确
3. 夜间卡面亮度高于背景
4. 日间主文字是深墨不是纯黑
5. `sendButtonFill ≠ sendButton`
6. 日间三条背景都够亮
7. 材质枚举拒绝脏值 / null / 空串
8. M3 映射使用瓷羽强调色
9. 默认主题未被污染

已做反向验证：把主文字改成纯黑后第 4 条失败，证明测试不是空跑。

依赖只有 JUnit 4 + android.jar —— 不用 `kotlin-reflect`（该模块 test 依赖里没有），
不用 `kotlin-test`，亮度用 `Color.red/green/blue` 而不是 `value`（Compose 的 `value`
是 ULong，按 Long 处理会在 CI 上类型不匹配）。这三条都是踩出来的，记在这免得再踩。

## CI

`feat/ui-porcelain-seagull` @ `1ffd4fc` — run **47706382870 success**：
scan gate 5/5、全量单测、instrumented 编译门、APK 构建与签名校验全绿，
artifact `RikkaMinis-apk` = **65,182,568 B（62.2 MB）**。

前两版同样绿：`2a3d636` run 47704569592（65,181,310 B）、
`d804c4c` run 47700329579（65,178,018 B）。

前三次红的真因（都不是设计问题，是实现细节）：

| run | 原因 | 修法 |
|---|---|---|
| 47649376970 | `mutableStateOf` / `Icons.Outlined.Palette` 未导入 | 补 import |
| 47652828151 | 测试用了 `kotlin-reflect` / `kotlin.test`，模块里没有 | 改显式字段清单 |
| 47698842748 | 亮度按 `Color.value`(ULong) 做 Long 位运算 | 改 `red+green+blue` |

## 布局接线（第二批）

- **聊天区海鸥水印** `ui/theme/PorcelainWatermark.kt`：Canvas 直接画三条羽面路径，
  坐标已预变换到 564×480 包围盒，绘制侧零矩阵运算。日 4% / 夜 4.8% 透明度。
  垫在消息 Box 最底层、右上角，文字永远在水印之上。与原图标母版形状 IoU **0.9912**。
- **会话抽屉**：标题下方「新建 / 搜索」双按钮（搜索用 `FocusRequester` 聚焦到原
  输入框，不另开一层界面）；底部统计条（会话数 / 消息数，衬线数字）。
  只报真实数据，设计稿里的 token 用量在这个作用域拿不到，没有编。
- **设置行图标块**：瓷羽下改成 29dp 圆角方块 + 13% 同色浅底 + 同色图标；
  默认主题仍是实底 + 白图标。

三处全部由 `LocalChatPalette.current.background == PorcelainColors.bone/.night`
判定，非瓷羽时一行都不渲染。

## 布局接线（第三批）

- **用户气泡**：瓷羽下改 `RoundedCornerShape(16,16,4,16)`（右下角收成 4dp 的小尾巴），
  内边距 15/10（原 14/8），消息上下间距 14/16 + 6。排队中的虚线气泡不跟 ——
  它的描边半径写死 18dp，跟新形状对不上会歪。
- **会话分组标题**：瓷羽下压到 10sp + 0.12em 字距，右侧接一条发丝横线，
  计数落在最右。默认主题仍是 13sp 半粗 + 5dp 间隙。

## 关于设计稿里的「统计三联条」

那不是组件，是设计稿里对话**内容本身**在聊的数据（1207 单测 / 5/5 守卫 / 34 资源）。
真实 App 里它属于模型输出或 Markdown 表格，没有对应的界面元素可接。
把它做成硬编码组件等于伪造数据，所以不做。

## 还没做

真正的布局项已经清空。剩下的是需要真机核对观感才能定的：
字号在实际 DPI 下的观感、水印在长对话滚动时的干扰程度、夜釉下 icon 浅底 13%
是否偏亮。这些得装机看，截图看不出来。
