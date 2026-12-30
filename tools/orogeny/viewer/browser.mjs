/** Run against an offline packed file. Node 22+ and Edge or Chromium are required. */
import {spawn} from 'node:child_process';
import {mkdtemp, readFile, writeFile, rm} from 'node:fs/promises';
import {pathToFileURL} from 'node:url';

import {join, resolve, dirname} from 'node:path';
import {setTimeout as wait} from 'node:timers/promises';
import assert from 'node:assert/strict';
const bin=process.env.BROWSER_BIN||'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';
export async function checkViewer(target,check) {
  target=resolve(target);
const out=dirname(target),tmp=await mkdtemp(join(out,'.edge-'));
const proc=spawn(bin,['--headless=new','--disable-gpu','--disable-background-networking','--no-first-run','--no-default-browser-check',
  '--disable-extensions','--no-proxy-server','--user-data-dir='+tmp,'--remote-debugging-port=0','about:blank'],
  {windowsHide:true,stdio:'ignore'});
let socket;
try{
  let port;
  for(let i=0;i<90 && !port;i++){
    await wait(120);
    try{port=(await readFile(join(tmp,'DevToolsActivePort'),'utf8')).split('\n')[0].trim();}catch{}
    if(proc.exitCode!=null) throw Error('Browser exited '+proc.exitCode);
  }
  assert(port,'Missing local browser port');
  const pages=await (await fetch('http://127.0.0.1:'+port+'/json/list')).json();
  socket=new WebSocket(pages.find(p=>p.type==='page').webSocketDebuggerUrl);
  await new Promise((ok,err)=>{socket.onopen=ok;socket.onerror=err;});
  let seq=0;
  const pending=new Map(),errors=[];
  socket.onmessage=({data})=>{
    const m=JSON.parse(data);
    if(m.method==='Runtime.exceptionThrown')errors.push(m.params.exceptionDetails.exception?.description);
    if(pending.has(m.id)){pending.get(m.id)(m);pending.delete(m.id);}
  };
  const cdp=(method,params={})=>new Promise((ok,err)=>{
    const id=++seq,timer=setTimeout(()=>err(Error(method+' timed out')),10000);
    pending.set(id,m=>{clearTimeout(timer);m.error?err(Error(m.error.message)):ok(m.result);});
    socket.send(JSON.stringify({id,method,params}));
  });
  const js=async expression=>{
    const m=await cdp('Runtime.evaluate',{expression,returnByValue:true,awaitPromise:true});
    if(m.exceptionDetails)throw Error(m.exceptionDetails.exception?.description);
    return m.result.value;
  };
  const tick=()=>js('new Promise(ok=>requestAnimationFrame(()=>requestAnimationFrame(()=>ok(true))))');
  const mouse=(type,x,y,props={})=>cdp('Input.dispatchMouseEvent',{x,y,type,...props});
  async function click(id,fraction=.5){
    const [x,y]=await js("(()=>{const r=document.getElementById('"+id+"').getBoundingClientRect();return [r.x+r.width*"+fraction+",r.y+r.height/2]})()");
    await mouse('mousePressed',x,y,{button:'left',buttons:1,clickCount:1});
    await mouse('mouseReleased',x,y,{button:'left',buttons:0,clickCount:1});await tick();
  }
  const screen=async key=>writeFile(join(out,'check-'+key+'.png'),Buffer.from((await cdp('Page.captureScreenshot')).data,'base64'));
  const size=(width,height)=>cdp('Emulation.setDeviceMetricsOverride',{width,height,deviceScaleFactor:1,mobile:false});
  const camera=()=>js('JSON.parse(canvas.dataset.camera)');
  await cdp('Page.enable');await cdp('Runtime.enable');await size(1280,800);
  await cdp('Page.navigate',{url:pathToFileURL(target).href});
  for(let i=0;i<50&&!(await js('!!document.getElementById("scene")?.dataset.camera'));i++)await wait(100);
  await check({js,click,tick,mouse,screen,size,camera,errors,out,target});
  await cdp('Browser.close');
}finally{
  socket?.close();
  if(proc.exitCode===null)await Promise.race([new Promise(ok=>proc.once('exit',ok)),wait(1000)]);
  if(proc.exitCode===null)proc.kill();
  await rm(tmp,{recursive:true,force:true,maxRetries:5,retryDelay:200});
}
}
