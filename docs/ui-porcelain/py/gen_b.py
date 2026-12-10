import sys, os
sys.path.insert(0, os.path.dirname(__file__))
from common import bird, ic, phone, slot, head, page

CHAT = f"""
<div class="topbar">
  <div class="iconbtn">{ic('menu')}</div>
  <div class="brand">
    <div class="mark">{bird('b-mark')}</div>
    <div>
      <div class="name">RikkaMinis</div>
      <div class="meta"><span class="dot"></span>Opus 4.5 · 空闲 · 上下文 42%</div>
    </div>
  </div>
  <div class="ghost">{ic('plus', 19)}</div>
  <div class="ghost">{ic('more', 19)}</div>
</div>

<div class="thread">
  <div class="day">今天 · 21:08</div>

  <div class="msg user" style="opacity:.42"><div class="bubble">把 V2 堆栈行合进去，别动 main</div></div>
  <div class="msg ai" style="opacity:.5">
    <p>已在新分支上做完，main 还是 cc07c6eb，没开 PR。</p>
  </div>

  <div class="msg user"><div class="bubble">跑一遍 subagent 测试，然后把失败的源码守卫列出来</div></div>

  <div class="msg ai">
    <div class="who"><div class="mini">{bird('b-who', mono='#6FA9AC')}</div><span>RIKKAMINIS</span></div>
    <p>1207 个用例全绿，源码守卫 5/5 过。顺手把 CI 也 trigger 了，等构建完我把 artifact 大小报你。</p>

    <div class="toolcard">
      <div class="hd">{ic('terminal', 15)}<span class="nm">shell</span><span class="tag">成功 · 3m 12s</span></div>
      <div class="bd"><span class="k">$</span> sh scripts/run_subagent_tests.sh<br>
      <span class="ok">OK 1207 tests · scan 5/5</span><br>
      <span class="k">$</span> gh workflow run build-apk.yml</div>
    </div>

    <div class="subagents">
      <div class="sa"><i class="rail"></i><span class="nm">测试审计</span><span class="act">1207 例通过 · 无跳过</span><span class="rt">6 轮</span></div>
      <div class="sa run"><i class="rail"></i><span class="nm">CI 盯梢</span><span class="act">等待 build-apk 排队…</span><span class="rt">0:24</span></div>
    </div>

    <p style="margin-top:11px">CI 我已经挂上了，你不用守着。出来结果我直接推到这条会话，<b>失败就把日志尾巴贴上</b>。</p>
  </div>
</div>

<div class="composer">
  <div class="cmp-card">
    <div class="ph">继续问，或输入 / 调用命令…</div>
    <div class="row">
      <span class="chip on">{ic('spark', 13)} Opus 4.5</span>
      <span class="chip">{ic('clock', 13)} 42%</span>
      <span class="chip">{ic('layers', 13)} 快速</span>
      <div class="send">{ic('send', 19, 2)}</div>
    </div>
  </div>
  <div class="hint">夜间 · 海面模式 · 长按 ↑ 语音</div>
</div>
"""


def drawer():
    groups = [
        ("置顶", [("会话列表与子智能体堆栈", "还差 CI 一遍复跑", True, True)]),
        ("今天", [
            ("launcher M3 → P2 资源替换", "34 个资源，全部替换完成", False, False),
            ("备份包里加子智能体可见性", "commit a1ff1755 · CI success", False, False),
            ("子智能体身份显示修复", "内置 runtime 现在有名字了", False, False),
        ]),
        ("昨天", [
            ("海鸥图标 B1 帆影定稿", "安全半径 30.36dp · 圆形零裁切", False, False),
            ("涨停板复盘 12-04", "退潮期 · 仓位 0%", False, False),
        ]),
    ]
    out = []
    for g, items in groups:
        out.append(f'<div class="dr-group">{g}</div>')
        for ti, sb, act, pin in items:
            out.append(
                f'<div class="srow{" active" if act else ""}">'
                f'<div class="sq">{ic("layers", 15)}</div>'
                f'<div class="tx"><div class="ti">{ti}</div><div class="sb">{sb}</div></div>'
                + (f'<span class="pin">{ic("pin", 13)}</span>' if pin else '') + '</div>'
            )
    return f"""
<div class="drawer">
  <div class="sea"></div>
  <div class="dr-head">
    <div class="dr-brand">
      <div class="mark">{bird('b-dr', mono='#BFE6E4')}</div>
      <div><div class="t">RikkaMinis</div><div class="s">Deep Tide</div></div>
    </div>
    <div class="newbtn">{ic('plus', 17)} 新建会话 <span class="k">⌘N</span></div>
    <div class="dr-search">{ic('search', 15)} 搜索会话与消息</div>
  </div>
  <div class="dr-list">{''.join(out)}</div>
  <div class="dr-foot">
    <div class="fb">{ic('sliders', 18)}</div>
    <div class="fb">{ic('shield', 18)}</div>
    <div class="fb">{ic('terminal', 18)}</div>
    <div class="ver">v2.4.0 · 65 MB</div>
  </div>
</div>
"""


def settings():
    def row(icon, color, bg, ti, sb=None, val=None, badge=None, on=False):
        return (
            f'<div class="sr"><div class="tile" style="background:{bg};color:{color}">{ic(icon, 16)}</div>'
            f'<div class="tx"><div class="ti">{ti}</div>' + (f'<div class="sb">{sb}</div>' if sb else '') + '</div>'
            + (f'<span class="badge">{badge}</span>' if badge else '')
            + (f'<span class="val">{val}</span>' if val else '')
            + f'<span class="chev">{ic("chevron", 15)}</span></div>'
        )
    return f"""
<div class="set-head">
  <div class="eyebrow">PREFERENCES</div>
  <h2>设置</h2>
  <div class="sub">墨潮主题 · 海面反光跟随深色模式</div>
</div>
<div class="set-body">
  <div class="sect"><div class="lbl">外观</div><div class="panel">
    {row('palette', '#7FD6D6', '#143034', '主题', '墨潮 · 深色', val='深色')}
    {row('spark', '#7FD6D6', '#143034', '强调色', '海鸥墨蓝', val='墨蓝')}
  </div></div>
  <div class="sect"><div class="lbl">智能体运行时</div><div class="panel">
    {row('bot', '#6EC0C3', '#14272D', '子智能体', '4 个角色 · 1 个在跑', badge='1')}
    {row('clock', '#94A9AC', '#182A2F', '定时任务', '每天 08:30 巡检')}
    {row('memory', '#C495B8', '#2B2027', '记忆', 'GLOBAL.md · 今日日志')}
    {row('terminal', '#9FB6B8', '#192B30', '沙箱与终端', 'Ubuntu · aarch64')}
  </div></div>
  <div class="sect"><div class="lbl">模型与连接</div><div class="panel">
    {row('layers', '#6EC0C3', '#14272D', '服务商', 'OpenRouter · 3 个可用', badge='3')}
    {row('key', '#D2B37A', '#2C2619', '环境变量', '2 个已设置')}
  </div></div>
</div>
<div class="set-foot">RikkaMinis · Deep Tide · 2026</div>
"""


body = (
    head(
        "CONCEPT B · DEEP TIDE",
        "墨潮 <em>／ Deep Tide</em>",
        "深色优先的一套：把墨蓝灰海鸥放进深夜海面，紫青的反光和主按钮的微光都从海面往上打。"
        "顶部和输入框用极细的内描边代替阴影，代码块和工具卡在这种底上最耐看。",
        [("深夜", "#0C1519"), ("海面", "#122127"), ("浅潮", "#143034"),
         ("潮光", "#7FD6D6"), ("暗纹", "#1D2C31"), ("浪白", "#E9F1F1")],
    )
    + '<div class="stage">'
    + slot('<b>01</b><s></s>聊天 · 工具卡与堆栈', phone(CHAT))
    + slot('<b>02</b><s></s>会话抽屉', phone(drawer()))
    + slot('<b>03</b><s></s>设置', phone(settings()))
    + '</div>'
)

THEME = "b"
SCREENS = [("聊天 · 工具卡与堆栈", CHAT), ("会话抽屉", drawer()), ("设置", settings())]
HEADER = head(
    "CONCEPT B · DEEP TIDE",
    "墨潮 <em>／ Deep Tide</em>",
    "深色优先的一套：把墨蓝灰海鸥放进深夜海面，紫青的反光和主按钮的微光都从海面往上打。"
    "顶部和输入框用极细的内描边代替阴影，代码块和工具卡在这种底上最耐看。",
    [("深夜", "#0C1519"), ("海面", "#122127"), ("浅潮", "#143034"),
     ("潮光", "#7FD6D6"), ("暗纹", "#1D2C31"), ("浪白", "#E9F1F1")],
)
EXTRA_STYLE = ""
BODY_CLS = "b on-dark"

open(os.path.join(os.path.dirname(__file__), "..", "b_deep_tide.html"), "w").write(
    page("墨潮 · 海鸥 UI 方案 B", "b.css", "b on-dark", body)
)
print("ok")
