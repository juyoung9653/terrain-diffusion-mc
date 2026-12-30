'use strict';
const $=id=>document.getElementById(id), scenes=JSON.parse($('data').textContent).scenes;
const canvas=$('scene'), ctx=canvas.getContext('2d'), stage=$('stage'), tip=$('tip');
const modes=['D','E','F'];
const metricNames=[
  ['maxDetour','최대 우회 폭'],['uphillSteps','수면이 높아지는 곳'],
  ['settledBankGap2','물가 2칸 이상 턱'],['higherDrySteps','땅에 생긴 새 턱'],
  ['longestRaisedBank','메운 물가 최장 길이'],['bankFill','메운 흙'],['addedWalls','별도로 쌓은 둑'],
  ['totalEarthwork','깎고 채운 전체 블록'],
  ['wetBanksAt80','강 밖 물 · 400틱']
];
const methods={
  D:'시험용 경로를 고정하고 현재 설치된 평야 보정으로 수면과 강변을 맞춥니다.',
  E:'상류와 하류를 잇는 길 중 땅을 적게 건드리는 내리막을 찾습니다. 물이 샐 수 있는 가장자리만 막습니다.',
  F:'같은 내리막을 따라가며 강변의 높이 차가 큰 곳을 다듬고, 바깥으로 갈수록 원래 기복을 남깁니다.'
};
let scene,mode='F',yaw,tilt,zoom,cut,overview=true,slice=false,dry=false,highlight=false,line=true,focus,bounds;
let picks=[],frame=0,drag=null,scale,tap=null,panX=0,panZ=0,paths;
const pressed=(id,on)=>$(id).setAttribute('aria-pressed',String(on));
const clamp=(n,lo,hi)=>Math.max(lo,Math.min(hi,n));
function mark(){tip.hidden=true;if(!frame)frame=requestAnimationFrame(render);}
// __BLOCKS__
function pathFor(v){
  const centers=[];
  for(let x=0;x<scene.width;x++){
    const wet=[];
    for(let i=x;i<v.source.length;i+=scene.width)if(v.source[i]!=null)wet.push(i);
    if(!wet.length)continue;
    const i=wet[Math.floor(wet.length/2)];
    centers.push({x,z:Math.floor(i/scene.width),i,ground:scene.ground[i],water:v.source[i]});
  }
  return centers;
}
function renderRoutes(point,height,L){
  if(!line||slice)return;
  const screen=key=>paths[key].filter(p=>p.x<L).map(p=>point(p.x+.5,height(p.i)+.04,p.z+.5));
  ctx.save();ctx.lineCap='round';ctx.lineJoin='round';
  function draw(points,stroke,width,dash){
    ctx.beginPath();ctx.setLineDash(dash);
    for(const p of points)ctx.lineTo(...p);
    ctx.strokeStyle=stroke;ctx.lineWidth=width;ctx.stroke();
  }
  if(mode!=='D'){
    const before=screen('D');
    draw(before,'#fffbefda',4,[5,6]);draw(before,'#9a4f24',2,[5,6]);
  }
  const pts=screen(mode);
  draw(pts,'#06416a9c',4,[]);draw(pts,'#f0ffffe6',1.8,[]);
  for(let j=7;j<pts.length-2;j+=15){
    const [x,y]=pts[j],a=pts[j-2],b=pts[j+2];
    ctx.save();ctx.translate(x,y);ctx.rotate(Math.atan2(b[1]-a[1],b[0]-a[0]));
    ctx.beginPath();ctx.moveTo(-4,-4);ctx.lineTo(2,0);ctx.lineTo(-4,4);
    ctx.lineWidth=5;ctx.strokeStyle='#134b74';ctx.stroke();
    ctx.lineWidth=2;ctx.strokeStyle='white';ctx.stroke();ctx.restore();
  }
  ctx.restore();
}
function profile(){
  const points=Object.values(paths).flat(), a=paths[mode];
  const high=Math.max(...points.map(p=>Math.max(p.ground,p.water)))+1;
  const low=Math.min(...points.map(p=>Math.min(p.ground,p.water)))-1;
  const y=h=>8+56*(high-h)/(high-low),x=i=>32+267*(i-a[0].x)/Math.max(1,a.at(-1).x-a[0].x);
  const svg=$('profile');svg.replaceChildren();
  function add(tag,attrs){
    const el=document.createElementNS(svg.namespaceURI,tag);
    for(const [k,v] of Object.entries(attrs))el.setAttribute(k,v);
    svg.append(el);return el;
  }
  for(const tick of [high,Math.round((high+low)/2),low]){
    add('line',{x1:30,x2:300,y1:y(tick),y2:y(tick),stroke:'#dfe5e2'});
    add('text',{x:0,y:y(tick)+3}).textContent='Y'+tick;
  }
  for(const [key,kind] of [['ground','ground'],['water','trace']]){
    const d=a.map((p,i)=>(i?'H'+x(p.x)+'V':'M'+x(p.x)+' ')+y(p[key])).join('');
    add('path',{d,class:kind});
  }
  if(slice)add('line',{x1:x(cut),x2:x(cut),y1:3,y2:70,stroke:'#ba6723','stroke-width':2});
}
function refresh(){
  for(const id of modes)pressed(id,id===mode);
  for(const [id,on] of Object.entries({highlight,dry,overview:!overview&&!slice,slice,line}))pressed(id,on);
  $('old').hidden=!line||mode==='D'||slice;
  $('now').hidden=!line||slice;
  $('cutMark').hidden=$('fillMark').hidden=!highlight;
  $('wallMark').hidden=!highlight||!scene.variants[mode].metrics.addedWalls;
  $('hint').hidden=highlight;
  $('hint').textContent=matchMedia('(max-width:840px)').matches?'끌어서 회전 · 두 손가락으로 확대':'끌어서 회전 · 휠로 확대';
  $('cutbox').hidden=!slice;
  $('cutpos').textContent='X '+(scene.minX+cut);
  $('method').textContent=methods[mode];
  for(const row of $('metrics').rows)for(let j=0;j<3;j++)row.cells[j+1].classList.toggle('hot',modes[j]===mode);
  profile();mark();
}
function reset(){
  yaw=.24;tilt=.83;zoom=1;panX=panZ=0;overview=true;slice=false;dry=false;
  $('cut').value=cut=focus.section;
  refresh();
}
function setMode(key){mode=key;refresh();}
function setScene(){
  scene=scenes[+$('site').value];
  const {width:w,depth:d,variants:v}=scene;
  paths=Object.fromEntries(modes.map(k=>[k,pathFor(v[k])]));
  const low=Math.min(...modes.map(k=>Math.min(...v[k].bed)));
  const high=Math.max(...modes.map(k=>Math.max(...['bed','flow','wall','source'].map(f=>Math.max(...v[k][f].filter(x=>x!=null))))));
  bounds={bottom:low-2,high,x:w*.5,z:d*.5,y:(high+low)*.5-1};
  const score=(p,j)=>Math.abs(p.z-paths.D[j].z)-.02*Math.abs(p.x-w/2);
  const peak=paths.F.reduce((best,p,j)=>score(p,j)>score(paths.F[best],best)?j:best,0);
  const p=paths.F[peak];
  focus={x:p.x+.5,z:p.z+.5,y:p.water,section:p.x};
  $('cut').min=0;$('cut').max=w-1;
  const table=$('metrics');table.replaceChildren();
  for(const [key,title] of [['','항목'],...metricNames]){
    const row=table.insertRow();
    for(const id of ['',...modes]){
      const cell=document.createElement(!id||!key?'th':'td');
      cell.textContent=!id?title:!key?id:v[id].metrics[key].toLocaleString('ko-KR',{maximumFractionDigits:2});
      row.append(cell);
    }
  }
  reset();
}
$('reset').onclick=reset;
$('overview').onclick=()=>{overview=slice||!overview;slice=false;zoom=1;panX=panZ=0;yaw=.24;tilt=.83;refresh();};
$('slice').onclick=()=>{
  slice=!slice;overview=!slice;zoom=1;panX=panZ=0;yaw=slice?1.46:.24;tilt=slice?.36:.83;
  if(slice)frameCut();
  refresh();
};
function frameCut(){
  cut=+$('cut').value;
  const p=paths.F[cut],center=paths.D[cut];
  panZ=(p.z+center.z)/2+.5-focus.z;
  zoom=Math.min(1,17/(Math.abs(p.z-center.z)+10));
}
$('cut').oninput=()=>{frameCut();refresh();};
$('dry').onclick=()=>{dry=!dry;refresh();};
$('line').onclick=()=>{line=!line;refresh();};
$('highlight').onclick=()=>{highlight=!highlight;refresh();};
for(const key of modes)$(key).onclick=()=>setMode(key);
document.addEventListener('keydown',e=>{
  if(e.ctrlKey||e.metaKey||e.altKey||e.target.tagName==='INPUT')return;
  if(modes.includes(e.key.toUpperCase()))setMode(e.key.toUpperCase());
  else if(e.key==='Home')reset();
});
scenes.forEach((s,i)=>$('site').add(new Option(s.title,i)));
$('site').onchange=setScene;setScene();
new ResizeObserver(mark).observe(stage);
