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
| 0/1/2 | 缺失 / null / 非法值 | 默认瓷羽，明暗仍按原设置 |
| 0/1/2 | `porcelain` | 瓷羽日间 / 或瓷羽夜釉 |
| 0/1/2 | `default` | 经典青绿 + iOS 灰；显式选择保留，尚未做逐像素验收 |

应用默认材质现为**瓷羽**，外观页将瓷羽排首位并标注默认，旧「默认」项改名「经典」。
`PorcelainStyle.DEFAULT` 仍是历史存储值 `"default"`，不能改成 `"porcelain"`，
否则会覆盖已保存的经典选择。缺省采用 `FALLBACK = PORCELAIN`，启动、偏好监听、
外观页和 `MinisTheme` 都经同一个纯 `resolve()`，不主动写回或迁移已保存的选择。

为什么不做成「theme_mode = 3」：那会让「瓷羽 + 夜间」变成不可表达的组合，并且所有
`themeMode == 2` 的暗色判断都会失效。材质单独存一个字符串键 `surface_style`，
将来加第三种材质是纯增量改动。

## 代码位置

| 文件 | 作用 |
|---|---|
| `ui/theme/PorcelainPalette.kt` | 两套 `ChatPalette` + M3 `ColorScheme` 映射 + 所有色值常量 |
| `ui/theme/PorcelainStyle.kt` | 材质枚举、合法值检查及显式 `LocalPorcelainStyle` |
| `ui/theme/PorcelainTransitions.kt` | 涉及瓷羽的 ChatPalette / M3 色槽统一 260ms 插值 |
| `ui/theme/PorcelainWatermark.kt` | 原始海鸥前景 PNG 装饰水印，旋转 -7° |
| `ui/theme/Theme.kt` | `MinisTheme(surfaceStyle = …)` 选择色板并提供显式材质标识 |
| `ui/settings/AppearanceScreen.kt` | 主题下方的「材质」选择区；`KEY_SURFACE_STYLE` |
| `ui/settings/SettingsComponents.kt` / `SettingsScreen.kt` | 通用与主设置页的衬线标题、分组横线、卡面及功能图标块 |
| `MainActivity.kt` | 读取偏好并传给 `MinisTheme` |

## 色板要点

- 日间底 `#F4F2EC` 骨瓷白，卡面 `#FBFAF6`，描边 `#E9E5D9`
- 夜间底 `#101719` 青黛，卡面 `#182124`（比底亮一档，T153 的教训）
- 强调色：日 `#2E7A82` 墨青 / 夜 `#6FC7C9` 潮青
- 主文字：日 `#16343F` 深墨（**不是纯黑**，纯黑压暖白像塑料膜）
- `sendButtonFill` 与 `sendButton` 保持分离 —— 这两个槽位合成一个 token 会打穿文字对比度

正文与辅助文字以当前 `PorcelainPalette.kt` 为准，不把设计稿装饰色当作正文色：

| 槽位 | 日间 | 夜间 |
|---|---|---|
| `primaryText` | `#16343F` | `#E8EFEE` |
| `secondaryText` | `#5B6E73` | `#8A9B9E` |
| `tertiaryText` | `#55686D` | `#8A9B9E` |
| `link` / `thinking` | `#276B73` | `#6FC7C9` |
| `disabledText`（非活跃正文） | `#A3AFAD` | `#64787C` |
| M3 `primary` / `onPrimary` | `#276B73` / `#FFFFFF` | `#6FC7C9` / `#08252A` |
| M3 `tertiary` / `onTertiary` | `#806034` / `#FFFFFF` | `#D2B37A` / `#101719` |
| M3 `tertiaryContainer` / `onTertiaryContainer` | `#F4EEE1` / `#806034` | `#2C2619` / `#D2A06A` |

原稿 `#93A19F`、`#A3AFAD`、`#64787C` 及原始墨青 `#2E7A82` 保留为历史设计、
装饰、禁用态或非文字图标用色，不作为活跃正文可读性的依据。
活跃正文、链接、占位符、辅助标签均按 WCAG AA 普通文字 **≥4.5:1** 校验，
**小字号没有豁免**；14sp 半粗也不自动等于 WCAG 大字。
对比度须先做 sRGB source-over alpha 合成，再线性化求相对亮度，且检查真实承载面，
包括背景、卡面、输入框、工具卡、用户气泡等；不沿用旧版错误的对比度数字。

## 测试与验证边界

当前测试为 **16 项色板测试 + 13 项布局接线 + 6 项抽屉呈现 + 6 项消息呈现 +
7 项堆栈呈现 + 8 项终端配色 = 56 项**：

- `PorcelainPaletteTest`：WCAG 线性 sRGB 与 alpha 算法校准、日夜活跃文字在常用承载面
  的对比度、M3 文字/容器配对、明暗标记、夜间卡面层级、日间深墨、发送色槽分离、
  浅底、材质合法值、M3 强调色映射，以及相对 `befbb7dc` 的完整默认色板快照。
- `PorcelainLayoutWiringTest`：注释剥离器、显式材质身份、主设置页与通用设置组件、
  聊天微标/气泡宽度/输入框描边、抽屉真实数据/水印/选中态、紧凑搜索、PNG 旋转、
  所有 ChatPalette 颜色接入同一 260ms 过渡，以及发送按压真实交互源、0.94/120ms、
  默认发送入口保留，以及仅瓷羽设置项在副标题与箭头间保留 8dp。
- `PorcelainDrawerPresentationTest`：12sp 预览实色、120ms 选中底色、默认绕过该行
  动画、选中描边/点位保留。
- `PorcelainMessagePresentationTest`：Soul 自定义名字与菜单、瓷羽助手微标、默认标头、
  思考文字实色、基础正文 13/22.75sp 及用户字体倍率。
- `PorcelainStackPresentationTest`：14dp 圆角、6dp 状态点与 3dp 光晕、完整 2.4 秒周期、
  排队不呼吸、默认状态轨/雷达保留；从生产色板读取颜色校验日夜叠色承载面，
  并约束生产文字色采用 sRGB `compositeOver`，不把 Oklab `lerp` 冒充同一算法。
- `TerminalOutputColorsTest`：四主题 resolver 在黑底与 `#1F1F1F` HUD 的 AA 对比度、
  默认材质精确保留原 success、显式瓷羽身份、旧浅色 success 失败反证，以及 Shell
  正文/CPU/MEM 三处和子智能体 ANSI/baseOverride/非终端 fallback 的接线约束。

本地两套验证均为 **56/56**：一套使用 Compose 色值桩，一套实际链接官方
Compose 1.9.1 Color；Runtime/M3 仍用最小桩，均不是真实 Android/Compose 渲染。
源码守卫也不是布局测量、运行时交互或截图验收，56 项覆盖不代表界面已全面验收。
新增5项验证缺省/非法值归一、有效存储值兼容、解析幂等性，以及启动/设置冷读与监听、
主题缺省参数和材质行顺序；明暗轴与用户已选经典材质不变。

## CI

本轮 `fix/porcelain-ui-completion` 基于 `befbb7dc`，首笔源码修复为 `6bc7b5ef`。
每次验收须核对 CI run 的 `head_sha` 与最终待合并提交一致；早期提交或旧分支的
历史成功记录、APK 体积不能代替最终 head 验收。本地环境缺少 Android SDK，
不能运行真实 Gradle Android 构建；本文件不预写远端构建结论。

本轮本地记录：瓷羽/终端 56/56、现有子智能体回归 1207/1207、静态扫描 5/5；
原始前景 alpha 裁切与水印 PNG 逐像素一致，中英文字符串 XML 解析通过。
这些记录不等于真实 Android 编译、instrumented 测试、APK 构建或签名校验通过。

## 当前布局接线

- **水印**：`PorcelainWatermark.kt` 使用原 P2 海鸥前景像素裁切 PNG
  `drawable-nodpi/porcelain_gull_watermark.png`，不再使用 Canvas 路径重绘。
  `Image` 按主文字色 tint，`contentDescription = null`，不承担点击或页面布局职责，
  旋转 **-7°**，默认宽 128dp、宽高比 865:741；聊天日 4% / 夜 4.8%，垫在消息之下。
- **抽屉头部**：RikkaMinis 微标、衬线「会话」、实际可见会话数与最近更新时间副行；
  头部水印日 7% / 夜 5%，当前调用宽 **128dp**，与设计宽度对齐；
  高度按 PNG 的 865:741 比例计算（约 109.7dp），不是强拉伸到设计示意的 108dp。
- **抽屉操作与列表**：新建 / 搜索双按钮，搜索聚焦现有编辑器；紧凑搜索改用
  `BasicTextField`，视觉最小 32dp 并随字体增长，外层聚焦和清除按钮保持 48dp 触控区，
  双按钮最小 48dp。选中会话有卡面、0.5dp 描边及独立 5dp 圆点；分组微标接发丝线。
  底部统计使用真实会话/消息数据，不编造 token 用量。选中底色仅瓷羽走 120ms
  淡入；12sp 预览使用实色 `secondaryText`，不再对 M3 文字额外乘 0.85。
- **聊天区**：增加 CONVERSATION 微标，顶栏按字号缩放留高；用户气泡最大宽度
  74%，非排队气泡增加 0.5dp 描边，保留 16/16/4/16 圆角与 15/10 内边距；
  排队虚线描边保留原处理。输入卡增加 20dp 圆角外描边，避免被不透明内容盖住。
  助手微标为 10sp/1.5sp 字距，仍显示 Soul 自定义名字，菜单与无障碍标签保留；
  基础 Markdown 正文为 13sp/22.75sp（1.75 行高），继续乘用户字号倍率，非瓷羽
  仍为 16sp/24sp。思考计数使用实色 thinking，正文和截断提示用实色 primaryText；
  发送按压为 0.94/120ms，不改原发送/入队/停止路径。
- **子智能体堆栈**：仅瓷羽采用 14dp 圆角、6dp 状态点 + 3dp 光晕，运行态完整往返
  2.4 秒、alpha 0.14–0.28；排队静止，成功绿/失败红。小字专色以少量 primaryText
  做 sRGB source-over，修正染色头栏的日间成功/失败、夜间失败文字；排队计数
  采用 tertiaryText，默认紫色、11dp、3dp 状态轨与雷达呼吸保留。
- **设置区**：主设置页与通用组件均接入衬线标题、分组微标/横线、16dp 卡片及
  0.5dp 描边；主设置页增加 PREFERENCES。29dp / 9dp 圆角功能图标块按原图标色相
  映射瓷青、石板、藕紫、砂金的日夜专用色，不再统一按原色 13% 透明度计算。
  设置项的文本列与箭头之间仅瓷羽增加 8dp 留白，避免长副标题紧贴图标。
- **固定深色终端**：Shell 正文与 CPU/MEM HUD、子智能体无显式 ANSI 前景的终端
  fallback 仅瓷羽使用 `#5FC79F`（黑底约 10.16:1，HUD `#1F1F1F` 约 7.97:1）。
  默认材质继续使用原 success；全局成功色、白色命令、蓝色 URL、baseOverride、
  显式 ANSI 前景优先级与非终端摘要配色均不改，不承诺任意 ANSI 色都满足 AA。

所有瓷羽专属分支使用 **`LocalPorcelainStyle.current`**，由 `MinisTheme` 显式提供；
不再以背景色等于 bone/night 判断材质，避免色板插值时样式丢失。
`PorcelainTransitions.kt` 在切换任一端涉及瓷羽时统一插值 ChatPalette 与 M3 颜色，
时长 **260ms**、`FastOutSlowInEasing`；默认材质自身明暗切换保留即时 `snap()`，
冷启动直接处于目标色板。源码接线不等于已验证逐帧效果或中间帧对比度。

## 关于设计稿里的「统计三联条」

那不是组件，是设计稿里对话**内容本身**在聊的数据（1207 单测 / 5/5 守卫 / 34 资源）。
真实 App 里它属于模型输出或 Markdown 表格，没有对应的界面元素可接。
把它做成硬编码组件等于伪造数据，所以不做。

## 待验收与已知差异

以上是源码中已补齐的 UI 接线，不承诺「全部完成」。助手微标保留用户名称而非写死
RIKKAMINIS；基础正文已对齐13/1.75，但不擅自将首段识别成14.5sp强调段；代码、标题等
仍沿原渲染规则派生。水印保留 PNG 原始宽高比，设计稿尺寸是示意；间距、行间细线等
仍须截图逐项比对。还需真实 Android 编译、运行时交互和
截图/真机验收，核对字体缩放与截断、48dp 触控区域、日夜各承载面、长对话水印干扰、
功能图标块观感，以及 260ms 切换效果。
