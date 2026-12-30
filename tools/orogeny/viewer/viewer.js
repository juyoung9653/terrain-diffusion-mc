'use strict';
const $=id=>document.getElementById(id), scenes=JSON.parse($('data').textContent).scenes;
const plains=['notch','widePlain','carvedPlain','carvedWide','gentle','flat','broad33'];
const rank=s=>plains.includes(s.id)?plains.indexOf(s.id):plains.length;
scenes.sort((a,b)=>rank(a)-rank(b));
const canvas=$('scene'), ctx=canvas.getContext('2d'), stage=$('stage'), tip=$('tip');
const modes=['A','C','D'], metricNames=[
  ['groundGapMean','수원 높이 차'],['settledGapMean','수면 높이 차'],['settledGap2','수면 차이 2칸 이상'],
  ['fullBedCut','파낸 강바닥'],['bankCuts','깎은 강변'],['bankFill','메운 강변'],
  ['addedWalls','새 둑 블록'],['wetBanksAt80','강 밖 물 · 400틱']
];
const methods={
  A:'수면보다 낮은 강변의 빈칸을 흙이나 돌로 막습니다. 주황색이 새로 쌓은 둑입니다.',
  D:'평평한 곳에서는 양쪽 강변을 따라 수면을 맞추고, 움푹 팬 곳만 좁게 메웁니다.',
  C:'낮은 강변에 맞춰 수원과 바닥을 내리고, 주변 물길의 높이도 함께 조정합니다.'
};
let scene, mode='D', yaw, tilt, zoom, cut, overview=false, slice=false, dry=false, highlight=true, focus, bounds;
let picks=[], frame=0, drag=null, scale, tap=null, panX=0, panZ=0;
const pressed=(id,on)=>$(id).setAttribute('aria-pressed',String(on));
const clamp=(n,lo,hi)=>Math.max(lo,Math.min(hi,n));
function mark() {
  tip.hidden=true;
  if (!frame) frame=requestAnimationFrame(render);
}
function refresh() {
  for (const id of modes) pressed(id,mode===id);
  $('method').textContent=mode==='C' && scene.variants.C.metrics.bankCuts ?
    '수원과 바닥을 함께 내리고, 물가의 가파른 땅을 깎아 경사를 줄입니다.' : methods[mode];
  if (mode==='A'&&!highlight) $('method').textContent='수면보다 낮은 강변의 빈칸을 막습니다. 새 둑도 주변 땅과 같은 색으로 보입니다.';
  if (mode==='D') {
    const m=scene.variants.D.metrics;
    if (scene.id==='mouth'||scene.id==='lake') $('method').textContent='하구와 호수에서는 기존 수면 높이를 유지합니다.';
    else if (!m.plainColumns) $('method').textContent='이 구간은 평야 보정을 적용하지 않고 이전 강변 규칙을 유지합니다.';
    else if (m.bedRestored) $('method').textContent='강 너머의 낮은 땅 때문에 깊게 파인 곳에서 수면과 강바닥을 함께 올려 수심을 유지합니다.';
  }
  for (const id of ['overview','slice','dry','highlight']) pressed(id,{overview,slice,dry,highlight}[id]);
  $('landLegend').hidden=$('bankLegend').hidden=!highlight;
  $('cutLegend').hidden=!highlight || !modes.some(k=>scene.variants[k].metrics.bankCuts>0);
  $('fillLegend').hidden=!highlight || !modes.some(k=>scene.variants[k].metrics.bankFill>0);
  $('naturalLegend').hidden=highlight;
  $('cutbox').hidden=!slice;
  $('cutpos').textContent='X '+(scene.minX+cut);
  for (let row of $('metrics').rows)
    for (let k=1;k<=3;k++) row.cells[k].classList.toggle('hot',modes[k-1]===mode);
  mark();
}
function setMode(id) { mode=id; refresh(); }
function reset() {
  yaw=.53; tilt=.72; zoom=1; overview=false; slice=false; dry=false; panX=panZ=0;
  cut=clamp(Math.floor(focus.section),0,scene.width-1);
  $('cut').value=cut;
  refresh();
}
function setScene() {
  scene=scenes[+$('site').value];
  const {width:w,depth:d,variants:v}=scene;
  const a=v.A,c=v.C,plain=v.D;
  // Rank the changed columns in one common frame, independent of the displayed variant.
  const targets=[];
  for (let i=0;i<w*d;i++) {
    const score=(a.wall[i]!=null?4:0)+(a.wall[i]!=null && c.wall[i]==null?5:0)
      +(plain.source[i]!==c.source[i]?1:0)+(plain.source[i]==null&&plain.bed[i]!==c.bed[i]?8:0);
    if (score) targets.push({x:i%w+.5,z:Math.floor(i/w)+.5,score});
  }
  const sum=targets.reduce((a,t)=>a+t.score,0);
  const mean=key=>targets.reduce((a,t)=>a+t[key]*t.score,0)/sum;
  const low=Math.min(...modes.map(k=>Math.min(...v[k].bed)));
  const high=Math.max(...modes.flatMap(k=>['bed','flow','wall','source'].map(f=>
      Math.max(...v[k][f].filter(y=>y!=null)))));
  const center=(low+high)*.5;
  bounds={bottom:low-2,high,x:w*.5,z:d*.5,y:center-.5};
  focus={x:mean('x')||w*.5,z:mean('z')||d*.5,y:center+.8,section:w*.5};
  if (targets.length) {
    const score=t=>t.score/(4+Math.hypot(t.x-focus.x,t.z-focus.z));
    const best=targets.reduce((a,b)=>score(b)>score(a)?b:a);
    focus.x=focus.section=best.x;
    if (d>=48) focus.z=best.z;
    if (w<22) {focus.x=w*.5; focus.z=d*.5;}
  }
  $('cut').min=0; $('cut').max=w-1;
  const table=$('metrics'); table.replaceChildren();
  for(const [k,title] of [['','항목'],...metricNames]) {
    const row=table.insertRow();
    for(const id of ['',...modes]) {
      const cell=document.createElement(!id || !k ? 'th':'td');
      cell.textContent=!id ? title : !k ? id : v[id].metrics[k].toLocaleString('ko-KR',{maximumFractionDigits:2});
      row.append(cell);
    }
  }
  $('note').textContent='물길 '+a.metrics.riverColumns.toLocaleString('ko-KR')+'칸의 원래 지면을 기준으로 평균 높이 차를 쟀습니다. 수원은 처음 놓은 물, 수면은 100틱 뒤의 물입니다. 물 흐름을 단순화한 모의실험입니다.';
  reset();
}
// __BLOCKS__
$('reset').onclick=reset;
$('overview').onclick=()=>{overview=!overview;zoom=1;slice=false;panX=panZ=0;refresh();};
$('slice').onclick=()=>{slice=!slice;overview=false;zoom=1;panX=panZ=0;yaw=slice?1.34:.53;tilt=slice?.32:.72;refresh();};
$('cut').oninput=()=>{cut=+$('cut').value;refresh();};
$('dry').onclick=()=>{dry=!dry;refresh();};
$('highlight').onclick=()=>{highlight=!highlight;refresh();};
for (const id of modes) $(id).onclick=()=>setMode(id);
document.addEventListener('keydown',e=>{
  if(e.ctrlKey||e.metaKey||e.altKey||['SELECT','INPUT'].includes(e.target.tagName))return;
  if(modes.includes(e.key.toUpperCase()))setMode(e.key.toUpperCase());
  else if(e.code==='Space' && e.target.tagName!=='BUTTON'){e.preventDefault();setMode(modes[(modes.indexOf(mode)+1)%3]);}
  else if(e.code==='Home')reset();
  else if(e.key==='+')magnify(1.25);
  else if(e.key==='-')magnify(.8);
  else if(e.key.startsWith('Arrow')){
    e.preventDefault();rotate(({ArrowLeft:.13,ArrowRight:-.13})[e.key]||0,({ArrowUp:.1,ArrowDown:-.1})[e.key]||0);
  }
});
for (const [label,plain] of [['평야와 넓은 강',true],['그 밖의 시험 지형',false]]) {
  const group=document.createElement('optgroup');
  group.label=label;
  scenes.forEach((s,i)=>{
    if (plains.includes(s.id)===plain) group.append(new Option(s.title,i,false,i===0));
  });
  $('site').append(group);
}
$('site').onchange=setScene;
setScene();
new ResizeObserver(mark).observe(stage);
