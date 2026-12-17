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
