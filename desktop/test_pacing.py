"""Exercise the real capture-to-encoder path without desktop access."""
import asyncio
from share import Screen

async def test():
    track = Screen(None,1440,900)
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
