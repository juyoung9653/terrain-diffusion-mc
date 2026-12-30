"""Inspect closed BCL4 v1/v2 fixtures without writing to the worlds.

For mixed groups, every sector of the original record is shared. The isolated
target estimate omits other columns before recompressing that one record.
"""
import argparse
import hashlib
import json
from pathlib import Path
import struct
import zlib
from collections import Counter
import runpy
import packed_columns as bclc

ROOT=Path(__file__).resolve().parents[4]
nbt_fields=runpy.run_path(str(ROOT/'tools/river_planner/prepare-playtest.py'))['nbt_fields']

HEADER=8192
SECTOR=4096
FORMATS={b'BCL4':(1,1), b'BCL4:2:2':(2,2), b'BCL4:2:4':(2,4)}


def groups(path,version,width,metadata=None):
    # Read all groups including non-target columns to detect overlaps and truncation.
    data=path.read_bytes()
    assert len(data)>=HEADER and len(data)%SECTOR==0
    assert (version,width) in FORMATS.values()
    assert struct.unpack_from('>4sII',data)==(b'BCL4',version,zlib.crc32(data[SECTOR:HEADER]))
    expected_max=None
    if version==2:
        span,maximum,checksum=struct.unpack_from('>3I',data,12)
        assert span==width
        if maximum or checksum:  # early v2 files left both reserved fields empty
            assert zlib.crc32(data[:20])==checksum
            expected_max=maximum
    observed_max=0
    side=16//width
    members=4*width*width
    table=4*members
    limit=(64<<20)+(16 if version==1 else 256)
    rx,ry,rz=map(int,path.name.split('.')[1:-1])
    spans=[]
    for group,pos in enumerate(struct.unpack_from('>1024I',data,SECTOR)):
        if pos==0:
            continue
        assert group<4*side*side and HEADER<=pos<=len(data)-12
        slot,size,n=struct.unpack_from('>III',data,pos)
        assert slot==group and 0<size<=limit+(1<<20) and table<=n<=limit
        observed_max=max(observed_max,n)
        end=pos+12+size
        assert pos>=HEADER and end<=len(data)
        spans.append((pos,end))
        decompressor=zlib.decompressobj()
        raw=decompressor.decompress(data[pos+12:end],n+1)
        assert len(raw)==n and decompressor.eof and not decompressor.unused_data
        lengths=struct.unpack_from(f'>{members}i',raw)
        assert all(-1<=v<=16<<20 for v in lengths) and max(lengths)>=0
        assert table+sum(v for v in lengths if v>=0)==n
        gx=rx*16+(slot%side)*width
        gz=rz*16+(slot//side%side)*width
        gy=ry*16+(slot//(side*side))*4
        offset=table
        entries={}
        for index,length in enumerate(lengths):
            if length>=0:
                x=gx+index%width
                z=gz+index//width%width
                y=gy+index//(width*width)
                entries[index]=((x,z),y,raw[offset:offset+length])
                offset+=length
        yield entries,pos,end
    ordered=sorted(spans)
    assert all(a[1]<=b[0] for a,b in zip(ordered,ordered[1:]))
    if expected_max is not None:
        assert expected_max==observed_max, f'Incorrect maximum raw group length in {path}'
    if metadata is not None:
        metadata['checksummed']+=int(expected_max is not None)
        metadata['maxRawBytes']=max(metadata['maxRawBytes'],observed_max)


def records(path,spans_by_column=None):
    """Keep the original per-column iterator for fixtures built with v1."""
    for entries,start,end in groups(path,1,1):
        column=next(iter(entries.values()))[0]
        if spans_by_column is not None:
            spans_by_column.append((column,start,end))
        yield column,{y:raw for _,y,raw in entries.values()},end-start


def isolated_size(members,selected):
    lengths=[-1]*members
    for i,raw in selected.items():
        lengths[i]=len(raw)
    header=struct.pack(f'>{members}i',*lengths)
    return 12+len(zlib.compress(header+b''.join(selected[i] for i in sorted(selected)),6))


def allocated(sizes):
    free=[]
    total=0
    for size in sizes:
        slot=next((i for i,n in enumerate(free) if n>=size),None)
        if slot is None:
            block=(size+SECTOR-1)//SECTOR*SECTOR
            total+=block
            free.append(block-size)
        else:
            free[slot]-=size
    return total


def inspect(world,targets):
    directory=world/'cubes'
    marker=directory/'bcl-packed-v1.marker'
    packed=marker.is_file()
    assert not any(directory.glob('*.mcr3d')), 'Legacy cube file present'
    assert not any(directory.glob('*.pending')) and not any(directory.glob('*.saving')), 'Not a clean save'
    regions=list(directory.glob('*.bcl4'))
    assert bool(regions)==packed
    if packed:
        tag=marker.read_bytes().strip()
        assert tag in FORMATS, f'Unknown storage marker: {tag!r}'
        version,width=FORMATS[tag]
    else:
        version=width=None
    selected=[]
    columns=set()
    covered=set()
    status=Counter()
    all_status=Counter()
    all_cubes=entries=payload=repacked=files=exclusive=shared=0
    all_groups=all_group_bytes=shared_groups=touched_bytes=0
    digests={}
    metadata=Counter()
    for file in sorted(regions):
        sizes=[]
        all_sizes=[]
        requested,neighbors=set(),set()
        for group,start,end in groups(file,version,width,metadata):
            length=end-start
            all_cubes+=len(group)
            all_groups+=1
            all_group_bytes+=length
            all_sizes.append(length)
            subset={}
            for i,(pos,y,raw) in group.items():
                tags=nbt_fields(raw)
                assert tags[('v',)][3]==1 and tags[('status',)][3] in range(6)
                value=tags[('status',)][3]
                all_status[value]+=1
                if pos in targets:
                    assert (pos,y) not in digests
                    digests[pos,y]=hashlib.sha256(raw).digest()
                    subset[i]=raw
                    columns.add(pos)
                    status[value]+=1
                    if value==5: covered.add((pos,y))
            sectors=range(start//SECTOR,(end-1)//SECTOR+1)
            mixed=len(subset)<len(group)
            if mixed: neighbors.update(sectors)
            if subset:
                requested.update(sectors)
                touched_bytes+=length
                shared_groups+=int(mixed)
                size=isolated_size(4*width*width,subset) if mixed else length
                entries+=len(subset)
                payload+=size
                sizes.append(size)
        assert allocated(all_sizes)+HEADER==file.stat().st_size
        exclusive+=len(requested-neighbors)*SECTOR
        shared+=len(requested&neighbors)*SECTOR
        if sizes:
            files+=1
            repacked+=allocated(sizes)
            selected.extend(sizes)
    mca={}
    column_hashes={}
    column_statuses=Counter()
    def observe(pos,stamp,raw):
        assert pos not in column_hashes
        status=bclc.column_status(raw,pos)
        if pos in targets:
            assert status=='minecraft:full'
        column_hashes[pos]=(stamp,hashlib.sha256(raw).digest())
        column_statuses[status]+=1

    column_files=bclc.packed_regions(world/'region')
    packed_column_files=column_files or []
    column_disk=sum(f.stat().st_size for f in packed_column_files)
    column_groups=column_target_groups=column_mixed=column_touched=column_subset=0
    for path in packed_column_files:
        for start,end,values in bclc.groups(path):
            column_groups+=1
            for pos,(stamp,raw) in values.items():
                observe(pos,stamp,raw)
            chosen={key:v for key,v in values.items() if key in targets}
            if chosen:
                mixed=len(chosen)!=len(values)
                column_target_groups+=1
                column_mixed+=int(mixed)
                column_touched+=end-start
                column_subset+=bclc.isolated_size(chosen) if mixed else end-start
    mca_files=list((world/'region').glob('r.*.mca'))
    mca_records=mca_all_entries=0
    mca_sectors=mca_single=mca_bytes=mca_empty=0
    for path in mca_files:
        x,z=map(int,path.name.split('.')[1:-1])
        data=path.read_bytes()
        if not data: continue
        assert len(data)%SECTOR==0 and len(data)>=HEADER
        offsets=struct.unpack_from('>1024I',data)
        stamps=struct.unpack_from('>1024I',data,SECTOR)
        used={0,1}
        for i,entry in enumerate(offsets):
            if not entry: continue
            mca_all_entries+=1
            pos=(x*32+(i&31),z*32+(i>>5))
            start,count=entry>>8,entry&255
            sectors=set(range(start,start+count))
            assert count>0 and (start+count)*SECTOR<=len(data) and not (used & sectors)
            used.update(sectors)
            off=start*SECTOR
            length,codec=struct.unpack_from('>IB',data,off)
            assert 1<length<=count*SECTOR-4 and codec==2
            mca_sectors+=count
            mca_single+=int(count==1)
            mca_bytes+=4+length
            raw=bclc.inflate(data[off+5:off+4+length],bclc.MAX_COLUMN)
            observe(pos,stamps[i],raw)
            if pos in targets:
                assert pos not in mca
                mca[pos]=count*SECTOR
                mca_records+=4+length
        mca_empty+=len(data)-len(used)*SECTOR
    assert targets<=column_hashes.keys()
    column_digest=hashlib.sha256()
    stamp_digest=hashlib.sha256()
    for (x,z),(stamp,value) in sorted(column_hashes.items()):
        column_digest.update(struct.pack('>ii',x,z)+value)
        stamp_digest.update(struct.pack('>iiI',x,z,stamp))
    windows=world/'cubic-windows.json'
    required=set()
    if packed:
        assert targets==columns
        if windows.is_file():
            required={((r['x'],r['z']),y) for r in json.loads(windows.read_bytes())
                      if (r['x'],r['z']) in targets for y in range(r['min'],r['max']+1)}
            assert required and required<=covered
    mca_disk=sum(p.stat().st_size for p in mca_files)
    packed_disk=sum(p.stat().st_size for p in regions)
    # This fingerprints uncompressed cube NBT at exact coordinates, not just
    # palette counts. Identical storage inputs must survive any group layout.
    digest=hashlib.sha256()
    for ((x,z),y),value in sorted(digests.items()):
        digest.update(struct.pack('>iii',x,y,z)+value)
    return dict(actualTerrainFilesBytes=mca_disk+column_disk+packed_disk,actualMcaBytesIncludingHeaders=mca_disk,
                actualColumnFilesBytes=column_disk+mca_disk,actualColumnEntries=len(column_hashes),
                actualColumnStatuses=dict(column_statuses),columnNbtSha256=column_digest.hexdigest(),
                columnTimestampSha256=stamp_digest.hexdigest(),actualBclcFiles=len(packed_column_files),
                actualBclcBytesIncludingHeaders=column_disk,actualBclcGroups=column_groups,
                targetBclcGroups=column_target_groups,targetBclcSharedGroups=column_mixed,
                targetBclcTouchedBytes=column_touched,targetBclcIsolatedBytes=column_subset,
                actualMcaFiles=len(mca_files),actualMcaEntries=mca_all_entries,
                actualMcaSingleSectorEntries=mca_single,actualMcaRecordBytes=mca_bytes,
                actualMcaColumnSectorBytes=mca_sectors*SECTOR,actualMcaFreeSectorBytes=mca_empty,
                packedVersion=version,packedWidth=width,actualBcl4Groups=all_groups,
                checkedV2Headers=metadata['checksummed'],largestRawGroupBytes=metadata['maxRawBytes'],
                actualBcl4RecordBytes=all_group_bytes,
                actualRegionFiles=len(regions),actualBcl4BytesIncludingHeaders=packed_disk,
                actualCubes=all_cubes,allStatuses=dict(all_status),
                targetColumns=len(targets),targetEntries=entries,targetGroups=len(selected),
                targetSharedGroups=shared_groups,targetTouchedRecordBytes=touched_bytes,
                targetCubeNbtSha256=digest.hexdigest() if packed else None,
                targetStatuses=dict(status),targetRequestedFull=len(required),
                targetBcl4RegionCount=files,targetRecordBytes=payload,targetMcaSectorBytes=sum(mca.values()),
                targetMcaRecordBytes=mca_records,targetBcl4RepackedSectorBytes=repacked,
                targetBcl4ExclusiveSectorBytes=exclusive,targetBcl4SharedWithNeighborsSectorBytes=shared,
                targetMcaPlusExclusiveBytes=None if column_files else sum(mca.values())+exclusive,
                targetMcaPlusAllTouchedBytes=None if column_files else sum(mca.values())+exclusive+shared,
                targetRepackedPlusMcaBytes=None if column_files else repacked+sum(mca.values()),
                targetRepackedPlusColumnsBytes=repacked+column_subset+sum(mca.values()))


if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('worlds',nargs='*',default=['TdBenchA','BclBenchSlabA'],help='Trial names or paths of world directories')
    p.add_argument('--base',type=Path,default=ROOT/'build/og-regional/build/structure-density')
    p.add_argument('--bounds',nargs=4,type=int,metavar=('X0','Z0','X1','Z1'),default=[62,-76,69,-69])
    args=p.parse_args()
    x0,z0,x1,z1=args.bounds
    assert __debug__ and x0<=x1 and z0<=z1
    targets={(x,z) for x in range(x0,x1+1) for z in range(z0,z1+1)}
    results={}
    for name in args.worlds:
        d=Path(name)
        world=d if d.is_dir() else args.base/name/'world'
        assert (world/'level.dat').is_file() and (world/'region').is_dir()
        measured=inspect(world,targets)
        if results:
            baseline=next(iter(results.values()))
            measured['targetRepackedRatioToFirst']=measured['targetRepackedPlusColumnsBytes']/baseline['targetRepackedPlusColumnsBytes']
            measured['allTerrainFilesRatioToFirst']=measured['actualTerrainFilesBytes']/baseline['actualTerrainFilesBytes']
        results[name]=measured
    print(json.dumps(results,indent=2))
