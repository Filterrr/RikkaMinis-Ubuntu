import sys, os
sys.path.insert(0, os.path.dirname(__file__))
from common import bird, ic, phone, slot, head, page

# ------------------------------------------------------------------ chat screen
def chat():
    return f"""
<div class="topbar">
  <div class="iconbtn">{ic('menu')}</div>
  <div class="brand">
    <div class="mark">{bird('a-mark')}</div>
    <div class="txt">
      <div class="name">RikkaMinis</div>
      <div class="meta"><span class="dot"></span>Sonnet 4.6 · 3 个子智能体在跑</div>
    </div>
  </div>
  <div class="ghost">{ic('plus', 19)}</div>
  <div class="ghost">{ic('more', 19)}</div>
</div>

<div class="thread">
  <div class="day">今天 · 17:42</div>

  <div class="msg user" style="opacity:.55"><div class="bubble">先确认 P2 的海鸥前景没被 B1 的船盖住</div></div>

  <div class="msg ai" style="opacity:.62">
    <p>已核对：船在右下水面，与海鸥实形零重叠，前景图层与上一提交逐字节一致。</p>
  </div>

  <div class="msg user"><div class="bubble">帮我把 launcher 的 M3 资源全换成海鸥那套，再跑一遍全量单测</div></div>

  <div class="msg ai">
    <div class="who"><div class="mini">{bird('a-who', mono='#8FA3A8')}</div><span>RIKKAMINIS</span></div>
    <p>收到。先扫一遍现有资源引用，确认哪些密度要替换，再并行派两个子智能体：一个改资源，一个盯测试。</p>
    <div class="toolcard">
      <div class="hd">{ic('folder', 15)}<span class="nm">glob</span><span class="tag">完成 · 0.4s</span></div>
      <div class="bd"><span class="k">pattern</span> assets/launcher-m3/**/*.png<br><span class="k">结果</span> 34 个文件 <span class="ok">✓</span></div>
    </div>
    <div class="subagents">
      <div class="sa run"><i class="rail"></i><span class="nm">资源替换</span><span class="act">正在写 ic_launcher_foreground…</span><span class="rt">4/8 轮</span></div>
      <div class="sa run"><i class="rail"></i><span class="nm">测试巡检</span><span class="act">run_subagent_tests.sh</span><span class="rt">1:12</span></div>
      <div class="sa"><i class="rail"></i><span class="nm">变更审计</span><span class="act">已结束 · 无越界改动</span><span class="rt">2 轮</span></div>
    </div>
    <p style="margin-top:11px">资源目录已经扫干净了，现在两个子智能体在跑。替换完成我会先把单测结果贴给你，再动 CI。</p>
  </div>
</div>

<div class="composer">
  <div class="cmp-card">
    <div class="ph">问点什么，或长按说话…</div>
    <div class="row">
      <span class="chip on">{ic('spark', 13)} Sonnet 4.6</span>
      <span class="chip">{ic('cpu', 13)} 思考中</span>
      <span class="chip">{ic('folder', 13)} 3 个</span>
      <div class="send">{ic('send', 19, 2)}</div>
    </div>
  </div>
  <div class="hint">子智能体在跑 · 点上方堆栈可展开</div>
</div>
"""

# ------------------------------------------------------------------ drawer
def drawer():
    rows = [
        ("今天", [
            ("会话列表与子智能体堆栈", "子智能体堆栈行改完了，还差 CI", True, True),
            ("launcher M3 → P2 资源替换", "34 个资源，全部替换完成", False, False),
            ("备份包里加子智能体可见性", "commit a1ff1755 · CI success", False, False),
        ]),
        ("昨天", [
            ("海鸥图标 B1 帆影定稿", "安全半径 30.36dp · 圆形零裁切", False, False),
            ("涨停板复盘 12-04", "退潮期 · 仓位 0%", False, False),
        ]),
        ("更早", [
            ("V2 堆栈行两态方案", "收起 30dp + 展开 300dp", False, False),
        ]),
    ]
    out = []
    for g, items in rows:
        out.append(f'<div class="dr-group">{g}</div>')
        for ti, sb, act, pin in items:
            out.append(
                f'<div class="srow{" active" if act else ""}">'
                f'<div class="sq">{ic("layers", 15)}</div>'
                f'<div class="tx"><div class="ti">{ti}</div><div class="sb">{sb}</div></div>'
                + (f'<span class="pin">{ic("pin", 13)}</span>' if pin else '') +
                '</div>'
            )
    return f"""
<div class="drawer">
  <div class="sea"></div>
  <div class="dr-head">
    <div class="dr-brand">
      <div class="mark">{bird('a-dr')}</div>
      <div><div class="t">RikkaMinis</div><div class="s">Seagull Edition</div></div>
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

# ------------------------------------------------------------------ settings
def settings():
    def row(icon, color, bg, ti, sb=None, val=None, badge=None):
        return (
            f'<div class="sr"><div class="tile" style="background:{bg};color:{color}">{ic(icon, 16)}</div>'
            f'<div class="tx"><div class="ti">{ti}</div>' + (f'<div class="sb">{sb}</div>' if sb else '') + '</div>'
            + (f'<span class="badge">{badge}</span>' if badge else '')
            + (f'<span class="val">{val}</span>' if val else '')
            + f'<span class="chev">{ic("chevron", 15)}</span></div>'
        )
    return f"""
<div class="set-head">
  <div class="eyebrow">SETTINGS</div>
  <h2>设置</h2>
  <div class="sub">模型、智能体与外观，都在这一页</div>
</div>
<div class="set-body">
  <div class="sect"><div class="lbl">模型与连接</div><div class="panel">
    {row('layers', '#2C6A79', '#E3EEED', '服务商', 'OpenRouter · 3 个可用', badge='3')}
    {row('bot', '#4A6360', '#EAEFEC', '模型组', '默认 · 快速 · 推理')}
    {row('key', '#8A6A3B', '#F4EEE1', '环境变量', '2 个已设置')}
  </div></div>
  <div class="sect"><div class="lbl">智能体运行时</div><div class="panel">
    {row('spark', '#2C6A79', '#E3EEED', '子智能体', '4 个角色 · 2 个在跑', badge='2')}
    {row('clock', '#4A6360', '#EAEFEC', '定时任务', '每天 08:30 巡检')}
    {row('memory', '#7A5A72', '#F0E9EE', '记忆', 'GLOBAL.md · 今日日志')}
    {row('terminal', '#3F5A63', '#E9EEEF', '沙箱与终端', 'Ubuntu · aarch64')}
  </div></div>
  <div class="sect"><div class="lbl">外观</div><div class="panel">
    {row('palette', '#2C6A79', '#E3EEED', '主题', '潮白', val='跟随系统')}
    {row('sliders', '#4A6360', '#EAEFEC', '聊天菜单', '6 个快捷动作')}
  </div></div>
</div>
<div class="set-foot">RikkaMinis · Seagull Edition · 2026</div>
"""


CSS = """
.a .drawer .sea { height: 300px; }
"""

body = (
    head(
        "CONCEPT A · TIDAL WHITE",
        "潮白 <em>／ Tidal White</em>",
        "把图标的骨瓷白底和墨蓝灰海鸥直接搬进界面：暖白底、极细的沙色描边、"
        "底部一道由浅入深的海水渐变承接输入框。信息密度不动，只换皮肤和呼吸感。",
        [("骨瓷白", "#FBFAF5"), ("沙线", "#E7E4D9"), ("海面", "#D3E4E3"),
         ("浅潮", "#E3EEED"), ("墨蓝", "#2C6A79"), ("深海", "#1E3742")],
    )
    + f'<style>{CSS}</style>'
    + '<div class="stage">'
    + slot('<b>01</b><s></s>聊天 · 子智能体堆栈', phone(chat()))
    + slot('<b>02</b><s></s>会话抽屉', phone(drawer()))
    + slot('<b>03</b><s></s>设置', phone(settings()))
    + '</div>'
)

THEME = "a"
SCREENS = [("聊天 · 子智能体堆栈", chat()), ("会话抽屉", drawer()), ("设置", settings())]
HEADER = head(
    "CONCEPT A · TIDAL WHITE",
    "潮白 <em>／ Tidal White</em>",
    "把图标的骨瓷白底和墨蓝灰海鸥直接搬进界面：暖白底、极细的沙色描边、"
    "底部一道由浅入深的海水渐变承接输入框。信息密度不动，只换皮肤和呼吸感。",
    [("骨瓷白", "#FBFAF5"), ("沙线", "#E7E4D9"), ("海面", "#D3E4E3"),
     ("浅潮", "#E3EEED"), ("墨蓝", "#2C6A79"), ("深海", "#1E3742")],
)
EXTRA_STYLE = CSS
BODY_CLS = "a"

open(os.path.join(os.path.dirname(__file__), "..", "a_tidal_white.html"), "w").write(
    page("潮白 · 海鸥 UI 方案 A", "a.css", "a", body)
)
print("ok")
