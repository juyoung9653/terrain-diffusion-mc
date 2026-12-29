"""Offline checks of the standard viewer fragments and paired block data."""
import json
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest

from tools.realism.preview import block_view


def fixture():
    def layer():
        return dict(ground=[4, 7, 6, 8], material=[0, 0, 0, 0], leaves=[1, 10, 1],
                    logs=[1, 8, 2], plants=[0, 5, 3], water=[2, 9, 4], snowBlocks=[3, 9, 5, 3])

    first = dict(x0=-2, z0=0, x=-1, z=1, old=layer(), new=layer())
    first["new"]["ground"][0] -= 1
    return dict(profiles=[3, 4], size=2, seed="8984794872968810960", sites=dict(winter=first),
                palette=["minecraft:" + n for n in ("stone", "oak_leaves", "oak_log", "fern", "water", "snow")],
                inputs={"private": "must-not-appear"})


def cliff_fixture():
    data = fixture()
    data["profiles"] = [4, 5]
    data["palette"].extend(["minecraft:tuff", "minecraft:dirt", "minecraft:air"])
    for side, rock in (("old", 0), ("new", 6)):
        data["sites"]["winter"][side] = dict(
            ground=[69, 64, 64, 64], material=[7, 0, 0, 0],
            cliffBlocks=[0, 68, rock, 0, 0, 67, 8, 0, 0, 66, 4, 0, 0, 65, 0, 0])
    return data


class BlockViewTest(unittest.TestCase):
    def test_offline_composition_and_script_boundary(self):
        source = fixture()
        hostile = "</script><script>alert(0)</script>"
        source["sites"]["winter"]["label"] = hostile
        page = block_view.render_html(source)
        self.assertNotIn("must-not-appear", page)
        self.assertNotRegex(page, r"@shared |__RENDERER__|__SCENE_DATA__|<script>alert")
        self.assertNotRegex(page, r"(?i)\b(?:src|href)\s*=|@import|url\(|\b(?:fetch|import)\s*\(|XMLHttpRequest|WebSocket")
        scripts = re.findall(r"<script[^>]*>(.*?)</script>", page, re.S)
        self.assertEqual(len(scripts), 2)
        data, renderer = scripts
        self.assertEqual(json.loads(data)["sites"]["winter"]["label"], hostile)
        self.assertEqual(json.loads(data)["seed"], source["seed"])
        for name in ("fit", "setup", "draw", "show", "softwareDraw", "pickedColumn", "scale", "bake"):
            self.assertEqual(renderer.count(f"function {name}("), 1)
        ids = set(re.findall(r'\bid="([^"]+)"', page))
        self.assertFalse(set(re.findall(r"\$\('([^']+)'\)", renderer)) - ids)
        self.assertIn("e.code==='Space'", renderer)

    def test_invalid_inputs_never_fabricate_a_surface(self):
        for path, broken in (("profiles", [4, 3]), ("seed", None), ("palette", "stone"),
                             ("sites", {}), ("sites.winter.new", None), ("sites.winter.x0", 1.5),
                             ("sites.winter.z", 2), ("size", 145), ("sites.winter.size", 3),
                             ("sites.winter.old.ground", [4]), ("sites.winter.new.material", [0, 0, 0, -1]),
                             ("sites.winter.new.half", [0, 1, 2, 0]), ("sites.winter.new.water", [4, 8, 4]),
                             ("sites.winter.old.waterBlocks", [0, 4, 4]),
                             ("sites.winter.old.logs", [1, 7]), ("sites.winter.old.plants", [0, 8, 6]),
                             ("sites.winter.new.snowBlocks", [3, 9, 5, 9])):
            with self.subTest(path=path), self.assertRaises(ValueError):
                source = fixture()
                parts = path.split(".")
                obj = source
                for key in parts[:-1]:
                    obj = obj[key]
                obj[parts[-1]] = broken
                block_view.render_html(source)

    def test_standalone_output_preserves_inputs(self):
        with tempfile.TemporaryDirectory() as work:
            path = Path(work) / "blocks.json"
            output = path.with_name("review.html")
            path.write_text(json.dumps(fixture()), encoding="utf-8")
            self.assertEqual(block_view.build(path, output), output)
            self.assertEqual(output.read_text(encoding="utf-8"), block_view.render_html(fixture()))
            with self.assertRaises(FileExistsError):
                block_view.build(path, output)
            self.assertEqual(json.loads(path.read_bytes()), fixture())

    def test_cliff_layers_must_cover_exactly_the_exposed_range(self):
        for bad in (None, [], [0, 68, 0], [0, 67, 0, 0], [0, 68, 9, 0], [0, 68, 0, 2]):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                data = cliff_fixture()
                site = data["sites"]["winter"]
                if bad is None:
                    del site["new"]["cliffBlocks"]
                else:
                    site["new"]["cliffBlocks"] = bad + site["new"]["cliffBlocks"][4:]
                block_view.scene(data)

    def run_viewer(self, source, exercise):
        if not shutil.which("node"):
            self.skipTest("Node.js is optional")
        # Use the assembled script. A DOM stub exercises the real CPU triangle
        # renderer and input handlers without installing or launching a browser.
        page = block_view.render_html(source)
        data, js = re.findall(r"<script[^>]*>(.*?)</script>", page, re.S)
        stub = """
const ids={},noop=()=>{},ctx={createImageData:(w,h)=>({width:w,height:h,data:new Uint8Array(w*h*4)}),putImageData:noop};
function el(){return {style:{},checked:false,append:child=>ids[child.id]=child,addEventListener:noop,setAttribute:noop,
 clientWidth:260,clientHeight:200,getContext:k=>k==='2d'?ctx:null}}
const document={documentElement:{dataset:{}},getElementById:k=>ids[k]??=el(),createElement:el};
const window={addEventListener:(k,f)=>window[k]=f},requestAnimationFrame=()=>1;
class ResizeObserver{observe(){}}
document.getElementById('payload').textContent=JSON.stringify(DATA);
document.getElementById('water').checked=true;
"""
        subprocess.run(["node", "-"], input=(stub.replace("DATA", data) + js + exercise).encode(),
                       check=True, timeout=20)

    def test_software_projection_and_camera_lock(self):
        self.run_viewer(fixture(), """
if(key!=='winter'||mode!=='all')throw Error('fallback without basin');
for(const m of Object.keys(modes)){
 $('mode-'+m).onclick();$('before').onclick();draw();
 const camera=[az,tilt,zoom,px,py].join();
 window.keydown({target:canvas,code:'Space',preventDefault:noop});draw();
 if(rev!==1 || camera!==[az,tilt,zoom,px,py].join() || !depth.some(Number.isFinite))throw Error(m);
}
""")

    def test_habitat_pair_is_explicit_and_keeps_the_view_on_switch(self):
        for profiles, revisions in (([6, 6], None), ([6, 6], [0, 0]), ([6, 6], [1, 0]),
                                    ([6, 6], [0, True]), ([5, 6], [0, 1]), ([5, 5], [0, 1])):
            with self.subTest(profiles=profiles, revisions=revisions), self.assertRaises(ValueError):
                data = dict(fixture(), profiles=profiles)
                if revisions is not None:
                    data["habitatRevisions"] = revisions
                block_view.scene(data)
        source = dict(fixture(), profiles=[6, 6], habitatRevisions=[0, 1])
        source["sites"]["basin"] = source["sites"]["winter"]
        self.run_viewer(source, """
draw();
if(key!=='winter'||mode!=='all'||rev!==1||!$('stamp').textContent.includes('생태 개선안 · 설정 6'))
 throw Error('habitat view');
if($('before').textContent!=='기존 · 설정 6'||$('after').textContent!=='생태 개선안 · 설정 6')
 throw Error('habitat labels');
canvas.setPointerCapture=noop;
canvas.getBoundingClientRect=()=>({left:0,top:0,width:canvas.width,height:canvas.height});
const e={clientX:130,clientY:100,button:0,pointerId:1},startAz=az,startZoom=zoom;
canvas.onpointerdown(e);canvas.onpointermove({...e,clientX:160});canvas.onpointerup({...e,clientX:160});
$('plus').onclick();draw();
if(startAz===az||startZoom===zoom)throw Error('camera controls');
const camera=()=>JSON.stringify([key,az,tilt,zoom,px,py,state.center,state.projection]),start=camera();
window.keydown({target:canvas,code:'Space',preventDefault:noop});draw();
if(rev!==0||!$('stamp').textContent.includes('기존 · 설정 6')||camera()!==start)throw Error('baseline');
$('after').onclick();draw();
if(rev!==1||camera()!==start||!depth.some(Number.isFinite))throw Error('trial');
""")

    def test_wall_mesh_preserves_gaps_water_materials_and_counts(self):
        self.run_viewer(cliff_fixture(), """
function panels(){
 const {coord,offset,bytes}=softMesh,rows={};
 for(let p=0;p<offset;p+=60){
  const k=p>>1;
  if(coord[k]!==-1||coord[k+5]!==0||coord[k+2]!==0||coord[k+7]!==0||coord[k+1]>=coord[k+11])continue;
  rows[coord[k+1]/8]=[coord[k+11]/8,bytes[p+26],bytes[p+27],bytes[p+28]];
 }
 return rows;
}
if(!$('before').textContent.endsWith('4')||!$('after').textContent.endsWith('5'))throw Error('profiles');
for(const m of ['all','surface','terrain','plants']){
 $('water').checked=true;$('mode-'+m).onclick();draw();
 const expected=Number(m==='all'||m==='surface'),faces=panels();
 if(state.changed!==expected||!!state.diff[0]!==!!expected)throw Error('cliff change '+m);
 if(faces[67]||faces[65]?.[0]!==66||faces[68]?.[0]!==69||faces[69]?.[0]!==70||
    !!faces[66] !== (m!=='terrain'))throw Error('wall '+m+' '+JSON.stringify(faces));
 if(expected && !(faces[68][2]>faces[68][1]&&faces[69][1]>faces[69][2]))throw Error('tuff or dirt');
 $('water').checked=false;refresh(false);draw();
 if(panels()[66]||state.changed!==expected)throw Error('water hidden');
}
""")

    def test_profile_six_water_closeups_keep_same_camera(self):
        source = fixture()
        source["profiles"] = [5, 6]
        source["sites"] = {}
        for name, x, z, y in [('lake',1554,-145,104), ('coast',-6850,11711,57)]:
            site = dict(x0=x-8, z0=z-8, x=x, z=z, size=16)
            for choice in ('old', 'new'):
                site[choice] = dict(ground=[y-1]*256, material=[0]*256, cliffBlocks=[],
                                    water=[8*16+8, y, 4] if choice == 'new' else [])
            source['sites'][name] = site
        self.run_viewer(source, """
draw();
if(key!=='lake'||!$('water').checked||rev!==1)throw Error('first view');
if(!$('before').textContent.endsWith('5')||!$('after').textContent.endsWith('6'))throw Error('profiles');
$('cliff-1').onclick();draw();
if(key!=='coast'||$('water').checked)throw Error('expose seabed');
const camera=()=>JSON.stringify([az,tilt,zoom,px,py,state.center,state.projection]), start=camera();
$('before').onclick();draw();
if(rev!==0||camera()!==start)throw Error('comparison moved camera');
$('cliff-0').onclick();draw();
if(key!=='lake'||!$('water').checked)throw Error('restore water');
""")

    def test_cliff_preset_pick_and_rotation_lock(self):
        source = cliff_fixture()
        for name, x, z, y in (("coast", -6797, 11696, 86), ("winter", -7483, -2657, 133)):
            heights = [y+2]*16*9 + [y-3]*16*7
            layers = [v for i in range(16*8, 16*9) for h in range(y+1, y-3, -1) for v in (i,h,6,0)]
            sample = dict(ground=heights, material=[0]*16**2, cliffBlocks=layers)
            source["sites"][name] = dict(x0=x, z0=z, size=16, old=sample, new=sample)
        self.run_viewer(source, """
if(key!=='coast'||mode!=='surface'||rev!==1)throw Error('open coast wall');
canvas.getBoundingClientRect=()=>({left:0,top:0,width:canvas.width,height:canvas.height});
canvas.setPointerCapture=noop;
for(let j=0;j<2;j++){
 $('cliff-'+j).onclick();draw();
 if(key!==(j?'winter':'coast'))throw Error('preset');
 const e={clientX:130,clientY:100,button:0,pointerId:1};
 probe(e);
 if(!$('climateTip').textContent.includes('응회암'))throw Error('probe '+$('climateTip').textContent);
 canvas.onpointerdown(e);
 const {point,screen}=drag.pivot,ox=screen[0]+px,oy=screen[1]+py;
 canvas.onpointermove({...e,clientX:180});draw();
 const [x,y]=projected(...point);
 if(Math.abs(x+px-ox)+Math.abs(y+py-oy)>1e-6||az===drag.az)throw Error('rotation');
 canvas.onpointerup({...e,clientX:180});
 scale(1.12);draw();
 const camera=()=>JSON.stringify([az,tilt,zoom,px,py,state.center,state.projection]),before=camera();
 $('before').onclick();draw();
 if(camera()!==before)throw Error('revision moved');
 $('mode-all').onclick();draw();
 if(camera()!==before)throw Error('mode moved');
 $('after').onclick();
}
""")

    def test_webgl_receives_the_same_faces_as_the_software_renderer(self):
        self.run_viewer(cliff_fixture(), """
for(const m of ['surface','all','terrain','plants']){
 for(const side of [0,1]){
  $('mode-'+m).onclick();change(side);
  const cpu=softMesh.bytes.subarray(0,softMesh.offset);
  let uploaded;
  // Capture the WebGL upload without a GPU, browser or shader compiler.
  gl={bufferData:(_,bytes)=>{uploaded=bytes}};
  bake(state.layers[side]);gl=null;
  if(!uploaded||uploaded.length!==cpu.length||indexCount*10!==cpu.length||
     cpu.some((n,i)=>n!==uploaded[i]))throw Error('different WebGL mesh '+m+' '+side);
 }
}
""")

    def test_initial_basin_and_interior_closeup(self):
        source = fixture()
        sample = dict(ground=[63]*48**2, material=[0]*48**2)
        source["sites"]["basin"] = dict(x0=-48, z0=0, size=48, old=sample, new=sample)
        self.run_viewer(source, """
if(key!=='basin'||mode!=='all'||rev!==1)throw Error('basin should open first');
const weights=new Float32Array(NN);
weights.fill(10,0,N*8);
weights[22*N+23]=1;
const target=focalPoint(weights);
if(target!==22*N+23)throw Error('cut edge displaced the interior close-up');
""")

    def test_snow_on_leaves_and_ice_and_submerged_plants(self):
        source = fixture()
        site = source["sites"]["winter"]
        site["new"]["ground"] = site["old"]["ground"].copy()
        source["palette"].append("minecraft:ice")
        site["new"]["snowBlocks"].extend([1, 11, 5, 4])
        self.run_viewer(source, """
function counts(expected){
 for(const [m,n] of Object.entries(expected)){
  $('mode-'+m).onclick();draw();
  if(state.changed!==n)throw Error(m+' expected '+n+' got '+state.changed);
 }
}
const pair=sites.winter;
counts({terrain:0,surface:0,plants:0,all:1});
if(!state.diff[1]||!state.layers[1].trees.boxes.some(([i,y,k,h])=>i===1&&y===11&&k==='snow'&&h===.5))
 throw Error('four snow layers on identical leaves were not marked and drawn');
pair.old.snowBlocks.push(1,11,5,3);
counts({all:1,plants:0,surface:0});
pair.old.snowBlocks=[1,11,5,4,3,9,5,3];
counts({all:0});
pair.new.snowBlocks[5]++;
counts({all:1,surface:0});
pair.new.snowBlocks[5]--;
for(const r of [pair.old,pair.new])r.water[2]=6;
pair.new.snowBlocks.push(2,10,5,2);
counts({all:1,surface:1,plants:0});
$('water').checked=false;
counts({surface:1,all:1});
if(state.layers[1].trees.boxes.some(([i,y,k])=>i===2&&k==='snow'))throw Error('floating snow');
pair.new.snowBlocks.pop();pair.new.snowBlocks.push(3);
pair.new.snowBlocks[3]=6;
counts({surface:2,all:2,plants:0});
for(const r of [pair.old,pair.new])r.water[2]=4;
pair.new.plants.push(2,7,3);
$('water').checked=true;
counts({plants:1});
if(!$('about').textContent.includes('물과 얼음'))throw Error('missing underwater hint');
$('water').checked=false;
counts({plants:1});
if(!state.layers[1].trees.boxes.some(([i,y])=>i===2&&y===7))throw Error('hidden plant');
""")

    def test_water_over_air_preserves_bed_and_toggle(self):
        source = fixture()
        source["palette"].append("minecraft:ice")
        for side in ("old", "new"):
            source["sites"]["winter"][side] = dict(ground=[64]*4, material=[0]*4)
        source["sites"]["winter"]["old"]["waterBlocks"] = [0, 66, 4]
        self.run_viewer(source, """
const pair=sites.winter;
for(const m of ['all','surface','plants','terrain']){
 const visible=m!=='terrain', count=Number(m==='all'||m==='surface');
 $('water').checked=true;
 $('mode-'+m).onclick();$('before').onclick();draw();
 const old=state.layers[0],camera=[az,tilt,zoom,px,py].join();
 if(old.h[0]!==65 || old.kinds[0]==='water' || state.changed!==count)throw Error('bed '+m);
 if($('waterBox').hidden===visible||old.trees.boxes.length!==Number(visible))throw Error('water switch '+m);
 // Verify actual horizontal faces at the bed, the suspended bottom and
 // the waterline. No face may stretch from the rock to the water above.
 const {coord,offset}=softMesh,planes=new Set();
 for(let k=1;k<offset/2;k+=15){
  const heights=[coord[k]/8,coord[k+5]/8,coord[k+10]/8];
  if(Math.min(...heights)<=65 && Math.max(...heights)>=66)throw Error('filled gap '+m);
  if(heights.every(h=>h===heights[0]))planes.add(heights[0]);
 }
 if(!planes.has(65)||planes.has(66)!==visible||planes.has(66.875)!==visible)throw Error('missing face '+m);
 window.keydown({target:canvas,code:'Space',preventDefault:noop});draw();
 if(!rev||camera!==[az,tilt,zoom,px,py].join()||state.layers[1].trees.boxes.length)throw Error('camera '+m);
 $('water').checked=false;refresh(false);draw();
 if(state.changed!==count||state.layers[0].trees.boxes.length)throw Error('hidden water '+m);
}
// Same waterline, but the other column has water down to the ground.
pair.new.water=[0,66,4];$('water').checked=true;
$('mode-surface').onclick();draw();
if(state.changed!==1||state.layers[1].h[0]!==66.875)throw Error('solid and detached runs conflated');
// Separate water and ice over another water layer, with snow on the ice.
for(const r of [pair.old,pair.new]){
 r.water=[0,65,4];r.waterBlocks=[0,67,4,0,68,6];
}
pair.new.snowBlocks=[0,69,5,4];
for(const m of ['surface','all','plants']){
 $('water').checked=true;$('mode-'+m).onclick();draw();
 const v=state.layers[1];
 if(v.h[0]!==65.875||v.trees.boxes.length!==3||v.trees.boxes[0][3]!==1||
    v.trees.boxes[1][2]!=='ice'||v.trees.tall[0]!==69.5)throw Error('snow or ice '+m);
 $('water').checked=false;refresh(false);draw();
 if(state.changed!==Number(m!=='plants')||state.layers[1].trees.boxes.length||state.layers[1].h[0]!==65)
  throw Error('hidden ice or snow '+m);
}
""")


if __name__ == "__main__":
    unittest.main()
