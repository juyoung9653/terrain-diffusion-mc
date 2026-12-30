const textures=new Map();
function noise(x,z) {
  let n=Math.imul(x+1933,3432918353)^Math.imul(z+911,2246822507);
  n=Math.imul(n^(n>>>16),0x45d9f3b);
  return ((n^(n>>>16))>>>0)/4294967296;
}
// Original, deterministic pixel textures. Different materials also have different edge patterns.
const palette={
  grass:['#8eb66b','#82ac61','#9abd70','#91b96a'],
  mud:['#996e50','#966947','#ab805a','#a47551'],
  earth:['#967050','#996f4e','#a47a53','#8f674d'],
  rock:['#8b8c82','#95968b','#8a887f','#98978b'],
  cut:['#ba7051','#b26949','#bd714f','#ac634a'],
  fill:['#bdc65c','#ccd074','#c5cb69','#b4bc56'],
  bank:['#f4ab47','#eda043','#f0a548','#eaa347'],
  source:['#2c9ecb','#279ac6','#2898c8','#319ecc'],
  flow:['#5de1d2','#64e7cd','#60dfcd','#6cebd1']
};
function texture(kind,face,seed) {
  const key=kind+face+seed;
  if(textures.has(key))return textures.get(key);
  const t=document.createElement('canvas'); t.width=t.height=16;
  const g=t.getContext('2d'), water=kind==='source'||kind==='flow';
  g.fillStyle=palette[kind][seed];g.fillRect(0,0,16,16);
  if(face && kind==='mud'){
    g.fillStyle='#75974f';g.fillRect(0,0,16,3);
    for(let k=0;k<16;k++)g.fillRect(k,3,1,Math.floor(noise(seed,k)*3));
  }
  for(let k=0;k<(water?11:76);k++){
    const a=noise(seed+15,k),b=noise(k+45,seed+3);
    g.fillStyle=noise(k,seed)>.5?'rgba(255,255,239,.13)':'rgba(34,40,25,.10)';
    g.fillRect(Math.floor(16*a),Math.floor(16*b),water?3:1+(k%2),1);
  }
  if (water && face===0 && seed%2===0) {
    g.fillStyle='#ebfff969';g.fillRect(6+seed,7,6,1);g.fillRect(3+seed,8,3,1);
  }
  if (face) {
    g.fillStyle=face===1?'#10273a30':'#10273a52';g.fillRect(0,0,16,16);
  }
  textures.set(key,t); return t;
}
function render(){
  frame=0; picks=[];
  const W=stage.clientWidth,H=stage.clientHeight,r=Math.min(devicePixelRatio||1,2);
  if(canvas.width!==Math.round(W*r)||canvas.height!==Math.round(H*r)){
    canvas.width=Math.round(W*r);canvas.height=Math.round(H*r);
  }
  ctx.setTransform(r,0,0,r,0,0);ctx.clearRect(0,0,W,H);
  const {width:w,depth:d,variants,ground}=scene, v=variants[mode];
  const u=Math.cos(yaw),s=Math.sin(yaw), ct=Math.cos(tilt),st=Math.sin(tilt);
  const sx=s>0?1:-1,sz=u>0?1:-1;
  const L=slice?cut+1:w;
  const cx=(slice?L-.8:overview?bounds.x:focus.x)+panX;
  const cz=(overview?bounds.z:focus.z)+panZ;
  const cy=overview?bounds.y:focus.y;
  const extra=bounds.high-bounds.bottom+1;
  const short=w<=22;
  const target=overview||short?Math.min((W-46)/(w*Math.abs(u)+d*Math.abs(s)),(H-120)/((d*Math.abs(u)+w*Math.abs(s))*st+extra*ct)):
      Math.min((W-12)/(slice?20:24),(H-50)/(slice?12:15));
  scale=Math.max(2,target)*zoom;
  const midY=H*.5+(slice?-14:0);
  function point(x,y,z){
    x-=cx;z-=cz;
    return [W*.5+scale*(x*u-z*s),midY+scale*((z*u+x*s)*st-(y-cy)*ct)];
  }
  function quad(p,q,t,l) {
    ctx.beginPath();ctx.moveTo(...p);ctx.lineTo(...q);ctx.lineTo(...t);ctx.lineTo(...l);ctx.closePath();
  }
  const first=point(0,bounds.bottom-1,0),last=point(L,bounds.bottom-1,d);
  quad(first,point(L,bounds.bottom-1,0),last,point(0,bounds.bottom-1,d));
  ctx.fillStyle='#274e3b27';ctx.shadowColor='#203d2f55';ctx.shadowBlur=28*r;ctx.shadowOffsetY=10*r;ctx.fill();
  ctx.shadowBlur=ctx.shadowOffsetY=0;ctx.shadowColor='transparent';
  const solid=i=>v.wall[i]??v.bed[i];
  const hollow=i=>v.wallBase[i]!=null&&v.wallBase[i]>v.bed[i]+1;
  const height=i=>dry?solid(i):v.flow[i]!=null?v.flow[i]-1+v.flowLevel[i]/9:
      v.source[i]!=null?v.source[i]-1/9:solid(i);
  const columns=[];
  for(let z=0;z<d;z++)for(let x=0;x<L;x++)columns.push({x,z,depth:s*x+u*z});
  columns.sort((a,b)=>a.depth-b.depth);
  ctx.imageSmoothingEnabled=false;
  for(const {x,z} of columns) {
    const i=x+z*w, top=height(i), edge=solid(i), bed=v.bed[i];
    const mid=point(x+.5,top,z+.5);
    if(mid[0]<-scale || mid[0]>W+scale || mid[1]>H+scale || mid[1]+scale*(extra+1)<0) continue;
    const seed=Math.floor(noise(x+scene.minX,z+scene.minZ)*4);
    // Only the material changes. Geometry, occlusion, water levels and picking stay identical.
    const soil=v.source[i]!=null?'rock':highlight&&bed<ground[i]?'cut':highlight&&bed>ground[i]?'fill':'grass';
    const soilTop=highlight?bed:edge;
    const at=(xx,zz)=>xx>=0 && xx<L && zz>=0 && zz<d?height(xx+w*zz):bounds.bottom-1;
    function face(kind,side,p,q,t,l,fy) {
      const textureSeed=(seed+Math.floor(fy))&3;
      const tile=texture(kind,side,textureSeed);
      // Project the square texture into the visible face. A subpixel overlap closes canvas seams.
      ctx.save();ctx.transform((q[0]-p[0])/16,(q[1]-p[1])/16,(l[0]-p[0])/16,(l[1]-p[1])/16,p[0],p[1]);
      const k=Math.min(.68,6/scale);
      ctx.drawImage(tile,-k,-k,16+2*k,16+2*k);
      ctx.restore();
      quad(p,q,t,l);
      ctx.strokeStyle=kind==='bank'?'#854a214d':kind==='flow'?'#e4fff88c':kind==='source'?'#d8fffd26':'#21261821';
      ctx.lineWidth=.72;ctx.stroke();
      if(!side&&fy===top){
        // Draw contact shadows on the lower surface and a pale rim against the shore.
        const rim=kind==='flow'||kind==='source';
        const ps=[p,q,t,l,p], ns=[at(x,z-1),at(x+1,z),at(x,z+1),at(x-1,z)];
        for(let j=0;j<4;j++)if(ns[j]>top+.04) {
          const e=ps[j],f=ps[j+1],m=mid;
          const toward=h=>[.82*h[0]+.18*m[0],.82*h[1]+.18*m[1]];
          quad(e,f,toward(f),toward(e));ctx.fillStyle=rim?'#e3fff982':'#27231429';ctx.fill();
        }
      }
      picks.push({i,points:[p,q,t,l]});
    }
    if (hollow(i)) face(soil,0,point(x,bed,z),point(x+1,bed,z),point(x+1,bed,z+1),point(x,bed,z+1),bed);
    for(const side of [1,2]){
      const nx=side===1?x+sx:x,nz=side===1?z:z+sz,j=nx+nz*w;
      const gap=nx>=0&&nx<L&&nz>=0&&nz<d&&hollow(j);
      const neighbor=gap?v.bed[j]:at(nx,nz);
      const ux=side===1?x+(sx>0?1:0):x,uz=side===1?z:z+(sz>0?1:0);
      const vx=ux+(side===1?0:1),vz=uz+(side===1?1:0);
      for(let y=Math.floor(neighbor)+1;y<=Math.ceil(top);y++){
        if(hollow(i)&&y>bed&&y<v.wallBase[i])continue;
        if(gap&&y>=v.wallBase[j]&&y<=v.wall[j])continue;
        const lo=Math.max(neighbor,y-1),hi=Math.min(top,y);
        if(hi-lo<.001)continue;
        const mat=y>edge ? (v.source[i]!=null && y<=v.source[i]?'source':'flow') :
          y>soilTop?'bank':y===soilTop?(soil==='grass'?'mud':soil):y<=soilTop-3?'rock':'earth';
        face(mat,side,point(ux,hi,uz),point(vx,hi,vz),point(vx,lo,vz),point(ux,lo,uz),hi);
      }
    }
    const mat=top>edge?(v.flow[i]!=null&&!v.refillSource?.[i]?'flow':'source'):highlight&&v.wall[i]!=null?'bank':soil;
    face(mat,0,point(x,top,z),point(x+1,top,z),point(x+1,top,z+1),point(x,top,z+1),top);
    if(typeof markColumn==='function')markColumn(v,i,picks.at(-1).points);
  }
  if(typeof renderRoutes==='function')renderRoutes(point,height,L);
  canvas.dataset.camera=JSON.stringify({yaw,tilt,zoom,cx,cy,cz,scale,cut,slice});
  canvas.dataset.mode=mode;
}
function inspect(x,y){
  const hit=picks.findLast(({points:p})=>{
    let above=true,below=true;
    for(let k=0;k<4;k++){
      const [a,b]=p[k],[c,d]=p[(k+1)%4],n=(x-a)*(d-b)-(y-b)*(c-a);
      if(n<0)above=false;
      if(n>0)below=false;
    }
    return above||below;
  });
  if(!hit){tip.hidden=true;return;}
  const {i}=hit, v=scene.variants[mode];
  const range=(l,h)=>l===h?h:l+' ~ '+h;
  const lines=['X '+(scene.minX+i%scene.width)+'  ·  Z '+(scene.minZ+Math.floor(i/scene.width)),
    '원래 땅 Y '+scene.ground[i]+'  ·  바닥 Y '+v.bed[i]];
  if(v.wall[i]!=null)lines.push('새 둑 Y '+range(v.wallBase[i],v.wall[i]));
  if(v.source[i]!=null)lines.push('수원 Y '+v.source[i]);
  if(v.flow[i]!=null)lines.push(v.refillSource?.[i]?'재생된 수원 Y '+v.flow[i]:'흐른 물 Y '+v.flow[i]+'  ·  수위 '+v.flowLevel[i]+'/8');
  tip.textContent=lines.join('\n');tip.hidden=false;
  tip.style.left=clamp(x+14,6,stage.clientWidth-tip.offsetWidth-6)+'px';
  tip.style.top=clamp(y+12,6,stage.clientHeight-tip.offsetHeight-6)+'px';
}
function magnify(f){zoom=clamp(zoom*f,.33,5);mark();}
function rotate(x,y){yaw+=x;tilt=clamp(tilt+y,.12,1.53);mark();}
const fingers=new Map();
let pinch;
canvas.onpointerdown=e=>{
  fingers.set(e.pointerId,[e.clientX,e.clientY]);
  drag={x:e.clientX,y:e.clientY};tap=drag;
  canvas.setPointerCapture(e.pointerId);tip.hidden=true;
  if(fingers.size>1){pinch=null; tap=null;}
};
canvas.onpointermove=e=>{
  if (!drag){if(e.pointerType==='mouse')inspect(e.offsetX,e.offsetY);return;}
  if (!fingers.has(e.pointerId))return;
  fingers.set(e.pointerId,[e.clientX,e.clientY]);
  if(fingers.size===2){
    const [[a,b],[c,d]]=fingers.values(),dist=Math.hypot(a-c,b-d);
    if(pinch&&dist)magnify(dist/pinch);
    pinch=dist;return;
  }
  const dx=e.clientX-drag.x,dy=e.clientY-drag.y;
  if(tap&&Math.hypot(e.clientX-tap.x,e.clientY-tap.y)>3)tap=null;
  drag={x:e.clientX,y:e.clientY};
  if(e.shiftKey){
    const dz=dy/Math.sin(tilt);
    panX-=(dx*Math.cos(yaw)+dz*Math.sin(yaw))/scale;
    panZ-=(-dx*Math.sin(yaw)+dz*Math.cos(yaw))/scale;
    mark();
  } else rotate(-dx*.008,dy*.007);
};
canvas.onpointerup=canvas.onpointercancel=e=>{
  if(tap&&e.type==='pointerup')inspect(e.offsetX,e.offsetY);
  tap=null;fingers.delete(e.pointerId);drag=null;
  if(fingers.size){const [x,y]=fingers.values().next().value;drag={x,y};}
};
canvas.onpointerleave=e=>{if(e.pointerType==='mouse')tip.hidden=true;};
canvas.addEventListener('wheel',e=>{e.preventDefault();magnify(Math.exp(-clamp(e.deltaY,-160,160)*.0016));},{passive:false});
$('plus').onclick=()=>magnify(1.25);
$('minus').onclick=()=>magnify(.8);
