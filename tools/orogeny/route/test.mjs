import {checkViewer} from '../viewer/browser.mjs';
import {readFile,writeFile} from 'node:fs/promises';
import {join} from 'node:path';
import {createHash} from 'node:crypto';
import assert from 'node:assert/strict';
await checkViewer(process.argv[2]||'build/valley-sim/valley.html',async ({js,click,tick,mouse,screen,size,camera,errors,out,target})=>{
  assert.deepEqual(errors,[]);
  assert.equal(await js('canvas.dataset.mode'),'F');
  assert.equal(await js('scene.id'),'valley');
  const initial=await camera();
  await screen('default');
  await mouse('mousePressed',384,427,{button:'left',buttons:1,clickCount:1});
  await mouse('mouseMoved',350,485,{button:'left',buttons:1});
  await mouse('mouseReleased',350,485,{button:'left',buttons:0,clickCount:1});
  await tick();
  const rotated=await camera();
  assert.notEqual(initial.yaw,rotated.yaw);assert.notEqual(initial.tilt,rotated.tilt);
  await mouse('mouseWheel',350,492,{deltaY:-120,deltaX:0});await tick();
  const zoomed=await camera();assert(zoomed.zoom>rotated.zoom);
  for(const key of 'DEF'){await click(key);assert.deepEqual(await camera(),zoomed);}
  await click('reset');assert.deepEqual(await camera(),initial);
  await click('line');assert(await js('!line'));await click('line');
  await click('D');await screen('fixed');
  await click('F');await click('highlight');await screen('blended');await click('highlight');
  await click('slice');const cross=await camera();assert(cross.slice);
  await screen('cut');
  await click('D');assert.deepEqual(await camera(),cross);await click('F');
  await click('cut',cross.cut>47 ? .2 : .8);assert.notEqual((await camera()).cut,cross.cut);
  await click('dry');assert(await js('dry'));await click('dry');await click('slice');
  await click('overview');assert(await js('!overview'));await screen('close');
  const n=await js('scenes.length');
  let changed=0;
  for(let i=0;i<n;i++){
    await js("document.getElementById('site').selectedIndex="+i+";setScene()");
    await tick();const fixed=await camera();
    const hashes=new Set();
    for(const key of 'DEF'){
      await click(key);
      assert.equal(await js('canvas.dataset.mode'),key);assert.deepEqual(await camera(),fixed);
      hashes.add(createHash('sha256').update(await js('canvas.toDataURL()')).digest('hex'));
      assert(await js('picks.length>0 && paths[mode].length===scene.width'));
      assert(await js("metricNames.every(([k],j)=>document.querySelectorAll('#metrics td.hot')[j].textContent===scene.variants[mode].metrics[k].toLocaleString('ko-KR',{maximumFractionDigits:2}))"));
      assert(await js("document.querySelectorAll('#profile path').length===2"));
    }
    if(hashes.size>1)changed++;
    if(await js("scene.id==='ridge'||scene.id==='basin'"))await screen(await js("scene.id"));
  }
  assert(changed>0);
  await size(390,844);await js("document.getElementById('site').selectedIndex=0;setScene()");await tick();await screen('phone');
  assert(await js('document.documentElement.scrollWidth<=innerWidth'));
  assert.deepEqual(errors,[]);
  const sha256=createHash('sha256').update(await readFile(target)).digest('hex');
  const scenesSha256=await js("JSON.parse(document.getElementById('data').textContent).scenesSha256");
  const report={sha256,scenesSha256,scenes:n,initial,rotated,zoomed,changed,mobileWidth:390,errors};
  await writeFile(join(out,'viewer-checks.json'),JSON.stringify(report,null,2));console.log(JSON.stringify(report));
});
