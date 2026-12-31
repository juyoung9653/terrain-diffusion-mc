"""Compare equal sites after the game has released all full-detail columns."""
import json
import re
import sys
from client import CANDIDATES, RUNS, require

def load(name):
    require(re.fullmatch('v[0-9]+',name),'Invalid run name')
    root=RUNS/name
    def read(file):return json.loads((root/file).read_bytes())
    check=read('voxy-check.json')
    require(check['status']=='success' and all(check['checks'].values()),check)
    manifest=read('manifest.json')
    receipt=read('input-receipt.json')['files_sha256']
    sample=read('voxy-sample.json')
    stored=read('voxy-far-cells.json')
    grid={(x*16+8,z*16+8) for x in range(92,101) for z in range(-100,-91)}
    rows={(s['x'],s['z']):s for s in sample['rows']}
    require(len(rows)==len(stored)==sample['unloaded']==81 and set(rows)==grid,'Incomplete grid')
    counts=dict(initial=sum(s['client']==s['near'] for s in rows.values()),afterRelease=sample['afterMatches'],
                biome=sample['biomeMatches'],light=sample['lightMatches'],deepLoaded=sample.get('deepLoaded',False),
                deepBlock=sample.get('deepBlock'),notes=check['notes'])
    for s in stored:
        x,z=s['x'],s['z']
        row=rows[x,z]
        require(row['y']==s['y'] and row['farStateId']==s['live4'],'Mismatched coordinates')
        row['db']=s
    for k in [*(f'stored{n}' for n in range(5)),'below4','below32']:
        counts[k]=sum(r['db'][k]>0 for r in rows.values())
    counts['agreement4']=sum(s['stored4']==s['live4'] for s in stored)
    counts['missing4']=sum(s['stored4']==-1 for s in stored)
    return rows,manifest,receipt,counts

def compare(ref,test):
    a,ma,ha,ca=load(ref)
    b,mb,hb,cb=load(test)
    require(not ma['candidate'] and mb['candidate'],'Expected stock then candidate')
    for k in ('seed','activeJars','neoForge','java','collector','minMb','maxMb','optionOverrides','shader','voxy'):
        require(ma[k]==mb[k],f'Different {k}')
    matches=[path.name for path,sha in CANDIDATES.values() if sha==mb['bridge']]
    require(len(matches)==1 and hb.get('mods/'+matches[0])==mb['bridge'],'Unknown candidate')
    allowed={'config/bettercubicchunks.json','config/modernfix-mixins.properties',
             'mods/bettercubicchunks-neoforge-1.21.1-0.1.10.jar',
             'mods/'+matches[0]}
    diff={p for p in set(ha)|set(hb) if ha.get(p)!=hb.get(p)}
    require(diff==allowed,sorted(diff))
    eq=[p for p in a if a[p]['y']==b[p]['y']]
    matched={f'lod{n}':sum(a[p][f'lod{n}']==b[p][f'lod{n}'] for p in eq) for n in range(5)}
    # Palette numbers are local to a world. Compare presence and mapped names only.
    loss={k:[p for p in eq if a[p]['db'][k]>0 and b[p]['db'][k]<=0]
          for k in ['stored0','stored1','stored2','stored3','stored4','below4','below32']}
    cliffs={p for p in eq if any(q in eq and a[p]['y']-a[q]['y']>=16
             for q in ((p[0]+16,p[1]),(p[0]-16,p[1]),(p[0],p[1]+16),(p[0],p[1]-16)))}
    result=dict(reference=ca,candidate=cb,sameY=len(eq),differentY=[p for p in a if p not in eq],
                sameClient=sum(a[p]['client']==b[p]['client'] for p in eq),sameLive=matched,
                lost=loss,cliffSites=len(cliffs),cliffLoss16=sorted(cliffs.intersection(loss['below4'])),
                changes=sorted(diff))
    print(json.dumps(result,ensure_ascii=False,indent=2))
    with (RUNS/test/'voxy-comparison.json').open('x',encoding='utf8') as f:json.dump(result,f,indent=2)

if __name__=='__main__':compare(*sys.argv[1:])
