# 瓷羽 Porcelain Feather — 界面规格

选定方案 C。基于已定稿的 P2「逸白」海鸥（B1 帆影为当前活动图标变体）。
**只改呈现层**：不改导航结构、不改数据层、不改子智能体运行逻辑。

---

## 1. 设计支点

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

### 对比度实测（日间，对 `#F4F2EC`）
- 主文字 `#16343F` = **11.75:1**
- 正文 `#2A454E` = **9.11:1**
- 强调 `#2E7A82` = **4.44:1**（略低于 AA 正文 4.5，用于 ≥14sp 半粗或图标安全；要当正文用请换 `#276B73` = 4.9:1）
- 次要 `#5B6E73` = **4.78:1**（可承载正文）
- 三级 `#93A19F` = **2.39:1** —— **只能用于 10sp 以下辅助标签/占位符，绝不能压正文**
- 主按钮 `#F6F4EE` on `#1E434E` = **9.70:1**

### 夜间对比度（对 `#101719`）
- 主文字 `#E8EFEE` = **15.55:1**
- 正文 `#C6D4D3` = **11.88:1**
- 潮青 `#6FC7C9` = **9.23:1**
- 次要 `#7E9295` = **5.55:1**
- 主按钮 `#08252A` on `#6FC7C9` = **8.17:1**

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

- 主题切换：色板交叉淡入 260ms，`FastOutSlowInEasing`
- 会话行点击：背景淡入 120ms
- 堆栈运行点：呼吸光晕 2.4s 循环，`opacity 0.14 → 0.28`
- 发送键按下：缩放 0.94，120ms
- **不加**页面级转场动画、不加卡片浮起、不加海鸥扇翅

---

## 6. 落地到代码

### 6.1 新增色板
`ui/theme/ChatColors.kt` 已有 `LightChatPalette` / `DarkChatPalette`。新增一套 **Porcelain** 覆盖层：
```kotlin
// 建议新增 ui/theme/PorcelainPalette.kt
val PorcelainLight = ChatPalette(
    isDark = false,
    background = Color(0xFFF4F2EC),
    secondaryBg = Color(0xFFFBFAF6),
    inputBg = Color(0xFFFBFAF6),
    inputIconBg = Color(0xFFF5F3EC),
    inputBorder = Color(0xFFE9E5D9),
    primaryText = Color(0xFF16343F),
    secondaryText = Color(0xFF5B6E73),
    tertiaryText = Color(0xFFA3AFAD),
    userBubble = Color(0xFFE7EFEC),
    toolBg = Color(0xFFFBFAF6),
    toolBorder = Color(0xFFE9E5D9),
    separator = Color(0xFFEFECE1),
    sendButtonFill = Color(0xFF1E434E),
    link = Color(0xFF2E7A82),
    // …
)
val PorcelainDark = PorcelainLight.copy(
    isDark = true,
    background = Color(0xFF101719),
    secondaryBg = Color(0xFF182124),
    inputBg = Color(0xFF182124),
    primaryText = Color(0xFFE8EFEE),
    secondaryText = Color(0xFF9BB0B1),
    tertiaryText = Color(0xFF64787C),
    userBubble = Color(0xFF1C2E33),
    toolBg = Color(0xFF182124),
    toolBorder = Color(0xFF253033),
    separator = Color(0xFF1F2A2D),
    sendButtonFill = Color(0xFF6FC7C9),
    link = Color(0xFF6FC7C9),
)
```

### 6.2 主题枚举
`AppearanceScreen` 里主题选项增加一项 `Porcelain`（显示名「瓷羽」），跟现有浅/深/跟随系统正交：
- 材质轴：`System / Porcelain`
- 明暗轴：`Light / Dark / Follow system`

不要塞成第四个「明暗」选项，否则用户选夜间会丢掉瓷羽。

### 6.3 字体
仓库若未内置衬线字体，用 `FontFamily.Serif` 是最省事的（Android 会落到 Noto Serif）。
若要严格一致，把 `NotoSerifCJK-Regular/Bold.otf` 放 `res/font/`，`FontFamily(Font(R.font.noto_serif_cjk))`。
**只在 3 处使用**：页面标题、统计数字、设置页标题。

### 6.4 接入点（按改动量从小到大）
1. `ui/theme/Theme.kt` → 增加 Porcelain 的 Material3 `ColorScheme` 映射（surface/primary/outline 等）
2. `ui/theme/ChatColors.kt` → 新增上面两个 palette，`MinisTheme` 里按材质+明暗选择
3. `ui/chat/ChatScreen.kt` 顶栏 → 换成「微标 + 衬线标题 + 模型副行」三行结构（现在是左对齐标题 + 模型行，结构接近，只改排版与字色）
4. `ui/chat/ChatHistoryDrawer.kt` → 头部换双按钮 + 搜索框 + 分组横线 + 统计条
5. `ui/settings/SettingsComponents.kt` → `SettingsSection` 的分组标题加发丝横线；`SettingsRow` 图标块改 29dp 圆角方块 + 功能色
6. 背景水印：在聊天区 `Box` 里叠一个 `Image`（海鸥前景 PNG，`alpha = 0.04f`，`Modifier.rotate(-7f)`），**不要**用矢量重绘

### 6.5 不要动
- 导航图、路由、`AppNavigation`
- 数据层、Room、provider 持久化
- 子智能体 registry / 堆栈行的逻辑层（`SubagentStackSummary`）
- 图标资源（P2 + B1 已经定稿）

---

## 7. 交付物

- 效果图（总览，日夜各三屏）：`index.html`
- 日间三屏单页：`c_porcelain.html`
- 夜间三屏单页：`c_porcelain_night.html`
- 生成器：`py/common.py`、`py/gen_c.py`、`py/gen_final.py`
- 色板 CSS 变量：`css/c.css`

改一行色板就能整体换肤，这就是这套东西的价值。
