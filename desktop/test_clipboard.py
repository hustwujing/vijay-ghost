from share import clip_chunks
data = '1:4:' + 'x'*87384
parts = list(clip_chunks(data))
assert all(len(p)<4096 and p.startswith('clip:') for p in parts)
assert ''.join(p.split(':',2)[2] for p in parts)==data
assert not list(clip_chunks('1:1:\nsecret'))

import asyncio
import io
from share import Screen


async def mixed_records():
    stream = asyncio.StreamReader()
    wire = io.StringIO()
    screen = Screen(stream, wire=wire)
    received = []
    screen.clipboard = received.append
    marker = b'1:7:YQ=='
    pixels = b'VG-CLIP 8\nxxxxx!'
    assert len(pixels) == 16
    stream.feed_data(b'VG-CLIP 8\n' + marker + b'[2,2]\n' + pixels)
    stream.feed_eof()
    try:
        await screen.read()
    except asyncio.IncompleteReadError:
        pass
    assert screen.latest == pixels and received == [marker.decode()]
    assert wire.getvalue() == ''


asyncio.run(mixed_records())
assert list(clip_chunks('0:0:-')) == ['clip:1:0:0:-']
