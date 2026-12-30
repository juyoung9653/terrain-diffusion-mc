import {checkViewer} from '../viewer/browser.mjs';
import assert from 'node:assert/strict';
import {readdirSync} from 'node:fs';
const path='build/regional/';
await checkViewer(path+readdirSync(path).find(f=>f.endsWith('.html')), async({js,click,tick,mouse,screen,size,camera,errors})=>{
  assert.deepEqual(errors,[]);
  for(const id of ['climate','river','snow']){
    await click(id);
    await click('reset');
    await click('before');
    const before=await camera(),a=await js('canvas.toDataURL().slice(-8000)');
    await screen(id+'-before');
    await click('after');await screen(id+'-after');
    assert.equal(await js('document.getElementById("after").getAttribute("aria-pressed")'),"true");
    assert.deepEqual(await camera(),before);
    assert.notEqual(await js('canvas.toDataURL().slice(-8000)'),a);
    if(id==='climate'){
      await click('overlay');await screen('snow-cover');
      assert.equal(await js('document.getElementById("overlay").checked'),true);
      await click('overlay');assert.deepEqual(await camera(),before);
    }
    await click('diff');await click('diff');
    await mouse('mousePressed',437,350,{button:'left',buttons:1,clickCount:1});
    await mouse('mouseMoved',490,390,{button:'left',buttons:1});
    await mouse('mouseReleased',490,390,{button:'left',buttons:0,clickCount:1});
    await tick();const rotated=await camera();assert.notEqual(before.yaw,rotated.yaw);
    await mouse('mouseWheel',490,390,{deltaY:-120,deltaX:0});await tick();
    const zoomed=await camera();assert(zoomed.zoom>rotated.zoom);
    await click('before');assert.deepEqual(await camera(),zoomed);
    await click('after');assert.deepEqual(await camera(),zoomed);
    await click('top');await click('reset');
    await js('document.querySelectorAll("#keys button")[1].click()');await tick();
    await screen(id+'-close');
    console.log(id,await js('document.getElementById("stats").textContent'));
  }
  await size(390,820);await click('climate');await tick();await screen('phone');
  assert.deepEqual(errors,[]);
});
