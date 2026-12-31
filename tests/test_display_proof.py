"""Synthetic screenshot gate: real decoded PNGs, exact receipts and distinct scenes."""
import contextlib
import hashlib
import importlib.util
import io
from pathlib import Path
import random
import struct
import tempfile
import unittest
import zlib

spec=importlib.util.spec_from_file_location('display_proof',Path(__file__).resolve().parents[1]/'tools/display-proof.py')
proof=importlib.util.module_from_spec(spec)
spec.loader.exec_module(proof)


def chunk(tag,data):
    return struct.pack('>I',len(data))+tag+data+struct.pack('>I',zlib.crc32(tag+data)&0xffffffff)


def png(width=120,height=80,*,seed=2,compressed=None,header=(8,6,0,0,0),data=None,split=False,level=6):
    rng=random.Random(seed)
    channels=3 if header[1]==2 else 4
    if data is None:
        data=b''.join(b'\0'+rng.randbytes(width*channels) for _ in range(height))
    if compressed is None:compressed=zlib.compress(data,level)
    parts=[compressed] if not split else [compressed[:3],compressed[3:100],compressed[100:]]
    return (b'\x89PNG\r\n\x1a\n'+chunk(b'IHDR',struct.pack('>IIBBBBB',width,height,*header))
            +b''.join(chunk(b'IDAT',part) for part in parts)+chunk(b'IEND',b''))


def filtered_rows(rows, channels):
    """Build filtered fixture rows independently from unfiltered reference pixels."""
    previous=bytes(len(rows[0]))
    result=[]
    for y,row in enumerate(rows):
        mode=y%5
        values=bytearray()
        for x,byte in enumerate(row):
            left=row[x-channels] if x>=channels else 0
            above=previous[x]
            diagonal=previous[x-channels] if x>=channels else 0
            candidates=[left,above,diagonal]
            paeth=min(candidates,key=lambda v:abs(left+above-diagonal-v))
            predictor=(0,left,above,(left+above)//2,paeth)[mode]
            values.append((byte-predictor)%256)
        result.append(bytes([mode])+values)
        previous=row
    return b''.join(result)


class DisplayProofTest(unittest.TestCase):
    def fixture(self,temp,copied=False):
        root=Path(temp)/'screens'
        root.mkdir()
        for i,name in enumerate(proof.NAMES):
            (root/name).write_bytes(png(seed=2 if copied else i))
        return root,Path(temp)/'capture.log'

    def receipts(self,root,log):
        lines=[]
        for name in proof.NAMES:
            raw=(root/name).read_bytes()
            width,height=struct.unpack_from('>II',raw,16)
            lines.append(f'I/DisplayProof( 1234): {name} {width}x{height} {len(raw)} bytes sha256={hashlib.sha256(raw).hexdigest()}')
        log.write_text('\n'.join(lines)+'\n')
        return lines

    def checked(self,root,log):
        with contextlib.redirect_stdout(io.StringIO()):
            return proof.verify(root,log)

    def test_crc_valid_but_invalid_pixel_stream_fails(self):
        stride=120*4+1
        valid=b''.join(b'\0'+random.Random(i).randbytes(stride-1) for i in range(80))
        compressed=zlib.compress(valid)
        corrupt={
            'not-zlib':png(compressed=b'not a compressed stream'+b'x'*1500),
            'truncated-zlib':png(compressed=compressed[:-2]),
            'wrong-length':png(data=valid[:-1]),
            'oversized':png(data=valid+b'\0'*(2*1024*1024)),
            'extra-stream':png(compressed=compressed+zlib.compress(b'extra')),
            'trailing-bytes':png(compressed=compressed+b'junk'),
            'bad-filter':png(data=b'\x05'+valid[1:]),
            'invalid-depth':png(header=(2,6,0,0,0)),
            'invalid-method':png(header=(8,6,1,0,0)),
            'invalid-filter-method':png(header=(8,6,0,1,0)),
            'invalid-interlace':png(header=(8,6,0,0,2)),
            'oversized-header':png(width=4097,data=valid),
        }
        for reason,raw in corrupt.items():
            with self.subTest(reason=reason),tempfile.TemporaryDirectory() as temp:
                path=Path(temp)/'fixture.png'
                path.write_bytes(raw)
                self.assertGreater(len(raw),1000)
                self.assertRaises(ValueError,proof.png_identity,path)

    def test_actual_rgb_rgba_filters_and_split_idat_have_same_decoded_pixels(self):
        width,height=120,80
        rng=random.Random(3)
        rgb_rows=[rng.randbytes(width*3) for _ in range(height)]
        rgba_rows=[]
        for row in rgb_rows:
            rgba=bytearray(b'\xff'*(width*4))
            rgba[0::4]=row[0::3];rgba[1::4]=row[1::3];rgba[2::4]=row[2::3]
            rgba_rows.append(bytes(rgba))
        expected=hashlib.sha256(struct.pack('>II',width,height)+b''.join(rgba_rows)).hexdigest()
        with tempfile.TemporaryDirectory() as temp:
            for i,(color,channels,rows) in enumerate(((2,3,rgb_rows),(6,4,rgba_rows))):
                path=Path(temp)/f'{i}.png'
                raw=png(data=filtered_rows(rows,channels),header=(8,color,0,0,0),split=True)
                path.write_bytes(raw)
                self.assertEqual((width,height,len(raw),hashlib.sha256(raw).hexdigest(),expected),
                                 proof.png_identity(path))

    def test_copied_or_reencoded_scene_fails(self):
        for reencoded in (False,True):
            with self.subTest(reencoded=reencoded),tempfile.TemporaryDirectory() as temp:
                root,log=self.fixture(temp,copied=True)
                if reencoded:
                    (root/proof.NAMES[1]).write_bytes(png(level=1,split=True))
                    self.assertNotEqual((root/proof.NAMES[0]).read_bytes(),(root/proof.NAMES[1]).read_bytes())
                self.receipts(root,log)
                self.assertRaisesRegex(ValueError,'duplicate decoded',self.checked,root,log)

    def test_capture_receipt_must_match_each_file_and_be_unique(self):
        for problem in ('width','height','length','hash','missing','duplicate','unexpected','malformed','substitution'):
            with self.subTest(problem=problem),tempfile.TemporaryDirectory() as temp:
                root,log=self.fixture(temp)
                lines=self.receipts(root,log)
                if problem=='width':lines[0]=lines[0].replace('120x80','121x80')
                elif problem=='height':lines[0]=lines[0].replace('120x80','120x81')
                elif problem=='length':lines[0]=lines[0].replace(f' {len((root/proof.NAMES[0]).read_bytes())} bytes',' 9999 bytes')
                elif problem=='hash':lines[0]=lines[0].split('sha256=')[0]+'sha256='+'0'*64
                elif problem=='missing':lines.pop()
                elif problem=='duplicate':lines.append(lines[0])
                elif problem=='unexpected':lines[0]=lines[0].replace(proof.NAMES[0],'unexpected.png')
                elif problem=='malformed':lines[0]=lines[0].split(' sha256=')[0]
                elif problem=='substitution':(root/proof.NAMES[0]).write_bytes(png(seed=8))
                log.write_text('\n'.join(lines)+'\n')
                self.assertRaises(ValueError,self.checked,root,log)

    def test_expected_pngs_pass_and_corrupt_missing_extra_or_tiny_fail(self):
        for problem in (None,'corrupt','missing','extra','tiny'):
            with self.subTest(problem=problem),tempfile.TemporaryDirectory() as temp:
                root,log=self.fixture(temp)
                first=root/proof.NAMES[0]
                self.receipts(root,log)
                if problem=='corrupt':
                    data=bytearray(first.read_bytes());data[40]^=1;first.write_bytes(data)
                if problem=='missing':first.unlink()
                if problem=='extra':(root/'unexpected.png').write_bytes(png())
                if problem=='tiny':first.write_bytes(png(20,20))
                if problem:self.assertRaises(ValueError,self.checked,root,log)
                else:self.assertEqual(3,len(self.checked(root,log)))


if __name__=='__main__':
    unittest.main()
