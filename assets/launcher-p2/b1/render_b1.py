#!/usr/bin/env python3
"""Re-render the approved B1 "帆影" native 1536px artwork. Requires Pillow, NumPy, rsvg-convert.
The checked-in PNGs are the release inputs; Android builds need no renderer.
Run: python3 assets/launcher-p2/b1/render_b1.py [--check]
"""
from pathlib import Path
from io import BytesIO
import argparse,json,subprocess
import numpy as np
from PIL import Image,ImageDraw,ImageFilter,ImageChops

ROOT=Path(__file__).resolve().parent
MASTERS=ROOT.parent
N=1536;S=N/1024

def rgb(h):return np.array([int(h[i:i+2],16) for i in (1,3,5)],np.float32)
def pathmask(d):
    svg=f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1024 1024"><path d="{d}" fill="white"/></svg>'
    r=subprocess.run(['rsvg-convert','-w',str(N),'-h',str(N)],input=svg.encode(),capture_output=True,check=True)
    return Image.open(BytesIO(r.stdout)).convert('RGBA').getchannel('A')
def shifted(m,dx,dy):
    o=Image.new('L',m.size);o.paste(m,(round(dx*S),round(dy*S)));return o
def tint(m,c,opacity=1):
    o=Image.new('RGBA',m.size,c);o.putalpha(m.point(lambda v:round(v*opacity)));return o
def gradient(m,a,b,y0,y1):
    y=np.arange(N,dtype=np.float32)/S
    t=np.clip((y-y0)/(y1-y0),0,1)
    c=rgb(a)[None,:]*(1-t[:,None])+rgb(b)[None,:]*t[:,None]
    p=np.broadcast_to(c[:,None,:],(N,N,3)).astype('uint8')
    return Image.fromarray(np.dstack((p,np.asarray(m))))

def surface(p,m):
    y,x=np.mgrid[0:N,0:N].astype(np.float32)
    bx0,by0,bx1,by1=m.getbbox()
    t=np.clip(.45*(x-bx0)/max(1,bx1-bx0)+.55*(y-by0)/max(1,by1-by0),0,1)
    c=rgb(p['hi'])[None,None,:]*(1-t[...,None])+rgb(p['lo'])[None,None,:]*t[...,None]
    if p['kind']=='surface':
        # 只留极浅受光，别把小船做成塑料玩具。
        h=np.asarray(m.filter(ImageFilter.GaussianBlur(.8*S)),np.float32)/255*.8
        gy,gx=np.gradient(h,1/S,1/S);nx,ny=-gx,-gy;norm=np.sqrt(nx*nx+ny*ny+1)
        light=np.array([-.7,-.4,.85]);light/=np.linalg.norm(light)
        dot=np.clip((nx*light[0]+ny*light[1]+light[2])/norm,0,1)
        c*=(.95+.065*dot)[...,None]
    return Image.fromarray(np.dstack((np.clip(c,0,255).astype('uint8'),np.asarray(m))))

def rounded():
    m=Image.new('L',(N,N));ImageDraw.Draw(m).rounded_rectangle((0,0,N-1,N-1),radius=N*.235,fill=255);return m

def sea_background(m):
    sea=m['sea'];bg=Image.open(MASTERS/'p2_background_1536.png').convert('RGBA')
    # 海面压在下方：同一叠层顺序必须保持，否则船会浮在浪花之上。
    bg=Image.alpha_composite(bg,gradient(pathmask(sea['path']),*sea['surface_colors'],*sea['surface_y']))
    mask=pathmask(sea['path']);crest=ImageChops.subtract(mask,shifted(mask,0,sea['crest_shift_y']))
    bg=Image.alpha_composite(bg,tint(crest,sea['crest_color'],sea['crest_opacity']))
    bg=Image.alpha_composite(bg,gradient(pathmask(sea['ribbon']),*sea['ribbon_colors'],*sea['ribbon_y']))
    bg=Image.alpha_composite(bg,tint(pathmask(sea['far']),sea['far_color'],sea['far_opacity']))
    return bg

def vessel(m):
    parts=m['vessel']['parts'];sb=m['boat_shadow'];masks=[pathmask(p['d']) for p in parts]
    union=Image.new('L',(N,N))
    for p,mask in zip(parts,masks):
        if p['kind']!='water':union=ImageChops.lighter(union,mask)
    boat=Image.new('RGBA',(N,N))
    for p,mask in zip(parts,masks):
        if p['kind']=='water':boat=Image.alpha_composite(boat,surface(p,mask))
    # 船贴着水面，阴影只向下压，不做悬浮光晕。
    boat=Image.alpha_composite(boat,tint(shifted(union,sb['shift_x'],sb['shift_y']).filter(ImageFilter.GaussianBlur(sb['blur']*S)),sb['color'],sb['opacity']))
    for p,mask in zip(parts,masks):
        if p['kind']!='water':boat=Image.alpha_composite(boat,surface(p,mask))
    return boat,union

def render():
    m=json.loads((ROOT/'manifest.json').read_text(encoding='utf-8'))
    bird=Image.open(MASTERS/'p2_foreground_1536.png').convert('RGBA')
    boat,union=vessel(m)
    environment=Image.alpha_composite(sea_background(m),boat)
    full=Image.alpha_composite(environment,bird)
    preview=full.copy();preview.putalpha(rounded());preview=preview.resize((1024,1024),Image.Resampling.LANCZOS)
    return {'b1_boat_1536.png':boat,'b1_boat_mask_1536.png':union,'b1_background_1536.png':environment.convert('RGB'),
            'b1_full_1536.png':full,'b1_preview_1024.png':preview}

if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('--check',action='store_true');a=p.parse_args()
    results=render();bad=[]
    for name,image in results.items():
        target=ROOT/name
        if a.check:
            if not target.is_file():bad.append(name+' missing');continue
            actual=Image.open(target)
            if (actual.mode,actual.size,actual.tobytes())!=(image.mode,image.size,image.tobytes()):bad.append(name+' pixels differ')
        else:image.save(target,format='PNG',compress_level=6)
    if bad:raise SystemExit('B1 master mismatch: '+', '.join(bad))
    print(f'B1 native masters {"CHECK PASS" if a.check else "RENDERED"}: {len(results)} files, native 1536px, approved bird reused byte-for-byte')
