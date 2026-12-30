import {checkViewer} from './browser.mjs';
import {readFile,writeFile} from 'node:fs/promises';
import {join} from 'node:path';
import {createHash} from 'node:crypto';
import assert from 'node:assert/strict';
await checkViewer(process.argv[2]||'build/bank-sim/riverbanks.html',async ({js,click,tick,mouse,screen,size,camera,errors,out,target})=>{
  assert.deepEqual(errors,[]);
  assert.equal(await js('canvas.dataset.mode'),'D');
  assert.equal(await js('scene.id'),'notch');
  await screen('default');
  const initial=await camera();
  await mouse('mousePressed',384,427,{button:'left',buttons:1,clickCount:1});
  await mouse('mouseMoved',350,492,{button:'left',buttons:1});
  await mouse('mouseReleased',350,492,{button:'left',buttons:0,clickCount:1});
  await tick();
  const rotated=await camera();
  assert.notEqual(initial.yaw,rotated.yaw);assert.notEqual(initial.tilt,rotated.tilt);
  await mouse('mouseWheel',350,492,{deltaY:-120,deltaX:0});await tick();
  const changed=await camera();assert(changed.zoom>rotated.zoom);
  const images=new Set();
  for(const key of 'ACD'){
    await click(key);assert.deepEqual(changed,await camera());
    assert.equal(await js('canvas.dataset.mode'),key);
    images.add(await js('canvas.toDataURL()'));
  }
  assert.equal(images.size,3);
  await click('reset');assert.deepEqual(initial,await camera());
  await click('C');await screen('previous');
  await click('D');await click('slice');await screen('plain-cut');
  await click('C');await screen('previous-cut');
  await js("document.getElementById('site').selectedIndex=scenes.findIndex(s=>s.id==='bend');setScene()");
  await tick();
  const bend=await camera();
  for(const key of ['A','C']){
    await click(key);await screen(key==='A'?'wall':'fitted');
    assert(await js("document.getElementById('highlight').getAttribute('aria-pressed')==='true'"));
    await js("window.savedFaces=JSON.stringify(picks);window.savedImage=canvas.toDataURL();true");
    await click('highlight');assert.deepEqual(bend,await camera());
    assert(await js("!highlight && !document.getElementById('naturalLegend').hidden && document.getElementById('bankLegend').hidden && document.getElementById('cutLegend').hidden"));
    assert(await js("savedImage!==canvas.toDataURL() && savedFaces===JSON.stringify(picks)"));
    await screen('natural-'+key);
    await click('highlight');assert.deepEqual(bend,await camera());
    assert(await js("highlight && document.getElementById('naturalLegend').hidden && savedImage===canvas.toDataURL()"));
  }
  await click('slice');assert((await camera()).slice);
  await screen('cut');
  const beforeCut=(await camera()).cut;
  await click('cut',.7);
  assert.notEqual((await camera()).cut,beforeCut);
  await click('dry');assert(await js('dry'));await screen('bed');
  await click('overview');assert(await js('overview'));await screen('full');
  const n=await js('scenes.length');
  for(let i=0;i<n;i++){
    await js("document.getElementById('site').selectedIndex="+i+";document.getElementById('site').dispatchEvent(new Event('change'))");
    await tick();
    const fixed=await camera();
    for(const key of 'ACD'){
      await js("document.getElementById('"+key+"').click()");await tick();
      assert.equal(await js("canvas.dataset.mode"),key);assert.deepEqual(fixed,await camera());
      assert(await js('picks.length>0'));
      assert(await js("metricNames.every(([k],idx)=>document.querySelectorAll('#metrics td.hot')[idx].textContent===scene.variants[mode].metrics[k].toLocaleString('ko-KR',{maximumFractionDigits:2}))"));
    }
  }
  await js("document.getElementById('site').selectedIndex=scenes.findIndex(s=>s.id==='bend');setScene()");
  await size(390,844);await tick();await screen('phone');
  assert(await js('document.documentElement.scrollWidth<=innerWidth'));
  await click('highlight');assert(await js('!highlight'));await click('highlight');
  assert.deepEqual(errors,[]);
  const sha256=createHash('sha256').update(await readFile(target)).digest('hex');
  const scenesSha256=await js("JSON.parse(document.getElementById('data').textContent).scenesSha256");
  const report={sha256,scenesSha256,scenes:n,initial,rotated,zoomed:changed,changedImages:images.size,mobileWidth:390,identicalNaturalGeometry:['A','C'],errors};
  await writeFile(join(out,'viewer-checks.json'),JSON.stringify(report,null,2));
  console.log(JSON.stringify(report));
});
