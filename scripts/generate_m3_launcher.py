#!/usr/bin/env python3
"""Generate/check Android M3 launcher resources from native lossless masters.
Run from anywhere: python3 scripts/generate_m3_launcher.py [--check]
Pillow is only required for generation/checking; Android builds use checked-in PNGs.
"""
from __future__ import annotations
import argparse, hashlib, io, json, math
from pathlib import Path
from PIL import Image, ImageDraw

ROOT=Path(__file__).resolve().parents[1]
RES=ROOT/'src/android/app/src/main/res'
MASTERS=ROOT/'assets/launcher-m3'
DENSITIES={'mdpi':1.,'hdpi':1.5,'xhdpi':2.,'xxhdpi':3.,'xxxhdpi':4.}
# 圆形安全区半径33dp；实体占29.5dp，给右侧投影和系统动效留余量。
DP_PER_DESIGN=29.5/337.
MASTER_DP=1024*DP_PER_DESIGN
ANDROID='http://schemas.android.com/apk/res/android'
ADAPTIVE='''<?xml version="1.0" encoding="utf-8"?>
<!-- [launcher-m3] M3 冷暖陶瓷地图。无损PNG，左侧受光、右侧投影。
     昼夜用同名资源 + -night 目录，禁止文件名带连字符。
     前景是纯透明双弧，不带预览底板；单色层只保留对应双弧轮廓。 -->
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@mipmap/ic_launcher_background" />
    <foreground android:drawable="@mipmap/ic_launcher_foreground" />
    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />
</adaptive-icon>
'''


def png_bytes(image):
    buf=io.BytesIO();image.save(buf,format='PNG',compress_level=9)
    return buf.getvalue()


def foreground(master,size):
    width=round(size*MASTER_DP/108)
    tile=master.resize((width,width),Image.Resampling.LANCZOS)
    result=Image.new('RGBA',(size,size))
    # alpha_composite不能用paste(tile,mask=tile)：后者会把半透明阴影的alpha平方。
    at=(size-width)//2
    result.alpha_composite(tile,(at,at))
    return result


def compose(fg,bg):return Image.alpha_composite(bg.convert('RGBA'),fg)


def crop_visible(image):
    size=image.width;start=round(size*18/108);end=round(size*90/108)
    return image.crop((start,start,end,end))


def mask_for(size,kind):
    mask=Image.new('L',(size,size));d=ImageDraw.Draw(mask)
    if kind=='circle':d.ellipse((0,0,size-1,size-1),fill=255)
    elif kind=='squircle':
        pts=[];r=(size-1)/2
        for i in range(1000):
            t=i/1000*math.tau;c=math.cos(t);s=math.sin(t)
            pts.append((r+r*math.copysign(abs(c)**.5,c),r+r*math.copysign(abs(s)**.5,s)))
        d.polygon(pts,fill=255)
    else:d.rounded_rectangle((0,0,size-1,size-1),radius=round(size*.22),fill=255)
    return mask


def mono_xml():
    lines=[]
    for radius,start,sweep in [(300,140,300),(213,330,275)]:
        r=radius*DP_PER_DESIGN
        point=lambda a:(54+r*math.cos(math.radians(a)),54+r*math.sin(math.radians(a)))
        a,b=point(start),point(start+sweep)
        lines.append(f'''    <path android:pathData="M {a[0]:.6f},{a[1]:.6f} A {r:.6f},{r:.6f} 0 1 1 {b[0]:.6f},{b[1]:.6f}"
        android:strokeColor="#FFFFFFFF" android:strokeWidth="{74*DP_PER_DESIGN:.6f}"
        android:strokeLineCap="round" android:fillColor="#00000000" />''')
    return f'''<?xml version="1.0" encoding="utf-8"?>
<!-- [launcher-m3] M3 对应单色双弧，108dp画布，实体半径29.5dp。
     开口与彩色母版完全一致：外140°/300°、内330°/275°（屏幕顺时针）。
     地图边界仅是同一实体内的分色，不挖穿剪影，主题图标保留双弧识别。 -->
<vector xmlns:android="{ANDROID}" android:width="108dp" android:height="108dp"
    android:viewportWidth="108" android:viewportHeight="108">
{chr(10).join(lines)}
</vector>
'''


def mono_png():
    size=1728;scale=size/108
    alpha=Image.new('L',(size,size));d=ImageDraw.Draw(alpha)
    width=74*DP_PER_DESIGN*scale;cx=cy=size/2
    for radius,start,sweep in [(300,140,300),(213,330,275)]:
        r=radius*DP_PER_DESIGN*scale
        # 等距离采样圆头保持以r为中心，别用内收的ImageDraw.arc叠出双重轮廓。
        for a in [start+i*sweep/1800 for i in range(1801)]:
            x=cx+r*math.cos(math.radians(a));y=cy+r*math.sin(math.radians(a))
            d.ellipse((x-width/2,y-width/2,x+width/2,y+width/2),fill=255)
    result=Image.new('RGBA',(size,size),'white');result.putalpha(alpha)
    return result.resize((432,432),Image.Resampling.LANCZOS)


def generate():
    payload={};visuals={};meta={'selected':'M3','adaptive_canvas_dp':108,
        'safe_circle_radius_dp':33,'solid_radius_dp':29.5,'master_canvas_dp':MASTER_DP,
        'foreground':'RGBA alpha retained, no background thresholding','files':{}}
    for mode in ('day','night'):
        fgmaster=Image.open(MASTERS/f'm3_{mode}_foreground_2048.png').convert('RGBA')
        bgmaster=Image.open(MASTERS/f'm3_{mode}_background_2048.png').convert('RGB')
        for density,factor in DENSITIES.items():
            q=f'mipmap-{"night-" if mode=="night" else ""}{density}'
            size=round(108*factor)
            fg=foreground(fgmaster,size);bg=bgmaster.resize((size,size),Image.Resampling.LANCZOS)
            payload[f'{q}/ic_launcher_foreground.png']=png_bytes(fg)
            payload[f'{q}/ic_launcher_background.png']=png_bytes(bg)
            # Legacy also uses the adaptive visible crop, so they aren't different logos/sizes.
            fglarge=foreground(fgmaster,1080);bglarge=bgmaster.resize((1080,1080),Image.Resampling.LANCZOS)
            visible=crop_visible(compose(fglarge,bglarge))
            visible.putalpha(mask_for(visible.width,'roundrect'))
            legacy=visible.resize((round(48*factor),round(48*factor)),Image.Resampling.LANCZOS)
            payload[f'{q}/ic_launcher.png']=png_bytes(legacy)
        q=f'mipmap-{"night-" if mode=="night" else ""}anydpi-v26'
        payload[f'{q}/ic_launcher.xml']=ADAPTIVE.encode()
        sample=crop_visible(compose(foreground(fgmaster,1080),bgmaster.resize((1080,1080),Image.Resampling.LANCZOS)))
        for kind in ['circle','squircle','roundrect']:
            im=sample.copy();im.putalpha(mask_for(im.width,kind))
            visuals[f'launcher_{mode}_{kind}.png']=im.resize((512,512),Image.Resampling.LANCZOS)
    payload['drawable/ic_launcher_monochrome.xml']=mono_xml().encode()
    payload['drawable-nodpi/ic_launcher_monochrome.png']=png_bytes(mono_png())
    for name,data in sorted(payload.items()):
        record={'sha256':hashlib.sha256(data).hexdigest()}
        if name.endswith('.png'):
            im=Image.open(io.BytesIO(data));record.update(width=im.width,height=im.height,mode=im.mode)
        meta['files'][name]=record
    return payload,meta,visuals


def apply(check=False,preview=None):
    if (ROOT/'assets/launcher-p2/manifest.json').is_file():
        raise SystemExit('M3 is archived; active launcher is P2. Run scripts/generate_p2_launcher.py instead.')
    payload,meta,visuals=generate();bad=[]
    for name,data in payload.items():
        target=RES/name
        if check:
            if not target.is_file():bad.append(name+' missing');continue
            if name.endswith('.png'):
                actual=Image.open(target);expected=Image.open(io.BytesIO(data))
                if (actual.size,actual.mode,actual.tobytes())!=(expected.size,expected.mode,expected.tobytes()):bad.append(name+' pixels differ')
            elif target.read_bytes()!=data:bad.append(name+' content differs')
        else:
            target.parent.mkdir(parents=True,exist_ok=True);target.write_bytes(data)
    if bad:raise SystemExit('M3 resource mismatch: '+', '.join(bad))
    if not check:(MASTERS/'android_resources.json').write_text(json.dumps(meta,ensure_ascii=False,indent=2)+'\n')
    if preview:
        preview.mkdir(parents=True,exist_ok=True)
        for name,im in visuals.items():im.save(preview/name,format='PNG',compress_level=9)
    print(f'M3 {"CHECK PASS" if check else "GENERATED"}: {len(payload)} resources; native PNG masters; safe circle29.5/33dp')


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--check',action='store_true')
    parser.add_argument('--preview',type=Path)
    args=parser.parse_args();apply(args.check,args.preview)
