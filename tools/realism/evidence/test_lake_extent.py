"""Offline tests for the fixed lake comparison. No real run or Anvil files needed."""
from pathlib import Path
import json
import unittest
from unittest.mock import patch

from tools.realism.evidence import lake_extent as audit


class Blocks:
    def __init__(self):
        self.names = {}
        self.levels = {}
        self.missing_chunks = set()
        self.non_full_chunks = {}

    def water(self, x, y, z, level="0"):
        self.names[x,y,z] = "minecraft:water"
        self.levels[x,y,z] = level

    def state(self, x, y, z):
        key = x >> 4, z >> 4
        if key in self.missing_chunks or key in self.non_full_chunks:
            return None
        name = self.names.get((x,y,z), "minecraft:stone")
        if name is None:
            return None
        return name, name in ("minecraft:chest", "minecraft:water", "minecraft:seagrass")

    def fluid_level(self, x, y, z):
        return self.levels[x,y,z]


class LakeExtentTests(unittest.TestCase):
    def setUp(self):
        self.lake = dict(x=-1,z=-1,stageMeters=60,waterY=64,area=2,depthMeters=30,
                         storage=31*30*30,spillX=1,spillZ=0,sillMeters=60)
        self.m = {(-1,-1):30,(0,0):59,(1,0):60,(2,0):31}
        self.world = Blocks()

    def test_strict_sublevel_uses_diagonals_and_excludes_the_saddle(self):
        area, edge = audit.footprint(self.lake,lambda x,z:self.m.get((x,z),90),30)
        self.assertEqual(area,{(-1,-1):30,(0,0):59})
        self.assertEqual(edge[1,0],60)
        self.assertNotIn((2,0),area)
        self.assertEqual(audit.fingerprint(area),audit.fingerprint(reversed(area)))

    def test_reject_incomplete_native_input_and_inconsistent_plans(self):
        with self.assertRaises(ValueError):
            audit.footprint(self.lake,lambda x,z:self.m.get((x,z)),30)
        for key,value in [("area",1),("area",3),("waterY",66),("depthMeters",31),("sillMeters",61),("storage",0)]:
            with self.subTest(key=key), self.assertRaises(ValueError):
                audit.footprint(self.lake | {key:value},lambda x,z:self.m.get((x,z),90),30)

    def test_explicit_levels_ice_waterlogged_plants_and_unavailable(self):
        w=self.world
        w.water(0,64,0)
        w.water(0,63,0)
        w.names[1,64,0]="minecraft:ice"
        w.water(1,63,0)
        w.water(2,64,0,"2")
        w.water(3,64,0,None)
        w.names[4,64,0]="minecraft:seagrass"
        w.names[5,64,0]="minecraft:chest"
        w.names[6,64,0]=None
        w.missing_chunks.add((-1,-1))
        w.non_full_chunks[1,0]="minecraft:features"
        points = {(-1,-1),(16,0)} | {(i,0) for i in range(8)}
        result=audit.measured(w,self.lake,points)
        self.assertEqual(result["area"],10)
        self.assertEqual(result["readColumns"],7)
        self.assertEqual(result["unmeasured"],3)
        self.assertEqual(result["surface"],dict.fromkeys(audit.KINDS,1))
        self.assertEqual(result["depthWithIce"]["histogram"],{"1":3,"2":2})
        self.assertEqual(result["liquidDepth"]["blocks"],6)
        self.assertEqual(result["wetOrIceColumns"],5)
        self.assertIsNone(result["lowPoint"]["material"])

    def test_contacts_are_cardinal_and_cover_the_submerged_shore(self):
        w=self.world
        w.water(-1,64,-1)
        w.water(-1,63,-1)
        w.water(-2,63,-1,"8")  # falling neighbour below the surface
        w.water(0,64,-1,"1")
        w.water(0,64,0,"2")    # diagonal only
        w.water(-1,64,-2,"0") # neighbouring still water
        w.names[-1,63,0]="minecraft:cave_air"
        result=audit.measured(w,self.lake,{(-1,-1)})["shore"]
        self.assertEqual(result["adjacentColumns"],4)
        self.assertEqual(result["pairedSideFaces"],8)
        self.assertEqual(result["outsideFlowingBlocks"],2)
        self.assertEqual(result["possibleOutwardBlocks"],2)
        self.assertEqual(result["outsideAirBlocks"],1)

    def test_no_extrapolation_below_missing_section(self):
        w=self.world
        w.water(-1,64,-1)
        w.names[-1,63,-1]=None
        result=audit.measured(w,self.lake,{(-1,-1)})
        self.assertEqual(result["unknownDepth"],1)
        self.assertIsNone(result["depthWithIce"]["maximum"])

    def test_incomplete_capture_stops_before_world_reads(self):
        receipt=dict(status="success",biomeVisualReviewSaveFlushed=True)
        for field,bad in [("passed",False),("exit_code",1),("timed_out",True),("receipt",{})]:
            launch=dict(passed=True,exit_code=0,timed_out=False,receipt=receipt)
            launch[field]=bad
            files=[json.dumps(d).encode() for d in (launch,receipt,dict(complete=True))]
            with patch.object(Path,"read_bytes",side_effect=files), patch.object(audit,"provenance") as read:
                with self.assertRaises(ValueError):
                    audit.closed(Path("unfinished"))
                read.assert_not_called()


if __name__ == "__main__":
    unittest.main()
