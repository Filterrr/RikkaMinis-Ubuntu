"""Overview sheet: three concepts side by side, one screen each."""
import sys, os
sys.path.insert(0, os.path.dirname(__file__))
from common import bird, ic, page

sys.argv = ["x"]
import gen_a, gen_b, gen_c

CONCEPTS = [
    ("A", "潮白", "TIDAL WHITE", "暖白骨瓷 + 墨蓝灰海鸥，直接沿用图标配色",
     gen_a, "a", "", ["#FBFAF5", "#E7E4D9", "#D3E4E3", "#E3EEED", "#2C6A79", "#1E3742"]),
    ("B", "墨潮", "DEEP TIDE", "深夜海面 + 潮青反光，深色优先",
     gen_b, "b", "on-dark", ["#0C1519", "#122127", "#1A2C32", "#143034", "#7FD6D6", "#E9F1F1"]),
    ("C", "瓷羽", "PORCELAIN FEATHER", "骨瓷纸感 + 衬线标题，最克制",
     gen_c, "c", "", ["#F4F2EC", "#FBFAF6", "#E9E5D9", "#E7EFEC", "#2E7A82", "#16343F"]),
]

cards = []
for tag, zh, en, desc, mod, cls, extra, chips in CONCEPTS:
    label, markup = mod.SCREENS[0]
    sw = "".join(f'<i style="background:{c}"></i>' for c in chips)
    cards.append(f"""
<div class="cc {extra}">
  <div class="cc-head">
    <div class="cc-tag">方案 {tag}</div>
    <div class="cc-zh">{zh}</div>
    <div class="cc-en">{en}</div>
    <div class="cc-desc">{desc}</div>
    <div class="cc-chips">{sw}</div>
  </div>
  <div class="cc-phone {cls}">{mod.phone(markup)}</div>
</div>""")

content = f"""
<div class="ov-head">
  <div>
    <div class="pres-eyebrow">RIKKAMINIS · UI REDESIGN</div>
    <h1>海鸥 <em>／ 三套界面方向</em></h1>
    <div class="pres-sub">沿用已定稿的 P2「逸白」海鸥（骨瓷白底 · 墨蓝灰飞鸟 · B1 帆影）。
    三套骨架完全一致 —— 顶栏左对齐标题、模型副行、子智能体堆栈、分组设置卡片 —— 只换材质、配色与海鸥出场方式。
    先看方向，选定后我再按选中的那套逐页落地成 Compose。</div>
  </div>
</div>
<div class="ov-stage">{''.join(cards)}</div>
<div class="ov-foot">
  <span><b>共同改动</b> 图标 / 品牌字 / 顶栏 / 输入框 / 会话抽屉 / 设置分组</span>
  <span><b>未改动</b> 数据层 · 导航结构 · 子智能体逻辑</span>
</div>
"""

css = """
body.ov { background:#E9E5DC; padding: 34px 30px 40px; min-width: 0; }
.ov-head { max-width: 1300px; margin: 0 auto 22px; }
.ov-head h1 { font-family:"Noto Serif CJK SC",serif; font-size:34px; font-weight:700; }
.ov-head h1 em { font-style:normal; opacity:.4; font-weight:400; }
.ov-stage { display:grid; grid-template-columns: repeat(3, 404px); gap:26px; justify-content:center;
  align-items:start; max-width:1300px; margin:0 auto; }
.cc { border-radius: 28px; padding: 16px 7px 12px; background:#F3F0E8; box-shadow: inset 0 0 0 1px #DFDACE; }.cc.on-dark { background:#101A1F; box-shadow: inset 0 0 0 1px #1E2E34; }
.cc-head { padding: 4px 14px 14px; }
.cc-tag { font-size:9px; letter-spacing:.2em; color:#A39C8C; font-weight:700; }
.on-dark .cc-tag { color:#5D757B; }
.cc-zh { font-family:"Noto Serif CJK SC",serif; font-size:23px; font-weight:700; margin-top:5px; line-height:1.15; }
.on-dark .cc-zh { color:#E9F1F1; }
.cc-en { font-size:8.5px; letter-spacing:.2em; color:#A39C8C; margin-top:4px; font-weight:600; }
.on-dark .cc-en { color:#5D757B; }
.cc-desc { font-size:10.5px; line-height:1.6; color:#6F6B5E; margin-top:7px; }
.on-dark .cc-desc { color:#8FA5A9; }
.cc-chips { display:flex; gap:5px; margin-top:10px; }
.cc-chips i { width:22px; height:12px; border-radius:4px; box-shadow: inset 0 0 0 1px rgba(0,0,0,.1); }
.cc-phone { display:flex; justify-content:center; }
.cc-phone .phone { box-shadow: 0 18px 40px -22px rgba(18,32,39,.5), 0 0 0 1px rgba(18,32,39,.09); }
.cc-phone.on-dark .phone { box-shadow: 0 20px 44px -22px rgba(0,0,0,.9), 0 0 0 1px rgba(140,220,225,.2); }
.ov-foot { max-width:1300px; margin:20px auto 0; display:flex; gap:26px; flex-wrap:wrap;
  font-size:10.5px; color:#7C786B; border-top:1px solid #D9D4C6; padding-top:12px; }
.ov-foot b { color:#4C4A42; }
@media (max-width: 1299px) { body.ov { padding:22px 12px 30px; } .ov-stage { grid-template-columns: minmax(0,404px); } }
"""

html = f"""<!doctype html>
<html lang="zh-Hans"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>海鸥 UI · 三套方向总览</title>
<link rel="stylesheet" href="css/base.css">
<link rel="stylesheet" href="css/a.css"><link rel="stylesheet" href="css/b.css"><link rel="stylesheet" href="css/c.css">
<style>{css}</style></head>
<body class="pres ov">{content}</body></html>"""

open(os.path.join(os.path.dirname(__file__), "..", "index.html"), "w").write(html)
print("overview ok", len(html))
