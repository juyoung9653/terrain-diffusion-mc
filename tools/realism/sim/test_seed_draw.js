// Exercise the script embedded in the standalone viewer, with an in-memory canvas.
const assert = require('node:assert/strict');
const {execFileSync} = require('node:child_process');
const path = require('node:path');
const vm = require('node:vm');
const script = execFileSync('python', ['-X', 'utf8', '-B', '-c',
  'from tools.realism.sim.viewer import renderer; print(renderer(seed=True))'],
  {cwd: path.resolve(__dirname, '../../..'), encoding: 'utf8'});

function runs(...pairs) {
  const bytes = [];
  for (let [id, count] of pairs) {
    while (count > 0) {
      const n = Math.min(65535, count);
      bytes.push(id & 255, id >> 8, n & 255, n >> 8);
      count -= n;
    }
  }
  return Buffer.from(bytes).toString('base64');
}

function check(n, wide) {
  const area = n*n, top = wide ? 256 : 2;
  const blocks = ['air', 'stone', 'grass_block', 'short_grass', 'water', 'dead_bush', 'poppy',
    'mangrove_roots', 'mangrove_propagule', 'jungle_sapling', 'jungle_log', 'cocoa', 'spruce_sapling']
    .map(k => ['minecraft:' + k, '']);
  if (wide) while (blocks.length <= top) blocks.push(blocks[2]);
  const data = [
    runs([1, 2*area], [0, area]),
    runs([1, area], [top, area], [3, area]),
    runs([1, area], [4, area], [0, area])
  ];
  const tint = c => ({grass: [c, 60, 90], foliage: [60, c, 90]});
  const biomeIds = Array.from({length: area}, (_, i) => i%n < 256 ? 1 : 2);
  const seed = {group: 'seed', x: n/2, z: n/2, x0: 0, z0: 0, y0: 0, y1: 2,
    size: n, surfaceLow: 1, underground: 0, cut: 2, floors: [1, 1, 1],
    labels: ['지면 높이', '나무 1배', '이전 실험'], data, biomeIds, priorBiomes: biomeIds,
    biomeNames: ['', '숲', '초원'], biomeColors: [{}, tint(80), tint(170)], changed: 2*area};
  if (n === 32) {
    const p = area/2+n/2-3;
    data.splice(2, 0, runs([1, area], [top, area], [0, p],
      [7, 1], [8, 1], [9, 1], [10, 1], [11, 1], [12, 1], [0, area-p-6]));
    seed.labels.splice(2, 0, '나무 0.5배');
    seed.floors.push(1);
  }
  const settings = {density: 1, rivers: false};
  const DATA = {blocks, scenes: {seed}, mode: 'seed', seed: '10', settings, seconds: 1,
    previous: {seed: '11', settings}, columns: {ground: Array(area).fill(1)},
    metrics: {terrain: {waterKinds: {}, seconds: 1}, geology: {seconds: 1}, forest: {seconds: 1}}};
  const ctx = {createImageData: (width, height) => ({width, height, data: new Uint8ClampedArray(width*height*4)}),
    putImageData() {}, setTransform() {}, beginPath() {}, closePath() {}, moveTo() {}, lineTo() {},
    stroke() {}, arc() {}, fill() {}};
  const nodes = {};
  const element = () => ({children: [], dataset: {}, setAttribute() {}, addEventListener() {},
    append(v) { this.children.push(v); }, replaceChildren(...items) { this.children = items; }});
  const get = id => nodes[id] ??= element();
  Object.assign(get('view'), {clientWidth: 520, clientHeight: 350, getContext: () => ctx,
    setPointerCapture() {},
    getBoundingClientRect: () => ({left: 0, top: 0, width: 520, height: 350})});
  const sandbox = vm.createContext({DATA, atob, window: {addEventListener() {}},
    document: {getElementById: get, createElement: element}, requestAnimationFrame() {}});
  const run = code => vm.runInContext(code, sandbox);
  run(script);
  run('draw()');
  assert.equal(run('volumes[ver].BYTES_PER_ELEMENT'), wide ? 2 : 1);
  assert.equal(run('slices.length'), 1);
  assert.equal(run('volumes[ver][s.size*s.size]'), top);
  assert.ok(run('palette[5].plant && palette[5].stem && palette[6].sprite.some(i=>i<0)'));
  if (n === 512) {
    // Chunk (16,0) and chunk (0,1) used to collide in the tint lookup.
    assert.equal(run('seedTints[8*s.size+264].grass[25]&255'), Math.floor(170*.87));
    assert.equal(run('seedTints[24*s.size+8].grass[25]&255'), Math.floor(80*.87));
  }
  run("$('trees').onclick(); spin=0; magnify(2); draw(); pick({clientX:260,clientY:182})");
  assert.match(get('hint').textContent, /물 → 잔디 블록/);
  const camera = () => run('[spin,pitch,zoom,panX,panY,cameraY,s.y0,cut].join()');
  const before = camera();
  run('setVersion(base); draw()');
  assert.equal(camera(), before);
  assert.ok(run('picks.some(i=>i && volumes[ver][i-1]===4)'));
  run("$('liquid').onclick(); $('diff').onclick(); draw()");
  assert.equal(run('slices.length'), 2);
  assert.ok(run('picks.every(i=>!i || volumes[ver][i-1]===1)'));
  run("$('caves').onclick(); spin=Math.PI/2; draw()");
  assert.equal(run('volumes[ver].length'), area);
  assert.ok(run('picks.some(i=>i>0)'));
  run("$('top').onclick(); $('reset').onclick(); draw()");
  assert.equal(run('volumes[ver].length'), area*3);
  const touch = (pointerId, clientX) => ({button: 0, pointerId, clientX, clientY: 150});
  const canvas = get('view');
  canvas.onpointerdown(touch(1, 190));
  canvas.onpointerdown(touch(2, 330));
  canvas.onpointermove(touch(2, 400));
  canvas.onpointerup(touch(2, 400));
  canvas.onpointerup(touch(1, 190));
  assert.ok(run('zoom===1.5 && panX===35 && touches.size===0'));
  const pinch = camera();
  run('setVersion(base); draw()');
  assert.equal(camera(), pinch);
  run('reset(); draw()');
  assert.ok(run('panX===0 && panY===0 && zoom===1'));
  if (n === 32) {
    run('setVersion(2); spin=0; pitch=.55; magnify(3); draw()');
    const visible = () => new Set(run('picks.filter(p=>p).map(p=>volumes[ver][p-1])'));
    const shown = visible();
    for (let id=7; id<=12; id++) assert.ok(shown.has(id), blocks[id][0]);
    run("$('trees').onclick(); draw()");
    for (const id of visible()) assert.ok(id === top || id === 1);
  }
  assert.throws(() => run("indexSeed('AQAAAA==',s.size*s.size)"), /데이터 오류/);
}

check(32, true);
check(512, false);
console.log('PASS seed renderer, compressed slices, tint boundaries, picking, toggles and camera');
