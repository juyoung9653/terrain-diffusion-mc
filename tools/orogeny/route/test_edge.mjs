import {checkViewer} from '../viewer/browser.mjs';
import {readFile,writeFile} from 'node:fs/promises';
import {join} from 'node:path';
import {createHash} from 'node:crypto';
import assert from 'node:assert/strict';

await checkViewer(process.argv[2]||'build/edge-sim/river-edge.html',async ({js,click,tick,mouse,screen,size,camera,errors,out,target})=>{
  assert.deepEqual(errors,[]);
  assert(await js('canvas.dataset.mode===data.best && settled && raw.id===data.first'));
  const initial=await camera();
  await screen('default');
  await click('first');await screen('original');
  await click('second');await screen('lower');
  await click('highlight');await screen('lower-marks');
  const after=await js('canvas.toDataURL()');
  await click('start');assert(await js('!settled && scene.variants.G.flow.every(x=>x==null)'));
  assert.notEqual(await js('canvas.toDataURL()'),after);await screen('start');
  await click('settled');assert.equal(await js('canvas.toDataURL()'),after);
  await click('best');await screen('best-marks');await click('highlight');
  assert.deepEqual(await camera(),initial);
  await mouse('mousePressed',384,427,{button:'left',buttons:1,clickCount:1});
  await mouse('mouseMoved',335,483,{button:'left',buttons:1});
  await mouse('mouseReleased',335,483,{button:'left',buttons:0,clickCount:1});
  await tick();
  const rotated=await camera();
  assert.notEqual(initial.yaw,rotated.yaw);assert.notEqual(initial.tilt,rotated.tilt);
  await mouse('mouseWheel',345,490,{deltaY:-120,deltaX:0});await tick();
  const zoomed=await camera();assert(zoomed.zoom>rotated.zoom);
  for(const id of ['first','second','best']){await click(id);assert.deepEqual(await camera(),zoomed);}
  await click('reset');assert.deepEqual(await camera(),initial);
  await click('slice');const cut=await camera();assert(cut.slice);await screen('cut');
  await click('second');assert.deepEqual(await camera(),cut);
  await click('cut',cut.cut>47 ? .2 : .8);assert.notEqual((await camera()).cut,cut.cut);
  await click('dry');assert(await js('dry'));await click('dry');await click('slice');
  await click('best');await click('overview');assert(await js('overview'));await screen('full');
  const n=await js('scenes.length');
  const other=await js("Array.from(document.getElementById('compare').options,o=>o.value)");
  for(let i=0;i<n;i++){
    await js("document.getElementById('site').selectedIndex="+i+";setScene()");
    await tick();const fixed=await camera();
    for(const k of ['F',...other,await js('data.best')]){
      if(other.includes(k)){
        await js("document.getElementById('compare').value='"+k+"';document.getElementById('compare').onchange()");await tick();
      }else await click(k==='F'?'first':'best');
      assert.equal(await js('canvas.dataset.mode'),k);assert.deepEqual(await camera(),fixed);
      assert(await js('picks.length>0'));
      assert(await js("metricNames.every(([k],j)=>document.querySelectorAll('#metrics td.hot')[j].textContent===raw.variants[mode].metrics[k].toLocaleString('ko-KR',{maximumFractionDigits:2}))"));
    }
  }
  await size(390,844);await js("document.getElementById('site').selectedIndex=0;setScene()");await tick();await screen('phone');
  assert(await js('document.documentElement.scrollWidth<=innerWidth'));
  assert.deepEqual(errors,[]);
  const sha256=createHash('sha256').update(await readFile(target)).digest('hex');
  const scenesSha256=await js('data.scenesSha256');
  const report={sha256,scenesSha256,scenes:n,other,initial,rotated,zoomed,mobileWidth:390,errors};
  await writeFile(join(out,'viewer-checks.json'),JSON.stringify(report,null,2));console.log(JSON.stringify(report));
});
