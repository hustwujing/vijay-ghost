"""Check menu telemetry against a real loopback WebRTC session without sharing the Mac."""
import asyncio
import json
from share import RTCPeerConnection, RTCConfiguration, VideoStreamTrack, send_stats


class Sink:
    def __init__(self):
        self.samples = []

    def write(self, data):
        sample = json.loads(data)
        assert sample["kind"] == "stats"
        self.samples.append(sample)

    async def drain(self):
        pass


async def run():
    sender, receiver = (RTCPeerConnection(RTCConfiguration(iceServers=[])) for _ in range(2))
    sink = Sink()
    sender.addTrack(VideoStreamTrack())
    task = asyncio.create_task(send_stats(sender, sink))
    try:
        await sender.setLocalDescription(await sender.createOffer())
        await receiver.setRemoteDescription(sender.localDescription)
        await receiver.setLocalDescription(await receiver.createAnswer())
        await sender.setRemoteDescription(receiver.localDescription)
        for _ in range(10):
            await asyncio.sleep(1)
            if task.done():
                task.result()
            if any(s["x"] > 0 and s["y"] >= 0 for s in sink.samples):
                print("WebRTC rate and RTT sample", sink.samples[-1])
                return
        raise AssertionError(sink.samples)
    finally:
        task.cancel()
        await sender.close()
        await receiver.close()


asyncio.run(run())

from share import Quality

def test_quality():
    q = Quality()
    assert q.limits == (1024, 20, 850000)
    for i in range(12):
        q.observe(i, i, .03, 0, active=False)
    assert q.level == 1
    for i in range(12, 24):
        q.observe(i, i, .03 if i%2 else .4, 0, True)
    q.observe(24, 24, .4, 0, True)
    q.observe(25, 24, .4, 0, True)
    q.observe(30, 30, .4, 0, True)
    assert q.level == 1
    q.observe(31, 31, .03, .1, True)
    assert q.limits == (640, 10, 400000)
    for i in range(32, 36):
        q.observe(i, i, .03, 0, True)
    q.observe(36, 36, None, 0, True)
    q.observe(37, 37, .03, 0, True)
    assert q.level == 0
    for i in range(38, 47):
        q.observe(i, i, .03, 0, True)
    assert q.limits == (1440, 30, 1500000)
    q.mode = "text"
    assert q.limits == (1920, 16, 3200000)
    q.mode = "save"
    assert q.limits == (800, 8, 350000)
    assert Quality().level == 1

test_quality()

def test_adaptive_motion():
    q=Quality()
    for _ in range(3): q.motion_sample(1)
    assert q.limits[:2]==(1920,12)
    q.motion_sample(22)
    assert q.limits[:2]==(1024,20)
    q.mode="save"
    for _ in range(5): q.motion_sample(0)
    assert q.limits[:2]==(800,8)
    q.mode="auto"
    q.level=0
    assert q.limits[:2]==(640,10)
test_adaptive_motion()
