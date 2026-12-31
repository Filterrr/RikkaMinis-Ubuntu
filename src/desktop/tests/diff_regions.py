from pathlib import Path
import numpy as np
from PIL import Image
P=Path('/var/minis/projects/39157ce2-0705-41ed-8428-2618e91a7f09')
for a,b in [('chat','01-workspace-light'),('artifact','02-workspace-dark'),('settings','03-settings-light')]:
    x=np.array(Image.open(P/'RikkaMinis-Ubuntu/docs/desktop/qa'/('actual-'+a+'.png')).convert('RGB'))
    y=np.array(Image.open(P/'desktop-design/renders'/(b+'.png')).convert('RGB'))
    diff=np.any(x!=y,axis=2)
    changed=diff.copy();changed[:110, :115]=False;changed[145:230,20:135]=False
    out=[]
    rows=np.flatnonzero(changed.any(axis=1))
    groups=np.split(rows,np.where(np.diff(rows)>8)[0]+1) if len(rows) else []
    for group in groups:
        if not len(group): continue
        y0,y1=int(group[0]),int(group[-1])+1
        columns=np.flatnonzero(changed[y0:y1].any(axis=0))
        if not len(columns): continue
        x0,x1=int(columns[0]),int(columns[-1])+1
        out.append({'bounds':[x0/2,y0/2,x1/2,y1/2],'pixels':int(changed[y0:y1,x0:x1].sum())})
    print(a,sorted(out,key=lambda v:v['pixels'],reverse=True)[:15])
