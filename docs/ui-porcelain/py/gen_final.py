"""Final delivery sheet: chosen concept C, day glaze on top, night glaze below."""
import sys, os
sys.path.insert(0, os.path.dirname(__file__))
from common import page

sys.argv = ["x"]
import gen_c as C

day_row = "".join(
    f'<div class="cell"><div class="cap"><b>{i:02d}</b><s></s>{label}</div>{C.phone(markup)}</div>'
    for i, (label, markup) in enumerate(C.SCREENS, 1)
)
night_row = "".join(
    f'<div class="cell"><div class="cap"><b>{i:02d}</b><s></s>{label}</div>'
    + C.phone(markup).replace('class="phone ', 'class="phone c night ')
    + '</div>'
    for i, (label, markup) in enumerate(C.SCREENS_NIGHT, 1)
)
content = f"""
<div class="wrap">
  <div class="hd">
    <div class="eb">RIKKAMINIS · UI REDESIGN · SELECTED</div>
    <h1>瓷羽 <em>／ Porcelain Feather</em></h1>
    <p>选定方案 C。骨瓷白打底、海鸥墨蓝作强调、衬线标题配无衬线正文，海鸥只做水印不抢内容。
    一套皮肤两副釉色：日间骨瓷白，夜间青黛夜釉，切换只换色板不换结构。</p>
    <div class="meta">
      <span><b>骨架</b> 沿用现有 Compose 结构，不动导航与数据层</span>
      <span><b>落地</b> MinisTheme / ChatPalette 扩一套 Porcelain 色板</span>
    </div>
  </div>

  <div class="band">
    <div class="band-h"><span class="t">日间</span><span class="s">BONE CHINA · #F4F2EC</span>
      <div class="sws">
        <i style="background:#F4F2EC"></i><i style="background:#FBFAF6"></i><i style="background:#E9E5D9"></i>
        <i style="background:#E7EFEC"></i><i style="background:#2E7A82"></i><i style="background:#16343F"></i>
      </div>
    </div>
    <div class="row">{day_row}</div>
  </div>

  <div class="band night">
    <div class="band-h"><span class="t">夜间</span><span class="s">MIDNIGHT CELADON · #101719</span>
      <div class="sws">
        <i style="background:#101719"></i><i style="background:#182124"></i><i style="background:#253033"></i>
        <i style="background:#1C2E33"></i><i style="background:#6FC7C9"></i><i style="background:#E8EFEE"></i>
      </div>
    </div>
    <div class="row">{night_row}</div>
  </div>

  <div class="ft">
    <span><b>页数</b> 聊天 / 会话画册 / 设置，日夜各一套共 6 屏</span>
    <span><b>图标</b> 沿用 P2 逸白 + B1 帆影，未重绘</span>
    <span><b>下一步</b> 按这套色板改 Theme.kt / ChatColors.kt，逐屏接线</span>
  </div>
</div>
"""

css = """
body.fin { background:#EDE9DF; padding: 30px 26px 34px; min-width: 0; }
.wrap { max-width: 1250px; margin: 0 auto; }
.hd .eb { font-size:9.5px; letter-spacing:.24em; color:#9A9484; font-weight:700; }
.hd h1 { font-family:"Noto Serif CJK SC",serif; font-size:32px; font-weight:700; margin-top:8px; letter-spacing:.01em; }
.hd h1 em { font-style:normal; font-weight:400; opacity:.4; }
.hd p { font-size:12px; line-height:1.75; color:#6B685C; margin-top:9px; max-width:660px; }
.hd .meta { display:flex; gap:24px; flex-wrap:wrap; margin-top:11px; font-size:10.5px; color:#8A8577; }
.hd .meta b { color:#4C4A42; margin-right:5px; }
.band { margin-top:22px; border-radius:22px; padding:16px 18px 20px; background:#F5F2EA; box-shadow: inset 0 0 0 1px #DFDACE; }
.band.night { background:#0D1416; box-shadow: inset 0 0 0 1px #1B2A2D; }
.band-h { display:flex; align-items:center; gap:12px; padding:0 4px 14px; }
.band-h .t { font-family:"Noto Serif CJK SC",serif; font-size:15px; font-weight:700; letter-spacing:.04em; }
.band-h .s { font-size:8.5px; letter-spacing:.18em; color:#A39C8C; }
.night .band-h .t { color:#E8EFEE; } .night .band-h .s { color:#5E787D; }
.band-h .sws { margin-left:auto; display:flex; gap:5px; }
.band-h .sws i { width:20px; height:12px; border-radius:4px; box-shadow: inset 0 0 0 1px rgba(0,0,0,.12); }
.row { display:flex; gap:20px; justify-content:center; align-items:flex-start; }
.cell { display:flex; flex-direction:column; gap:9px; align-items:center; }
.cell .cap { font-size:9.5px; letter-spacing:.14em; color:#8F8A7B; display:flex; align-items:center; gap:7px; font-weight:600; }
.night .cell .cap { color:#5E787D; }
.cell .cap b { font-weight:700; color:#5A574C; } .night .cell .cap b { color:#9DB3B6; }
.cell .cap s { width:14px; height:1px; background:currentColor; opacity:.5; text-decoration:none; }
.ft { margin-top:20px; display:flex; gap:26px; flex-wrap:wrap; border-top:1px solid #D9D4C6; padding-top:12px; font-size:10.5px; color:#7C786B; }
.ft b { color:#4C4A42; }
@media (max-width: 1310px) {
  .row { flex-wrap:wrap; }
}
"""

html = f"""<!doctype html>
<html lang="zh-Hans"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>瓷羽 · 日间与夜间</title>
<link rel="stylesheet" href="css/base.css"><link rel="stylesheet" href="css/c.css">
<style>{css}</style></head>
<body class="pres fin"><div class="c">{content}</div></body></html>"""

here = os.path.dirname(__file__)
open(os.path.join(here, "..", "index.html"), "w").write(html)
print("final ok", len(html))
