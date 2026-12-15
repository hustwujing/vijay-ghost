#!/usr/bin/env python3
"""Verify the APK's actual native embedded bootstrap, including incremental builds."""
import hashlib
import io
import json
import pathlib
import struct
import sys
import zipfile

apk_path=pathlib.Path(sys.argv[1])
expected=pathlib.Path(sys.argv[2] if len(sys.argv)>2 else 'app/src/main/cpp/bootstrap-aarch64.sha256').read_text().strip()
with zipfile.ZipFile(apk_path) as apk:
    elf=apk.read('lib/arm64-v8a/libtermux-bootstrap.so')
assert elf[:6]==b'\x7fELF\x02\x01','Expected little-endian ELF64'
section_offset=struct.unpack_from('<Q',elf,40)[0]
section_size,section_count=struct.unpack_from('<HH',elf,58)
sections=[struct.unpack_from('<IIQQQQIIQQ',elf,section_offset+i*section_size) for i in range(section_count)]
symbols={}
for section in sections:
    if section[1]!=11:continue
    strings_section=sections[section[6]]
    strings=elf[strings_section[4]:strings_section[4]+strings_section[5]]
    for offset in range(section[4],section[4]+section[5],section[9]):
        name,_,_,index,value,_=struct.unpack_from('<IBBHQQ',elf,offset)
        symbol=strings[name:strings.index(b'\0',name)]
        if symbol in (b'blob',b'blob_size'):
            target=sections[index]
            symbols[symbol]=target[4]+value-target[3]
size=struct.unpack_from('<I',elf,symbols[b'blob_size'])[0]
payload=elf[symbols[b'blob']:symbols[b'blob']+size]
actual=hashlib.sha256(payload).hexdigest()
assert actual==expected, f'APK embeds stale/wrong bootstrap: {actual}, expected {expected}'
with zipfile.ZipFile(io.BytesIO(payload)) as bootstrap:
    assert json.loads(bootstrap.read('etc/vijay-ghost-runtime.json'))['package']=='com.vghost'
    assert bootstrap.read('bin/login').startswith(b'#!/data/data/com.vghost/')
print('APK embedded runtime verified:', actual)
