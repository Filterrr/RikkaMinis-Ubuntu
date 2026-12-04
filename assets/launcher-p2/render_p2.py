#!/usr/bin/env python3
"""Re-render the approved native 1536px P2 artwork. Requires Pillow, NumPy, rsvg-convert.
The checked-in native PNGs are the release inputs; Android builds need no renderer.
Run: python3 assets/launcher-p2/render_p2.py [--check]
"""
from pathlib import Path
from io import BytesIO
import argparse,json,subprocess
import numpy as np
from PIL import Image,ImageDraw,ImageFilter,ImageChops

ROOT=Path(__file__).resolve().parent
N=1536;S=N/1024

def rgb(h):return np.array([int(h[i:i+2],16) for i in (1,3,5)],np.float32)
def mask(path,transform):
    src=f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1024 1024"><path fill="white" d="{path}" transform="{transform}"/></svg>'
    r=subprocess.run(['rsvg-convert','-w',str(N),'-h',str(N)],input=src.encode(),capture_output=True,check=True)
    return Image.open(BytesIO(r.stdout)).convert('RGBA').getchannel('A')
def shifted(m,x,y):
    o=Image.new('L',m.size);o.paste(m,(round(x*S),round(y*S)));return o
def solid(m,c,op):
    o=Image.new('RGBA',m.size,c);o.putalpha(m.point(lambda v:round(v*op)));return o

def background(material):
    yy,xx=np.mgrid[0:N,0:N].astype(np.float32);xx/=N;yy/=N
    a,b=map(rgb,material['background']);t=np.clip(xx*.3+yy*.7,0,1)
    c=a+(b-a)*t[...,None]
    glow=np.exp(-((xx-.18)**2+(yy-.16)**2)/.22)
    c+=glow[...,None]*1.5
    rng=np.random.default_rng(material['noise_seed'])
    c+=rng.normal(0,material['noise_sigma'],(N,N,1)).astype(np.float32)
    return Image.fromarray(np.clip(c,0,255).astype('uint8')).convert('RGBA')

def surface(colors,m):
    yy,xx=np.mgrid[0:N,0:N].astype(np.float32);xx/=N;yy/=N
    coord=np.clip(.85*xx+.15*yy,0,1)
    stops=np.array([0,.40,.69,1],np.float32);pal=np.array([rgb(h) for h in colors])
    c=np.stack([np.interp(coord,stops,pal[:,i]) for i in range(3)],axis=-1).astype(np.float32)
    h=np.asarray(m.filter(ImageFilter.GaussianBlur(1.1*S)),np.float32)/255*1.25
    gy,gx=np.gradient(h,1/S,1/S);nx,ny=-gx,-gy;norm=np.sqrt(nx*nx+ny*ny+1)
    l=np.array([-.70,-.40,.85]);l/=np.linalg.norm(l)
    dot=np.clip((nx*l[0]+ny*l[1]+l[2])/norm,0,1)
    c*=(.94+.075*dot)[...,None]
    half=l+np.array([0,0,1]);half/=np.linalg.norm(half)
    hi=np.clip((nx*half[0]+ny*half[1]+half[2])/norm,0,1)**25
    c+=hi[...,None]*2
    return Image.fromarray(np.dstack((np.clip(c,0,255).astype('uint8'),np.asarray(m))))

def render():
    m=json.loads((ROOT/'manifest.json').read_text());g=m['geometry'];material=m['material']
    masks=[mask(p,g['source_svg_transform']) for p in g['paths']]
    union=Image.new('L',(N,N))
    for shape in masks:union=ImageChops.lighter(union,shape)
    fg=Image.new('RGBA',(N,N))
    fg=Image.alpha_composite(fg,solid(shifted(union,4.5,5).filter(ImageFilter.GaussianBlur(5*S)),'#02090E',material['shadow']))
    fg=Image.alpha_composite(fg,solid(shifted(union,1.3,1.3).filter(ImageFilter.GaussianBlur(.8*S)),'#02070A',.22))
    for colors,shape in zip(material['surfaces'],masks):fg=Image.alpha_composite(fg,surface(colors,shape))
    bg=background(material);full=Image.alpha_composite(bg,fg)
    rounded=Image.new('L',(N,N));ImageDraw.Draw(rounded).rounded_rectangle((0,0,N-1,N-1),radius=N*.235,fill=255)
    preview=full.copy();preview.putalpha(rounded);preview=preview.resize((1024,1024),Image.Resampling.LANCZOS)
    mono=Image.new('RGBA',(N,N),'white');mono.putalpha(union)
    return {'p2_full_1536.png':full,'p2_foreground_1536.png':fg,
            'p2_background_1536.png':bg.convert('RGB'),'p2_preview_1024.png':preview,'p2_mono_1536.png':mono}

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
    if bad:raise SystemExit('P2 master mismatch: '+', '.join(bad))
    print(f'P2 native masters {"CHECK PASS" if a.check else "RENDERED"}: {len(results)} files, native 1536px, no upscaling')
