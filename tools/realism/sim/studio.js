// The local form is connected only in studio.py. Exported HTML is self-contained.
;(()=>{
  const input=id=>document.getElementById(id),initial=Number(document.body.dataset.generation);
  const message=(v,error=false)=>{
    input('progress').textContent=v;
    input('progress').classList.toggle('error',error);
  };
  function random(){
    const seed=crypto.getRandomValues(new BigInt64Array(1))[0];
    input('seed').value=seed.toString();
  }
  if(DATA){
    const cfg=DATA.settings;
    for(const id of ['x','z','size','density'])input(id).value=cfg[id];
    input('rivers').checked=cfg.rivers;
    input('seed').value=DATA.seed;
    input('save').download='terrain-'+DATA.seed+'.html';
  }else random();
  input('random').onclick=random;
  let timer;
  async function poll(watch=false){
    clearTimeout(timer);
    try{
      const response=await fetch('status',{cache:'no-store',headers:watch?{Prefer:'wait=1'}:{}});
      if(!response.ok)throw Error();
      const state=await response.json();
      if(state.generation!==initial){location.reload();return}
      input('inputs').disabled=state.busy;
      input('warm').hidden=!state.warm;
      if(state.busy){
        message('시드 '+state.seed+' · '+state.elapsed+'초 경과　'+state.message);
        // The local server wakes us as soon as the new scene is ready.
        timer=setTimeout(poll,state.watch?0:550,!!state.watch);
      }else if(state.error)message(state.error,true);
      else {
        message('');
        if(state.warm)timer=setTimeout(poll,10000);
      }
    }catch{
      message('이 PC의 실험실에 연결할 수 없습니다. 잠시 후 다시 확인합니다.',true);
      timer=setTimeout(poll,5000);
    }
  }
  input('release').onclick=async()=>{
    input('release').disabled=true;
    try{
      await fetch('release',{method:'POST',headers:{'Content-Type':'application/json'},body:'{}'});
      await poll();
    }catch{message('실험실에 연결할 수 없습니다.',true)}
    finally{input('release').disabled=false}
  };
  input('create').onsubmit=async e=>{
    e.preventDefault();
    if(input('inputs').disabled)return;
    clearTimeout(timer);
    input('warm').hidden=true;
    const body={seed:input('seed').value.trim(),rivers:input('rivers').checked};
    for(const id of ['x','z','size','density'])body[id]=Number(input(id).value);
    input('inputs').disabled=true;
    message('시드와 좌표를 확인하고 있습니다.');
    try{
      const r=await fetch('generate',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)});
      const result=await r.json();
      if(!r.ok&&r.status!==409){
        input('inputs').disabled=false;
        message(result.error||'입력값을 확인하세요.',true);
        return;
      }
      if(result.seed)input('seed').value=result.seed;
      await poll();
    }catch{
      input('inputs').disabled=false;
      message('생성 요청을 보낼 수 없습니다. 실험실이 실행 중인지 확인하세요.',true);
    }
  };
  poll();
})();
