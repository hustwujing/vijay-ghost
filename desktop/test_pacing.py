"""Exercise the real capture-to-encoder path without desktop access."""
import asyncio
import io
from share import CaptureProtocolError, Screen

async def test():
    track = Screen(None, wire=io.StringIO())
    track.configure(1440,900)
    track.latest = bytes(1440*900*4)
    track.ready.set()
    first = await track.recv()
    assert (first.width,first.height,first.format.name)==(1024,640,"yuv420p")
    for i in range(1,11):
        track.ready.set()
        frame = await track.recv()
    assert frame.time >= 0.49
    idle = await track.recv()
    assert idle.time - frame.time >= 0.48
    print("10 frame intervals", frame.time, "idle interval", idle.time-frame.time)
    track.ready.set()
    await asyncio.sleep(.16)
    latest = await track.recv()
    assert latest.time - idle.time >= .15
    print("No stale timestamps after a slow frame")

asyncio.run(test())


async def test_wire_frames():
    # Frame bytes can contain control-looking text, even at the start of a frame.
    reader = asyncio.StreamReader()
    wire = io.StringIO()
    track = Screen(reader, wire=wire)
    task = asyncio.create_task(track.read())
    for header, payload, expected in [
        (b"[4,2]\n", b"VG-ERROR 1 BATTERY_CRITICAL\n".ljust(32, b"\xff"), (4, 2)),
        (b"[2,6]\n", bytes(range(48)), (2, 6))
    ]:
        for byte in header + payload:
            reader.feed_data(bytes([byte]))
            await asyncio.sleep(0)
        frame = await asyncio.wait_for(track.recv(), 2)
        assert (frame.width, frame.height) == expected
        assert wire.getvalue() == ""
    reader.feed_data(b"VG-ERROR 1 BATTERY_CRITICAL\n")
    try:
        await asyncio.wait_for(task, 2)
    except CaptureProtocolError:
        assert wire.getvalue() == "VG-ERROR 1 BATTERY_CRITICAL\n"
    else:
        raise AssertionError("active capture failure was dropped")

    for bad in [b"VG-ERROR 1 PRIVATE_DETAIL\n", b"VG-STATUS 1 POWER_WAKING\n",
                b"[]\n", b"[0,2]\n", b"[-2,2]\n", b"[2,3.5]\n", b"[2,true]\n",
                b"[99999999,2]\n", b"[4096,4096]\n", b"[1442,2]\n", b"[2,1442]\n", b"x" * 258]:
        reader = asyncio.StreamReader()
        reader.feed_data(bad)
        wire = io.StringIO()
        try:
            await asyncio.wait_for(Screen(reader, wire=wire).read(), 2)
        except CaptureProtocolError:
            assert wire.getvalue() == ""
        else:
            raise AssertionError(f"accepted malformed frame {bad!r}")
    print("Fragmented geometry changes and bounded midstream errors passed")


asyncio.run(test_wire_frames())

from share import dimensions
assert dimensions(b"[1440,1440]\n") == (1440,1440)
for level, edge in enumerate((640,1024,1440)):
    track = Screen(None, wire=io.StringIO())
    track.quality.level = level
    track.configure(900,1440)
    assert track.size == (edge*5//8,edge)
    track.configure(320,180)
    assert track.size == (320,180)
