'use strict';
const $=id=>document.getElementById(id);
const blocks=JSON.parse($('payload').textContent), sites=blocks.sites;
const labels={winter:'겨울 숲',basin:'호수 분지',peaks:'설산',coast:'해안 절벽',lake:'작은 호수',river:'강 끝'};
const bearings={winter:-.93,basin:.39,peaks:-2.17,coast:.36};
const modes={all:'전체 모습',terrain:'지형',surface:'지표 블록',plants:'식물'};
const names=Object.fromEntries(Object.entries(sites).map(([id,s])=>[id,s.label||labels[id]||id]));
const habitat=!!blocks.habitatRevisions;
const versions=blocks.habitatRevisions?.[1]===2?['시험 1 · 설정 6','시험 2 · 설정 6']:habitat?['기존 · 설정 6','생태 개선안 · 설정 6']:
 blocks.profiles?['기존 · 설정 '+blocks.profiles[0],'시험 · 설정 '+blocks.profiles[1]]:['이전 월드','비교 월드'];
const fmt=n=>n.toLocaleString('ko-KR');
// The camera looks at saved locations, never at invented replacement blocks.
const localViews=blocks.profiles?.[1]===6?[
 {key:'lake',label:'호수 연결',x:1554,z:-145,y:104,az:.36,tilt:1.12,span:20,
  note:'스페이스를 눌러 물이 옆 칸까지 이어지는지 비교해 보세요. 대각선으로만 닿은 물은 따로 셌어요.'},
 {key:'river',label:'자갈 앞',x:1956,z:0,y:75,az:1.12,tilt:.95,span:18,
  note:'물이 자갈 앞에서 멈추는 지점이에요. 이 화면은 저장된 블록을 보여 줘요. 물살은 서버에서 따로 쟀어요.'},
 {key:'winter',label:'뜬 돌',x:-7463,z:-2653,y:135,az:-1.03,tilt:.33,span:9,
  note:'돌 바로 아래를 보세요. 화면을 옆으로 돌리면 받침이 있는지 살펴볼 수 있어요.'},
 {key:'coast',label:'바다 밑',x:-6850,z:11711,y:57,az:.14,tilt:1.23,span:19,water:false,
  note:'물은 잠시 숨겼어요. 이곳은 처음 확인한 모래와 돌의 경계예요. ‘모래 띠’도 함께 비교해 보세요.'},
 {key:'coast',label:'물길 바닥',x:-6826,z:11703,y:70,az:.55,tilt:1.15,span:11,water:false,
  note:'물이 흘렀던 자리의 흙과 잔디를 비교해 보세요. 물과 얼음을 켜면 물길이 보여요.'},
 {key:'winter',label:'가문비',x:-7463,z:-2643,y:134,az:-.58,tilt:.64,span:13,mode:'plants',
  note:'낮은 가문비의 긴 가지가 어느 쪽을 향하는지 살펴보세요.'},
 {key:'basin',label:'묘목',x:1622,z:164,y:99,az:1.67,tilt:1,span:10,mode:'plants',
  note:'묘목과 주변 큰 나무를 함께 보세요. 마우스를 올리면 블록 이름이 나와요.'},
 {key:'basin',label:'혼합림',x:1582,z:182,y:107,az:-.4,tilt:1.07,span:23,mode:'plants',
  note:'가문비의 끝 가지와 근처 묘목을 함께 보세요.'},
 {key:'basin',label:'숲 그늘',x:1615,z:190,y:99,az:.58,tilt:.43,span:19,mode:'plants',
  note:'청크 경계를 사이에 둔 나무 밑의 식물을 비교해 보세요.'},
 {key:'coast',label:'모래 띠',x:-6814,z:11732,y:57,az:.32,tilt:1.03,span:19,water:false,
  note:'바다 밑 모래가 이어지는 길이와 자갈이 드러난 곳을 비교해 보세요.'},
 {key:'basin',label:'분지의 돌',x:1585,z:209,y:90,az:1.3,tilt:.4,span:10,
  note:'절벽 옆 돌 한 칸이 땅에서 떨어져 있는지 옆으로 돌려 보세요.'}
]:[];
const cliffViews=[...localViews,
 {key:'coast',label:'해안 서쪽',x:-6789,z:11704,y:86,az:-.27,tilt:.32,span:39},
 {key:'coast',label:'해안 동쪽',x:-6776,z:11708,y:87,az:-.38,tilt:.31,span:20},
 {key:'winter',label:'겨울 숲 절벽',x:-7475,z:-2649,y:133,az:.19,tilt:.41,span:13}
].filter(p=>{
 const s=sites[p.key];
 return s?.new.cliffBlocks&&p.x>=s.x0&&p.x<s.x0+s.size&&p.z>=s.z0&&p.z<s.z0+s.size;
});
let preset=habitat?null:localViews.length?cliffViews[0]:cliffViews.find(p=>p.key==='coast');
let key=preset?preset.key:habitat&&sites.winter?'winter':sites.basin?'basin':sites.winter?'winter':Object.keys(sites)[0];
let mode=preset?preset.mode||'surface':'all',rev=1;
let N=sites[key].size,NN=N*N,az=bearings[key]||.55,tilt=.69,zoom=1,frame=0,drag=null,state=null,px=0,py=0;
const terrainOnly=()=>false,temperatureMode=()=>false,marking=()=>false;
// @shared palette
Object.assign(byColor,{
 turf:[117,157,67],pine:[52,107,86],broadleaf:[105,148,64],birch:[173,160,129],
 reed:[169,181,82],fern:[71,133,66],flower:[230,161,67],flowerBlue:[124,147,231],
 flowerRed:[210,67,67],mud:[93,84,71],moss:[106,132,66],clay:[148,164,183],
 granite:[153,114,98],calcite:[200,201,191],andesite:[132,137,140],podzol:[130,90,54],
 rock:[143,143,134],tuff:[107,118,108],coal:[88,89,86],iron:[155,130,113],copper:[109,143,125],
 gravel:[164,156,149],earth:[163,160,133],water:[60,136,168],ice:[145,198,226],
 foliage:[78,131,73],snow:[232,241,246],grass:[128,161,77],dark:[73,82,78]
});
const material=blocks.palette.map(id=>{
 const k=id.split(':').pop();
 if(/^(air|cave_air|void_air|light|barrier|structure_void)$/.test(k))return 'air';
 for(const ore of ['coal','iron','copper'])if(k.endsWith(ore+'_ore'))return ore;
 if(k.includes('tuff'))return 'tuff';
 if(/snow/.test(k))return 'snow';
 if(k.includes('leaves'))return /spruce|pine|fir_/.test(k)?'pine':/oak|birch/.test(k)?'broadleaf':'foliage';
 if(k.includes('birch_log'))return 'birch';
 if(/andesite/.test(k))return 'andesite';
 if(/calcite|diorite/.test(k))return 'calcite';
 for(const m of ['granite','podzol','clay','mud','moss'])if(k.includes(m))return m;
 return mat(id);
});
const flora=blocks.palette.map(id=>/poppy|rose|red_tulip|berry/.test(id)?'flowerRed':
 /blue_orchid|cornflower|allium/.test(id)?'flowerBlue':
 /flower|tulip|daisy|dandelion|lily_of_the_valley/.test(id)?'flower':
 /reeds|cane|cattail/.test(id)?'reed':/fern|bush|vine|kelp/.test(id)?'fern':'turf');

// Compare the saved vegetation by relative height, so that a rising hill alone
// does not count as a change of plant. Order in the storage file is irrelevant.
function floraColumns(r){
 const cols=Array(NN);
 for(const field of ['leaves','logs','plants']){
  const a=r[field];
  for(let p=0;p<a.length;p+=3){
   const i=a[p];
   (cols[i]??=[]).push((a[p+1]-r.ground[i])*blocks.palette.length+a[p+2]);
  }
 }
 return cols.map(list=>list.sort((a,b)=>a-b).join(','));
}
function layer(side){
 const site=sites[key],r=site[side?'new':'old'],ground=r.ground;
 const h=new Float32Array(NN),kinds=[],trees={boxes:[],tall:new Float32Array(NN)};
 const surface=new Array(NN),leaf=new Uint8Array(NN),vegetation=floraColumns(r);
 const waterTop=new Array(NN),waterId=new Array(NN),snow=new Array(NN);
 const cliffs=r.cliffBlocks?Array(NN):null;
 let wetCliff=false;
 // The input contains exactly the exposed depths in descending Y order.
 // Retain palette IDs for comparison even when display colours coincide.
 if(cliffs)for(let p=0;p<r.cliffBlocks.length;p+=4){
  const c=r.cliffBlocks,i=c[p],id=c[p+2];
  (cliffs[i]??=[]).push(2*id+c[p+3]);
  if(fluid[id])wetCliff=true;
 }
 const bare=mode==='terrain',withPlants=mode==='all'||mode==='plants';
 const showWater=!bare&&$('water').checked;
 let lo=Infinity,hi=-Infinity,submerged=false;
 for(let i=0;i<NN;i++){
  const top=ground[i]+1-.5*r.half[i];
  h[i]=top+(bare?0:r.groundSnow[i]/8);
  kinds[i]=bare?'earth':r.groundSnow[i]?'snow':material[r.material[i]];
  if(mode==='plants'&&!r.groundSnow[i])kinds[i]='earth';
  surface[i]=r.material[i]+'|'+r.groundSnow[i];
  lo=Math.min(lo,ground[i]);hi=Math.max(hi,h[i]);
 }
 for(let p=0;p<r.water.length;p+=3){
  const i=r.water[p], y=r.water[p+1],id=r.water[p+2],k=material[id]==='ice'?'ice':'water';
  waterTop[i]=y+1;
  waterId[i]=id;
  surface[i]+='|'+id+'@'+y;
  if(showWater){
   h[i]=Math.max(h[i],y+(k==='ice'?1:.875));kinds[i]=k;hi=Math.max(hi,h[i]);
  }
 }
 // A disconnected water or ice voxel is never a height field. Leave the
 // terrain face beneath it and the air gap in between completely intact.
 const suspended=new Set(),wet=r.waterBlocks;
 for(let p=0;p<wet.length;p+=3)suspended.add(wet[p]+wet[p+1]*NN);
 for(let p=0;p<wet.length;p+=3){
  const i=wet[p],y=wet[p+1],id=wet[p+2];
  surface[i]+='|voxel'+id+'@'+y;
  if(!showWater)continue;
  const k=material[id]==='ice'?'ice':'water';
  const height=k==='ice'||suspended.has(i+(y+1)*NN)?1:.875;
  trees.boxes.push([i,y,k,height,false]);
  trees.tall[i]=Math.max(trees.tall[i],y+height);
 }
 if(withPlants){
  for(const field of ['logs','leaves','plants']){
   const a=r[field],isPlant=field==='plants';
   for(let p=0;p<a.length;p+=3){
    const i=a[p],y=a[p+1],id=a[p+2];
    if(y<waterTop[i]||suspended.has(i+y*NN))submerged=true;
    if(field==='leaves')leaf[i]=1;
    const k=isPlant?flora[id]:material[id];
    const height=isPlant&&/short_grass|flower|fern|poppy|dandelion/.test(blocks.palette[id])?.75:1;
    if(y+height<=h[i])continue;
    trees.boxes.push([i,y,k,height,isPlant]);
    trees.tall[i]=Math.max(trees.tall[i],y+height);
   }
  }
 }
 if(!bare){
  const a=r.snowBlocks;
  for(let p=0;p<a.length;p+=4){
   const i=a[p],y=a[p+1],depth=a[p+3]/8;
   // Count saved layers independently of the display toggles. A canopy
   // deposit changes the whole scene, not the plant or its substrate.
   const onWater=y===waterTop[i],onGround=y===ground[i]+1,onSuspended=suspended.has(i+(y-1)*NN);
   const relative=(y-ground[i])*8+a[p+3];
   (snow[i]??=[]).push(relative);
   if(onWater||onGround||onSuspended)surface[i]+='|snow'+relative;
   if((onWater||onSuspended)&&!showWater)continue;
   if(y+depth<=h[i])continue;
   if(onGround||onWater){
    h[i]=y+depth;kinds[i]='snow';
   }else if(onSuspended||mode==='all'){
    trees.boxes.push([i,y,'snow',depth,false]);trees.tall[i]=Math.max(trees.tall[i],y+depth);
   }
  }
 }
 return {site,r,ground,h,kinds,trees,lo,hi,leaf,vegetation,surface,submerged,
  cliffs,waterTop,waterId,showWater,wetCliff,
  snow:snow.map(column=>column.sort((a,b)=>a-b).join(','))};
}

const fluid=blocks.palette.map((id,i)=>material[i]==='water'||/^minecraft:(frosted_)?ice$/.test(id));
function cliffChanged(a,b,i){
 const left=a.cliffs?.[i],right=b.cliffs?.[i];
 if(!left||!right)return false;
 // Compare shared depths only. A lower neighbour can expose more rock
 // without changing the material in this column.
 for(let d=0;d<Math.min(left.length,right.length);d++)if(left[d]!==right[d])return true;
 return false;
}

// Standard orthographic projection, surface mesh, WebGL lighting and block shadows.
// @shared webgl
 function cliffSide(i,x,z,cut,d,brightness){
  function panel(lo,hi,k,lit=brightness){
   lo=Math.max(lo,cut);
   if(hi>lo)side(x,z,hi,lo,d,tint(i,byColor[k]),lit,.975);
  }
  const ground=v.ground[i],surface=ground+1-.5*v.r.half[i];
  const plain=mode==='terrain'||mode==='plants';
  const end=v.showWater?v.waterTop[i]:undefined;
  let base=surface;
  if(end!==undefined){
   if(material[v.waterId[i]]==='ice'){
    panel(surface,end-1,'water');panel(end-1,end,'ice');base=end;
   }else{
    base=end-.125;panel(surface,base,'water');
   }
  }
  if(v.h[i]>base)panel(base,v.h[i],'snow');
  panel(ground,surface,plain?'earth':material[v.r.material[i]]);
  for(let y=ground-1;y+1>cut;y--){
   const code=v.cliffs[i][ground-y-1],id=code>>1;
   if(material[id]==='air'||(fluid[id]&&!v.showWater))continue;
   const color=plain&&!fluid[id]?'earth':material[id];
   panel(y,y+1-.5*(code&1),color,brightness*(.98+.04*grain(i,y)));
  }
 }
 const occupied=new Set();
 for(const [i,y,,height,plant] of v.trees.boxes)if(!plant&&height===1)occupied.add(i+NN*y);
 for(const [i,y,k,height,plant] of v.trees.boxes){
  const x=i%N,z=(i/N)|0,h=y+height;
  if(h<=v.h[i])continue;
  const col=tint(i,byColor[k]),strength=(.91+.17*grain(i,y))*(h<v.trees.tall[i]?.82:1);
  if(plant){
   // Crossed stems keep the ground visible through low vegetation.
   const base=Math.max(y,v.h[i]),stem=k.startsWith('flower')?byColor.fern:col;
   const tip=k.startsWith('flower')?h-.25:h;
   for(let s=0;s<2;s++){
    const strip=(a,b,color)=>face([x,a,z+s],[x+1,a,z+1-s],[x+1,b,z+1-s],[x,b,z+s],color,strength,.72);
    if(tip>base)strip(base,tip,stem);
    if(tip<h)strip(Math.max(base,tip),h,col);
   }
  }else{
   if((k==='ice'||k==='water')&&y>v.h[i]&&!occupied.has(i+(y-1)*NN))
    top(x,z,y,col,strength*.55);
   if(height<1||!occupied.has(i+h*NN))top(x,z,h,col,strength*1.075);
   for(let d=0;d<4;d++){
    const j=i+pad[d],inside=x+dx[d]>=0&&x+dx[d]<N&&z+dz[d]>=0&&z+dz[d]<N;
    if(inside&&(occupied.has(j+y*NN)||v.h[j]>=h))continue;
    side(x,z,h,Math.max(y,v.h[i]),d,col,strength,.89);
   }
  }
  if(v.trees.tall[i]===h)flat.set([col[0]*strength,col[1]*strength,col[2]*strength,255],4*i);
 }
// @shared finish

// Select a patch rich in observed differences, with enough context on all sides.
// A summed-area table keeps this bounded even for a 144×144 window.
function focalPoint(weights){
 const stride=N+1,sum=new Float64Array(stride*stride);
 for(let z=0;z<N;z++)for(let x=0;x<N;x++){
  const j=(z+1)*stride+x+1;
  sum[j]=weights[z*N+x]+sum[j-1]+sum[j-stride]-sum[j-stride-1];
 }
 const r=Math.max(1,Math.min(10,Math.floor(N*.14)));
 // Keep the oblique close-up inside the sampled square. The change-count
 // window remains local, independent of the camera's wider field of view.
 const margin=Math.max(r,Math.floor(N/3));
 let best=-Infinity,focus=Math.floor(N/2)*N+Math.floor(N/2);
 for(let z=margin;z<N-margin;z++)for(let x=margin;x<N-margin;x++){
  const a=(z-r)*stride+x-r,b=(z+r+1)*stride+x+r+1;
  const total=sum[b]-sum[a+2*r+1]-sum[b-2*r-1]+sum[a];
  const d=((z-N/2)**2+(x-N/2)**2)/(N*N);
  const score=(total+weights[z*N+x])*(1-.6*d)-d;
  if(score>best){best=score;focus=z*N+x}
 }
 return focus;
}
function refresh(recenter=true){
 N=sites[key].size;NN=N*N;
 shadow=new Float32Array(NN);flat=new Uint8ClampedArray(NN*4);map.width=map.height=N;
 const layers=[layer(0),layer(1)],[a,b]=layers;
 const cover=new Float32Array(NN),diff=new Int8Array(NN),weights=new Float32Array(NN);
 const lo=Math.min(a.lo,b.lo),hi=Math.max(a.hi,b.hi);
 let changed=0;
 for(let i=0;i<NN;i++){
  cover[i]=Math.max(a.h[i],b.h[i],a.trees.tall[i],b.trees.tall[i]);
  const delta=b.ground[i]-a.ground[i]-.5*(b.r.half[i]-a.r.half[i]);
  const soil=a.surface[i]!==b.surface[i]||cliffChanged(a,b,i),plant=a.vegetation[i]!==b.vegetation[i];
  const ground=delta!==0;
  const changedHere=mode==='terrain'?ground:mode==='surface'?soil:mode==='plants'?plant:
   ground||soil||plant||a.snow[i]!==b.snow[i];
  if(changedHere){
   changed++;
   diff[i]=mode==='terrain'?Math.sign(delta):rev?1:-1;
   weights[i]=mode==='terrain'?Math.min(5,Math.abs(delta)):mode==='all'?
    1+2*(a.leaf[i]!==b.leaf[i])+Math.min(3,Math.abs(a.trees.tall[i]-b.trees.tall[i])*.25)+Math.min(2,Math.abs(delta)):1;
  }
 }
 const framing=recenter?{frameCover:cover,center:(lo+hi)*.5}:{frameCover:state.frameCover,center:state.center};
 state={layers,cover,diff,changed,focus:focalPoint(weights),floor:lo-5,...framing};
 show();if(recenter)focusPatch(preset);
}
function info(){
 const [a,b]=state.layers;
 $('climateTip').hidden=true;
 cliffViews.forEach((p,i)=>pressed('cliff-'+i,preset===p));
 for(const id in names)pressed('loc-'+id,id===key);
 for(const id in modes)pressed('mode-'+id,id===mode);
 $('stamp').textContent=names[key]+'  /  '+versions[rev];
 $('stamp').style.background=rev?'#e3f8e9f5':'#e0ecfff5';
 $('before').textContent=versions[0];$('after').textContent=versions[1];
 pressed('before',rev===0);pressed('after',rev===1);
 $('name').textContent=names[key];
 $('coordinate').textContent='X '+fmt(a.site.x0)+' · Z '+fmt(a.site.z0)+'부터 '+N+' × '+N+'칸';
 $('about').textContent={
  all:'스페이스를 눌러 같은 자리의 두 모습을 번갈아 보세요. 나무 사이와 비탈을 살펴보세요.',
  terrain:'나무와 물, 얇은 눈을 걷어 냈어요. 골짜기의 깊이와 비탈의 모양을 비교해 보세요.',
  surface:a.cliffs?'절벽 옆면을 가리키면 그 높이의 블록이 보여요. 스페이스로 같은 자리에서 전후를 바꿔 보세요.':
   '나무와 풀을 숨겼어요. 흙과 자갈, 바위가 만나는 곳을 보세요. 물을 숨기면 바닥도 볼 수 있어요.',
  plants:'나무와 풀을 지면과 함께 그렸어요. 잎 사이의 빈틈이나 낮은 식물이 이어지는 곳을 보세요.'
 }[mode];
 if(preset?.note&&mode===(preset.mode||'surface'))
  $('about').textContent=preset.note+'  X '+preset.x+' · Y '+preset.y+' · Z '+preset.z;
 if((a.submerged||b.submerged)&&$('water').checked)
  $('about').textContent+=' 물에 가린 식물은 ‘물과 얼음’을 끄면 볼 수 있어요.';
 $('waterBox').hidden=mode==='terrain'||!(a.wetCliff||b.wetCliff||a.r.water.length+b.r.water.length+a.r.waterBlocks.length+b.r.waterBlocks.length);
 $('metricName').textContent={terrain:'지면 높이가 달라진 칸',surface:a.cliffs?'지표·절벽·눈·물이 달라진 칸':'지표 재료·눈·물·얼음이 달라진 칸',plants:'식물이 달라진 칸',all:'지형·지표·물·식물·눈이 달라진 칸'}[mode];
 $('delta').textContent=fmt(state.changed)+' / '+fmt(NN)+'칸';
 $('detail').textContent=mode==='plants'?'잎이 덮은 칸　'+fmt(a.leaf.reduce((x,y)=>x+y,0))+' → '+fmt(b.leaf.reduce((x,y)=>x+y,0)):'';
 $('diagnosis').textContent=$('diff').checked?
  (mode==='terrain'?'주황은 높아진 곳, 파랑은 낮아진 곳이에요.':'달라진 칸을 기존 월드에서는 파랑, 시험 월드에서는 주황으로 표시해요.'):
  '차이 강조를 켜면 달라진 칸을 찾기 쉬워요.';
 $('tech').textContent=gl?'마우스로 돌리고, 오른쪽 버튼을 누른 채 끌어 이동하세요. 휠로 확대할 수 있어요.':'브라우저의 3D 가속이 꺼져 있어 같은 블록을 컴퓨터가 직접 그립니다. 움직임이 느리면 그래픽 가속을 켠 브라우저에서 열어 보세요.';
 $('scope').textContent=(a.cliffs?
  '저장된 월드에서 이웃 지면보다 높아 드러난 옆면을 높이별로 읽었습니다. 절벽 재료는 양쪽에서 함께 드러나는 깊이까지 비교합니다.':
  '이 자료에는 절벽 옆면 기록이 없어 지표색을 아래로 늘려 그렸습니다.')+
  ' 표본 바깥쪽 회녹색 단면은 잘린 경계입니다. 풀 모양과 색은 단순화했고 내부 동굴과 게임의 조명, 셰이더는 표시하지 않습니다.';
}
function updateFlat(){}
// @shared camera
// In a browser without WebGL, rasterize the very same triangles into a depth
// buffer. This also keeps overhanging leaves and gaps visible while rotating.
let softMesh,softImage,depth;
function softwareDraw(w,h){
 const ctx=canvas.getContext('2d'),{ca,sa,ct,st,u,mid}=state.projection;
 if(!softImage||softImage.width!==w||softImage.height!==h){
  softImage=ctx.createImageData(w,h);depth=new Float32Array(w*h)
 }
 const pixels=softImage.data;pixels.fill(0);depth.fill(-Infinity);
 const {coord,bytes,offset}=softMesh;
 const X=new Float64Array(3),Y=new Float64Array(3),D=new Float64Array(3);
 const sx=w*(.5+px),sy=h*(.5+py);
 for(let i=0;i<offset;i+=30){
  for(let p=0,k=i>>1;p<3;p++,k+=5){
   const x=coord[k],y=coord[k+1]/8-state.center,z=coord[k+2],t=sa*x+ca*z;
   X[p]=sx+(ca*x-sa*z)*u*.5;
   Y[p]=sy-(y*ct-t*st-mid)*u*.5;
   D[p]=t*ct+y*st;
  }
  const left=Math.max(0,Math.floor(Math.min(X[0],X[1],X[2]))),right=Math.min(w-1,Math.floor(Math.max(X[0],X[1],X[2])));
  if(left>right)continue;
  const top=Math.max(0,Math.floor(Math.min(Y[0],Y[1],Y[2]))),bottom=Math.min(h-1,Math.floor(Math.max(Y[0],Y[1],Y[2])));
  if(top>bottom)continue;
  const ax=X[1]-X[0],ay=Y[1]-Y[0],bx=X[2]-X[0],by=Y[2]-Y[0],det=ax*by-ay*bx;
  if(Math.abs(det)<1e-7)continue;
  const r=(bytes[i+6]+bytes[i+16]+bytes[i+26])/3,g=(bytes[i+7]+bytes[i+17]+bytes[i+27])/3,b=(bytes[i+8]+bytes[i+18]+bytes[i+28])/3;
  for(let y=top;y<=bottom;y++){
   const sy=y+.5-Y[0];
   for(let x=left;x<=right;x++){
    const sx=x+.5-X[0],a=(sx*by-sy*bx)/det;
    if(a<-.000001||a>1.000001)continue;
    const c=(ax*sy-ay*sx)/det;if(c<-.000001||a+c>1.000001)continue;
    const d=D[0]+a*(D[1]-D[0])+c*(D[2]-D[0]),k=y*w+x;
    if(d<depth[k])continue;
    depth[k]=d;pixels[k*4]=r;pixels[k*4+1]=g;pixels[k*4+2]=b;pixels[k*4+3]=255;
   }
  }
 }
 ctx.putImageData(softImage,0,0);
}
function draw(){
 frame=0;
 const ratio=gl?Math.min(2,window.devicePixelRatio||1):Math.min(1,1280/Math.max(1,canvas.clientWidth));
 const w=Math.max(1,Math.round(canvas.clientWidth*ratio)),h=Math.max(1,Math.round(canvas.clientHeight*ratio));
 if(canvas.width!==w||canvas.height!==h){canvas.width=w;canvas.height=h}
 const ca=Math.cos(az),sa=Math.sin(az),ct=Math.cos(tilt),st=Math.sin(tilt);
 const {spanX,spanY,mid}=fit(ca,sa,ct,st),u=1.86*zoom/Math.max(spanX/w,spanY/h);
 state.projection={ca,sa,ct,st,mid,u};
 if(gl){
  gl.viewport(0,0,w,h);gl.clear(gl.COLOR_BUFFER_BIT|gl.DEPTH_BUFFER_BIT);
  gl.uniform4f(rotate,ca,sa,ct,st);gl.uniform4f(screen,u/w,u/h,state.center,mid);
  gl.uniform2f(gl.getUniformLocation(program,'pan'),2*px,-2*py);
  gl.uniform1f(gl.getUniformLocation(program,'level'),-9999);
  gl.drawArrays(gl.TRIANGLES,0,indexCount)
 }else softwareDraw(w,h);
 $('angle').textContent='시선 '+Math.round(tilt*180/Math.PI)+'° · '+Math.round(zoom*100)+'%';
 $('north').setAttribute('transform','rotate('+(az*180/Math.PI)+' 23 32)');
 pressed('top',Math.abs(tilt-Math.PI/2)<.001);pressed('oblique',tilt<Math.PI/2-.001);
 document.documentElement.dataset.ready='true';
 document.documentElement.dataset.renderer=gl?'webgl2':'software-3d';
}
// @shared draw
function focusPatch(p){
 const s=sites[key],i=p?(p.z-s.z0)*N+p.x-s.x0:state.focus,w=canvas.clientWidth||1,h=canvas.clientHeight||1;
 const tx=i%N+.5-N*.5,tz=Math.floor(i/N)+.5-N*.5;
 az=p?p.az:(bearings[key]||.55);tilt=p?p.tilt:.72;
 const ca=Math.cos(az),sa=Math.sin(az),ct=Math.cos(tilt),st=Math.sin(tilt);
 const {spanX,spanY,mid}=fit(ca,sa,ct,st);
 zoom=p?Math.min(20,Math.min(w/1.12,h)*Math.max(spanX/w,spanY/h)/(.93*p.span)):
  Math.min(4.7,Math.max(1.65,N/33));
 const u=.93*zoom/Math.max(spanX/w,spanY/h);
 const landing=Math.max(state.layers[0].h[i],state.layers[1].h[i]);
 const y=p?p.y:(state.cover[i]+landing)*.5;
 // Both reference outcrops sit near the east cut. Leave more space on
 // their inland side when a wide viewport would otherwise show the void.
 const inset=p&&p.key==='coast'&&tx>N*.2?Math.min(.23,Math.max(0,.5-(N*.5-tx-.5)*u/w)):0;
 px=inset-(tx*ca-tz*sa)*u/w;
 py=((y-state.center)*ct-(tx*sa+tz*ca)*st-mid)*u/h;
 drawSoon();
}
function navigate(id){
 key=id;preset=localViews.length?null:cliffViews.find(p=>p.key===id);$('water').checked=true;refresh();
}
function change(v){
 if(v===rev)return;
 rev=v;
 if(mode!=='terrain')for(let i=0;i<NN;i++)if(state.diff[i])state.diff[i]=rev?1:-1;
 show();
}
function view(top){
 preset=null;info();
 az=top?0:(bearings[key]||.55);tilt=top?Math.PI*.5:.68;px=py=0;zoom=1;drawSoon()
}
// @shared zoom
setup();
$('water').checked=preset?.water!==false;
$('seed').textContent='시드 '+blocks.seed+'  ·  배율 '+blocks.scale;
for(const id in names)button('loc-'+id,names[id],()=>navigate(id),'locations');
for(const id in modes)button('mode-'+id,modes[id],()=>{mode=id;refresh(false)},'modes');
cliffViews.forEach((p,i)=>{
 const id='cliff-'+i;
 button(id,p.label,()=>{key=p.key;preset=p;mode=p.mode||'surface';$('water').checked=p.water!==false;refresh()},'cliffViews');
 $(id).title='X '+p.x+' · Y '+p.y+' · Z '+p.z;
});
$('cliffViews').hidden=!cliffViews.length;
$('before').onclick=()=>change(0);$('after').onclick=()=>change(1);
$('oblique').onclick=()=>view(false);$('top').onclick=()=>view(true);
$('reset').onclick=()=>{preset=null;info();focusPatch()};
$('reset').textContent='차이 가까이';$('reset').title='달라진 칸이 많은 곳을 확대합니다';
$('maskBox').hidden=true;
$('diff').onchange=()=>{show();$('diff').blur()};
$('water').onchange=()=>{refresh(false);$('water').blur()};
$('plus').onclick=()=>scale(1.24);$('minus').onclick=()=>scale(1/1.24);
$('how').textContent='스페이스로 전후 전환  ·  드래그 회전  ·  우클릭 이동  ·  휠 확대  ·  ← → 장소';
$('how').style.fontWeight='650';
$('how').style.color='#155c4b';
$('how').style.fontSize='14px';
// @shared picking
const nouns={grass_block:'잔디 블록',dirt:'흙',stone:'돌',andesite:'안산암',granite:'화강암',diorite:'섬록암',gravel:'자갈',coarse_dirt:'거친 흙',sand:'모래',mud:'진흙',podzol:'회백토',moss_block:'이끼 블록',snow_block:'눈 블록',snow:'눈',packed_ice:'꽁꽁 언 얼음',ice:'얼음',clay:'점토',water:'물',rooted_dirt:'뿌리내린 흙',tuff:'응회암',calcite:'방해석',deepslate:'심층암',grass:'잔디'};
function surfaceName(id){
 const raw=blocks.palette[id],k=raw.split(':').pop().replace(/^terrain_/,'').replace(/_slab$/,'');
 if(oreNames[k])return oreNames[k];
 if(k.startsWith('deepslate_')&&oreNames[k.slice(10)])return '심층암 '+oreNames[k.slice(10)];
 return (nouns[k]||k)+(raw.endsWith('_slab')?' 반 블록':'');
}
const oreNames={coal_ore:'석탄 광석',iron_ore:'철 광석',copper_ore:'구리 광석',lapis_ore:'청금석 광석'};
// The shared ray traversal gives the height interval visible in a column.
// Avoid picking an empty part of an overhang or an unmeasured sample cut.
let pickedY;
function pickLayer(v,i,entry,exit){
 const high=Math.min(v.h[i],entry);
 pickedY=Math.floor(high-1e-7);
 if(!v.cliffs||pickedY>=v.ground[i])return true;
 const code=v.cliffs[i]?.[v.ground[i]-pickedY-1];
 if(code===undefined)return false;
 const id=code>>1;
 return material[id]!=='air'&&(!fluid[id]||v.showWater)&&pickedY+1-.5*(code&1)>exit;
}
function probe(e){
 const tip=$('climateTip'),i=pickedColumn(e.clientX,e.clientY);
 if(i<0){tip.hidden=true;return}
 const [a,b]=state.layers;
 const where='X '+(a.site.x0+i%N)+' · Z '+(a.site.z0+Math.floor(i/N));
 if(a.cliffs){
  const desc=v=>{
   const d=v.ground[i]-pickedY;
   if(d===0)return surfaceName(v.r.material[i]);
   if(d>0){
    const code=v.cliffs[i]?.[d-1];
    return code===undefined?'가려진 곳':surfaceName(code>>1);
   }
   if(pickedY<v.waterTop[i])return pickedY===v.waterTop[i]-1?surfaceName(v.waterId[i]):'물';
   if((d===-1&&v.r.groundSnow[i])||(v.kinds[i]==='snow'&&pickedY===v.waterTop[i]))return '눈';
   return '지면 위';
  };
  tip.textContent=where+' · Y '+pickedY+'　'+desc(a)+' → '+desc(b);
 }else{
  const desc=v=>surfaceName(v.r.material[i])+' Y '+v.ground[i];
  tip.textContent=where+'　지면 '+desc(a)+' → '+desc(b);
 }
 tip.hidden=false
}
// On a close-up the sample centre is often off-screen. Keep the block
// under the pointer in place as the camera rotates about it.
function projected(x,y,z){
 const w=canvas.clientWidth,h=canvas.clientHeight;
 const ca=Math.cos(az),sa=Math.sin(az),ct=Math.cos(tilt),st=Math.sin(tilt);
 const {spanX,spanY,mid}=fit(ca,sa,ct,st),u=.93*zoom/Math.max(spanX/w,spanY/h);
 return [(x*ca-z*sa)*u/w,((x*sa+z*ca)*st-(y-state.center)*ct+mid)*u/h];
}
function rotationPivot(e){
 $('climateTip').hidden=true;
 if(!state.projection||e.button!==0||e.shiftKey)return;
 const i=pickedColumn(e.clientX,e.clientY);
 if(i<0)return;
 const point=[i%N+.5-N*.5,pickedY+.5,Math.floor(i/N)+.5-N*.5];
 return {point,screen:projected(...point)};
}
function holdPivot(){
 if(!drag.pivot)return;
 const {point,screen}=drag.pivot,[x,y]=projected(...point);
 px=drag.px+screen[0]-x;py=drag.py+screen[1]-y;
}
// @shared input
new ResizeObserver(drawSoon).observe(canvas);
refresh();
