'use strict';
const $=id=>document.getElementById(id),data=JSON.parse($('data').textContent),scenes=data.scenes;
const canvas=$('scene'),ctx=canvas.getContext('2d'),stage=$('stage'),tip=$('tip');
const methods={
  F:['이전 강변','물길에 맞춰 양쪽 땅 보정','이전 실험에서 굽이와 강폭에 맞춰 강변의 흙을 깎고 채운 모습입니다.'],
  U:['보정 없음','흙과 수원을 그대로 두기','강변을 원래 높이로 돌리고, 수원과 바닥은 이전 물길에 맞춘 채로 둡니다.'],
  G:['수원만 한 칸','보정한 곳에 닿은 수원 내리기','강변을 원래대로 돌리고 맞닿은 수원만 한 칸 내립니다. 강바닥이 그대로라 그 부분은 한 칸 얕아집니다.'],
  H:['바닥도 한 칸','수원과 바닥을 함께 내리기','맞닿은 수원과 그 아래 강바닥을 함께 내립니다. 처음 물 깊이가 유지됩니다.'],
  I:['수면 조절','보정 없이 물길 높이 맞추기','낮은 물가에 맞춰 필요한 구간의 수면과 바닥을 함께 조정합니다. 강변은 원래 땅 그대로입니다.'],
  K:['등고선 보정','원래 지형을 따라 경사 잇기','원래 수원과 강바닥을 유지합니다. 물이 넘칠 수 있는 곳을 땅의 기복과 굽이 방향에 맞춰 다듬습니다.'],
  L:['수면과 경사','물 높이와 강변 함께 조절','먼저 물길을 조절하고, 강변은 원래 지형의 기복과 굽이 방향에 맞춰 다듬습니다.']
};
const modes=['F','G',data.best],buttons=['first','second','best'];
const metricNames=[
  ['loweredColumns','내린 수원'],['reachedOldLevel','다시 찬 곳'],['restoredSources','그중 수원 재생'],
  ['settledGapMean','평균 높이 차'],['settledBankGap2','물가 2칸 이상 턱'],
  ['bankCuts','깎은 강변'],['bankFill','메운 강변'],['longestRaisedBank','메운 최장 길이'],
  ['wetBanksAt80','강 밖 물 · 400틱']
];
let scene,raw,mode=data.best,yaw,tilt,zoom,cut,overview=false,slice=false,dry=false,highlight=false,focus,bounds,settled=true;
let picks=[],frame=0,drag=null,scale,tap=null,panX=0,panZ=0;
const pressed=(id,on)=>$(id).setAttribute('aria-pressed',String(on));
const clamp=(n,lo,hi)=>Math.max(lo,Math.min(hi,n));
function mark(){tip.hidden=true;if(!frame)frame=requestAnimationFrame(render);}
// __BLOCKS__
function markColumn(v,i,points){
  if(!highlight||dry)return;
  const spill=v.flow[i]!=null&&v.source[i]==null,restored=settled&&v.refillSource[i];
  if(!v.lowered[i]&&!spill)return;
  ctx.save();
  ctx.beginPath();for(const p of points)ctx.lineTo(...p);ctx.closePath();
  ctx.fillStyle=spill?'#e0462fc7':restored?'#833eacc4':'#ffffff22';
  ctx.fill();
  ctx.lineWidth=clamp(scale*.065,.7,2.6);
  ctx.strokeStyle=spill?'#a12016':restored?'#5e218a':'#ffac26';ctx.stroke();
  ctx.restore();
}
function updateModes(){
  buttons.forEach((id,k)=>{
    const [title,short]=methods[modes[k]],b=$(id);
    b.innerHTML='<b>'+(k+1)+'</b><span>'+title+'<small>'+short+'</small></span><i></i>';
    b.onclick=()=>setMode(modes[k]);
  });
  const table=$('metrics');table.replaceChildren();
  for(const [key,title] of [['','항목'],...metricNames]){
    const row=table.insertRow();
    for(const id of ['',...modes]){
      const cell=document.createElement(!id||!key?'th':'td');
      cell.textContent=!id?title:!key?modes.indexOf(id)+1:raw.variants[id].metrics[key].toLocaleString('ko-KR',{maximumFractionDigits:2});
      row.append(cell);
    }
  }
}
function refresh(){
  scene=settled?raw:raw.start;
  const m=raw.variants[mode].metrics;
  buttons.forEach((id,k)=>pressed(id,modes[k]===mode));
  for(const [id,on] of Object.entries({highlight,dry,overview,slice,start:!settled,settled}))pressed(id,on);
  $('cutMark').hidden=!highlight||!m.bankCuts;
  $('fillMark').hidden=!highlight||!m.bankFill;
  $('sourceMark').hidden=dry;
  $('flowMark').hidden=!settled||dry;
  $('dropMark').hidden=!highlight||!m.loweredColumns||dry;
  $('restoreMark').hidden=!highlight||!settled||!m.restoredSources||dry;
  $('spillMark').hidden=!highlight||!settled||!m.wetBanks||dry;
  $('help').hidden=highlight&&!dry;
  $('cutbox').hidden=!slice;
  $('cutpos').textContent='X '+(scene.minX+cut);
  $('method').textContent=m.insetFailed?
    (mode==='I'?'수면을 한 칸 내리거나 물길을 옮기는 범위 안에서 안전한 경로를 찾지 못해 원래 물길을 표시합니다.':'수면 조절만으로는 안전한 경로가 없어 원래 물길에 등고선 보정을 적용했습니다.'):methods[mode][2];
  $('detail').textContent=settled?
    (m.loweredColumns?'내린 '+m.loweredColumns+'칸 중 '+m.reachedOldLevel+'칸에 원래 높이까지 물이 다시 찼습니다. ':'')+
    (m.wetBanks?'강 밖 '+m.wetBanks+'칸에 물이 있습니다.':'강 밖에 찬 물은 없습니다.'):
    '강변을 '+m.bankCuts+'블록 깎고 '+m.bankFill+'블록 채웠습니다. 수원 '+m.loweredColumns+'칸을 내렸습니다.';
  for(const row of $('metrics').rows)for(let j=0;j<3;j++)row.cells[j+1].classList.toggle('hot',modes[j]===mode);
  mark();
}
function reset(){
  yaw=.38;tilt=.82;zoom=1;panX=panZ=0;overview=false;slice=false;dry=false;
  $('cut').value=cut=focus.section;
  refresh();
}
function setMode(key){mode=key;refresh();}
function setScene(){
  raw=scenes[+$('site').value];
  const {width:w,depth:d,variants:v}=raw;
  if(!raw.start){
    const empty=Array(w*d).fill(null);
    raw.start={...raw,variants:Object.fromEntries(Object.entries(v).map(([k,a])=>[k,{...a,flow:empty,flowLevel:empty}]))};
  }
  const low=Math.min(...Object.values(v).map(k=>Math.min(...k.bed)));
  const high=Math.max(...Object.values(v).map(k=>Math.max(...['bed','flow','source'].map(f=>Math.max(...k[f].filter(x=>x!=null))))));
  bounds={bottom:low-2,high,x:w*.5,z:d*.5,y:(high+low)*.5-1};
  let x0=Math.floor(w/2),max=-Infinity;
  const scores=Array(w).fill(0);
  for(let i=0;i<w*d;i++){
    const a=v.G,b=v.F,c=v[data.best];
    const wet=a.source[i]==null&&a.flow[i]!=null;
    scores[i%w]+=(wet?6:0)+(a.lowered[i]?2:0)+(a.refillSource[i]?1:0)+
      (b.source[i]==null&&c.source[i]==null&&b.bed[i]!==c.bed[i]?3:0);
  }
  for(let x=6;x<w-6;x++){
    let score=-.03*Math.abs(x-w/2);
    for(let j=-6;j<=6;j++)score+=(7-Math.abs(j))*scores[x+j];
    if(score>max){x0=x;max=score;}
  }
  const z=v.F.center[x0];
  focus={x:x0+.5,z:z+.5,y:v.F.source[x0+z*w],section:x0};
  $('cut').min=0;$('cut').max=w-1;
  updateModes();reset();
}
$('reset').onclick=reset;
$('overview').onclick=()=>{overview=slice||!overview;slice=false;zoom=1;panX=panZ=0;yaw=overview?.24:.38;tilt=.82;refresh();};
function frameCut(){
  cut=+$('cut').value;
  const c=raw.variants.F.center[cut];
  panZ=c+.5-focus.z;zoom=1;
}
$('slice').onclick=()=>{
  slice=!slice;overview=false;zoom=1;panX=panZ=0;yaw=slice?1.46:.38;tilt=slice?.36:.82;
  if(slice)frameCut();refresh();
};
$('cut').oninput=()=>{frameCut();refresh();};
$('dry').onclick=()=>{dry=!dry;refresh();};
$('highlight').onclick=()=>{highlight=!highlight;refresh();};
$('start').onclick=()=>{settled=false;refresh();};
$('settled').onclick=()=>{settled=true;refresh();};
document.addEventListener('keydown',e=>{
  if(e.ctrlKey||e.metaKey||e.altKey||e.target.tagName==='INPUT')return;
  if(['1','2','3'].includes(e.key))setMode(modes[+e.key-1]);
  if(e.key==='Home')reset();
});
scenes.forEach((s,i)=>$('site').add(new Option(s.title,i,false,s.id===data.first)));
$('site').onchange=setScene;
for(const k of ['G','H','U',...Object.keys(scenes[0].variants).filter(k=>!['F','G','H','U',data.best].includes(k))]){
  $('compare').add(new Option('② '+methods[k][0],k));
}
$('compare').onchange=()=>{modes[1]=$('compare').value;updateModes();setMode(modes[1]);};
setScene();
new ResizeObserver(mark).observe(stage);
