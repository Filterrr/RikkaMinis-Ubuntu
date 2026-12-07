# 瓷羽 Porcelain Feather — 界面规格

选定方案 C。基于已定稿的 P2「逸白」海鸥（B1 帆影为当前活动图标变体）。
**只改呈现层**：不改导航结构、不改数据层、不改子智能体运行逻辑。

---

## 1. 设计支点

下表保留原始设计稿颜色作为历史视觉意图，不是当前活跃文字色板。
正文、辅助文字、链接及 M3 配对以本节「当前源码色槽」和 `PorcelainPalette.kt` 为准；
原始浅灰、墨青仅用于相应装饰、禁用态或非文字图标，不因字号小而获得对比度豁免。

| 项 | 日间 Bone China | 夜间 Midnight Celadon |
|---|---|---|
| 背景 | `#F4F2EC` 骨瓷白 | `#101719` 青黛近黑 |
| 卡面 / 输入框 | `#FBFAF6` 纸白 | `#182124` |
| 手机底（壳体） | `#F4F2EC` | `#0C1315` |
| 描边（发丝线） | `#E9E5D9` 沙线 | `#253033` |
| 次级分隔线 | `#EFECE1` | `#1F2A2D` |
| 主文字 | `#16343F` 深墨 | `#E8EFEE` 夜墨 |
| 正文 | `#2A454E` | `#C6D4D3` |
| 次要文字 | `#93A19F` | `#7E9295` |
| 三级 / 占位 | `#A3AFAD` | `#64787C` |
| 用户气泡 | `#E7EFEC` / 描边 `#DCE7E3` | `#1C2E33` / `#273F45` |
| 强调 / 链接 | `#2E7A82` 墨青 | `#6FC7C9` 潮青 |
| 主按钮填充 | `#1E434E`（文字 `#F6F4EE`） | `#6FC7C9`（文字 `#08252A`） |
| 成功 | `#2E7A5E` | `#5FC79F` |
| 警示 | `#B0724A` | `#D2A06A` |
| 搜索框 | `#EDEAE2` | `#172023` |
| Chip 底 | `#F5F3EC` | `#1B2528` |

### 功能色块（图标底）
- 瓷青 `#E7EFEC` / 字 `#2E7A82`（主，日）
- 石板 `#EAEFEC` / 字 `#4F6B70`（次，日）
- 藕紫 `#F0E9EE` / 字 `#7A5A72`（记忆，日）
- 砂金 `#F4EEE1` / 字 `#8A6A3B`（密钥/强调色，日）
- 夜版：`#173336`/`#6FC7C9`、`#1A2B2F`/`#9FB6BA`、`#2B2027`/`#C495B8`、`#2C2619`/`#D2B37A`

### 当前源码色槽（`PorcelainPalette.kt`）

| 槽位 | 日间 | 夜间 |
|---|---|---|
| `primaryText` | `#16343F` | `#E8EFEE` |
| `secondaryText` | `#5B6E73` | `#8A9B9E` |
| `tertiaryText` | `#55686D` | `#8A9B9E` |
| `link` / `thinking` | `#276B73` | `#6FC7C9` |
| `disabledText`（非活跃文字） | `#A3AFAD` | `#64787C` |
| M3 `primary` / `onPrimary` | `#276B73` / `#FFFFFF` | `#6FC7C9` / `#08252A` |
| M3 `tertiary` / `onTertiary` | `#806034` / `#FFFFFF` | `#D2B37A` / `#101719` |
| M3 `tertiaryContainer` / `onTertiaryContainer` | `#F4EEE1` / `#806034` | `#2C2619` / `#D2A06A` |

注意：夜间 ChatPalette 的 secondary/tertiary 均为 `#8A9B9E`，不代表 M3 的
`secondary` / `onSurfaceVariant` 也变成此色；后两者当前仍为 `#7E9295`。
日间 `inkBody #2A454E`、夜间 `moonBody #C6D4D3` 是保留常量，不是
ChatPalette 独立的正文槽；界面文字应按实际读取的 `primaryText` 等槽位解释。

### 对比度规则与验证

删除旧稿的错误对比度数字及小字豁免：活跃正文、辅助标签、链接与占位符均按
WCAG AA 普通文字 **≥4.5:1** 校验，**≤10sp 不豁免，14sp 半粗也不自动视为大字**。
禁用态与纯装饰另行区分，不能把装饰浅色用于活跃文字后仍声称达标。

`PorcelainPaletteTest` 使用 sRGB 通道 source-over alpha 合成，再线性化计算相对亮度，
不使用 RGB 简单平均值充当 WCAG 亮度。日夜活跃文字覆盖背景、卡面、输入框、工具卡、
用户气泡、工具胶囊、sheet 头部、行内代码底，以及代码块配对；M3 校验实际
on-color / color 与 container 配对，并检查 primary、tertiary 在 surface 上的文字用法。
这些是静态端点色板约束，不等于所有真实渲染、动画中间帧或截图已验收。

---

## 2. 排版

| 层级 | 字体 | 字号 / 行高 | 字重 | 用在哪 |
|---|---|---|---|---|
| 页面标题 | 衬线（Noto Serif CJK / Source Han Serif） | 21sp / 1.22 | 700 | 聊天页会话名、会话画册「会话」、设置「设置」 |
| 区块标题 | 无衬线 | 12.5sp | 550 | 设置行标题、会话行标题 |
| 正文 | 无衬线 | 13sp / 1.75 | 400 | 回答正文 |
| 强调段 | 无衬线 | 14.5sp / 1.55 | 550 | 回答首段结论 |
| 小标签 | 无衬线 | 10sp | 550~600 | 副标题、状态行 |
| 微标（全大写 + 字距） | 无衬线 | 9sp，letterSpacing .22em | 600 | `CONVERSATION` / `PREFERENCES` / 分组名 |
| 数字（衬线） | 衬线 | 17~19sp | 700 | 统计数字（会话数 / 单测数） |

**规则**：衬线只用于页面级标题和统计数字，正文、按钮、标签一律无衬线。不要在正文里混衬线。

---

## 3. 骨架（三屏）

以下为原设计示意，不把静态样例数字或尺寸当作当前实现验收结果。
当前源码接线与示意差别见 §6.4。水印均使用原始 PNG、旋转 -7°，
宽 128dp、高度按 865:741 原始宽高比约 109.7dp，不强拉伸到示意的 108dp。

### 3.1 聊天
```
[状态栏]
[顶栏 48dp]  ☰ | 微标 CONVERSATION
                 衬线标题（会话名，1 行省略）
                 模型副行（Sonnet 4.6 · N 个子智能体 · 上下文 x%）
             (+ 圆形按钮) (⋯ 圆形按钮)
[消息区]     海鸥水印：右上，128×108dp，旋转 -7°，opacity 0.04（夜 0.048）
             · 用户气泡：右对齐，最大 74% 宽，圆角 16/16/4/16
             · 助手：左对齐无气泡，微标 RIKKAMINIS + 正文
             · 统计三联条：等宽卡片，12dp 圆角，发丝描边
             · 子智能体堆栈：14dp 圆角容器，行间 1px 分隔
               每行 = 6dp 状态点 + 名字(600) + 活动文本(截断) + 右侧用时/轮次
               状态色：运行 墨青 + 3dp 光晕 / 完成 成功绿 / 失败 警示红
[输入卡]     20dp 圆角，发丝描边 + 柔和外阴影
             占位符 → 一行 chip（模型 · 上下文 · 档位）→ 圆形发送键
[页脚]       9sp 提示行
```

### 3.2 会话画册
```
[头部] 微标 RikkaMinis / 衬线标题「会话」/ 副行「18 段对话 · 最近更新 2 分钟前」
       海鸥水印：右上 128×108dp，opacity 0.07（夜 0.05）
[双按钮] [+ 新建]（主按钮实心） / [🔍 搜索]（描边）
[搜索框] 32dp 高，9dp 圆角
[分组]  微标 + 发丝横线；行 = 标题(550) + 副行(10sp)
        当前会话：白卡 + 发丝描边 + 左侧 5dp 墨青圆点
[统计条] 18 会话 / 4 智能体 / 1.2M tokens（衬线数字）
[底栏]   设置 · 记忆 · 终端 …… v2.4.0
```

### 3.3 设置
```
[头部] PREFERENCES / 衬线「设置」
[分组] 外观 / 智能体 / 模型 / 关于
       分组标题 = 微标 + 向右延伸的发丝横线
[卡片] 16dp 圆角，发丝描边，行间 1px 分隔
       行 = 29dp 圆角方块图标（功能色）+ 标题 + 副行 + [徽章/值] + 折角
[页脚] 9sp 版本行
```

---

## 4. 圆角与间距

- 圆角阶梯：卡片 16 / 堆栈 14 / 统计 12 / 输入卡 20 / 圆形按钮 50% / 图标块 9
- 页面横向内边距：**20dp**（聊天）/ **22dp**（画册与设置头部）/ **16dp**（设置卡片组）
- 纵向节奏：分组之间 15dp，卡片行内 11dp 上下，行间距 1px 分隔线
- 发丝线统一 **1px**（≈0.33–0.5dp），不要 2dp 硬边

---

## 5. 动效（保持克制）

- 主题切换：当前涉及瓷羽的任一端切换由同一 transition 插值 ChatPalette 与 M3 色槽，260ms，`FastOutSlowInEasing`；默认材质自身明暗切换 `snap()`，冷启动直接目标色。
- 会话行点击：已接入瓷羽选中背景淡入 120ms；默认材质直接绘制目标色，不保留该行瓷羽动画。
- 堆栈运行点：已接入 6dp 状态点 + 3dp 光晕，完整往返 2.4s，`opacity 0.14 → 0.28`；仅运行态呼吸，排队静止。默认材质保留雷达。
- 发送键按下：已接真实按压源，缩放 0.94、120ms；保留原点击、禁用、发送/入队和停止路径。
- 以上是源码规格，不代表短按、中断、帧率、TalkBack 或真机观感已通过验收。
- **不加**页面级转场动画、不加卡片浮起、不加海鸥扇翅

---

## 6. 落地到代码

### 6.1 当前色板
`ui/theme/PorcelainPalette.kt` 已定义 `PorcelainLightPalette`、`PorcelainDarkPalette`
及 `porcelainColorScheme(dark)`，基于 `ui/theme/ChatColors.kt` 的 `ChatPalette`。
本节仅列关键槽位；完整字段和 M3 配对以源码为准，不再保留会误导实现的旧建议代码：

```kotlin
// PorcelainLightPalette
primaryText = PorcelainColors.ink          // #16343F
secondaryText = PorcelainColors.slate      // #5B6E73
tertiaryText = PorcelainColors.auxiliary    // #55686D
disabledText = PorcelainColors.mistFaint    // #A3AFAD，禁用态
link = PorcelainColors.tealText            // #276B73
thinking = PorcelainColors.tealText

// PorcelainDarkPalette
primaryText = PorcelainColors.moon         // #E8EFEE
secondaryText = PorcelainColors.moonSecondary // #8A9B9E
tertiaryText = PorcelainColors.moonAuxiliary // #8A9B9E
disabledText = PorcelainColors.moonMist     // #64787C，禁用态
link = PorcelainColors.tide                // #6FC7C9
thinking = PorcelainColors.tide
```

### 6.2 主题枚举
`AppearanceScreen` 提供独立的材质选择（瓷羽显示名「瓷羽（默认）」、旧项改名「经典」），跟浅/深/跟随系统正交：
- 材质轴：`default / porcelain`（`surface_style`）
- 明暗轴：`Light / Dark / Follow system`（`theme_mode`）

缺失、null或非法`surface_style`由`PorcelainStyle.resolve()`统一回退到`FALLBACK=PORCELAIN`；
显式`"default"`仍是经典，显式`"porcelain"`仍是瓷羽，不覆盖已保存选择。
启动/外观页冷读及偏好监听、`MinisTheme`缺省参数与内部解析全部遵循此规则。
`LocalPorcelainStyle`在主题之外保留中性的false缺省；应用内由`MinisTheme`提供实际身份。

`PorcelainStyle` 检查合法取值；`Theme.kt` 显式提供 `LocalPorcelainStyle`，所有瓷羽
布局分支读取此标识，不再靠背景色与 bone/night 相等判定，避免 260ms 插值期间身份丢失。

不要塞成第四个「明暗」选项，否则用户选夜间会丢掉瓷羽。

### 6.3 字体
仓库若未内置衬线字体，用 `FontFamily.Serif` 是最省事的（Android 会落到 Noto Serif）。
若要严格一致，把 `NotoSerifCJK-Regular/Bold.otf` 放 `res/font/`，`FontFamily(Font(R.font.noto_serif_cjk))`。
**只在 3 处使用**：页面标题、统计数字、设置页标题。

### 6.4 当前已补齐的 UI 接线（非截图验收）
1. `Theme.kt` / `PorcelainTransitions.kt`：ChatPalette 与 M3 同一 260ms 颜色插值，显式材质标识与颜色值分离；默认材质自身保留即时明暗切换。
2. `ChatScreen.kt`：CONVERSATION 微标、衬线会话标题与模型副行；瓷羽顶栏 84dp 起随 fontScale 扩展，非瓷羽维持 68dp。输入卡以独立 0.5dp / 20dp 圆角 border 接在绘制后、内容 padding 前，避免不透明状态内容覆盖描边。
3. `ChatUserMessageUI.kt`：瓷羽气泡最大 74% 宽，非排队气泡增加 0.5dp 描边；保留 16/16/4/16 圆角及 15/10 内边距，排队虚线保留原处理，默认材质仍为 80% 最大宽。
4. `ChatHistoryDrawer.kt`：RikkaMinis 微标、衬线「会话」、真实可见会话数与最近更新时间副行；新建/搜索双按钮最小 48dp。紧凑搜索用 `BasicTextField`，视觉最小 32dp 并可随字体增长，聚焦外层及清除按钮保持 48dp；选中行卡面、0.5dp 描边和独立 5dp 圆点；分组微标/横线。底部用真实会话/消息数，不伪造智能体数或 token 用量。
5. `SettingsScreen.kt` 与 `SettingsComponents.kt`：主设置页 PREFERENCES、衬线标题，通用设置标题同样接入；分组微标/0.5dp 横线，16dp 卡片与 0.5dp 描边；29dp / 9dp 圆角图标块按原色相映射瓷青/石板/藕紫/砂金专用日夜色，不再统一原色 13% alpha。夜间图标实际石板 `#ADC2C5`、藕紫 `#C2A0B8`、砂金 `#D2A06A`，与 §1 原稿图标配色需区分。
6. `PorcelainWatermark.kt`：`Image` 读取 `drawable-nodpi/porcelain_gull_watermark.png` 原 P2 前景裁切像素，非 Canvas/矢量重绘；按主文字色 tint、`contentDescription = null`、旋转 -7°。默认宽 128dp、宽高比 865:741；聊天日 0.04 / 夜 0.048。抽屉当前也显式传入 **128dp**，日 0.07 / 夜 0.05。原设计 128×108dp 是示意，当前按像素原比例得到约 109.7dp 高。

7. `ChatAssistantMessageUI.kt` / `StreamingMarkdownText.kt`：助手标头为 10sp、1.5sp 字距的微标，保留 Soul 自定义名、回退名和消息菜单；原稿固定 RIKKAMINIS 仅为示例身份，不硬编码覆盖用户。基础正文 13sp/22.75sp（1.75）并乘用户字号倍率，默认材质仍16sp/24sp；代码块等派生元素沿原渲染规则，不自动识别首段为14.5sp强调段。思考计数用实色 thinking，正文与截断提示用实色 primaryText，不再对瓷羽文字叠加 .6/.45/.35。
8. `SubagentPromptRow.kt`：瓷羽14dp圆角、6dp点与3dp外光晕、运行完整2.4秒往返；排队不呼吸，完成绿/失败红，默认11dp/紫色/状态轨与雷达保留。小字使用少量 primaryText source-over 成功/错误色，排队计数用tertiaryText，覆盖日夜染色头栏；不是把Oklab `Color.lerp` 当sRGB合成。展开状态、滚动、详情入口及计数逻辑不改。
9. `ChatScreen.kt` / `ChatHistoryDrawer.kt`：瓷羽发送按压0.94/120ms，抽屉选中底色120ms；默认按钮保持原clickable，默认抽屉直接绘制目标背景。抽屉12sp预览用实色secondaryText，消除选中背景上原.85 alpha低对比。

10. 截图反馈补丁：`SettingsScreen.kt` 的瓷羽设置项文本列与箭头之间保留8dp；`ChatColors.kt` 的纯resolver和composable访问器为瓷羽固定深色终端提供`#5FC79F`。`ChatToolDetailUI.kt` 的13sp输出、CPU/MEM 11sp HUD及`SubagentDetailScreen.kt`终端默认前景接入；默认材质仍用原success，不改全局成功色、白色命令、蓝色链接、baseOverride或显式ANSI前景优先级。非终端摘要保持原色，不声称任意ANSI色均合格。

原设计里的统计三联条是示例对话内容而非固定 UI，不硬编码样例单测/守卫/资源数量。
本节说明源码中实际接线，不声明所有设计动效、间距或默认主题均已逐像素验证。

### 6.5 不要动
- 导航图、路由、`AppNavigation`
- 数据层、Room、provider 持久化
- 子智能体 registry / 堆栈行的逻辑层（`SubagentStackSummary`）
- 图标资源（P2 + B1 已经定稿）

---

## 7. 验证状态与交付物

### 验证状态

- 当前 **16 项色板 + 13 项布局接线 + 6 项抽屉呈现 + 6 项消息呈现 + 7 项堆栈呈现 + 8 项终端配色 = 56 项**。
  新增缺省/非法值瓷羽回退、经典存储值兼容、解析幂等性和所有冷读/监听/主题兜底接线验证。
  包括静态色板、真实思考/抽屉叠色、旧透明度失败反证、M3配对、默认快照、注释处理、
  组件/动效接线、日夜堆栈文字（含徽章双层alpha）、设置项8dp留白，以及终端/HUD
  真实resolver四主题对比度、默认颜色保持和ANSI覆盖顺序。
- 本地色值桩与官方 Compose 1.9.1 Color 两套均 **56/56**；Runtime/M3 仍为最小桩，
  不是真实 Android/Compose 编译或渲染，不等于布局测量、触控/焦点交互或截图验收。
- 本轮 CI 必须核对 run 的 `head_sha` 等于最终待合并提交；旧分支、首笔源码提交
  `6bc7b5ef` 或任何早期 run 的结果都不能代替最终 head 验证。本文件不预写远端结论。
  本地瓷羽/终端56/56、现有子智能体回归1207/1207、静态扫描5/5；缺少Android SDK，
  本地不能运行真实Gradle Android构建，不以这些结果宣称Android编译、instrumented
  测试、APK构建或签名校验已通过。
- 仍需真实 Android 构建、运行时与截图/真机核对：字号缩放、截断、48dp 触控区、
  搜索/清除焦点行为、水印视觉占位与长对话干扰、夜间功能图标观感和 260ms 过渡。
  不再使用「全部完成」「剩余布局项清空」等验收承诺。

### 设计资产

- 效果图（总览，日夜各三屏）：`index.html`
- 日间三屏单页：`c_porcelain.html`
- 夜间三屏单页：`c_porcelain_night.html`
- 生成器：`py/common.py`、`py/gen_c.py`、`py/gen_final.py`
- 色板 CSS 变量：`css/c.css`

改一行色板就能整体换肤，这就是这套东西的价值。
