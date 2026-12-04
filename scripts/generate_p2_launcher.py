#!/usr/bin/env python3
"""Generate/check P2 Yi Bai launcher resources from native lossless PNG masters.
Run: python3 scripts/generate_p2_launcher.py [--check] [--preview DIRECTORY]
Only Pillow is needed; builds consume checked-in Android PNG/XML resources.
"""
from __future__ import annotations
import argparse,hashlib,io,json,math
from pathlib import Path
from PIL import Image,ImageDraw

ROOT=Path(__file__).resolve().parents[1]
RES=ROOT/'src/android/app/src/main/res'
MASTERS=ROOT/'assets/launcher-p2'
DENSITIES={'mdpi':1.,'hdpi':1.5,'xhdpi':2.,'xxhdpi':3.,'xxxhdpi':4.}
ANDROID='http://schemas.android.com/apk/res/android'
ADAPTIVE='''<?xml version="1.0" encoding="utf-8"?>
<!-- [launcher-p2] P2 逸白：骨瓷白底、墨蓝灰海鸥。日夜固定同一图标。
     前景保留真实 alpha，不带底板；主题图标沿用同一三路径剪影。 -->
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@mipmap/ic_launcher_background" />
    <foreground android:drawable="@mipmap/ic_launcher_foreground" />
    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />
</adaptive-icon>
'''

def png_bytes(image):
    b=io.BytesIO();image.save(b,format='PNG',compress_level=9);return b.getvalue()
def sha(data):return hashlib.sha256(data).hexdigest()
def manifest():
    m=json.loads((MASTERS/'manifest.json').read_text(encoding='utf-8'))
    assert m['selected']=='P2' and m['native_pixels']==1536
    for name,digest in m['native_files_sha256'].items():
        assert sha((MASTERS/name).read_bytes())==digest,'Native master changed: '+name
    assert sha((MASTERS/'p2_preview_1024.png').read_bytes())==m['source_preview_sha256']
    return m

def foreground(master,size):
    width=round(size*72/108);tile=master.resize((width,width),Image.Resampling.LANCZOS)
    out=Image.new('RGBA',(size,size));at=(size-width)//2
    # 真alpha合成，不能paste(tile,mask=tile)把半透明阴影alpha再平方。
    out.alpha_composite(tile,(at,at));return out

def background(master,size):
    # 中央72dp沿用选定背景；外沿只延展边缘，不把底板硬塞进foreground。
    width=round(size*72/108);tile=master.convert('RGB').resize((width,width),Image.Resampling.LANCZOS)
    start=(size-width)//2;end=start+width;tail=size-end
    out=Image.new('RGB',(size,size));out.paste(tile,(start,start))
    out.paste(tile.crop((0,0,width,1)).resize((width,start)),(start,0))
    out.paste(tile.crop((0,width-1,width,width)).resize((width,tail)),(start,end))
    out.paste(tile.crop((0,0,1,width)).resize((start,width)),(0,start))
    out.paste(tile.crop((width-1,0,width,width)).resize((tail,width)),(end,start))
    for xy,point,extent in [((0,0),(0,0),(start,start)),((end,0),(width-1,0),(tail,start)),
                            ((0,end),(0,width-1),(start,tail)),((end,end),(width-1,width-1),(tail,tail))]:
        out.paste(Image.new('RGB',extent,tile.getpixel(point)),xy)
    return out

def mask_for(size,kind):
    m=Image.new('L',(size,size));d=ImageDraw.Draw(m)
    if kind=='circle':d.ellipse((0,0,size-1,size-1),fill=255)
    elif kind=='squircle':
        pts=[];r=(size-1)/2
        for i in range(1000):
            t=i/1000*math.tau;c=math.cos(t);s=math.sin(t)
            pts.append((r+r*math.copysign(abs(c)**.5,c),r+r*math.copysign(abs(s)**.5,s)))
        d.polygon(pts,fill=255)
    else:d.rounded_rectangle((0,0,size-1,size-1),radius=round(size*.235),fill=255)
    return m

def mono_xml(m):
    g=m['geometry'];t=g['source_transform'];scale=t['scale']*72/1024
    x=18+t['translate_x']*72/1024;y=18+t['translate_y']*72/1024
    paths='\n'.join(f'        <path android:fillColor="#FFFFFFFF" android:pathData="{p}" />' for p in g['paths'])
    return f'''<?xml version="1.0" encoding="utf-8"?>
<!-- [launcher-p2] 同一海鸥轮廓；系统主题图标自行着色，不保留彩色渐变。 -->
<vector xmlns:android="{ANDROID}" android:width="108dp" android:height="108dp"
    android:viewportWidth="108" android:viewportHeight="108">
    <group android:scaleX="{scale:.12f}" android:scaleY="{scale:.12f}"
        android:translateX="{x:.12f}" android:translateY="{y:.12f}">
{paths}
    </group>
</vector>
'''

def generate():
    m=manifest();fgmaster=Image.open(MASTERS/'p2_foreground_1536.png').convert('RGBA')
    bgmaster=Image.open(MASTERS/'p2_background_1536.png').convert('RGB')
    preview=Image.open(MASTERS/'p2_preview_1024.png').convert('RGBA')
    payload={};visuals={}
    # 不偷改用户选定的白底：两个模式全部像素一致，防止-night限定符翻出旧M3。
    for mode in ('day','night'):
        for density,factor in DENSITIES.items():
            q=f'mipmap-{"night-" if mode=="night" else ""}{density}';size=round(108*factor)
            payload[f'{q}/ic_launcher_foreground.png']=png_bytes(foreground(fgmaster,size))
            payload[f'{q}/ic_launcher_background.png']=png_bytes(background(bgmaster,size))
            payload[f'{q}/ic_launcher.png']=png_bytes(preview.resize((round(48*factor),)*2,Image.Resampling.LANCZOS))
        q=f'mipmap-{"night-" if mode=="night" else ""}anydpi-v26';payload[f'{q}/ic_launcher.xml']=ADAPTIVE.encode()
        # 用实际最高密度Android图层合成遮罩预览，不拿母版代替适配结果。
        sample=Image.alpha_composite(background(bgmaster,432).convert('RGBA'),foreground(fgmaster,432)).crop((72,72,360,360))
        for kind in ['circle','squircle','roundrect']:
            im=sample.copy();im.putalpha(mask_for(im.width,kind));visuals[f'launcher_{mode}_{kind}.png']=im.resize((512,512),Image.Resampling.LANCZOS)
    payload['drawable/ic_launcher_monochrome.xml']=mono_xml(m).encode()
    mono=Image.open(MASTERS/'p2_mono_1536.png').convert('RGBA')
    payload['drawable-nodpi/ic_launcher_monochrome.png']=png_bytes(foreground(mono,432))
    meta={'selected':'P2','appearance':'fixed bone-white/ink-blue in day and night',
          'adaptive_canvas_dp':108,'visible_canvas_dp':72,'safe_radius_dp':33,
          'native_master_pixels':1536,'foreground':'real RGBA alpha, no background thresholding',
          'geometry':m['geometry'],'files':{}}
    for name,data in sorted(payload.items()):
        record={'sha256':sha(data)}
        if name.endswith('.png'):
            im=Image.open(io.BytesIO(data));record.update(width=im.width,height=im.height,mode=im.mode)
        meta['files'][name]=record
    return payload,meta,visuals

def apply(check=False,preview=None):
    payload,meta,visuals=generate();bad=[]
    for name,data in payload.items():
        target=RES/name
        if check:
            if not target.is_file() or target.read_bytes()!=data:bad.append(name)
        else:target.parent.mkdir(parents=True,exist_ok=True);target.write_bytes(data)
    metadata=MASTERS/'android_resources.json'
    content=json.dumps(meta,ensure_ascii=False,indent=2)+'\n'
    if check:
        if not metadata.is_file() or metadata.read_text()!=content:bad.append('android_resources.json')
    else:metadata.write_text(content)
    if bad:raise SystemExit('P2 resource mismatch: '+', '.join(bad))
    if preview:
        preview.mkdir(parents=True,exist_ok=True)
        for name,im in visuals.items():im.save(preview/name,format='PNG',compress_level=9)
    print(f'P2 {"CHECK PASS" if check else "GENERATED"}: {len(payload)} resources, native1536, fixed day/night, matching monochrome')

if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('--check',action='store_true');p.add_argument('--preview',type=Path)
    a=p.parse_args();apply(a.check,a.preview)
