import sys, os
sys.path.insert(0, os.path.dirname(__file__))
from common import bird, ic, phone, slot, head, page

DAY = dict(
    tile_teal=("#2E7A82", "#E7EFEC"), tile_slate=("#4F6B70", "#EAEFEC"),
    tile_plum=("#7A5A72", "#F0E9EE"), tile_sand=("#8A6A3B", "#F4EEE1"),
    wm="#16343F", mini="#9BAAA8", cmp_foot="#A 潮白 · B 墨潮 · C 瓷羽",
    theme_sub="瓷羽 · 骨瓷白",
)
NIGHT = dict(
    tile_teal=("#6FC7C9", "#173336"), tile_slate=("#9FB6BA", "#1A2B2F"),
    tile_plum=("#C495B8", "#2B2027"), tile_sand=("#D2B37A", "#2C2619"),
    wm="#BFE6E4", mini="#6C8C8E", cmp_foot="夜色瓷羽 · 22:40 自动切换",
    theme_sub="瓷羽 · 夜釉",
)


# ------------------------------------------------------------------ chat screen
def chat(t):
    return f"""
<div class="topbar">
  <div class="menu">{ic('menu')}</div>
  <div class="titles">
    <div class="k">CONVERSATION</div>
    <div class="t">资源替换与全量回归</div>
    <div class="m">Sonnet 4.6 · 3 个子智能体 · 上下文 61%</div>
  </div>
  <div class="round">{ic('plus', 17)}</div>
  <div class="round">{ic('more', 17)}</div>
</div>

<div class="thread">
  <div class="watermark">{bird('c-wm', mono=t['wm'])}</div>
  <div class="msg user" style="opacity:.5"><div class="bubble">P2 前景别动，只换背景对吧</div></div>
  <div class="msg ai" style="opacity:.58">
    <p>对，海鸥前景和单色层都不动，只替换背景和 legacy PNG。</p>
  </div>
  <div class="msg user"><div class="bubble">图标的船和云都上了，现在把 app 的界面也按海鸥这套重做，先出效果图</div></div>

  <div class="msg ai">
    <div class="who"><div class="mini">{bird('c-who-' + t['wm'], mono=t['mini'])}</div><span>RIKKAMINIS</span></div>
    <p class="big">三版界面都做出来了：<em>潮白</em>是图标原配的暖白，<em>墨潮</em>走深夜海面，<em>瓷羽</em>更克制、更像纸质手册。</p>
    <p>骨架没动 —— 顶栏还是左对齐标题 + 模型行，设置还是分组卡片，只调了底色、描边、圆角和海鸥的出场位置。</p>

    <div class="split">
      <div class="stat ok"><div class="n">1207</div><div class="l">单测全绿</div></div>
      <div class="stat"><div class="n">5/5</div><div class="l">源码守卫</div></div>
      <div class="stat warn"><div class="n">34</div><div class="l">资源待替换</div></div>
    </div>

    <div class="stack">
      <div class="sh">{ic('layers', 13)} 子智能体 <span class="n">2 在跑 · 1 完成</span></div>
      <div class="st run"><i class="dotm"></i><span class="nm">概念稿</span><span class="act">正在渲染三版界面…</span><span class="rt">2/6</span></div>
      <div class="st run"><i class="dotm"></i><span class="nm">资源核对</span><span class="act">比对 P2 母版摘要</span><span class="rt">0:41</span></div>
      <div class="st done"><i class="dotm"></i><span class="nm">取色</span><span class="act">6 个主题色已定</span><span class="rt">3 轮</span></div>
    </div>
  </div>
</div>

<div class="composer">
  <div class="cmp">
    <div class="ph">说说你想先看哪一版…</div>
    <div class="row">
      <span class="chip on">{ic('spark', 12)} Sonnet 4.6</span>
      <span class="chip">{ic('clock', 12)} 61%</span>
      <span class="chip">{ic('layers', 12)} 标准</span>
      <div class="send">{ic('send', 18, 2)}</div>
    </div>
  </div>
  <div class="foot">{t['cmp_foot']}</div>
</div>
"""


# ------------------------------------------------------------------ drawer
def drawer(t):
    groups = [
        ("今天", [
            ("资源替换与全量回归", "3 个子智能体 · 2 在跑", True),
            ("海鸥 UI 三版概念稿", "潮白 / 墨潮 / 瓷羽", False),
            ("备份包里的子智能体", "a1ff1755 · CI success", False),
        ]),
        ("昨天", [
            ("B1 帆影图标定稿", "安全半径 30.36dp", False),
            ("涨停板复盘 12-04", "退潮期 · 仓位 0%", False),
        ]),
        ("更早", [
            ("V2 堆栈行两态", "收起 30dp + 展开 300dp", False),
            ("agent 优化第二批", "CI 47214239563 success", False),
        ]),
    ]
    out = []
    for g, items in groups:
        out.append(f'<div class="dr-group"><b>{g}</b><s></s></div>')
        for ti, sb, act in items:
            out.append(
                f'<div class="srow{" active" if act else ""}">'
                + ('<i class="tick"></i>' if act else '')
                + f'<div class="tx"><div class="ti">{ti}</div><div class="sb">{sb}</div></div></div>'
            )
    return f"""
<div class="drawer">
  <div class="art">{bird('c-art-' + t['wm'], mono=t['wm'])}</div>
  <div class="dr-head">
    <div class="k">RikkaMinis</div>
    <h3>会话</h3>
    <div class="s">18 段对话 · 最近更新 2 分钟前</div>
    <div class="dr-actions">
      <div class="b primary">{ic('plus', 15)} 新建</div>
      <div class="b">{ic('search', 15)} 搜索</div>
    </div>
  </div>
  <div class="dr-list">{''.join(out)}</div>
  <div class="dr-stat">
    <div><b>18</b><span>会话</span></div>
    <div><b>4</b><span>智能体</span></div>
    <div><b>1.2M</b><span>tokens 本月</span></div>
  </div>
  <div class="dr-foot">
    <span class="fb">设置</span><span class="fb">记忆</span><span class="fb">终端</span>
    <span class="sp"></span><span class="ver">v2.4.0</span>
  </div>
</div>
"""


# ------------------------------------------------------------------ settings
def settings(t):
    def row(icon, colors, ti, sb=None, val=None, badge=None):
        color, bg = colors
        return (
            f'<div class="sr"><div class="tile" style="background:{bg};color:{color}">{ic(icon, 15)}</div>'
            f'<div class="tx"><div class="ti">{ti}</div>' + (f'<div class="sb">{sb}</div>' if sb else '') + '</div>'
            + (f'<span class="badge">{badge}</span>' if badge else '')
            + (f'<span class="val">{val}</span>' if val else '')
            + f'<span class="chev">{ic("chevron", 14)}</span></div>'
        )
    return f"""
<div class="set-head">
  <div class="k">PREFERENCES</div>
  <h3>设置</h3>
</div>
<div class="set-body">
  <div class="sect"><div class="lbl">外观<s></s></div><div class="card">
    {row('palette', t['tile_teal'], '主题', t['theme_sub'], val='跟随日落')}
    {row('spark', t['tile_sand'], '强调色', '海鸥墨蓝', val='墨蓝')}
    {row('layers', t['tile_slate'], '字体', '衬线标题 + 无衬线正文', val='衬线')}
  </div></div>
  <div class="sect"><div class="lbl">智能体<s></s></div><div class="card">
    {row('bot', t['tile_teal'], '子智能体', '4 个角色', badge='2 在跑')}
    {row('clock', t['tile_slate'], '定时任务', '每天 08:30 巡检')}
    {row('memory', t['tile_plum'], '记忆', 'GLOBAL.md · 今日')}
  </div></div>
  <div class="sect"><div class="lbl">模型<s></s></div><div class="card">
    {row('layers', t['tile_teal'], '服务商', 'OpenRouter · 3 个', badge='3')}
    {row('key', t['tile_sand'], '环境变量', '2 个已设置')}
  </div></div>
  <div class="sect"><div class="lbl">关于<s></s></div><div class="card">
    {row('shield', t['tile_slate'], '隐私与沙箱', '本地 Alpine · 无遥测')}
    {row('download', t['tile_plum'], '更新', 'v2.4.0 · 已是最新', val='检查')}
  </div></div>
</div>
<div class="set-foot">RikkaMinis · Porcelain Feather · 2026</div>
"""


DAY_HEADER = head(
    "CONCEPT C · PORCELAIN FEATHER",
    "瓷羽 <em>／ Porcelain Feather</em>",
    "最克制的一版：跟图标同一套骨瓷白，卡片像压印在纸上的浅浮雕，标题用衬线体，"
    "海鸥只作为背景水印出现。适合长时间读长回答和代码的人。",
    [("骨瓷", "#F4F2EC"), ("纸白", "#FBFAF6"), ("沙线", "#E9E5D9"),
     ("瓷青", "#E7EFEC"), ("墨青", "#2E7A82"), ("深墨", "#16343F")],
)
NIGHT_HEADER = head(
    "CONCEPT C · PORCELAIN NIGHT",
    "瓷羽 · 夜 <em>／ Midnight Celadon</em>",
    "同一套瓷羽的夜釉：底子换成青黛近黑，卡片抬到 #182124，强调色从墨青提亮成潮青，"
    "衬线标题和沙线描边全部保留。海鸥水印在暗底上升一点透明度，够看见但不抢字。",
    [("夜瓷", "#101719"), ("卡面", "#182124"), ("夜线", "#253033"),
     ("夜瓷青", "#1C2E33"), ("潮青", "#6FC7C9"), ("夜墨", "#E8EFEE")],
)

THEME = "c"
SCREENS = [("聊天 · 衬线标题", chat(DAY)), ("会话画册", drawer(DAY)), ("设置", settings(DAY))]
SCREENS_NIGHT = [("聊天 · 夜釉", chat(NIGHT)), ("会话画册", drawer(NIGHT)), ("设置", settings(NIGHT))]
HEADER = DAY_HEADER
EXTRA_STYLE = ""
BODY_CLS = "c"

day_body = DAY_HEADER + '<div class="stage">' + (
    slot('<b>01</b><s></s>聊天 · 衬线标题', phone(chat(DAY)))
    + slot('<b>02</b><s></s>会话画册', phone(drawer(DAY)))
    + slot('<b>03</b><s></s>设置', phone(settings(DAY)))
) + '</div>'

night_body = NIGHT_HEADER + '<div class="stage">' + (
    slot('<b>01</b><s></s>聊天 · 夜釉', phone(chat(NIGHT)))
    + slot('<b>02</b><s></s>会话画册', phone(drawer(NIGHT)))
    + slot('<b>03</b><s></s>设置', phone(settings(NIGHT)))
) + '</div>'

here = os.path.dirname(__file__)
open(os.path.join(here, "..", "c_porcelain.html"), "w").write(
    page("瓷羽 · 海鸥 UI 方案 C", "c.css", "c", day_body)
)
open(os.path.join(here, "..", "c_porcelain_night.html"), "w").write(
    page("瓷羽·夜 · 海鸥 UI 方案 C 夜间", "c.css", "c night on-dark", night_body)
)
print("ok")
