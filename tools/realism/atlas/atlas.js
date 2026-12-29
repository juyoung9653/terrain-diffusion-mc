'use strict';
const $=id=>document.getElementById(id), cv=$('view'),ctx=cv.getContext('2d');
const {names,scenes,pairs,blocks}=DATA;
const versions=DATA.habitatTrial===2?['시험 1','시험 2']:DATA.habitat?['기존','개선안']:['설정 5','설정 6'];
if(DATA.habitat){
  document.title='바이옴 관찰실 · 설정 6 '+versions.join('과 ');
  $('v5').textContent=versions[0];
  $('v6').textContent=versions[1];
  document.querySelector('header .kicker').textContent='TERRAIN DIFFUSION　 /　 설정 6　 /　 시험 월드';
}
// Deliberately schematic colours. The block inspector uses the saved identifiers.
const colors={
  grass_block:'#78a454', dirt:'#996f4e', dirt_path:'#b08a4d', rooted_dirt:'#8d6245',coarse_dirt:'#866045',
  podzol:'#735239',mycelium:'#978487',moss_block:'#719744',moss_carpet:'#7ba74b',
  mud:'#565354',clay:'#a9b0bb',gravel:'#948a86',sand:'#e6d39b',red_sand:'#c97444',
  stone:'#898c90',deepslate:'#4e5058',andesite:'#8e8d87',diorite:'#cfceca',granite:'#ac7160',
  tuff:'#71776d', basalt:'#5e5d70',smooth_basalt:'#5f6269',dripstone_block:'#91634e',pointed_dripstone:'#be8060',
  calcite:'#e9e5d8',amethyst_block:'#9777cb',budding_amethyst:'#7857ad',sculk:'#144146',sculk_vein:'#187074',
  obsidian:'#342e47',bedrock:'#45484e',ice:'#86c8e6',frosted_ice:'#97d0ef',packed_ice:'#9cccef',blue_ice:'#659cdc',
  snow:'#fcfdff',snow_block:'#ecf5ff',powder_snow:'#f4f9ff',magma_block:'#d96729',lava:'#ff7b24',
  water:'#4d9ac2',bubble_column:'#549dc5',rock_salt:'#d9bba9',native_sulfur:'#eacf45',gypsum:'#d9d1c4',
  glow_lichen:'#b5c780',azalea:'#619236',flowering_azalea:'#af759e',red_mushroom:'#d15542',brown_mushroom:'#a58060',
  fern:'#448245',large_fern:'#376d3f',short_grass:'#92b644',tall_grass:'#a6c354',dandelion:'#ffcc42',poppy:'#d65249',
  cornflower:'#6499e6',oxeye_daisy:'#fffae5',lily_pad:'#4b813e',sugar_cane:'#a2bf63',kelp:'#416d3a',seagrass:'#47825a',
  tall_seagrass:'#529153',kelp_plant:'#426a47',cactus:'#448042',vine:'#537e44',
  snowy_plant:'#f7fcff',cave_vines:'#9eb44d',cave_vines_plant:'#7f9a41'
};
const materials={grass_block:'잔디 블록',dirt:'흙',coarse_dirt:'거친 흙',podzol:'회백토',mud:'진흙',gravel:'자갈',
  sand:'모래',red_sand:'붉은 모래',clay:'점토',stone:'돌',deepslate:'심층암',andesite:'안산암',diorite:'섬록암',
  granite:'화강암',tuff:'응회암',calcite:'방해석',basalt:'현무암',smooth_basalt:'매끄러운 현무암',moss_block:'이끼 블록',
  dripstone_block:'점적석 블록',snow_block:'눈 블록',ice:'얼음',packed_ice:'꽁꽁 언 얼음',blue_ice:'푸른 얼음',
  water:'물',lava:'용암',magma_block:'마그마 블록',sculk:'스컬크',amethyst_block:'자수정 블록',rock_salt:'암염',native_sulfur:'자연황',
  gypsum:'석고',bedrock:'기반암',air:'공기',cave_air:'동굴 공기',void_air:'공기',obsidian:'흑요석',
  short_grass:'짧은 잔디',tall_grass:'키 큰 잔디',moss_carpet:'이끼 융단',glow_lichen:'발광 이끼',fern:'고사리',
  mud_bricks:'진흙 벽돌',terracotta:'테라코타',rooted_dirt:'뿌리내린 흙',cobblestone:'조약돌',mycelium:'균사체',
  budding_amethyst:'싹 틔우는 자수정',kelp_plant:'켈프 줄기',tall_seagrass:'키 큰 해초',powder_snow:'가루눈',
  sandstone:'사암',kelp:'켈프',seagrass:'해초',bubble_column:'거품 기둥',coal_ore:'석탄 광석',snow:'눈',
  acacia_log:'아카시아나무 원목',oak_log:'참나무 원목',large_fern:'큰 고사리',oxeye_daisy:'데이지',red_sandstone:'붉은 사암',
  spruce_log:'가문비나무 원목',spruce_leaves:'가문비나무 잎',oak_leaves:'참나무 잎',birch_log:'자작나무 원목',birch_leaves:'자작나무 잎',
  mangrove_roots:'맹그로브 뿌리',muddy_mangrove_roots:'진흙에 묻힌 맹그로브 뿌리',mangrove_log:'맹그로브 원목',mangrove_leaves:'맹그로브 잎',
  cave_vines:'동굴 덩굴',cave_vines_plant:'동굴 덩굴 식물',vine:'덩굴',red_mushroom:'빨간색 버섯',brown_mushroom:'갈색 버섯',
  lily_pad:'수련잎',cactus:'선인장',sugar_cane:'사탕수수',dead_bush:'마른 덤불',pointed_dripstone:'뾰족한 점적석'};

// The atlas reports saved coral types. Rendering is schematic and does not infer live growth.
for(const [kind,name,tint] of [['tube','관','#3973d4'],['fire','불','#ee645b'],['brain','뇌','#e68cc2'],
                             ['bubble','거품','#b969d6'],['horn','사방','#f1ca47']]){
  const coral=name+(kind==='horn'?'산호':' 산호');
  for(const [part,label] of [['',coral],['_block',coral+' 블록'],['_fan','부채형 '+coral],['_wall_fan','부채형 '+coral+' 벽']]){
    const id=kind+'_coral'+part;
    materials[id]=label;
    materials['dead_'+id]='죽은 '+label;
    colors[id]=tint;
  }
}

function color(k){
  if(colors[k])return colors[k];
  if(k.endsWith('_slab'))return color(k.slice(0,-5));
  if(k.endsWith('_sapling')||k.endsWith('_leaves'))return k.startsWith('spruce')?'#35664f':k.startsWith('birch')?'#85aa51':k.startsWith('jungle')?'#448338':'#59833b';
  if(/_(wood|log|roots)$/.test(k))return k.startsWith('birch')?'#eee3cb':k.startsWith('spruce')?'#513d2b':'#805934';
  if(k.includes('sandstone'))return '#d8be86';
  if(k.includes('terracotta'))return '#b77351';
  if(k.includes('amethyst'))return '#9f77d0';
  if(k.includes('sculk'))return '#206262';
  if(k.endsWith('_ore'))return k.includes('gold')?'#d0a83c':k.includes('copper')?'#86a092':k.includes('diamond')?'#6fc5c7':k.includes('iron')?'#ac8c79':'#4f545b';
  if(/bush|bamboo|vine|grass|spore|moss|dripleaf/.test(k))return '#659541';
  return '#888781';
}
const palette=blocks.map(([id,shape])=>{
  const k=id.split(':').pop(),base=parseInt(color(k).slice(1),16);
  const air=/^(cave_air|void_air|air)$/.test(k),liquid=/^(bubble_column|water)$/.test(k);
  const stem=/_(sapling|fungus)$|flower|tulip|dandelion|poppy|grass$|fern$|mushroom$|daisy|kelp|dripleaf|berry|sugar_cane|vine$|cave_vines|lichen|dripstone$|orchid|bamboo|roots$|azalea$|dead_bush|_coral(_(wall_)?fan)?$/.test(k);
  const plant=stem||/_(leaves|wood|log)$|moss_carpet|lily_pad|cactus/.test(k);
  const layers=(id==='minecraft:snow'||id==='snowrealmagic:snowy_plant')&&shape;
  const high=layers?Number(shape)/8:k==='moss_carpet'||k==='lily_pad'?.1:shape==='bottom'?.5:1;
  const rgb=[base>>16,base>>8&255,base&255];
  const shades=Array.from({length:36},(_,i)=>'rgb('+rgb.map(v=>Math.min(255,Math.floor(v*(.51+i*.017)))).join(',')+')');
  const label=layers?(k==='snow'?'눈 ':'식물을 덮은 눈 ')+layers+'층':materials[k]||k.split('_').join(' ');
  return {id,k,air,liquid,plant,stem,high,low:shape==='top'?.5:0,shades,label};
});
// Decode little-endian (palette index, repeat count) pairs. X varies fastest.

function expand(text,n){
  const bytes=atob(text),out=new Uint16Array(n);
  const read=i=>bytes.charCodeAt(i)+(bytes.charCodeAt(i+1)<<8);
  let p=0;
  for(let i=0;i<bytes.length;i+=4){
    const id=read(i),count=read(i+2);
    if(!palette[id]||!count||count+p>n)throw Error('저장 블록 데이터 오류');
    out.fill(id,p,p+count);
    p+=count;
  }
  if(p!==n)throw Error('저장 블록 개수 오류');
  return out;
}
const label=['육지','바다·해안','동굴'];
if(names.length>45)label.push('지점');
let diff=false;
let active=1,group=0,ver=1,s,volumes,cut,liquid=true,trees=true,mark=true,spin=-.64,pitch=.83,zoom=1;
let faces=[],queued=false,cameraY=0;
const press=(element,yes)=>element.setAttribute('aria-pressed',String(yes));
const clip=(n,min,max)=>Math.max(min,Math.min(max,n));
const title=i=>names[i][1];
const number=i=>Object.keys(scenes).filter(j=>names[j][2]===i).length;
$('total').textContent=(number(0)+number(1)+number(2))+' / 44종';

function button(text,fn,selected){
  const btn=document.createElement('button');
  btn.textContent=text;
  btn.onclick=fn;
  press(btn,selected);
  return btn;
}
function menu(){
  $('groups').replaceChildren(...label.map((text,i)=>{
    const btn=button(text,()=>{
      group=i;
      const first=Object.keys(scenes).find(k=>names[k][2]===group);
      if(first!==undefined)select(+first);
      else menu();
    },i===group);
    const count=document.createElement('small');
    count.textContent=number(i)+' / '+names.filter(n=>n[2]===i).length;
    btn.append(count);
    return btn;
  }));
  const list=$('list'),prev=list.scrollTop,prevX=list.scrollLeft;
  list.replaceChildren();
  names.forEach(([key,text,g],i)=>{
    if(g!==group)return;
    const sample=scenes[i],btn=button(text,()=>select(i),i===active),tag=document.createElement('span');
    btn.id='biome-'+i;
    btn.title=key;
    btn.disabled=!sample;
    tag.textContent=!sample?'미관측':sample.detail?(sample.bothTicked?'100틱':'저장'):
      sample.biomes.every(j=>j===i)?(DATA.habitat?'양쪽':'5 · 6'):versions[Number(sample.biomes[1]===i)];
    btn.append(tag);
    list.append(btn);
  });
  list.scrollTop=prev;
  list.scrollLeft=prevX;
  const btn=$('biome-'+active);
  if(btn){
    const bounds=list.getBoundingClientRect(),hit=btn.getBoundingClientRect();
    list.scrollTop+=Math.min(0,hit.top-bounds.top)+Math.max(0,hit.bottom-bounds.bottom);
    list.scrollLeft+=Math.min(0,hit.left-bounds.left)+Math.max(0,hit.right-bounds.right);
  }
}

function select(i){
  s=scenes[i];
  active=i;
  group=names[i][2];
  ver=s.detail||s.biomes[1]===i?1:0;
  const pair=pairs[s.pair],n=s.size*s.size*(s.y1-s.y0+1);
  volumes=s.data.map(d=>expand(d,n));
  $('cut').min=s.y0;
  $('cut').max=s.y1;
  $('kind').textContent=label[group]+'　/　'+names[i][0].split(':')[1];
  $('title').textContent=title(i);
  $('dims').textContent=s.size+' × '+s.size+'칸　·　Y '+s.y0+' ~ '+s.y1;
  $('coverage').textContent='기준점 · '+(s.bothTicked===true?'양쪽 100틱 확인 청크':'완성 청크');
  $('source').textContent='시드 '+pair.seed+'　·　배율 '+pair.scale+'　·　추가 모드 '+pair.extraMods+'개　·　공통 완성 청크 '+pair.chunks.toLocaleString()+'개　·　'+pair.runs.join(' / ');
  $('sides').replaceChildren(...[0,1].map(v=>{
    const btn=button('',()=>setVersion(v),v===ver),strong=document.createElement('b'),line=document.createElement('span');
    strong.textContent=versions[v]+'　'+title(s.biomes[v]);
    line.textContent=(s.detail?'기준 Y ':s.biomes[v]?'바닥 Y ':'같은 위치 Y ')+s.floors[v]+' · '+palette[s.bed[v]].label+'　/　바로 위 '+palette[s.above[v]].label;
    btn.title=palette[s.bed[v]].id+' / '+palette[s.above[v]].id;
    btn.append(strong,line);
    return btn;
  }));
  $('detail').textContent='추가 모드 '+pair.extraMods+'개　·　시드 '+pair.seed+'　·　표시 범위 전체에서 블록 종류, 눈 두께, 아래쪽 반 블록 여부가 다른 칸 '+s.differences.toLocaleString()+'개'
            +(s.biomes[0]!==s.biomes[1]?'　·　설정마다 같은 위치의 바이옴 또는 바닥 조건이 다릅니다.':'');
  menu();
  reset();
  setVersion(ver);
}
function reset(){
  spin=-.65;
  pitch=s.cave?1.02:.73;
  zoom=1;
  cut=s.cut;
  liquid=s.detail ? !['bed','cave'].includes(s.detail) :
    s.cave ? s.focused===true&&s.above.some(i=>palette[i].liquid) : !names[active][0].endsWith('ocean');
  trees=true;
  mark=true;
  $('cut').value=cut;
  cameraY=(s.y0+Math.max(...s.floors))/2+(s.cave?1:4);
  refresh();
}
// Keep the camera and cut height intact across setting changes.

function setVersion(i){
  ver=i;
  press($('v5'),ver===0);
  press($('v6'),ver===1);
  Array.from($('sides').children).forEach((el,j)=>press(el,j===i));
  refresh();
}
function refresh(){
  $('xyz').textContent=versions[ver]+'　 X '+s.x+'　Y '+s.floors[ver]+'　Z '+s.z;
  $('height').textContent='Y '+cut;
  press($('liquid'),liquid);
  press($('trees'),trees);
  press($('mark'),mark);
  press($('diff'),diff);
  $('hint').textContent=cut<s.floors[ver]?'기준점 아래를 보고 있습니다.':diff?'분홍색 테두리 · 변경된 블록':'드래그로 회전　·　휠로 확대　·　블록을 눌러 확인';
  schedule();
}
function schedule(){if(!queued){queued=true;requestAnimationFrame(draw)}}
// Project cubes in far-to-near order for the current camera quadrant.
function draw(){
  queued=false;
  const width=cv.clientWidth,height=cv.clientHeight,dpr=Math.min(2,window.devicePixelRatio||1);
  const w=Math.round(width*dpr),h=Math.round(height*dpr);
  if(cv.width!==w||cv.height!==h){cv.width=w;cv.height=h}
  ctx.setTransform(dpr,0,0,dpr,0,0);
  ctx.clearRect(0,0,width,height);
  const n=s.size,sq=n*n,cos=Math.cos(spin),sin=Math.sin(spin),sn=Math.sin(pitch),cs=Math.cos(pitch);
  const ratio=Math.min((width-30)/(1.48*n),(height-40)/(1.40*n*sn+cs*(s.cave?10:19)))*zoom;
  const X=x=>x*ratio*cos,Z=z=>z*ratio*sin;
  function point(x,y,z){
    return [width/2+X(x-n/2)+Z(z-n/2),height*.52+ratio*(sn*(-sin*(x-n/2)+cos*(z-n/2))-(y-cameraY)*cs)];
  }
  const sideX=sin<0?1:-1,sideZ=cos>0?1:-1;
  const block=volumes[ver];
  const visible=palette.map(t=>!t.air&&(liquid||!t.liquid)&&(trees||!t.plant));
  const full=palette.map((t,j)=>visible[j]&&!t.stem&&t.high===1&&t.low===0);
  const maxLayer=(cut-s.y0+1)*sq;
  faces=[];
  ctx.lineJoin='round';
  ctx.lineWidth=.65;
  function face(a,b,c,d,color,index){
    ctx.beginPath();
    ctx.moveTo(...a);
    ctx.lineTo(...b);
    ctx.lineTo(...c);
    ctx.lineTo(...d);
    ctx.closePath();
    ctx.fillStyle=color;
    ctx.fill();
    const different=diff&&block[index]!==volumes[1-ver][index];
    ctx.strokeStyle=different?'#ed3687':color;
    ctx.lineWidth=different?1.65:.65;
    ctx.stroke();
    faces.push([a,b,c,d,index]);
  }
  for(let zi=0;zi<n;zi++)for(let xi=0;xi<n;xi++){
    const z=sideZ>0?zi:n-zi-1,x=sideX>0?xi:n-xi-1;
    for(let i=z*n+x,y=s.y0;i<maxLayer;i+=sq,y++){
      const id=block[i];
      if(!visible[id])continue;
      const t=palette[id];
      const openX=t.stem||x+sideX<0||x+sideX>=n||!full[block[i+sideX]];
      const openZ=t.stem||z+sideZ<0||z+sideZ>=n||!full[block[i+sideZ*n]];
      const top=t.high<1||i+sq>=maxLayer||!full[block[i+sq]];
      if(!top&&!openX&&!openZ)continue;
      const pad=t.stem?.27:0;
      const nx=x+(sideX>0?1-pad:pad),fx=x+1-(nx-x),nz=z+(sideZ>0?1-pad:pad),fz=z+1-(nz-z);
      const up=y+t.high,lo=y+t.low;
      const a=point(nx,up,nz),b=point(fx,up,nz),c=point(fx,up,fz),d=point(nx,up,fz);
      const noise=((Math.imul(x+s.x0,19081)^Math.imul(z+s.z0,37147)^Math.imul(y,8147))>>>2)%6;
      const shade=t.shades;
      if(openZ)face(a,b,point(fx,lo,nz),point(nx,lo,nz),shade[13+noise],i);
      if(openX)face(a,d,point(nx,lo,fz),point(nx,lo,nz),shade[6+noise],i);
      if(top)face(a,b,c,d,shade[26+noise],i);
    }
  }
  if(mark&&cut>=s.floors[ver]){
    const x=s.x-s.x0,z=s.z-s.z0,y=s.floors[ver]+1;
    const corners=[[x,z],[x+1,z],[x+1,z+1],[x,z+1]].map(([i,j])=>point(i,y,j));
    ctx.beginPath();
    corners.forEach(([i,j])=>ctx.lineTo(i,j));
    ctx.closePath();
    ctx.lineWidth=4;
    ctx.strokeStyle='#3e3428';
    ctx.stroke();
    ctx.lineWidth=2;
    ctx.strokeStyle='#ffd06a';
    ctx.stroke();
    const p=point(x+.5,y,z+.5);
    ctx.beginPath();
    ctx.moveTo(...p);
    ctx.lineTo(p[0],p[1]-21);
    ctx.stroke();
    ctx.beginPath();
    ctx.arc(p[0],p[1]-24,4,0,Math.PI*2);
    ctx.fillStyle='#ffbb3c';
    ctx.fill();
    ctx.strokeStyle='white';
    ctx.stroke();
  }
  cv.dataset.faces=faces.length;
}
// The last painted face under the cursor is the visible one.

function pick(event){
  const box=cv.getBoundingClientRect(),x=event.clientX-box.left,y=event.clientY-box.top,n=s.size;
  for(let j=faces.length-1;j>=0;j--){
    const f=faces[j];
    let sign=0;
    for(let k=0;k<4;k++){
      const [ax,ay]=f[k],[bx,by]=f[(k+1)%4];
      sign+=Math.sign((bx-ax)*(y-ay)-(by-ay)*(x-ax));
    }
    if(Math.abs(sign)<3)continue;
    const i=f[4],coords=[s.x0+i%n,s.y0+Math.floor(i/n/n),s.z0+Math.floor(i/n)%n];
    const m=volumes.map(a=>palette[a[i]]);
    $('hint').textContent=coords.join(', ')+'　·　'+(m[0]===m[1]?m[0].label:versions[0]+' '+m[0].label+'　/　'+versions[1]+' '+m[1].label);
    $('hint').title=m.map(t=>t.id).join(' / ');
    return;
  }
}
let drag=null;
cv.onpointerdown=e=>{
  if(e.button!==0)return;
  cv.setPointerCapture(e.pointerId);
  drag=[e.clientX,e.clientY,spin,pitch];
};
cv.onpointermove=e=>{
  if(!drag)return;
  spin=drag[2]+(e.clientX-drag[0])*.009;
  pitch=clip(drag[3]+(e.clientY-drag[1])*.007,.10,1.565);
  schedule();
};
cv.onpointerup=e=>{
  if(drag&&Math.hypot(e.clientX-drag[0],e.clientY-drag[1])<4)pick(e);
  drag=null;
};
cv.onlostpointercapture=()=>drag=null;
function magnify(scale){zoom=clip(zoom*scale,.28,5);schedule()}
cv.addEventListener('wheel',e=>{e.preventDefault();magnify(Math.exp(-clip(e.deltaY,-240,240)*.0017))},{passive:false});
cv.onkeydown=e=>{
  if(e.code==='Space'){e.preventDefault();if(!e.repeat)setVersion(1-ver);return}
  if(e.key==='ArrowLeft')spin-=.14;
  else if(e.key==='ArrowRight')spin+=.14;
  else if(e.key==='ArrowUp')pitch=clip(pitch+.12,.1,1.565);
  else if(e.key==='ArrowDown')pitch=clip(pitch-.12,.1,1.565);
  else if(e.key==='+'||e.key==='=')magnify(1.2);
  else if(e.key==='-')magnify(.83);
  else return;
  e.preventDefault();
  schedule();
};
$('v5').onclick=()=>setVersion(0);
$('v6').onclick=()=>setVersion(1);
$('cut').oninput=e=>{cut=Number(e.target.value);refresh()};
$('liquid').onclick=()=>{liquid=!liquid;refresh()};
$('trees').onclick=()=>{trees=!trees;refresh()};
$('mark').onclick=()=>{mark=!mark;refresh()};
$('diff').onclick=()=>{diff=!diff;refresh()};
$('above').onclick=()=>{pitch=1.565;spin=0;schedule()};
$('angle').onclick=()=>{pitch=s.cave?1.02:.73;spin=-.65;schedule()};
$('plus').onclick=()=>magnify(1.25);
$('minus').onclick=()=>magnify(.8);
$('reset').onclick=reset;
window.addEventListener('resize',schedule);
const initial=Number(location.hash.slice(1))||DATA.initial;
select(scenes[initial]?initial:scenes[6]?6:Number(Object.keys(scenes)[0]));
