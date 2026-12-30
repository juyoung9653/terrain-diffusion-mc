"""Self-contained, orthographic block viewer. Inputs are the two generation rules evaluated at matched sites."""
import json, gzip, base64, struct, hashlib
from pathlib import Path
import numpy as np

here=Path(__file__).resolve().parent
out=here.parents[2]/'build/regional'
names=['바다','온대림','온대 소림','온대 초원','북방림','북방 소림','한랭 초원','건조 소림','건조 초원','열대림','열대 소림','사막','설원 침엽수림','온대 우림','산지림','스텝','설원 소림','설원 툰드라','고산 툰드라','빙하 고지','갈대 습지','담수 늪','맹그로브','강변 숲','강물','눈','초지','모래 해안']
colors='346f92 456c47 47895a 80b858 457361 799872 709276 9b9b63 b9bc64 277c48 55aa52 e5ca8b 8fa59c 3f8263 486756 b19a54 8fada8 b0c2cb 818190 d6e6f1 849547 499673 416d51 60a769 26bbff eef6fa 80904e e2cb93'.split()
def layer(kind):
    raw=(out/(kind+'-view.bin')).read_bytes()
    x,z,w,h,s=struct.unpack_from('>5i',raw)
    water=kind=='river'
    a=np.frombuffer(raw,offset=20,dtype='>i2,>i2,>i2,>i2,>i2' if water else '>i2,u1,u1,u1,u1').reshape(h,w)
    y=a['f0']
    assert np.all((-500<y)&(y<2000))
    panels=[]
    data=[]
    for side in range(2):
        if water:
            bed=a['f'+str(1+2*side)]
            top=a['f'+str(2+2*side)]
            ground=np.where(bed==-32768,y,bed)
            sea=(y<62)&(top==62)&(bed==-32768)
            river=(top!=-32768)&~sea
            height=np.where(sea,62,np.where(river,top,ground))
            c=np.where(sea,0,np.where(river,24,np.where(ground<65,27,np.where(ground<73,3,15))))
            stat=int(river.sum())
        else:
            height=np.maximum(62,y)
            bio=a['f'+str(1+side)]
            snow=a['f'+str(3+side)]
            if kind=='snow-only':
                c=np.where(snow,25,26)
                stat=int(snow.sum())
            else:
                c=np.where(bio==0,np.where(y<62,0,27),bio)
                stat=int((bio==15).sum())
        assert np.all((c>=0)&(c<len(names)))
        data.append(c)
        panels.append(dict(stat=stat,levels=height.astype('<i2').tobytes(),labels=c.astype('u1').tobytes()))
    payload=b''.join(p.pop('levels')+p.pop('labels') for p in panels)
    count=((data[0]==24)!=(data[1]==24)).sum() if water else (data[0]!=data[1]).sum()
    extra={}
    if kind=='climate-only':
        both=np.frombuffer((out/'climate-view.bin').read_bytes(),offset=20,dtype='>i2,u1,u1,u1,u1')
        assert np.array_equal(both['f0'],y.ravel())
        extra['snow']=base64.b64encode(gzip.compress(both['f3'].tobytes()+both['f4'].tobytes(),mtime=0)).decode()
    return dict(x=x,z=z,w=w,h=h,s=s,count=int(count),panels=panels,**extra,
                palette=[int(i) for i in np.unique(data)],sha=hashlib.sha256(raw).hexdigest(),
                payload=base64.b64encode(gzip.compress(payload,mtime=0)).decode())
scenes=[layer(k) for k in ('climate-only','river','snow-only')]
shell=(here/'viewer.html').read_text(encoding='utf8')
target=out/'지형과_물길_비교.html'
target.write_text(shell.replace('/*DATA*/',json.dumps(dict(names=names,colors=colors,scenes=scenes),ensure_ascii=False,separators=(',',':'))),encoding='utf8')
print(target,target.stat().st_size)
print([{k:v for k,v in d.items() if k!='payload'} for d in scenes])
