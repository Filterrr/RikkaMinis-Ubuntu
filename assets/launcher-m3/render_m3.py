#!/usr/bin/env python3
"""M3 lossless master renderer. Python 3 + Pillow + numpy; no network/font dependency.
Design coordinates stay 1024; sample 2x and write native 2048px RGBA/RGB PNG.
SVG retains editable map borders, not the full PNG normal-lit ceramic finish.
"""
from pathlib import Path
import argparse, gc, hashlib, json, math
import numpy as np
from PIL import Image, ImageDraw, ImageFilter, PngImagePlugin

SPEC=dict(id='M3',name='冷暖·陶瓷地图',en='DUAL / CERAMIC MAP',count=8,
    outer=['#D2E0E7','#7F97AA'],inner=['#EEE1C4','#B6A17D'],
    amplitude=24.,micro=.105,relief=1.0,bevel=10.,depth=13.,shadow=.29,
    tip='冷蓝外弧 / 暖米内弧 · 地图咬合 · 陶瓷')
SIZE,SS=1024,2
N=SIZE*SS
AX=(np.arange(N,dtype=np.float32)+.5)/SS
X,Y=np.meshgrid(AX-512,AX-512)
RAD=np.hypot(X,Y)
THETA=np.mod(np.rad2deg(np.arctan2(Y,X)),360)
LIGHT=np.array([-.83,0,.62],dtype=np.float32);LIGHT/=np.linalg.norm(LIGHT)
SHAPE=Image.new('L',(N,N))
ImageDraw.Draw(SHAPE).rounded_rectangle((0,0,N-1,N-1),radius=226*SS,fill=255)


def rgb(h):return np.array([int(h[j:j+2],16) for j in (1,3,5)],dtype=np.float32)

def hexcolor(c):return '#'+''.join(f'{int(np.clip(v,0,255)):02X}' for v in c)

def colorbook(spec,reverse=False):
    ends=(spec['inner'] or spec['outer']) if reverse else spec['outer']
    out=[]
    for i in range(spec['count']):
        t=i/(spec['count']-1)
        # 明度单调，色温微交替；同色方案双弧真共用这一组色，不额外再凑八色。
        c=rgb(ends[0])*(1-t)+rgb(ends[1])*t
        c+=np.array([1.0,-.2,-.8],dtype=np.float32)*(1 if i%2 else -1)
        out.append(c)
    return np.array(out,dtype=np.float32)

def palette(spec,rad,a0,sweep,reverse=False):
    n=spec['count'];angles=a0+(np.arange(n)+.5)*sweep/n
    ranks=np.argsort(np.argsort(np.cos(np.deg2rad(angles))))
    if reverse:ranks=n-1-ranks
    return colorbook(spec,reverse)[ranks]

def boundary(spec,rad,j,seed):
    rng=np.random.default_rng(seed+j*137)
    # 各条共享边界独立生成：宽湾、半岛、窄凹口和小锯齿混合，拒绝规律正弦和拼图圆扣。
    u=np.linspace(-1,1,601,dtype=np.float32)
    p=float(rng.uniform(0,math.tau));q=float(rng.uniform(0,math.tau))
    off=.24*np.sin(2.3*u+p)+.14*np.sin(7.9*u+q)
    centers=np.array([-.67,-.14,.43])+rng.uniform(-.12,.12,3)
    widths=rng.uniform(.15,.27,3)
    direction=1 if rng.uniform()>.5 else -1
    for k,(mu,w) in enumerate(zip(centers,widths)):
        off+=direction*((-1)**k)*rng.uniform(.65,1.1)*np.exp(-((u-mu)/w)**2)
        # 海湾有宽有窄，但不能窄成心电图尖刺；轮廓要像相扣的陆地。
        off-=direction*((-1)**k)*.26*np.exp(-((u-mu-w*.9)/(.07+rng.uniform(0,.035)))**2)
    off+=.024*np.sin(21*u+p)*np.sin(9*u+q)+.012*np.sin(37*u+q)
    kernel=np.exp(-.5*(np.arange(-12,13)/5.0)**2);kernel/=kernel.sum()
    off=np.convolve(np.pad(off,(12,12),mode='edge'),kernel,mode='valid')
    off/=np.max(np.abs(off));off*=spec['amplitude']
    # 缝在弧两边正常接入，保持环的内外轮廓干净。
    slope=np.gradient(off,u*37)
    return u,off.astype(np.float32),slope.astype(np.float32)

def shifted(mask,dx,dy):
    out=Image.new('L',mask.size);out.paste(mask,(int(round(dx*SS)),int(round(dy*SS))))
    return out

def arc_geometry(spec,radius,a0,sweep,reverse=False):
    n=spec['count'];half=37.;delta=np.mod(THETA-a0,360)
    body=(delta<=sweep)&(np.abs(RAD-radius)<=half)
    mask=body.copy();edge_dist=half-np.abs(RAD-radius)
    distances=[]
    for angle in [a0,a0+sweep]:
        d=np.hypot(X-radius*math.cos(math.radians(angle)),Y-radius*math.sin(math.radians(angle)))
        cap=(delta>sweep)&(d<=half)
        mask|=cap;edge_dist=np.where(cap,half-d,edge_dist);distances.append(d)
    idx=np.zeros((N,N),dtype=np.uint8)
    seamdist=np.full((N,N),1000.,dtype=np.float32)
    seamsign=np.ones((N,N),dtype=np.float32)
    u=np.clip((RAD-radius)/half,-1,1)
    profiles=[]
    for j in range(1,n):
        us,offset,slope=boundary(spec,radius,j,20261204+(17 if reverse else 0))
        drift=np.interp(u,us,offset).astype(np.float32)
        sl=np.interp(u,us,slope).astype(np.float32)
        b=j*sweep/n+np.rad2deg(drift/radius)
        idx+=(delta>b)
        signed=(delta-b)*math.pi/180*RAD/np.sqrt(1+sl*sl)
        dist=np.abs(signed)
        closer=dist<seamdist
        seamsign=np.where(closer,np.sign(signed),seamsign)
        seamdist=np.minimum(seamdist,dist)
        profiles.append({'index':j,'angle':a0+j*sweep/n,'u':us.tolist(),'offset':offset.tolist()})
    idx=np.where((delta>sweep)&(distances[0]<distances[1]),0,idx)
    # 每块从同一条边界取值，两侧严丝合缝；不挖透明洞、不画粗黑描边。
    cols=palette(spec,radius,a0,sweep,reverse)
    return {'mask':mask,'edge':edge_dist,'idx':idx,'seamdist':seamdist,'seamsign':seamsign,'profiles':profiles,'cols':cols}

def arc_render(spec,g,night=False):
    mask=g['mask'];idx=g['idx'];dist=g['seamdist'];edge=g['edge']
    paint=np.take(g['cols'],idx,axis=0)
    if night:paint=paint*.98+np.array([2,3,4],dtype=np.float32)
    t=np.clip(edge/spec['bevel'],0,1)
    top=np.sin(t*math.pi/2)*spec['depth']
    # 相接色块仅存在很小的高差；细沟不是贯通裂缝。
    tile_height=np.array([.10,.85,.25,.65,.0,.55,.20,.75],dtype=np.float32)[:spec['count']]*spec['relief']
    top+=np.take(tile_height,idx)*np.clip(t,0,1)
    groove=np.exp(-(dist/.75)**2)*1.0+np.exp(-(dist/2.2)**2)*.3
    top=np.where(mask,top-groove,0).astype(np.float32)
    gy,gx=np.gradient(top,1/SS,1/SS)
    nx,ny=-gx,-gy;norm=np.sqrt(1+nx*nx+ny*ny)
    lambert=np.clip((nx*LIGHT[0]+ny*LIGHT[1]+LIGHT[2])/norm,0,1)
    # 左边受光更强，但不能把内弧本来左深右浅的配色照反。
    broad=1-.020*X/337
    illum=(.85+.22*lambert)*broad
    paint*=illum[...,None]
    hv=LIGHT+np.array([0,0,1]);hv/=np.linalg.norm(hv)
    shine=np.clip((nx*hv[0]+ny*hv[1]+hv[2])/norm,0,1)**26
    paint+=shine[...,None]*(15 if spec['id']=='M3' else 9)
    # 微阴影沿真实地图线走，向右轻轻拖 .8px；不会把海岸边涂成黑色拉链。
    ao=np.exp(-(dist/1.5)**2)*spec['micro']
    seam=Image.fromarray(np.uint8(np.exp(-(dist/.70)**2)*mask*255))
    side=np.asarray(shifted(seam,.9,0).filter(ImageFilter.GaussianBlur(.65*SS)),dtype=np.float32)/255
    paint*=1-(ao+side*.045)[...,None]
    paint+=np.exp(-np.clip(edge,0,None)/1.1)[...,None]*lambert[...,None]*8
    rgba=np.dstack((np.uint8(np.clip(paint,0,255)),np.uint8(mask)*255))
    return Image.fromarray(rgba),Image.fromarray(np.uint8(mask)*255)


def export_svg(spec,geometries,night=False):
    parts=[];seam_paths=[]
    for g,(radius,a0,sweep,rev) in zip(geometries,[(300,140,300,False),(213,330,275,True)]):
        half=37.;n=spec['count']
        def point(rad,angle):
            t=math.radians(angle);return 512+rad*math.cos(t),512+rad*math.sin(t)
        def fmt(pt):return f'{pt[0]:.3f},{pt[1]:.3f}'
        def angle_at(k,u):
            if k==0:return a0
            if k==n:return a0+sweep
            b=g['profiles'][k-1]
            off=float(np.interp(u,b['u'],b['offset']))
            return b['angle']+math.degrees(off/radius)
        def edge(k,us):return [point(radius+37*u,angle_at(k,u)) for u in us]
        for k,col in enumerate(g['cols']):
            if night:col=col*.98+np.array([2,3,4])
            a,b=angle_at(k,1),angle_at(k+1,1)
            p,q=point(radius+half,a),point(radius+half,b)
            path=f'M {fmt(p)} A {radius+half},{radius+half} 0 0 1 {fmt(q)} '
            if k==n-1:
                path+=f'A {half},{half} 0 0 1 {fmt(point(radius-half,a0+sweep))} '
            else:
                path+=' '.join('L '+fmt(pt) for pt in edge(k+1,np.linspace(1,-1,161))[1:])+' '
            path+=f'A {radius-half},{radius-half} 0 0 0 {fmt(point(radius-half,angle_at(k,-1)))} '
            if k==0:path+=f'A {half},{half} 0 0 1 {fmt(p)} Z'
            else:path+=' '.join('L '+fmt(pt) for pt in edge(k,np.linspace(-1,1,161))[1:])+' Z'
            parts.append(f'<path d="{path}" fill="{hexcolor(col)}"/>')
        for k in range(1,n):
            pts=edge(k,np.linspace(-1,1,161))
            seam_paths.append('M '+fmt(pts[0])+' '+' '.join('L '+fmt(pt) for pt in pts[1:]))
    bg='#17212D' if night else '#F0F3F6'
    lines=''.join(f'<path d="{s}"/>' for s in seam_paths)
    return f'''<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1024 1024" width="1024" height="1024">
<title>{spec['id']} {spec['name']} - map interlocking</title><desc>Shared irregular map borders, no transparent cuts. Left light / right shadows. Editable color shapes. PNG contains the full normal-lit finish.</desc>
<defs><linearGradient id="base"><stop stop-color="{'#23313D' if night else '#FCFDFE'}"/><stop offset="1" stop-color="{bg}"/></linearGradient><filter id="cast" x="-30%" y="-30%" width="170%" height="160%"><feDropShadow dx="20" dy="0" stdDeviation="10" flood-color="#152638" flood-opacity=".30"/><feDropShadow dx="4" dy="0" stdDeviation="2" flood-color="#152638" flood-opacity=".15"/></filter><filter id="micro" x="-3%" y="-3%" width="108%" height="106%"><feGaussianBlur stdDeviation=".45"/></filter></defs>
<rect width="1024" height="1024" rx="226" fill="url(#base)"/>
<g filter="url(#cast)">{''.join(parts)}</g>
<g fill="none" stroke="#273747" stroke-width="1.0" opacity=".18" transform="translate(.8,0)" filter="url(#micro)">{lines}</g>
<g fill="none" stroke="#1D2C3C" stroke-width=".55" opacity=".12">{lines}</g>
</svg>'''


def verify(spec,gs):
    checks=[]
    for g,rev in zip(gs,[False,True]):
        n=spec['count'];cols=g['cols']
        angles=(140 if not rev else 330)+(np.arange(n)+.5)*(300 if not rev else 275)/n
        order=np.argsort(np.cos(np.deg2rad(angles)))
        lum=cols@np.array([.2126,.7152,.0722])
        diff=np.diff(lum[order]);assert np.all(diff>0 if rev else diff<0)
        assert len(set(hexcolor(c) for c in cols))==n
        # 无透明裂口；每条边界都有足够不规则度，内外轮廓未被割裂。
        assert np.all(np.bincount(g['idx'][g['mask']],minlength=n)>0)
        for p in g['profiles']:
            off=np.array(p['offset']);assert np.ptp(off)>spec['amplitude']
        checks.append({'arc':'inner' if rev else 'outer','colors':n,'horizontal_luminance':'PASS','interlock_boundaries':len(g['profiles'])})
    return checks


def png_save(image,path):
    meta=PngImagePlugin.PngInfo()
    meta.add_text('Title','M3 · 冷暖陶瓷地图')
    meta.add_text('Description','Left light, right shadow; shared map borders; lossless PNG master.')
    image.save(path,format='PNG',compress_level=9,pnginfo=meta)


def render_master(geometries,night=False):
    gx=np.exp(-((X+420)**2+Y*Y)/(480**2))
    bg=np.empty((N,N,3),dtype=np.float32);bg[:]=rgb('#17212D' if night else '#F0F3F6')
    bg+=(-X/512)[...,None]*(3 if night else 4)
    bg+=gx[...,None]*(6 if night else 8)
    background=Image.fromarray(np.uint8(np.clip(bg,0,255)))
    fg=Image.new('RGBA',(N,N));layers=[];full=np.zeros((N,N),dtype=np.uint8)
    for geom in geometries:
        layer,mask=arc_render(SPEC,geom,night)
        full=np.maximum(full,np.asarray(mask));layers.append(layer)
    mask=Image.fromarray(full)
    for dx,blur,opacity in [(20,11,SPEC['shadow']*(1.2 if night else 1)),(5,3,.19)]:
        alpha=shifted(mask,dx,0).filter(ImageFilter.GaussianBlur(blur*SS)).point(lambda v:int(v*opacity))
        shadow=Image.new('RGBA',(N,N))
        shadow.paste((0,4,10) if night else (45,61,78),(0,0,N,N),alpha)
        fg=Image.alpha_composite(fg,shadow)
    for layer in layers:fg=Image.alpha_composite(fg,layer)
    complete=Image.alpha_composite(background.convert('RGBA'),fg);complete.putalpha(SHAPE)
    return complete,fg,background


def build(target):
    target.mkdir(parents=True,exist_ok=True)
    gs=[arc_geometry(SPEC,300,140,300,False),arc_geometry(SPEC,213,330,275,True)]
    checks=verify(SPEC,gs)
    record={'selected':'M3','name':SPEC['name'],'format':'PNG lossless RGBA / RGB, 8 bit per channel',
        'master_pixels':2048,'design_coordinates':1024,'light':{'source':'left','shadow':'right'},
        'spec':SPEC,'geometry':{'outer_radius':300,'inner_radius':213,'width':74,
        'outer_start':140,'outer_sweep':300,'inner_start':330,'inner_sweep':275},
        'outer_palette':[hexcolor(c) for c in gs[0]['cols']],
        'inner_palette':[hexcolor(c) for c in gs[1]['cols']],
        'checks':checks,'files':{}}
    names=[]
    for night in (False,True):
        mode='night' if night else 'day'
        complete,fg,bg=render_master(gs,night)
        for suffix,image in [('',complete),('_foreground',fg),('_background',bg)]:
            name=f'm3_{mode}{suffix}_2048.png';png_save(image,target/name);names.append(name)
        # 降采样为查看方便；2048母版不是1024图的放大插值。
        name=f'm3_{mode}_1024.png'
        png_save(complete.resize((1024,1024),Image.Resampling.LANCZOS),target/name);names.append(name)
        name=f'm3_{mode}.svg';(target/name).write_text(export_svg(SPEC,gs,night),encoding='utf-8');names.append(name)
        print(f'M3 {mode}: native 2048 master + foreground + full-square background + 1024 + SVG',flush=True)
        del complete,fg,bg;gc.collect()
    for name in names:
        path=target/name
        entry={'sha256':hashlib.sha256(path.read_bytes()).hexdigest()}
        if path.suffix=='.png':
            with Image.open(path) as im:entry.update(width=im.width,height=im.height,mode=im.mode)
        record['files'][name]=entry
    (target/'manifest.json').write_text(json.dumps(record,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output',type=Path,default=Path(__file__).resolve().parent)
    build(parser.parse_args().output)
