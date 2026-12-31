"""Validate exactly the synthetic Bitmap screenshots and their instrumentation receipts."""
import hashlib
import re
import struct
import sys
import zlib
from pathlib import Path

NAMES = ('display-narrow-zh-light.png','display-narrow-en-dark.png','display-wide-en-dark.png')
LOG_TAG = re.compile(r'^I/DisplayProof\(\s*\d+\):\s*')
RECEIPT = re.compile(r'([a-z-]+\.png) (\d+)x(\d+) (\d+) bytes sha256=([0-9a-f]{64})')


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def paeth(left, above, upper_left):
    p=left+above-upper_left
    a,b,c=abs(p-left),abs(p-above),abs(p-upper_left)
    return left if a<=b and a<=c else above if b<=c else upper_left


def pixel_identity(compressed, width, height, channels):
    # Android's ARGB_8888 Bitmap PNG encoder writes non-interlaced RGB or RGBA.
    # Bound inflation by the exact IHDR shape (at most 4096²*4 + 4096 bytes).
    stride=width*channels
    expected=(stride+1)*height
    decoder=zlib.decompressobj()
    try:
        pixels=decoder.decompress(compressed, expected+1)
    except zlib.error as exc:
        raise ValueError('invalid PNG zlib stream') from exc
    require(len(pixels)==expected and decoder.eof and not decoder.unconsumed_tail
            and not decoder.unused_data,'invalid PNG scanline size or incomplete/extra zlib data')
    digest=hashlib.sha256(struct.pack('>II',width,height))
    previous=bytearray(stride)
    for offset in range(0,expected,stride+1):
        mode=pixels[offset]
        require(mode<=4,'invalid PNG scanline filter')
        row=bytearray(pixels[offset+1:offset+stride+1])
        if mode:
            for i in range(stride):
                left=row[i-channels] if i>=channels else 0
                above=previous[i]
                upper_left=previous[i-channels] if i>=channels else 0
                predictor=(left if mode==1 else above if mode==2 else
                           (left+above)//2 if mode==3 else paeth(left,above,upper_left))
                row[i]=(row[i]+predictor)&255
        # Hash decoded RGBA, not compressed bytes/metadata; opaque RGB and
        # equivalent RGBA images have the same identity even with different filters.
        if channels==3:
            rgba=bytearray(b'\xff'*(width*4))
            rgba[0::4]=row[0::3];rgba[1::4]=row[1::3];rgba[2::4]=row[2::3]
            digest.update(rgba)
        else:
            digest.update(row)
        previous=row
    return digest.hexdigest()


def png_identity(path):
    require(path.is_file() and not path.is_symlink() and 1000<path.stat().st_size<=10*1024*1024,
            f'invalid or missing synthetic screenshot {path.name}')
    raw=path.read_bytes()
    require(raw.startswith(b'\x89PNG\r\n\x1a\n'),'PNG signature missing')
    offset=8
    size=None
    channels=None
    compressed=bytearray()
    seen_data=False
    finished_data=False
    seen_palette=False
    while offset<len(raw):
        require(offset+12<=len(raw),'truncated PNG chunk')
        length=struct.unpack_from('>I',raw,offset)[0]
        require(offset+12+length<=len(raw),'truncated PNG data')
        kind=raw[offset+4:offset+8]
        data=raw[offset+8:offset+8+length]
        crc=struct.unpack_from('>I',raw,offset+8+length)[0]
        require(re.fullmatch(rb'[A-Za-z][A-Za-z][A-Z][A-Za-z]',kind),'invalid PNG chunk type')
        require(zlib.crc32(kind+data)&0xffffffff==crc,'PNG chunk CRC mismatch')
        if offset==8:
            require(kind==b'IHDR' and length==13,'invalid PNG header')
            width,height,depth,color,compression,filter_method,interlace=struct.unpack('>IIBBBBB',data)
            require(100<width<=4096 and 50<height<=4096,'unexpected synthetic screenshot dimensions')
            require(depth==8 and color in (2,6) and compression==filter_method==interlace==0,
                    'expected an 8-bit non-interlaced RGB/RGBA Bitmap PNG')
            size=(width,height)
            channels=3 if color==2 else 4
        elif kind==b'IHDR':
            raise ValueError('duplicate PNG header')
        elif kind==b'IDAT':
            require(not finished_data,'non-contiguous PNG IDAT chunks')
            seen_data=True
            compressed.extend(data)
        elif kind==b'PLTE':
            require(not seen_palette and not seen_data and 0<length<=768 and length%3==0,
                    'invalid PNG palette')
            seen_palette=True
        elif kind!=b'IEND':
            require(kind[0]>=ord('a'),'unsupported critical PNG chunk')
            # Bitmap uses RGBA rather than a transparent color-key, and emits
            # still screenshots rather than animated PNGs.
            require(kind not in (b'tRNS',b'acTL',b'fcTL',b'fdAT'),'not a static RGB/RGBA Bitmap screenshot')
        if seen_data and kind!=b'IDAT':
            finished_data=True
        offset+=12+length
        if kind==b'IEND':
            require(length==0 and offset==len(raw) and seen_data and size is not None,'invalid PNG end or missing image data')
            pixel_digest=pixel_identity(compressed,*size,channels)
            return (*size,len(raw),hashlib.sha256(raw).hexdigest(),pixel_digest)
    raise ValueError('missing PNG end')


def read_receipts(log):
    result={}
    with log.open(encoding='utf-8',errors='replace') as lines:
        for line in lines:
            prefix=LOG_TAG.match(line)
            if prefix is None:
                continue
            match=RECEIPT.fullmatch(line[prefix.end():].rstrip('\r\n'))
            require(match is not None,'malformed DisplayProof receipt')
            name,width,height,size,digest=match.groups()
            require(name in NAMES and name not in result,'unexpected or duplicate DisplayProof receipt')
            result[name]=(int(width),int(height),int(size),digest)
    require(set(result)==set(NAMES),'missing DisplayProof receipt')
    return result


def verify(directory, log):
    require(directory.is_dir() and not directory.is_symlink() and {p.name for p in directory.iterdir()}==set(NAMES),
            'synthetic display proof must contain exactly the three expected screenshots')
    receipts=read_receipts(log)
    result={}
    pixel_digests=set()
    for name in NAMES:
        width,height,size,digest,pixels=png_identity(directory/name)
        actual=(width,height,size,digest)
        require(actual==receipts[name],f'synthetic screenshot differs from capture receipt: {name}')
        require(pixels not in pixel_digests,'duplicate decoded synthetic screenshot')
        pixel_digests.add(pixels)
        result[name]=actual
    for name,(width,height,size,digest) in result.items():
        print(f'DISPLAY PROOF {name} {width}x{height} {size} bytes sha256={digest}')
    return result


if __name__=='__main__':
    verify(Path(sys.argv[1]),Path(sys.argv[2]))
