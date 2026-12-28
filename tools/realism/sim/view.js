// Shared atlas definitions are included by viewer.py.
let active,s,volumes,cut,ver,base,candidate,liquid,trees,mark,spin,pitch,zoom;
let faces=[],queued=false,cameraY=0,changed=false,biome=false;
const fmt=n=>n.toLocaleString('ko-KR');
const keys=Object.keys(scenes);
const text=(id,value)=>$(id).textContent=value;
const tags={water:'물길 계산',terrain:'높이 실험',forest:'식생 예측',geology:'지하 예측'};
function shades(rgb){
  if(DATA.mode==='seed'&&typeof seedShadesRGB==='function')return seedShadesRGB(rgb);
  return Array.from({length:36},(_,i)=>'rgb('+rgb.map(c=>Math.floor(c*(.52+i*.014))).join(',')+')');
}
const theme={ground:['지면 아래',[159,131,97]],surface:['지면',[152,181,104]],water:['물',[47,153,193]]};
for(const t of palette)if(t.id.startsWith('sim:')){
  const [name,rgb]=theme[t.k];
  t.shades=shades(rgb);t.label=name;
}
const accent=shades([248,121,60]);
const tints=[[147,159,166],[80,174,146],[167,187,96],[241,186,103],[111,148,209],[179,142,190],[200,144,112]];
let biomeShade;
const biomeMap=i=>i===0&&s.observed?s.observed:s.labels[i]==='이전 실험'?s.priorBiomes:s.biomeIds;
function highlight(i,t){
  const other=ver===base?candidate:base;
  if(biome){
    const col=i%(s.size*s.size);
    if(changed&&biomeMap(base)[col]!==biomeMap(candidate)[col])return accent;
    return biomeShade.get(biomeMap(ver)[col]);
  }
  if(changed&&volumes[ver][i]!==volumes[other][i])return accent;
  return s.group==='seed'&&t.tint?seedShades(i,t):t.shades;
}
function showBiome(i){
  if(!s.biomeIds)return;
  const col=i%(s.size*s.size);
  const a=s.biomeNames[biomeMap(base)[col]],b=s.biomeNames[biomeMap(candidate)[col]];
  $('hint').textContent+='　·　지면 바이옴 '+(a===b?a:a+' → '+b);
}
function reset(){
  spin=-.67;pitch=s.cave&&s.group!=='seed'?1.09:.73;zoom=1;
  if(DATA.mode==='seed'&&typeof resetPan==='function')resetPan();
  cut=s.cut;liquid=true;trees=true;mark=true;changed=false;biome=false;
  cameraY=s.cave?(s.y0+s.cut)/2:(s.y0+s.y1)/2;
  if(s.group==='water')cameraY-=3;
  $('cut').value=cut;
  refresh();
}
function select(key){
  active=key;s=scenes[key];
  volumes=s.data.map(d=>expand(d,s.size*s.size*(s.y1-s.y0+1)));
  base=0;
  candidate=ver=1;
  text('kind',DATA.groups[s.group].title+'　 /　'+tags[s.group]);
  text('title',s.title);
  text('dims',s.size+' × '+s.size+'칸');
  $('versions').replaceChildren(...s.labels.map((label,i)=>button(label,()=>setVersion(i),i===ver)));
  $('cut').min=s.y0;$('cut').max=s.y1;
  $('biome').hidden=!s.biomeIds;
  if(s.biomeIds){
    const ids=new Set([...s.observed,...s.biomeIds,...(s.priorBiomes||[])]);
    biomeShade=new Map([...ids].map((id,i)=>[id,shades(tints[(i+1)%tints.length])]));
  }
  for(const b of $('list').querySelectorAll('button'))press(b,b.dataset.key===key);
  $('trees').disabled=!volumes.some(v=>v.some(k=>palette[k].plant));
  $('liquid').disabled=!volumes.some(v=>v.some(k=>palette[k].liquid));
  reset();
}
function setVersion(i){
  if(i!==base&&i!==candidate){
    base=ver;candidate=i;
  }
  ver=i;
  refresh();
}
function checkLine(row){
  return row.name+'　'+fmt(row.total)+'곳 중 차이 '+fmt(row.different)+'곳';
}
function chip(label,warn=false){
  const tag=document.createElement('span');
  tag.textContent=label;
  if(warn)tag.className='warn';
  $('checks').append(tag);
}
function report(){
  $('checks').replaceChildren();
  if(DATA.mode==='seed')return seedReport();
  const result=DATA.groups[s.group],m=result.metrics;
  let settings='';
  if(DATA.previous){
    const p=DATA.previous.settings;
    settings={water:'유출량 입력 '+p.runoff+'배',terrain:'침식 '+p.erosion+'배',
      geology:s.cave?'기온 '+p.temperature+'℃ · 깊이 '+p.depth+'m':'지역별 지층 '+(p.regional?'켬':'끔'),
      forest:'밀도 '+p.density+'배'}[s.group];
  }
  if(s.labels[ver]==='이전 실험'){
    text('detail','이전 실험 · '+settings+'　/　현재 계산과 '+fmt(s.changed)+'칸 차이');
    return;
  }
  text('detail',s.description);
  if(s.group==='water'){
    const obs=m.savedWaterColumns[active.slice(6)];
    if(obs)chip('물기둥 대조 '+fmt(obs.total)+'곳 중 차이 '+fmt(obs.different)+'곳'+
      (obs.missing?' · 미확인 '+obs.missing+'곳':''),obs.different||obs.missing);
    if(obs?.bed?.total)chip('강바닥 재료 예측 '+fmt(obs.bed.total)+'곳 중 차이 '+fmt(obs.bed.different)+'곳');
    chip('유출량 입력 '+DATA.settings.runoff+'배');
  }else if(s.group==='forest'){
    const name=active.split('_').pop(),c=m.coverage[name],version=s.labels[ver];
    const d=ver===0?'saved':String(Number(ver===1?m.density:parseFloat(version)));
    const coverage=c[d]||c[d+'.0'];
    if(coverage)chip('나뭇잎이 덮은 자리 '+fmt(coverage['나뭇잎'])+'칸');
    const ids=biomeMap(ver),counts=new Map();
    for(const id of ids)counts.set(id,(counts.get(id)||0)+1);
    for(const [id,n] of [...counts].sort((a,b)=>b[1]-a[1]).slice(0,3))
      chip((ver===0?'저장 ':'예측 ')+s.biomeNames[id]+' '+fmt(n)+'칸');
  }else if(s.group==='geology'){
    for(const r of result.checks)if(r.name.startsWith(s.title))chip(checkLine(r));
  }else{
    let count=0;
    const area=s.size*s.size, a=volumes[0],b=volumes[1];
    for(let i=0;i<area;i++)for(let p=i;p<a.length;p+=area)if(a[p]!==b[p]){count++;break}
    chip('보정으로 높이가 달라진 자리 '+fmt(count)+'칸');
  }
  if(s.changed!==undefined){
    chip('이전 실험 · '+settings+' · 기본 계산과 '+fmt(s.changed)+'칸 차이');
  }
}
function refresh(){
  if(DATA.mode==='seed')cropSeed();
  text('xyz','X '+s.x+'　Y '+s.floors[ver]+'　Z '+s.z);
  text('height','Y '+cut);
  text('status','스페이스로 전환　 '+s.labels[base]+'　 ↔　'+s.labels[candidate]+
       (changed?'　·　'+(biome?'바이옴':'보이는 블록')+' 차이는 주황색으로 표시합니다.':''));
  for(const [id,on] of Object.entries({liquid,trees,mark,biome,diff:changed}))press($(id),on);
  Array.from($('versions').children).forEach((b,i)=>press(b,i===ver));
  text('hint','드래그로 회전 · 휠로 확대 · 블록을 눌러 확인');
  $('legend').replaceChildren();
  if(biome){
    let i=0;
    for(const id of biomeShade.keys()){
      const span=document.createElement('span');span.textContent=s.biomeNames[id];
      span.style.setProperty('--color','rgb('+tints[(++i)%tints.length].join(',')+')');$('legend').append(span);
    }
  }
  if(!biome&&!s.cave&&(s.group!=='seed'||ver===0)&&s.group!=='forest'&&s.group!=='geology'&&s.labels[ver]!=='저장 블록'){
    for(const [k,[label,rgb]] of Object.entries(theme)){
      if(k==='water'&&(!liquid||s.group!=='water'||ver===0))continue;
      const span=document.createElement('span');span.textContent=label;
      span.style.setProperty('--color','rgb('+rgb.join(',')+')');$('legend').append(span);
    }
  }
  report();schedule();
}
function init(){
  $('diff').onclick=()=>{changed=!changed;refresh()};
  $('biome').onclick=()=>{biome=!biome;refresh()};
  window.addEventListener('keydown',e=>{
    if(e.defaultPrevented||e.code!=='Space'||e.target.closest('form, input, select, summary, a'))return;
    e.preventDefault();if(!e.repeat)setVersion(ver===base?candidate:base);
  });
  if(DATA.mode==='seed')return seedInit();
  text('total',keys.length+'곳 · '+DATA.seconds.toFixed(1)+'초');
  text('notes',DATA.notes.join(' '));
  text('source','기준 월드 '+DATA.run+' · 시드 '+DATA.seed+' · 배율 1 · 구조물 켬 · 추가 모드 '+DATA.mods.length+'개');
  text('mods',DATA.mods.join(' · '));
  for(const [id,g] of Object.entries(DATA.groups)){
    const heading=document.createElement('b'),timing=document.createElement('small');
    heading.textContent=g.title;timing.textContent=g.seconds.toFixed(2)+'초';heading.append(timing);$('list').append(heading);
    for(const key of keys.filter(k=>scenes[k].group===id)){
      const t=scenes[key],b=button(t.title,()=>select(key),false);
      b.dataset.key=key;
      const tag=document.createElement('span');tag.textContent=tags[id];b.append(tag);
      $('list').append(b);
    }
    const box=document.createElement('div'),strong=document.createElement('strong');
    strong.textContent=g.title+(id==='water'?' · 서버 기록 대조':id==='terrain'?' · 높이 변화':' · 저장본과 예측 차이');
    box.append(strong);
    for(const row of g.checks){const p=document.createElement('p');p.textContent=checkLine(row);box.append(p)}
    if(id==='terrain')box.append('　침식 '+DATA.settings.erosion+'배');
    if(id==='forest')box.append('　기본 비교 밀도 '+DATA.settings.density+'배');
    $('results').append(box);
  }
  select(scenes.water_custom?'water_custom':scenes.water_bend?'water_bend':keys[0]);
}
