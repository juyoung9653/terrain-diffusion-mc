'use strict';
const $=id=>document.getElementById(id);
const data=JSON.parse($('payload').textContent);
let N=data.blocks.size,NN=N*N;
const terrainOnly=()=>mode==='wide'||mode==='relief'||mode==='climate';
const names={winter:'겨울 숲',basin:'호수 분지',peaks:'설산',coast:'해안 절벽'};
const modes={climate:'지역 기후',forest:'숲 변화',relief:'지표 보정',wide:'넓은 산맥',saved:'저장 블록'};
const fmt=v=>v.toLocaleString('ko-KR'), pct=v=>v.toFixed(1)+'%';
const bearings={winter:-.93,basin:.39,peaks:-2.17,coast:.36};
let key='winter',mode=data.climate?'climate':'forest',rev=1,az=bearings.winter,tilt=.68,zoom=1,frame=0,drag=null,state=null,px=0,py=0;
const paletteCache=new Map();
const pressed=(id,on)=>$(id).setAttribute('aria-pressed',String(!!on));
const button=(id,text,action,root)=>{
 const btn=document.createElement('button');btn.textContent=text;btn.id=id;
 btn.onclick=action;$(root).append(btn);
};
const colors={snow:0xe8f1f5,ice:0x99c5d9,water:0x438d9a,rock:0x848880,dark:0x626d68,sand:0xd8bf8b,soil:0x947451,
 grass:0x8ea359,conifer:0x296250,deciduous:0x588242,dry:0xac974c,bark:0x6a4832,gravel:0xa8a7a1};
function mat(name=''){
 if(paletteCache.has(name))return paletteCache.get(name);
 let c=/snowy_plant|snow_block|powder_snow|snow_slab|:snow$/.test(name)?'snow':
  /leaves|foliage/.test(name)?(/spruce|pine|fir_/.test(name)?'conifer':'deciduous'):
  /(_log|wood|bark|trunk)$/.test(name)?'bark':
  /water|seagrass|kelp|bubble_column/.test(name)?'water':
  /ice/.test(name)?'ice':/gravel/.test(name)?'gravel':
  /sand/.test(name)?'sand':/grass|moss|fern/.test(name)?'grass':
  /dirt|mud|podzol|soil|silt|loam/.test(name)?'soil':/slate|basalt|tuff/.test(name)?'dark':'rock';
 paletteCache.set(name,c);return c;
}
const rgb=hex=>[(hex>>16)&255,(hex>>8)&255,hex&255];
const byColor=Object.fromEntries(Object.entries(colors).map(([k,v])=>[k,rgb(v)]));
function grain(a,b){
 let k=Math.imul(a+873,374761393)+Math.imul(b-793,668265263)|0;
 k=Math.imul(k^(k>>>13),1274126177);return ((k^(k>>>16))>>>0)/4294967295;
}
function treeLayer(rec,palette){
 const boxes=[],canopy=new Uint8Array(NN),trunk=new Uint8Array(NN),tall=new Int16Array(NN);
 for(const [field,mask] of [['leaves',canopy],['logs',trunk]]){
  const flat=rec[field];
  for(let p=0;p<flat.length;p+=3){
   const i=flat[p],y=flat[p+1],id=flat[p+2];
   mask[i]=1;
   if(y+1>tall[i])tall[i]=y+1;
   boxes.push([i,y,mat(palette[id])]);
  }
 }
 return {boxes,canopy,trunk,tall};
}
// The larger historical windows are compact signed 16-bit block heights.
function heights(raw,size=N){
 const binary=atob(raw);
 if(binary.length!==size*size*2)throw new Error('지형 크기를 확인하세요.');
 const y=new Int16Array(size*size);
 for(let i=0;i<y.length;i++)y[i]=binary.charCodeAt(2*i)|(binary.charCodeAt(2*i+1)<<8);
 return y;
}

// The legacy strip is only available for explicit side-by-side display.
// It never supplies climate, materials, snow or tree decisions to a new map.
function originalDisplay(y){
 return y<=data.relief.seaY?'water':y<66?'sand':y<119?'grass':
  y<146?'dark':y<178?'rock':y<194?'ice':'snow';
}
const isLarge=()=>mode==='wide'||(mode==='climate'&&!!data.wide[key]);
const temperatureMode=()=>mode==='climate'&&$('thermal').checked;
const byte=(s,i)=>s.charCodeAt(i);
const deg=value=>((value-128)*.5);
const formatC=t=>(Math.abs(t)<.05?0:t).toFixed(1)+'℃';
const unit=(v,a,b)=>Math.max(0,Math.min(1,(v-a)/(b-a)));
const mixColor=(a,b,f)=>[a[0]+(b[0]-a[0])*f,a[1]+(b[1]-a[1])*f,a[2]+(b[2]-a[2])*f];
// Temperature is encoded at half-degree intervals for the map. Inputs to
// ecological decisions retain their original precision on the Java side.
const temperatures=Array.from({length:256},(_,v)=>{
 const t=deg(v);
 return t<0?mixColor([60,74,148],[136,206,227],unit(t,-20,0)):
  t<6?mixColor([136,206,227],[244,230,168],unit(t,0,6)):
  mixColor([244,230,168],[193,73,48],unit(t,6,26));
});
function climateColor(v,i){
 const s=v.fields,j=i*5;
 if(temperatureMode())return temperatures[v.oldTemps?byte(v.oldTemps,i):byte(s,j)];
 const t=deg(byte(s,j)),wet=byte(s,j+1)/127.5,snow=byte(s,j+2)/255,
       surface=byte(s,j+3),trees=byte(s,j+4)/255;
 // Discrete materials come from actual shore, glacier and cliff classifiers.
 // Elsewhere blend the substrate continuously with available moisture and tree cover.
 if(surface===128)return byColor.ice;
 if(surface===192)return [221,235,242];
 const exposed=surface===255||surface===64;
 let base;
 if(exposed)base=surface===64?[142,139,129]:[120,126,122];
 else if(surface===32)base=byColor.sand;
 else if(surface===16)base=byColor.gravel;
 else{
  const herb=mixColor([192,160,103],[119,149,77],unit(wet,.18,1.25));
  const wood=mixColor([48,95,78],[68,120,61],unit(t,1,18));
  base=mixColor(herb,wood,trees*.94);
 }
 return mixColor(base,byColor.snow,snow*(exposed ? .27 : 1));
}
let climateRows=null,levelY=130;
function climateTable(){
 if(climateRows)return climateRows;
 const tables={};
 for(const place in names){
  const large=data.wide[place],sample=(large?data.climate.wide:data.climate.relief)[place];
  const h=large?heights(large.after,large.size):data.relief.sites[place].groundY;
  const table=tables[place]=new Map(),samples=atob(sample.after),old=atob(sample.legacyTemperature);
  for(let i=0;i<h.length;i++){
   const y=h[i];
   if(y<data.relief.seaY)continue;
   let r=table.get(y);
   if(!r){r={n:0,t:0,snow:0,old:0,trees:0};table.set(y,r)}
   r.n++;r.t+=deg(byte(samples,5*i));r.old+=deg(byte(old,i));
   r.snow+=byte(samples,5*i+2)/255;r.trees+=byte(samples,5*i+4)/255;
  }
 }
 climateRows=tables;return tables;
}
function selectLevel(){
 const tables=climateTable(),range=$('level');
 const ys=[...tables[key].keys()];
 range.min=Math.min(...ys);range.max=Math.max(...ys);
 if(!tables[key].has(levelY)){
  // Prefer a well-sampled level common to at least two locations.
  const shared=ys.filter(y=>tables[key].get(y).n>=16&&Object.keys(tables).some(id=>id!==key&&tables[id].get(y)?.n>=16));
  const options=shared.length?shared:ys;
  options.sort((a,b)=>a-b);levelY=options[Math.floor(options.length/2)];
 }
 range.value=levelY;
 displayLevel();
}
function displayLevel(){
 const tables=climateTable(),host=$('bands');
 $('levelY').textContent='Y '+levelY;
 host.replaceChildren();
 for(const place in names){
  const r=tables[place].get(levelY);
  if(!r)continue;
  const row=document.createElement('button');
  row.className='bandRow';row.setAttribute('aria-current',place===key?'true':'false');
  row.title=names[place]+' · '+fmt(r.n)+'칸 · '+formatC(r.old/r.n)+' → '+formatC(r.t/r.n);
  row.onclick=()=>{if(place!==key)navigate(place)};
  for(const val of [names[place],formatC(r.t/r.n),pct(100*r.snow/r.n)]){
   const cell=document.createElement('span');cell.textContent=val;row.append(cell);
  }
  host.append(row);
 }
 const value=tables[key].get(levelY);
 $('levelInfo').textContent=value?
   names[key]+' '+fmt(value.n)+'칸의 평균 기온은 이전 '+formatC(value.old/value.n)+', 변경 후 '+formatC(value.t/value.n)+'예요.':
   '이 높이에 해당하는 육지가 없어요.';
}
const marking=()=>mode==='climate'&&$('line').checked;
function updateFlat(){
 if(gl)return;
 let output=flat;
 if(marking()){
  output=flat.slice();
  const terrain=state.layers[rev].ground;
  for(let i=0;i<NN;i++)if(terrain[i]===levelY)output.set([251,116,31,255],4*i);
 }
 map.getContext('2d').putImageData(new ImageData(output,N,N),0,0);
}
function levelChanged(){
 if(mode!=='climate')return;
 displayLevel();updateFlat();drawSoon();
}

function layer(side){
 const site=data.blocks.sites[key],reference=site[mode==='saved'&&!side?'old':'new'];
 const t=data.relief.sites[key],forest=data.forest.sites[key];
 let slopeOnly=terrainOnly();
 const after=mode==='climate'||!!side;
 const ground=isLarge()?heights(data.wide[key][after?'after':'before']):
   slopeOnly?t[after?'groundY':'rawY']:reference.ground;
 const columns=slopeOnly&&data.climate?(isLarge()?data.climate.wide:data.climate.relief)[key]:null;
 const fields=columns?atob(columns[after?'after':'before']):null;
 const oldTemps=mode==='climate'&&!side?atob(columns.legacyTemperature):null;
 const former=!fields||!!oldTemps;
 let record=mode==='forest'?forest[side?'after':'before']:reference;
 let trees=slopeOnly?treeLayer({leaves:[],logs:[]},[]):treeLayer(record,mode==='forest'?data.forest.palette:data.blocks.palette);
 let h=new Float32Array(NN),kinds=[],lo=Infinity,hi=-Infinity,n=0,canopy=0,wood=0,valid=0;
 for(let i=0;i<NN;i++){
  const y=ground[i];
  if(y===null){h[i]=-9000;kinds.push(null);continue}
  lo=Math.min(lo,y);hi=Math.max(hi,y);valid++;
  let k;
  if(slopeOnly){
   k=former?originalDisplay(y):y<data.relief.seaY?'water':'land';
   h[i]=y+1;
  }else{
   h[i]=y+1-.5*reference.half[i]+reference.groundSnow[i]/8;
   k=reference.groundSnow[i]>0?'snow':mat(data.blocks.palette[reference.material[i]]);
   if(mode==='saved' && reference.snow[i]>0 && reference.top[i]-y<3){
    h[i]=Math.max(h[i],reference.top[i]+reference.snow[i]/8);k='snow';
   }
   if(site.mask[i]){
    n++;canopy+=trees.canopy[i];wood+=trees.trunk[i];
   }
  }
  kinds.push(k);
 }
 return {ground,h,kinds,trees,n,canopy,wood,valid,lo,hi,site,fields,oldTemps};
}
const canvas=$('scene');
let gl;
try{gl=canvas.getContext('webgl2',{alpha:true,antialias:true,preserveDrawingBuffer:false})}catch(e){gl=null}
let program,buffer,rotate,screen,indexCount=0;
function setup(){
 if(!gl)return;
 const g=gl;
 program=g.createProgram();
 for(const [k,source] of [[g.VERTEX_SHADER,`#version 300 es
 in vec3 p;
 in vec3 albedo;
 uniform vec4 angle;
 uniform vec4 dims;
 uniform vec2 pan;
 out vec3 color;
 out vec3 world;
 void main(){
  float x=angle.x*p.x-angle.y*p.z;
  float z=angle.y*p.x+angle.x*p.z;
  float y=p.y*.125-dims.z;
  float front=z*angle.z+y*angle.w;
  gl_Position=vec4(x*dims.x,(y*angle.z-z*angle.w-dims.w)*dims.y,-front/580.,1.);
  gl_Position.xy+=pan;
  color=albedo;
  world=vec3(p.x,y,p.z);
 }`],[g.FRAGMENT_SHADER,`#version 300 es
 precision highp float;
 in vec3 color;
 in vec3 world;
 uniform float level;
 out vec4 pixel;
 float hash(vec3 p){
  vec3 x=fract(p*.1031);
  x+=dot(x,x.yzx+33.33);
  return fract((x.x+x.y)*x.z);
 }
 void main(){
  float speckle=hash(floor(world*4.0));
  float light=1.0+(speckle-.5)*.048;
  vec3 shown=clamp(color*light,0.,1.);
  if(abs(world.y-level)<.075)shown=vec3(1.,.43,.11);
  pixel=vec4(shown,1.);
 }`]]){
  const shader=g.createShader(k);g.shaderSource(shader,source);g.compileShader(shader);
  if(!g.getShaderParameter(shader,g.COMPILE_STATUS))throw new Error(g.getShaderInfoLog(shader));
  g.attachShader(program,shader);
 }
 g.linkProgram(program);if(!g.getProgramParameter(program,g.LINK_STATUS))throw new Error(g.getProgramInfoLog(program));
 g.useProgram(program);buffer=g.createBuffer();g.bindBuffer(g.ARRAY_BUFFER,buffer);
 for(const [attr,type,normalized,offset] of [['p',g.SHORT,false,0],['albedo',g.UNSIGNED_BYTE,true,6]]){
  const index=g.getAttribLocation(program,attr);
  g.enableVertexAttribArray(index);g.vertexAttribPointer(index,3,type,normalized,10,offset);
 }
 rotate=g.getUniformLocation(program,'angle');screen=g.getUniformLocation(program,'dims');
 g.enable(g.DEPTH_TEST);g.depthFunc(g.LEQUAL);g.clearColor(0,0,0,0);
}
let shadow=new Float32Array(NN),flat=new Uint8ClampedArray(NN*4);
function bake(v){
 shadow.fill(0);flat.fill(0);
 const showMask=$('mask').checked&&!terrainOnly(),showDiff=$('diff').checked&&mode!=='climate',relief=terrainOnly(),heat=temperatureMode();
 let cover=v.h.map((h,i)=>Math.max(h,v.trees.tall[i]));
 // Isometric light, keeping the same direction for either candidate.
 for(let z=0;z<N;z++)for(let x=0;x<N;x++){
  const i=x+z*N;
  if(!v.kinds[i])continue;
  let occ=0;
  for(let n=1;n<=13&&x>=n&&z>=n;n++){
   const dy=cover[i-n*(1+N)]-v.h[i]-.87*n;
   if(dy>0)occ=Math.max(occ,Math.min(1,dy/3+.18)*(1-.025*n));
  }
  shadow[i]=occ;
 }
 // Ten bytes per vertex. Snow and bottom slabs retain their eighth-block elevations.
 const memory=new ArrayBuffer(gl?(3*NN+8*N+6*v.trees.boxes.length+128)*60:0);
 const coord=new Int16Array(memory),bytes=new Uint8ClampedArray(memory);
 let offset=0;
 function vert(x,y,z,r,g,b){
  const j=offset>>1;
  coord[j]=x-N*.5;coord[j+1]=Math.round(y*8);coord[j+2]=z-N*.5;
  bytes[offset+6]=r;bytes[offset+7]=g;bytes[offset+8]=b;offset+=10;
 }
 function face(a,b,c,d,col,brightness,bottom){
  if(!gl)return;
  const r=col[0]*brightness,g=col[1]*brightness,bv=col[2]*brightness;
  vert(...a,r*bottom,g*bottom,bv*bottom);vert(...b,r*bottom,g*bottom,bv*bottom);vert(...c,r,g,bv);
  vert(...a,r*bottom,g*bottom,bv*bottom);vert(...c,r,g,bv);vert(...d,r,g,bv);
 }
 function tint(i,col){
  if(showDiff && state.diff[i]) return state.diff[i]>0 ? [247,147,43] : [51,93,194];
  return showMask && v.site.mask[i]?
    [col[0]*.56+62,col[1]*.56+39,col[2]*.56+82]:col;
 }
 function top(x,z,y,col,amount){
  face([x,y,z],[x+1,y,z],[x+1,y,z+1],[x,y,z+1],col,amount,1)
 }
 function side(x,z,y,base,d,col,amount,falloff){
  const q=d<2?x+d:x,r=d<2?z:z+d-2,s=d<2?q:q+1,t=d<2?r+1:r;
  face([q,base,r],[s,base,t],[s,y,t],[q,y,r],col,amount*[.86,.62,.9,.74][d],falloff)
 }
 const dx=[-1,1,0,0],dz=[0,0,-1,1],pad=[-1,1,-N,N];
 const bottom=state.floor;
 for(let z=0;z<N;z++)for(let x=0;x<N;x++){
  const i=z*N+x,y=v.h[i],k=v.kinds[i];if(!k)continue;
  let brightness=(.95+.09*grain(i,3))*(1-.27*shadow[i]);
  if(relief){
   if(k==='water')brightness*=Math.max(.48,1-(data.relief.seaY-y)*.016);
   const slopeX=x>2&&x<N-3?v.h[i+3]-v.h[i-3]:0;
   const slopeZ=z>2&&z<N-3?v.h[i+3*N]-v.h[i-3*N]:0;
   brightness*=1+.16*Math.tanh((slopeX+slopeZ)/7);
  }
  if(heat)brightness=1;
  const thermal=heat&&v.ground[i]>=data.relief.seaY;
  const col=tint(i,k==='land'||thermal?climateColor(v,i):byColor[k]);let edge=0;
  for(let d=0;d<4;d++){
   const border=x+dx[d]<0||x+dx[d]>=N||z+dz[d]<0||z+dz[d]>=N||!v.kinds[i+pad[d]];
   const other=border?bottom:v.h[i+pad[d]];
   if(other>=y){if(other>y+.2)edge++;continue}
   let cut=border?Math.max(other,y-1.125):other;
   if(border&&cut>other)side(x,z,cut,other,d,[113,124,112],.76,.43);
   side(x,z,y,cut,d,col,brightness,.84);
  }
  let bright=brightness*(1-edge*.035);top(x,z,y,col,bright);
  flat.set([col[0]*bright,col[1]*bright,col[2]*bright,255],4*i);
 }
 const occupied=new Set(v.trees.boxes.map(([i,y])=>i+NN*y));
 for(const [i,y,k] of v.trees.boxes){
  const x=i%N,z=(i/N)|0,h=y+1;
  if(h<=v.h[i]) continue;
  const col=tint(i,byColor[k]),strength=(.9+.21*grain(i,y))*(h<v.trees.tall[i]? .82:1);
  if(!occupied.has(i+h*NN))top(x,z,h,col,strength*1.075);
  for(let d=0;d<4;d++){
   const j=i+pad[d],inside=x+dx[d]>=0&&x+dx[d]<N&&z+dz[d]>=0&&z+dz[d]<N;
   if(inside&&(occupied.has(j+y*NN)||v.h[j]>=h))continue;
   side(x,z,h,y,d,col,strength,.89);
  }
  if(v.trees.tall[i]===h)flat.set([col[0]*strength,col[1]*strength,col[2]*strength,255],4*i);
 }
 if(offset>bytes.length)throw new Error('잘못된 모형 크기');
 if(gl){indexCount=offset/10;gl.bufferData(gl.ARRAY_BUFFER,bytes.subarray(0,offset),gl.STATIC_DRAW)}
}

// The view box encloses BOTH sides. Toggling a setting never moves the camera.
function refresh(){
 const n=isLarge()?data.wide[key].size:data.blocks.size;
 if(n!==N){
  N=n;NN=n*n;shadow=new Float32Array(NN);flat=new Uint8ClampedArray(NN*4);map.width=map.height=n;
 }
 const layers=[layer(0),layer(1)], [a,b]=layers;
 const lo=Math.min(a.lo,b.lo),hi=Math.max(a.hi,b.hi),floor=lo-5;
 const cover=new Float32Array(NN),diff=new Int8Array(NN);
 let up=0,down=0,maxDelta=0;
 for(let i=0;i<NN;i++){
  cover[i]=Math.max(a.h[i],b.h[i],a.trees.tall[i],b.trees.tall[i]);
  if(!a.kinds[i]||!b.kinds[i])continue;
  const d=a.n?b.trees.canopy[i]-a.trees.canopy[i]:b.ground[i]-a.ground[i];
  diff[i]=Math.sign(d);
  if(d>0)up++;else if(d<0)down++;
  maxDelta=Math.max(maxDelta,Math.abs(d));
 }
 state={layers,cover,diff,up,down,maxDelta,floor,center:(lo+hi)*.5};
 if(!a.n)$('mask').checked=false;
 if(mode==='climate')selectLevel();
 $('climateTip').hidden=true;
 show();
}
function legend(){
 const mask=$('mask').checked, leaf=!terrainOnly()&&state.layers[0].n;
 const entries=temperatureMode()?[['#3c4a94','−20℃'],['#88cee3','0℃'],['#f4e6a8','6℃'],['#c14930','26℃']]:
    mode==='climate'&&!rev?[['#438d9a','해저'],['#8ea359','낮은 곳'],['#848880','높은 곳'],['#d1e9f3','산정']]:
    terrainOnly()?[['#438d9a','해저'],['#6c8c50','식생'],['#787e7a','노출암'],['#99c5d9','빙하'],['#e0ebf0','눈']]:
     [['#e2ebef','눈'],['#438d9a','물'],['#848880','암석'],['#8ea359','풀'],['#296250','나무']];
 if(mode!=='climate'&&$('diff').checked)entries.splice(0,entries.length,['#f7932b',leaf?'잎이 늘어난 칸':'높아진 칸'],['#335dc2',leaf?'잎이 사라진 칸':'낮아진 칸']);
 if(mask&&leaf)entries.push(['#a38bb4','기존 숲']);
 $('legend').replaceChildren(...entries.map(([hex,name])=>{
  const el=document.createElement('span'),chip=document.createElement('i');
  chip.style.background=hex;el.append(chip,name);return el;
 }));
}
function info(){
 const [a,b]=state.layers,site=a.site,labels=mode==='saved'?['Terralith 사용','독립형 초안']:
  mode==='climate'?(temperatureMode()?['이전 기온','새 기온']:['이전 표시','지역 기후 반영']):
  mode==='forest'&&data.climate?['이전 규칙','새 기후 규칙']:
  mode==='wide'?['기존 설정 1','현실 설정 3']:['보정 전','보정 후'];
 for(const id in names)pressed('loc-'+id,id===key);
 for(const id in modes){
  const btn=$('mode-'+id);
  btn.disabled=!available(id);
  btn.title=btn.disabled?(id==='forest'?'겨울 숲과 호수 분지에서 비교할 수 있어요.':'이 구역에 계산된 지형이 없어요.'):'';
  pressed(btn.id,id===mode);
 }
 $('name').textContent=names[key];
 const origin=isLarge()?data.wide[key]:site;
 $('coordinate').textContent='기준점 X '+fmt(origin.x0)+' · Z '+fmt(origin.z0)+' · '+N+' × '+N+'칸';
 $('maskBox').hidden=!a.n;
 $('diffBox').hidden=$('metrics').hidden=mode==='climate';
 $('levels').hidden=$('lineBox').hidden=$('thermalBox').hidden=mode!=='climate';
 $('stamp').textContent=names[key]+'  /  '+labels[rev];
 $('before').textContent=labels[0];$('after').textContent=labels[1];
 pressed('before',rev===0);pressed('after',rev===1);
 if(mode==='climate'){
  $('about').textContent=temperatureMode()?
    '같은 지형에 예전 기온 계산과 새 기온 계산을 적용했어요. 푸른 곳일수록 추워요.':
    '이전 화면은 높이로 색을 정했어요. 이제 기온과 습윤도, 경사를 함께 써서 눈과 바위, 식생을 보여 줘요.';
  $('diagnosis').textContent='지면을 누르거나 슬라이더를 움직여 보세요. 표에서 장소를 바꾸면 같은 높이를 비교할 수 있어요.';
  $('tech').textContent='지역의 원래 기온과 습윤도를 바탕으로, 주변 평균보다 높은 곳은 더 춥게, 낮은 곳은 더 따뜻하게 계산했어요.';
  $('scope').textContent='호수 분지 144 × 144칸과 나머지 세 곳 512 × 512칸의 지형을 사용했어요. 같은 Y에 해당하는 해발 약 30m 구간에서 0.5℃ 단위로 저장한 기온을 평균 냈어요. 눈 덮임은 눈이 지면을 덮을 것으로 예상하는 비율이에요. 눈의 깊이와 계절 변화는 포함하지 않아요.';
  legend();return;
 }
 const treeMode=!!a.n;
 const values=state.layers.map(v=>treeMode?100*v.canopy/v.n: v.hi-v.lo);
 const full=treeMode?100:Math.max(1,...values);
 for(let k=0;k<2;k++){
  $('key'+k).textContent=labels[k];
  $('val'+k).textContent=treeMode?pct(values[k]):fmt(values[k])+'블록';
  $('bar'+k).style.width=(100*values[k]/full)+'%';
 }
 $('metricName').textContent=treeMode?'기존 숲 안에서 잎이 덮은 비율':'최고점과 최저점의 높이 차';
 if(treeMode){
  const delta=values[1]-values[0];
  $('delta').textContent=delta===0?'덮인 면적이 같음':(delta>0?'+':'−')+Math.abs(delta).toFixed(1)+'%p  ·  '+fmt(Math.abs(a.canopy-b.canopy))+'칸 '+(delta>0?'증가':'감소');
  $('detail').textContent='옛 '+(key==='winter'?'겨울 숲':'구름숲')+' '+fmt(a.n)+'칸 중 잎 '+fmt(a.canopy)+' → '+fmt(b.canopy)+'칸, 줄기 '+fmt(a.wood)+' → '+fmt(b.wood)+'칸. 같은 칸의 잎은 한 번만 세요.';
 }else{
  $('delta').textContent='높이가 달라진 곳 '+fmt(state.up+state.down)+' / '+fmt(a.valid)+'칸';
  $('detail').textContent='높아진 곳 '+fmt(state.up)+'칸 · 낮아진 곳 '+fmt(state.down)+'칸. 한 칸에서 가장 많이 바뀐 높이는 '+fmt(state.maxDelta)+'블록이에요.';
 }
 if(mode==='forest'&&data.climate){
  const sim=data.forest.sites[key],u=sim.before.stats,v=sim.after.stats;
  $('about').textContent='지면과 나무 후보 위치는 그대로 두고 지역 기온을 계산하는 방법과 수종, 바람에 따른 배치 규칙을 바꿨어요.';
  $('diagnosis').textContent='구역 평균 기온 '+formatC(u.meanC)+' → '+formatC(v.meanC)+'. 전체 나무는 '+fmt(u.planted)+' → '+fmt(v.planted)+'그루예요.';
  $('tech').textContent='왼쪽 조건은 이전 모형의 최종 결과예요. 표는 옛 숲 안에서 잎이 덮은 면적이고 나무 수는 구역 전체 기준이에요.';
  $('scope').textContent='저장된 지표 블록을 고정해 나무의 변화만 비교했어요. 바닥에 보이는 눈과 물은 당시 모습이고, 새로운 눈과 암석의 분포는 지역 기후에서 확인할 수 있어요. 기본 나무의 모양과 배치 순서는 근사했어요.';
 }else if(mode==='forest'){
  const sim=data.forest.sites[key],u=sim.before.stats,v=sim.after.stats;
  $('about').textContent='같은 지면과 기후에서 나무가 자랄 후보 위치를 고정하고, 추위와 바람에 따른 생존 확률을 바꿨어요.';
  $('diagnosis').textContent='구역 평균 '+v.meanC+'℃. 전체 나무 '+fmt(u.planted)+' → '+fmt(v.planted)+'그루. '+
   (v.ridgeColumns?'강풍 지역 '+fmt(v.ridgeColumns)+'칸에선 '+fmt(u.ridgePlanted)+' → '+fmt(v.ridgePlanted)+'그루예요.':
    '이곳은 따뜻한 비교 구역이에요. 바뀐 확률이 적용된 곳은 '+fmt(v.changedChanceColumns)+'칸이에요.');
  const observed=100*site.new.forestCounts.canopy/a.n;
  $('tech').textContent='보정 전 저장 블록에서는 '+pct(observed)+', 같은 조건을 흉내 낸 모형에서는 '+pct(values[0])+'예요. 두 모형 사이의 변화량을 봐 주세요.';
  $('scope').textContent='독립형 초안의 지면에 현재 모드의 숲 규칙을 적용했어요. 기본 나무의 모양과 배치 순서는 근사했고 구조물과 다른 모드의 장식은 다시 배치하지 않았어요. 차이 강조는 전체 구역에서 잎이 덮은 칸의 변화를 보여 줘요.';
 }else if(mode==='wide'){
  $('about').textContent='한 지점에서 시야를 넓혀 능선과 계곡이 어디까지 이어지는지 봐요. 같은 시드로 이전에 계산해 둔 두 설정이에요.';
  $('diagnosis').textContent='지면 높이 Y '+a.lo+'~'+a.hi+' → '+b.lo+'~'+b.hi+'. 해저를 포함한 구역 전체 기준이에요.';
  $('tech').textContent='산맥과 지표 보정을 함께 바꾼 결과예요. 지표 보정만 비교하려면 위에서 지표 보정을 선택하세요.';
  $('scope').textContent='넓은 산맥은 이전 설정 1과 현실 설정 3의 저장된 모의 지형이에요. 산맥의 높이는 각 설정에서 계산한 값이에요. 두 지형의 색은 같은 지역 기후 규칙으로 예상한 눈, 바위와 식생이에요.';
 }else if(mode==='relief'){
  $('about').textContent='산맥까지 계산한 지형에 침식, 퇴적, 빙하, 산사태, 해안 침식과 지층 보정을 더했어요.';
  $('diagnosis').textContent='지면 높이 Y '+a.lo+'~'+a.hi+' → '+b.lo+'~'+b.hi+'. 색은 기후에 따른 지표 예측이에요. 해저 높이도 볼 수 있어요.';
  $('tech').textContent='보정 전에도 산맥이 있어요. 두 화면 모두 물과 나무를 올리기 전이에요. 차이 강조로 높이가 바뀐 칸을 확인하세요.';
  $('scope').textContent='같은 시드에서 저장해 둔 산맥 높이에 모드의 실제 지형 보정 계산을 다시 적용했어요. 물길·습지·식생·구조물과 최종 표면 재료는 이 보기에서 제외했어요.';
 }else{
  $('about').textContent='같은 시드로 만든 두 시험 월드에서 저장된 표면과 나무 블록을 꺼냈어요. 독립형 초안은 이번 숲 보정 전 모습이에요.';
  $('diagnosis').textContent='전체 '+fmt(a.valid)+'칸 중 잎이 덮은 곳은 '+fmt(a.trees.canopy.reduce((s,x)=>s+x,0))+' → '+fmt(b.trees.canopy.reduce((s,x)=>s+x,0))+'칸이에요.';
  $('tech').textContent='두 월드에서 실제로 저장된 값이에요. 지역 기후와 숲 변화에서 새 규칙의 예상 효과를 확인하세요.';
  $('scope').textContent='저장된 지면과 물, 눈, 줄기와 잎을 블록 색으로 그렸어요. 셰이더, 게임의 조명, 식물의 세부 모양은 생략했어요. 차이 강조는 전체 구역에서 '+(a.n?'잎이 덮은 칸':'표면 높이')+'의 변화를 보여 줘요.';
 }
 legend();
}
function show(){
 info();
 bake(state.layers[rev]);
 updateFlat();
 drawSoon();
}
function fit(ca,sa,ct,st){
 const spanX=N*(Math.abs(ca)+Math.abs(sa));
 let low=(state.floor-state.center)*ct-spanX*.5*st,high=-Infinity;
 for(let i=0;i<NN;i++){
  if(!state.layers[0].kinds[i])continue;
  const depth=(i%N-N*.5+.5)*sa+((i/N|0)-N*.5+.5)*ca;
  high=Math.max(high,(state.cover[i]-state.center)*ct-depth*st);
 }
 high+=1;
 return {spanX,spanY:high-low,mid:(high+low)*.5};
}
function draw(){
 frame=0;
 const ratio=Math.min(2,window.devicePixelRatio||1);
 const w=Math.max(1,Math.round(canvas.clientWidth*ratio)),h=Math.max(1,Math.round(canvas.clientHeight*ratio));
 if(canvas.width!==w||canvas.height!==h){canvas.width=w;canvas.height=h}
 const ca=Math.cos(az),sa=Math.sin(az),ct=Math.cos(tilt),st=Math.sin(tilt);
 if(gl){
  const {spanX,spanY,mid}=fit(ca,sa,ct,st),u=1.86*zoom/Math.max(spanX/w,spanY/h);
  state.projection={ca,sa,ct,st,mid,u};
  gl.viewport(0,0,w,h);gl.clear(gl.COLOR_BUFFER_BIT|gl.DEPTH_BUFFER_BIT);
  gl.uniform4f(rotate,ca,sa,ct,st);gl.uniform4f(screen,u/w,u/h,state.center,mid);
  gl.uniform2f(gl.getUniformLocation(program,'pan'),2*px,-2*py);
  gl.uniform1f(gl.getUniformLocation(program,'level'),marking()?levelY+1-state.center:-9999);
  gl.drawArrays(gl.TRIANGLES,0,indexCount);
 }else{
  const ctx=canvas.getContext('2d'),span=Math.min(w,h)*.92*zoom;
  ctx.clearRect(0,0,w,h);ctx.imageSmoothingEnabled=false;
  ctx.drawImage(map,(w-span)/2+px*w,(h-span)/2+py*h,span,span);
 }
 $('angle').textContent=(gl?'시선 '+Math.round(tilt*180/Math.PI)+'°':'평면 지도')+' · '+Math.round(zoom*100)+'%';
 $('north').setAttribute('transform','rotate('+(az*180/Math.PI)+' 23 32)');
 pressed('top',Math.abs(tilt-Math.PI/2)<.001);pressed('oblique',tilt<Math.PI/2-.001);
 document.documentElement.dataset.ready='true';
 document.documentElement.dataset.renderer=gl?'webgl2':'2d';
}
function drawSoon(){
 $('climateTip').hidden=true;
 if(!frame)frame=requestAnimationFrame(draw);
}
function available(m){
 if(m==='climate')return !!data.climate;
 return m==='saved'||(m==='wide'?!!data.wide[key]:m==='forest'?!!data.forest.sites[key]:data.relief.sites[key].covered>0);
}
function navigate(id){
 key=id;
 if(tilt<Math.PI*.5-.001)az=bearings[key];
 if(!available(mode))mode=available('relief')?'relief':'saved';
 $('mask').checked=false;px=py=0;zoom=1;
 refresh();
}
function change(v){if(rev!==v){rev=v;show()}}
function view(top){
 az=top?0:bearings[key];tilt=top?Math.PI*.5:.68;px=py=0;zoom=1;
 drawSoon();
}
function scale(f,x=0,y=0){
 const s=Math.max(.6,Math.min(5,zoom*f));
 px=x-(x-px)*s/zoom;py=y-(y-py)*s/zoom;zoom=s;drawSoon();
}
const map=document.createElement('canvas');map.width=map.height=N;
setup();
if(!gl){
 $('oblique').disabled=true;
 $('how').textContent='평면 지도 · 드래그 이동 · 휠 확대 · 스페이스로 전환';
 view(true);
}
$('seed').textContent='시드 '+data.blocks.seed+'  ·  배율 1';
for(const id in names)button('loc-'+id,names[id],()=>navigate(id),'locations');
for(const id in modes)button('mode-'+id,modes[id],()=>{if(available(id)){mode=id;refresh()}},'modes');
$('before').onclick=()=>change(0);$('after').onclick=()=>change(1);
$('oblique').onclick=()=>view(false);$('top').onclick=()=>view(true);$('reset').onclick=()=>view(!gl);
$('mask').onchange=$('diff').onchange=$('thermal').onchange=show;
$('level').oninput=()=>{levelY=Number($('level').value);$('line').checked=true;levelChanged()};
$('line').onchange=levelChanged;
$('plus').onclick=()=>scale(1.24);$('minus').onclick=()=>scale(1/1.24);

// Invert the exact orthographic camera used for this frame. Traversing the
// crossed X/Z columns front-to-back also picks the upper face at steep angles.
function pickedColumn(clientX,clientY){
 const r=canvas.getBoundingClientRect(),w=canvas.width,h=canvas.height;
 const dx=(clientX-r.left)/r.width-.5-px,dy=(clientY-r.top)/r.height-.5-py;
 if(!gl){
  const span=Math.min(w,h)*.92*zoom;
  const x=Math.floor((.5+w*dx/span)*N),z=Math.floor((.5+h*dy/span)*N);
  return x<0||x>=N||z<0||z>=N?-1:z*N+x;
 }
 if(!state.projection)return -1;
 const {ca,sa,ct,st,u,mid}=state.projection,view=state.layers[rev];
 const U=2*dx*w/u,V=mid-2*dy*h/u;
 const x=N*.5+ca*U-sa*st*V,z=N*.5-sa*U-ca*st*V,y=state.center+ct*V;
 const vx=sa*ct,vz=ca*ct,epsilon=1e-7;
 let near=(view.hi+1-y)/st,far=(state.floor-y)/st;
 for(const [o,v] of [[x,vx],[z,vz]]){
  if(Math.abs(v)<epsilon){if(o<0||o>=N)return -1;continue}
  const a=-o/v,b=(N-o)/v;
  near=Math.min(near,Math.max(a,b));far=Math.max(far,Math.min(a,b));
 }
 for(let k=0;k<=N*2&&near>=far;k++){
  const t=near-epsilon,c=Math.floor(x+vx*t),r=Math.floor(z+vz*t);
  if(c<0||c>=N||r<0||r>=N)return -1;
  const i=r*N+c;
  const nextX=Math.abs(vx)<epsilon?-Infinity:(c+(vx<0?1:0)-x)/vx;
  const nextZ=Math.abs(vz)<epsilon?-Infinity:(r+(vz<0?1:0)-z)/vz;
  const next=Math.max(far,nextX,nextZ);
  if(view.h[i]>=y+st*next-epsilon){
   if(!k&&y+near*st<view.h[i]-1.125)return -1;
   return i;
  }
  if(next<=far||next>=near)break;
  near=next;
 }
 return -1;
}
function probe(e,select=false){
 const tip=$('climateTip');
 if(!state||mode!=='climate'){tip.hidden=true;return}
 const i=pickedColumn(e.clientX,e.clientY);
 if(i<0){tip.hidden=true;return}
 const v=state.layers[rev],s=v.fields;
 const base=isLarge()?data.wide[key]:v.site;
 const ground=v.ground[i],loc='X '+fmt(base.x0+i%N)+' · Z '+fmt(base.z0+Math.floor(i/N))+' · Y '+ground;
 const before=deg(byte(state.layers[0].oldTemps,i)),after=deg(byte(s,5*i));
 const txt=ground<data.relief.seaY?'해저':'기온 '+formatC(before)+' → '+formatC(after)+
    ' · 눈 덮임 '+pct(100*byte(s,5*i+2)/255);
 tip.textContent=loc+'　'+txt;
 tip.hidden=false;
 if(select&&ground>=data.relief.seaY){
  levelY=ground;$('level').value=ground;$('line').checked=true;levelChanged();tip.hidden=false;
 }
}
canvas.oncontextmenu=e=>e.preventDefault();
canvas.onpointerdown=e=>{
 canvas.setPointerCapture(e.pointerId);
 drag={x:e.clientX,y:e.clientY,az,tilt,px,py,move:!gl||e.shiftKey||e.button===2||e.button===1,id:e.pointerId};
};
canvas.onpointermove=e=>{
 if(!drag){probe(e);return}
 if(drag.id!==e.pointerId)return;
 const dx=e.clientX-drag.x,dy=e.clientY-drag.y;
 if(drag.move){px=drag.px+dx/canvas.clientWidth;py=drag.py+dy/canvas.clientHeight}
 else {az=drag.az+dx*.008;tilt=Math.max(.12,Math.min(Math.PI*.5,drag.tilt+dy*.006))}
 drawSoon();
};
canvas.onpointerup=e=>{
 if(!drag||drag.id!==e.pointerId)return;
 if(e.button===0&&Math.hypot(e.clientX-drag.x,e.clientY-drag.y)<4)probe(e,true);
 drag=null;
};
canvas.onpointerleave=()=>{$('climateTip').hidden=true};
canvas.onlostpointercapture=()=>drag=null;
canvas.addEventListener('wheel',e=>{
 e.preventDefault();
 const r=canvas.getBoundingClientRect();
 scale(Math.exp(-Math.sign(e.deltaY)*.13),(e.clientX-r.left)/r.width-.5,(e.clientY-r.top)/r.height-.5);
},{passive:false});
window.addEventListener('keydown',e=>{
 if(e.ctrlKey||e.altKey||e.metaKey||e.target.tagName==='INPUT')return;
 if(e.code==='Space'){e.preventDefault();if(!e.repeat)change(1-rev)}
 if(['ArrowLeft','ArrowRight'].includes(e.key)){
  e.preventDefault();const ids=Object.keys(names);
  navigate(ids[(ids.indexOf(key)+(e.key==='ArrowLeft'?-1:1)+ids.length)%ids.length]);
 }
});
new ResizeObserver(drawSoon).observe(canvas);
refresh();
