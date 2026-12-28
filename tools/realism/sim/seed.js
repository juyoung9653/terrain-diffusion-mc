// The stored arrays span the whole column. Draw only the slice around the chosen elevation.
let fullSeed,seedTints,priorTints;
// Use ClientEcologyTint's 4 × 4 samples per chunk and EcologyTint's interpolation weights.
// At the window edge, missing neighbours retain the colour of the local biome.
function tintColumns(ids,colors){
  if(!colors)return [];
  // A one-column gap prevents the last chunk from wrapping to the next row.
  const n=s.size,sides=n>>4,stride=sides+1,centres=new Map(),cache=new Map();
  for(let cz=0;cz<sides;cz++)for(let cx=0;cx<sides;cx++){
    const samples=[];
    for(let z=2;z<16;z+=4)for(let x=2;x<16;x+=4){
      const c=colors[ids[(cz*16+z)*n+cx*16+x]];
      if(c?.grass&&c.foliage)samples.push(c);
    }
    const count=samples.length;
    if(!count)continue;
    const mean=type=>[0,1,2].map(k=>Math.round(samples.reduce((a,c)=>a+c[type][k],0)/count));
    centres.set(cz*stride+cx,{count,grass:mean('grass'),foliage:mean('foliage')});
  }
  function fromRgb(rgb){
    const k=rgb[0]<<16|rgb[1]<<8|rgb[2];
    if(!cache.has(k))cache.set(k,shades(rgb));
    return cache.get(k);
  }
  return ids.map((id,i)=>{
    const local=colors[id];
    if(!local?.grass||!local.foliage)return;
    const x=i%n,z=Math.floor(i/n),dx=(x-8)&15,dz=(z-8)&15;
    const nw=((z-8)>>4)*stride+((x-8)>>4);
    const near=[nw,nw+1,nw+stride,nw+stride+1].map(k=>centres.get(k));
    const weights=[(16-dx)*(16-dz),dx*(16-dz),(16-dx)*dz,dx*dz].map((w,j)=>w*(near[j]?.count||0));
    const rest=4096-weights.reduce((a,b)=>a+b,0);
    function blend(key){
      if(x+s.x0===0&&z+s.z0===0)return fromRgb(local[key]);
      return fromRgb(local[key].map((v,k)=>Math.round(weights.reduce((a,w,j)=>
        a+(w?w*near[j][key][k]:0),v*rest)/4096)));
    }
    return {grass:blend('grass'),foliage:blend('foliage'),water:local.water&&fromRgb(local.water)};
  });
}
function seedShades(i,t){
  const lookup=s.labels[ver]==='이전 실험'?priorTints:seedTints;
  return lookup[i%(s.size*s.size)]?.[t.tint]||t.shades;
}
function cropSeed(){
  const all=scenes.seed;
  // Another seed's seabed can be lower than this window's suggested cave.
  // Choose the slice once for the pair so switching frames never moves the camera.
  s.cave=cut===all.underground||cut<all.surfaceLow;
  s.y0=s.cave?Math.max(all.y0,cut-22):Math.max(all.y0,Math.min(all.surfaceLow,cut-12));
  s.y1=cut;
  cameraY=(s.y0+s.y1)/2;
  // A running older studio may still embed the original atlas painter.
  if(typeof seedSlices!=='function')volumes=fullSeed.map(v=>v.subarray((s.y0-all.y0)*s.size*s.size));
  press($('top'),cut===all.y1);press($('caves'),cut===all.underground);
}
function seedReport(){
  const prev=s.labels[ver]==='이전 실험',opt=prev?DATA.previous:DATA;
  const biomeId=biomeMap(ver)[(s.z-s.z0)*s.size+s.x-s.x0];
  text('title',s.biomeNames[biomeId]+' · '+(s.cave?'지하 단면':cut<s.cut?'단면':'지표'));
  text('kind',(prev?'이전 시드 ':'시드 ')+opt.seed+'　/　'+(opt.settings.rivers?'강·호수 계산':'강·호수 생략'));
  text('shown',opt.seed);
  text('bounds','X '+s.x0+' ~ '+(s.x0+s.size-1)+'\nZ '+s.z0+' ~ '+(s.z0+s.size-1)+
       '\n기준점 X '+s.x+' · Z '+s.z);
  const comparison=DATA.previous?'　·　이전 계산과 기본 결과의 블록 차이 '+fmt(s.changed)+'칸':'';
  text('detail',(ver===0?'강과 표면 재료를 적용하기 전의 지면 높이입니다. 색은 높이 구분용입니다.':
       prev?'이전 계산 · 나무 밀도 '+opt.settings.density+'배':
       '지면 재료와 나무 위치는 예측입니다. 구조물과 외부 모드, 틱 변화는 제외했습니다.')+comparison);
  const counts=new Map();
  for(const id of biomeMap(ver))counts.set(id,(counts.get(id)||0)+1);
  for(const [id,n] of [...counts].sort((a,b)=>b[1]-a[1]).slice(0,3))
    chip(s.biomeNames[id]+' '+fmt(n)+'칸');
  if(!prev){
    const m=DATA.metrics.terrain.waterKinds;
    if(ver!==0){
      for(const [key,label] of Object.entries({river:'강',lake:'호수',wetland:'습지 물',ocean:'바닷물'}))
        if(m[key])chip(label+' '+fmt(m[key])+'칸');
      const coverage=DATA.metrics.forest.coverage;
      const density=ver===1?DATA.settings.density:parseFloat(s.labels[ver].replace('나무 ',''));
      const plants=coverage?.[density]||coverage?.[density+'.0'];
      if(plants){
        chip('나뭇잎이 덮은 자리 '+fmt(plants['나뭇잎'])+'칸');
        chip('작은 식물이 있는 자리 '+fmt(plants['작은 식물'])+'칸');
      }
    }
    const ys=ver===0?DATA.columns.original:DATA.columns.ground;
    let low=Infinity,high=-Infinity;
    for(const y of ys){if(y<low)low=y;if(y>high)high=y}
    chip('지면 Y '+low+' ~ '+high);
  }
}
function seedInit(){
  active='seed';s={...scenes.seed,labels:[...scenes.seed.labels]};
  seedTints=tintColumns(s.biomeIds,s.biomeColors);
  priorTints=s.priorBiomes?tintColumns(s.priorBiomes,s.priorColors||s.biomeColors):[];
  for(const t of palette){
    if(/^(grass_block|short_grass|tall_grass|fern|large_fern|sugar_cane)$/.test(t.k))t.tint='grass';
    else if(t.k==='vine'||(t.k.endsWith('_leaves')&&!/^(spruce|birch|cherry|azalea|flowering_azalea)_/.test(t.k)))t.tint='foliage';
    else if(t.k==='water'&&t.id.startsWith('minecraft:'))t.tint='water';
  }
  const count=s.size*s.size*(s.y1-s.y0+1);
  fullSeed=s.data.map(d=>typeof indexSeed==='function'?indexSeed(d,count):expand(d,count));
  base=DATA.previous?s.data.length-1:0;candidate=ver=1;
  if(!fullSeed[1].some(k=>palette[k].plant)&&!s.data.slice(2,DATA.previous?-1:undefined).some(d=>d!==s.data[1])){
    s.labels[1]='블록 예측';
  }
  text('total',s.size+' × '+s.size+'칸 · '+DATA.seconds.toFixed(1)+'초');
  text('dims','설정 6 · 배율 1');
  $('versions').replaceChildren(...s.labels.map((label,i)=>button(label,()=>setVersion(i),i===ver)));
  if(s.labels[1]==='블록 예측')Array.from($('versions').children).forEach((b,i)=>{
    if(i>1&&s.labels[i]!=='이전 실험')b.hidden=true;
  });
  $('cut').min=s.y0;$('cut').max=s.y1;
  $('biome').hidden=false;
  const ids=new Set(s.biomeIds);
  if(s.priorBiomes)for(const id of s.priorBiomes)ids.add(id);
  biomeShade=new Map([...ids].map((id,i)=>[id,shades(tints[(i+1)%tints.length])]));
  $('trees').disabled=!fullSeed.some(v=>v.some(k=>palette[k].plant));
  $('liquid').disabled=!fullSeed.some(v=>v.some(k=>palette[k].liquid));
  $('top').onclick=()=>{cut=s.cut;$('cut').value=cut;refresh()};
  $('caves').onclick=()=>{cut=s.underground;$('cut').value=cut;refresh()};
  const timing=DATA.metrics;
  $('limits').replaceChildren();
  function row(tag,value){const d=document.createElement(tag);d.textContent=value;$('limits').append(d)}
  row('summary','계산 범위와 소요 시간');
  row('p','실제 모드의 모델로 지형과 기후를 계산했습니다. 지층과 동굴, 지표 재료와 식물은 규칙을 일부 적용한 예측입니다. 바닐라 동굴, 세부 바이옴 경계, 구조물 보호, 물 흐름과 조명은 게임에서 달라질 수 있습니다.');
  row('p','단면 바깥과 아래는 잘라낸 경계입니다. 바이옴은 지면 기준이며 식물과 블록의 색과 모양은 단순화했습니다. 나무 밀도를 바꿔도 작은 식물이나 물가의 수종은 실제와 다를 수 있습니다.');
  row('p','모델 준비·지형 '+timing.terrain.seconds.toFixed(1)+'초 · 지표·지하 '+timing.geology.seconds.toFixed(1)+'초 · 식생 '+timing.forest.seconds.toFixed(1)+'초');
  row('p','지형 확인값 '+DATA.terrainSha256+' · 기본 블록 확인값 '+DATA.blocksSha256);
  reset();
}
