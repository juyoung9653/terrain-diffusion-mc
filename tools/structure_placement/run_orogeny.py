"""Run one new, isolated Orogeny field trial through the density suite."""
import argparse
from functools import partial
import json
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT/'tools'))
from build_evidence import read_validation, sha256, source_fingerprint
from probe_suite import Job, environment, gradle_command, prepared_run, run_suite


def inspect_fixture(run):
    manifest=json.loads((run/'input-manifest.json').read_bytes())
    if manifest['cacheMode']!='fresh river cache; fresh chunks':
        raise ValueError('Requires fresh, chunk-empty fixtures')
    for item in ('region','entities','poi','streamsreflowing','data/terrain_diffusion_natural_rivers.dat',
                 'data/terrain_diffusion_orogeny_rivers.dat','orogeny-audit.json'):
        if (run/'world'/item).exists():
            raise ValueError('Refusing a previously generated world')
    hashes=manifest['sha256']
    jars={p.relative_to(run).as_posix() for p in (run/'mods').glob('*.jar')}
    if jars!={p for p in hashes if p.startswith('mods/') and p.endswith('.jar')}:
        raise ValueError('Mod list changed')
    if any('streamsreflowing' in name.lower() or 'terrain-diffusion-mc' in name.lower() for name in jars):
        raise ValueError('Unwanted Streams or duplicated local TD JAR')
    for k,v in hashes.items():
        p=run/k
        if not p.resolve().is_relative_to(run) or not p.is_file() or sha256(p)!=v:
            raise ValueError(f'Fixture input changed {k}')


def receipt(path,*,lower,reference,regional=False):
    r=json.loads(path.read_bytes())
    if (r.get('status')!='success' or r.get('lower') is not lower or r.get('scale')!=(2 if regional else 5)
            or r.get('seed')!=(6625205117135903454 if regional else -4246927325587241764) or r.get('streams') is not False):
        return 'invalid_orogeny_world'
    if reference and r.get('sites')!=reference['sites']:
        return 'different_orogeny_sites'
    if not r.get('sites') or not r.get('chunks') or r.get('tickable')!=len(r['chunks']):
        return 'missing_orogeny_sites'
    if r.get('endTick',0)-r.get('startTick',0)<100 or r.get('phase')!='post_native_water_settlement':
        return 'missing_native_ticks'
    if not r.get('columns') or not r.get('currents',0) or r.get('wrongFlow')!=0:
        return 'invalid_orogeny_currents'
    return 'success'


def regional_materials(world, data):
    from chunk_profile.compare_rpg import raw_chunk
    from ecology.compare_saved_vegetation import decode_chunk
    chunks={}
    expected=[(671,59,-972,'minecraft:gravel'),(672,60,-972,'terrain_slabs:gravel_slab'),
              (673,60,-972,'minecraft:gravel'),(662,58,-960,'terrain_slabs:sand_slab')]
    for phase,columns in (('BeforeTicks','beforeTicks'),('AfterTicks','columns')):
        shore=data['shore'+phase]
        if [(q['x'],q['y'],q['z'],q['block']) for q in shore]!=expected:
            return 'unexpected_underwater_shore'
        beds=data['bed'+phase]
        positions={(row['x'],row['z']):row['current'] for row in data[columns] if row.get('current')}
        if not positions or set(positions)!={(q['x'],q['z']) for q in beds}:
            return 'missing_routed_materials'
        if not {(992,-1139),(1007,-1152),(980,-1125),(979,-1123),(978,-1121),(1171,-1237)}.issubset(positions):
            return 'missing_channel_or_extension'
        for q in beds:
            current=positions[q['x'],q['z']]
            if not q['wet'] or q['y']!=current['bedY']+1:
                return 'dry_routed_bed'
            if q['below']=='minecraft:grass_block' or q['block']=='terrain_slabs:grass_slab':
                return 'remaining_submerged_grass'
        for q in shore+beds:
            x,y,z=q['x'],q['y'],q['z']
            if q['block'].startswith('terrain_slabs:') and not all(q[k] for k in ('generated','bottom','source','wet')):
                return 'invalid_submerged_slab'
            if phase=='AfterTicks':
                key=(x//16,z//16)
                if key not in chunks:
                    chunks[key]=decode_chunk(raw_chunk(world,*key))
                if any(chunks[key].block(x%16,y-offset,z%16)!=q[k] for offset,k in enumerate(('block','below'))):
                    return 'material_changed_on_disk'
    return 'success'


def plains_receipt(path,*,contours=False,regional=False):
    from compare_orogeny import stored_currents, nbt_fields
    import gzip
    status = receipt(path, lower=False, reference=None, regional=regional)
    if status != 'success':
        return status
    data = json.loads(path.read_bytes())
    world = path.parent
    marker = nbt_fields(gzip.decompress((world/'data/terrain_diffusion_orogeny_rivers.dat').read_bytes()))
    profile = data['profile']
    if (not data.get('plains') or profile['version'] != (5 if regional else 4 if contours else 3) or profile['lowerSources']
            or any(marker[k,][3] != profile[k] for k in ('version','seed','scale','terrainProfile','lowerSources'))):
        return 'wrong_saved_plains_profile'
    if regional:
        if profile.get('forestEcology') is not True or marker['forestEcology',][3] != 1:
            return 'missing_saved_forest_ecology'
        if not data.get('contours') or (profile['seed'],profile['scale'])!=(data['seed'],data['scale']):
            return 'invalid_regional_profile'
        points=[('channel',992,-1139),('upstream',1007,-1152),('downstream',980,-1125),
                ('bedControl',1171,-1237),('shore',672,-972),('sand',662,-960)]
        if data['sites'] != [dict(kind=k,x=x,z=z) for k,x,z in points]:
            return 'missing_regional_sites'
        status=regional_materials(world,data)
        if status!='success':
            return status
    elif data['sites'][:2] != [dict(kind='channel',x=126937,z=-145682),dict(kind='mouth',x=95111,z=-110414)]:
        return 'missing_control_coordinates'
    if contours or regional:
        if not regional and (not data.get('contours') or data['sites'][2:] != [dict(kind='flat',x=127182,z=-146328)]):
            return 'missing_contour_sites_or_profile'
        start={(c['x'],c['z']) for c in data['beforeTicks']}
        if start!={(c['x'],c['z']) for c in data['columns']}:
            return 'changed_measurement_window'
        for sample in ('beforeTicks','columns'):
            rows=data[sample]
            if not all(c['plan'].get('contours') for c in rows):
                return 'contours_not_active_on_visited_water'
            tagged=[b for c in rows for b in c['banks'] if b['contourTarget']!=-32768]
            if not tagged or any(b['target']!=b['contourTarget'] for b in tagged):
                return 'missing_contour_banks'
            if any(b['wet'] and b['y']>b['target'] for b in tagged):
                return 'unexpected_water_over_contour'
    saved = stored_currents(world, data['chunks'])
    if data['missingBeds'] or data['missingWater']:
        return 'water_column_incomplete'
    if not all(any(abs(c['x']-s['x'])<10 and abs(c['z']-s['z'])<10 for c in data['columns'])
               for s in data['sites'] if not regional or s['kind'] not in ('shore','sand')):
        return 'site_without_river'
    for column in data['columns']:
        entry = column.get('current')
        if entry:
            expected = entry['bedY'],entry['waterY'],round(entry['flowX']*127),round(entry['flowZ']*127)
            if saved.get((column['x'],column['z'])) != expected:
                return 'current_changed_after_save'
    for phase in ('BeforeTicks','AfterTicks'):
        control = data['control'+phase]
        if ([r['drop'] for r in control] != [0,1,2]
                or any(r['missing'] or r['wetBanks'] or r['currents']!=4 for r in control)):
            return 'control_leak_or_flow_mismatch'
        flat = data['flat'+phase]
        if contours or regional:
            if not flat.get('contours') or not all(r.get('contours') for r in control):
                return 'controls_without_contour_pass'
            for r in control:
                if r['allWetBanks'] or len(r['columns'])!=4:
                    return 'water_escaped_control'
                for x,z,water,bed,top,low,raw,target,dry in r['columns']:
                    if (low!=bed or top<water or water-bed!=1 or raw!=r['originalWater']-r['drop']
                            or target!=dry or target<water or phase=='BeforeTicks' and top!=water):
                        return 'control_heights_mismatch'
        if (flat['wetBanks'] or flat['missing'] or flat['currents'] != 36 or len(flat['columns']) != 36
                or any(y!=actual or bed!=low or y!=flat['ground'] or y-bed!=2
                       for _,_,y,bed,actual,low in flat['columns'])):
            return 'flat_control_incorrect'
    return 'success'


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('name')
    p.add_argument('--bank-reference',help='Earlier successful A fixture in this tree')
    p.add_argument('--plains',action='store_true',help='Check new-world v3 on flat ground and at the mouth')
    p.add_argument('--contours',action='store_true',help='Check new-world v4 using the same three sites')
    p.add_argument('--regional',action='store_true',help='Check v5 using the reported scale-two river and seabed')
    p.add_argument('--gradle-user-home',required=True)
    p.add_argument('--java-home',required=True)
    p.add_argument('--neoforge-version',default='21.1.264')
    args=p.parse_args()
    def run_dir(name):
        return prepared_run(ROOT,'structure-density',f'build/structure-density/{name}','input-manifest.json')
    run=run_dir(args.name)
    lower=bool(args.bank_reference)
    if sum((args.regional,args.plains,args.contours,lower))>1:
        p.error('Choose only one river profile')
    variant='regional' if args.regional else 'contours' if args.contours else 'plains' if args.plains else 'lower' if lower else 'bank'
    options=['-I','tools/structure_placement/orogeny.init.gradle',f'-PtdStructureProbeDir={run}',
             f'-PtdOrogenyVariant={variant}']
    inputs=[Path(__file__).resolve().with_name(k) for k in (
        'run_orogeny.py','orogeny.init.gradle','orogeny-java','prepare_orogeny.py','prepare_fixture.py')]
    inputs+=[ROOT/'tools/probe_suite.py',ROOT/'tools/build_evidence.py']
    if args.plains or args.contours or args.regional:
        inputs.extend([Path(__file__).resolve().with_name('compare_orogeny.py'),ROOT/'tools/chunk_profile/compare_rpg.py'])
    if args.regional:
        inputs.extend(ROOT/'tools'/name for name in ('ecology/compare_saved_vegetation.py','ecology/map_saved.py',
                                                     'river_planner/prepare-playtest.py'))
    reference=None
    if lower:
        first=run_dir(args.bank_reference)
        read_validation(first/'validation-evidence.json',source_fingerprint(ROOT),ROOT)
        if json.loads((run/'input-manifest.json').read_bytes())['sha256']!=json.loads((first/'input-manifest.json').read_bytes())['sha256']:
            raise ValueError('A and B must use the same inputs')
        plan=first/'world/orogeny-audit.json'
        if receipt(plan,lower=False,reference=None)!='success':
            raise ValueError('Reference run is not a successful bank trial')
        reference=json.loads(plan.read_bytes())
        inputs.append(plan)
        options.append(f'-PtdOrogenyPlan={plan}')
    validator=(partial(plains_receipt,contours=args.contours,regional=args.regional) if args.plains or args.contours or args.regional
               else partial(receipt,lower=lower,reference=reference))
    job=Job(run,gradle_command(ROOT,options,False,neoforge_version=args.neoforge_version),
            run/'world/orogeny-audit.json',validator,
            prepare=partial(inspect_fixture,run),diagnostic_inputs=tuple(inputs))
    return run_suite(ROOT,'structure-density',[job],environment(args.java_home,args.gradle_user_home),force=True)


if __name__=='__main__':
    raise SystemExit(main())
