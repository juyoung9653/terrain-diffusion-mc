// Exercise the actual marker script with in-memory DOM and network responses.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const html = fs.readFileSync(path.join(__dirname,
  '../../../common/src/main/resources/assets/terrain-diffusion-mc/explorer/index.html'), 'utf8');
const script = html.split('<script>')[1].split('</script>')[0];
new vm.Script(script);
const code = script.slice(script.indexOf('const placesPanel ='), script.indexOf('// ── Tile marker'));
const elements = {};
const el = id => elements[id] ??= {
  hidden: false, style: {}, dataset: {}, selectedIndex: 0, select() {},
  replaceChildren(...options) { this.options = options; },
  addEventListener(name, handler) { this[name] = handler; }
};
const img = {naturalWidth: 256, classList: {contains: () => false}};
let copied, loads = 0, pending;
const state = {markerSession: 'bound', seed: '17', worldSeed: '17', coordScale: 3,
  coarseWindow: 50, coarseOffsetJ: 0, coarseOffsetI: 0, detailCI: null};
const list = [{kind: 'salt_cave', x: -769, y: 32, z: 45, distance: 47, evidence: 'blocks'},
  {kind: 'lake', x: 500000, y: 86, z: -330, evidence: 'model'}];
const sandbox = {
  document: {getElementById: el, addEventListener() {}}, navigator: {clipboard: {writeText(text) { copied = text; }}},
  Option: class {constructor(label) { this.label = label; }},
  AbortController, state, detailImg: img, coarseImg: img, statusBar: {}, detailSize: () => 1024,
  setInterval() {}, updateTileMarker() {}, loadCoarse() { loads++; }, loadDetail() { loads++; },
  async fetch(url, options) {
    assert.equal(url, '/api/world_markers?_s=17&scale=3');
    assert.equal(options.headers['X-TD-World'], 'bound');
    return {ok: true, json: async () => pending || {seed: '17', scale: 3, markers: list}};
  }
};
vm.createContext(sandbox);
vm.runInContext(code, sandbox);
(async () => {
  await sandbox.refreshPlaces();
  assert.equal(loads, 0);
  assert.equal(el('place-xyz').value, '-769 32 45');
  assert.match(el('place-note').textContent, /실제 블록/);
  await el('place-copy').click();
  assert.equal(copied, '-769 32 45');
  el('place-show').click();
  assert.equal(state.detailCJ * 256 + state.detailPanJ, -257);
  assert.equal(state.detailCI * 256 + state.detailPanI, 15);
  sandbox.drawPlace();
  assert.ok(Math.abs(parseFloat(el('detail-place').style.left) - 50) < .1);
  assert.equal(loads, 1);
  el('place-list').selectedIndex = 1;
  el('place-list').change();
  assert.match(el('place-note').textContent, /지형 예측/);
  assert.ok(el('coarse-place').hidden);
  el('place-show').click();
  assert.equal(loads, 3);
  assert.equal(state.coarseOffsetJ, state.detailCJ);
  assert.equal(sandbox.validPlace({...list[0], kind: '<img src=x>'}), false);
  assert.equal(sandbox.validPlace({...list[0], y: 1.5}), false);
  let release;
  pending = new Promise(done => { release = done; });
  const old = sandbox.refreshPlaces();
  state.seed = '18';
  sandbox.resetPlaces();
  release({seed:'17', scale:3, markers:list});
  await old;
  assert.ok(el('world-places').hidden && el('detail-place').hidden);
  assert.equal(el('place-xyz').value, '');
  console.log('PASS explorer coordinates, live updates, copy, seed mismatch and no implicit map loads');
})().catch(error => { console.error(error); process.exitCode = 1; });
