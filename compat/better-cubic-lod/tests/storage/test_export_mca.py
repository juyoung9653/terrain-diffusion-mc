"""Closed-world regression tests for BCLC decoding and MCA export. No Minecraft required."""
import random
import struct
import tempfile
import unittest
import zlib
from pathlib import Path

from export_mca import export, read_mca
from packed_columns import groups


def nbt(x, z, blob=b''):
    return (b'\x0a\0\0\x03\0\x04xPos' + struct.pack('>i',x) +
            b'\x03\0\x04zPos' + struct.pack('>i',z) +
            b'\x08\0\x06Status\0\x0eminecraft:full' +
            b'\x07\0\x04blob' + struct.pack('>i',len(blob)) + blob + b'\0')


def write_packed(path, rows):
    # Deliberately build by walking slots, independently of the decoder.
    _, rx, rz, _ = path.name.split('.')
    rx, rz = int(rx), int(rz)
    data = bytearray(288)
    maximum = 0
    for index in range(64):
        table, payload = bytearray(), bytearray()
        for i in range(16):
            key = (32*rx+(index&7)*4+(i&3),32*rz+(index>>3)*4+(i>>2))
            if key not in rows:
                table += struct.pack('>ii',-1,0)
                continue
            timestamp, raw = rows[key]
            table += struct.pack('>iI',len(raw),timestamp)
            payload += raw
        if payload:
            raw = table+payload
            compressed = zlib.compress(raw)
            maximum = max(maximum,len(raw))
            struct.pack_into('>I',data,32+4*index,len(data))
            data += struct.pack('>4I',index,len(compressed),len(raw),zlib.crc32(compressed))+compressed
    struct.pack_into('>4sIiiII',data,0,b'BCLC',1,rx,rz,zlib.crc32(data[32:288]),maximum)
    struct.pack_into('>I',data,24,zlib.crc32(data[:24]))
    path.write_bytes(data)


class ExportCheck(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        self.directory = root/'world'/'region'
        self.directory.mkdir(parents=True)
        self.output = root/'standard'
        (self.directory/'bcl-columns-v1.marker').write_bytes(b'BCLC:1:4')
        self.path = self.directory/'r.-1.2.bclc'
        self.rows = {(x,z):(0xf0000000+i,nbt(x,z)) for i,(x,z) in
                     enumerate([(-1,95),(-32,64),(-31,67),(-25,68),(-28,68)])}
        write_packed(self.path,self.rows)

    def test_export_and_oversized(self):
        self.rows[-10,80] = 41,nbt(-10,80,random.Random(35).randbytes(1100000))
        write_packed(self.path,self.rows)
        before = self.path.read_bytes()
        result = export(self.directory.parent,self.output)
        self.assertEqual(result['verifiedColumns'],len(self.rows))
        self.assertEqual(result['externalFiles'],1)
        self.assertTrue((self.output/'c.-10.80.mcc').is_file())
        actual = {key:(stamp,data) for key,stamp,data in read_mca(self.output/'r.-1.2.mca')}
        self.assertEqual(self.rows,actual)
        self.assertEqual(self.path.read_bytes(),before)
        with self.assertRaises(ValueError):
            export(self.directory,self.output)

    def test_reject_incomplete_or_mixed(self):
        for extra in ('r.-1.2.bclc.pending','r.-1.2.bclc.saving','r.-1.2.mca','c.-1.95.mcc'):
            path = self.directory/extra
            path.touch()
            with self.assertRaises(ValueError):
                export(self.directory,self.output)
            path.unlink()
        with self.assertRaises(ValueError):
            export(self.directory,self.directory.parent/'other')
        self.assertFalse(self.output.exists())

    def test_bad_checksum_slot_position_and_truncation(self):
        data = self.path.read_bytes()
        for offset in (0,12,16,20,24,28,32,288,300,310):
            corrupt = bytearray(data)
            corrupt[offset] ^= 1
            self.path.write_bytes(corrupt)
            with self.assertRaises(ValueError):
                list(groups(self.path))
        self.path.write_bytes(data[:-1])
        with self.assertRaises(ValueError):
            export(self.directory,self.output)
        self.output.mkdir()
        write_packed(self.path,{(-1,95):(1,nbt(-2,95))})
        with self.assertRaises(ValueError):
            export(self.directory,self.output)
        self.assertEqual(list(self.output.iterdir()),[])
        self.path.write_bytes(data)
        self.assertEqual(export(self.directory,self.output)['verifiedColumns'],len(self.rows))


if __name__ == '__main__':
    unittest.main()
