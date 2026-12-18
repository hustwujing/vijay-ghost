import asyncio
import math
import struct
from share import RTCPeerConnection, RTCConfiguration, VideoStreamTrack
from share import Screen, SystemAudio, CaptureProtocolError


async def main():
    audio = SystemAudio()
    pcm = b'\x01\x00' * 960
    audio.feed('1', pcm)
    assert not audio.pending
    audio.request('2')
    audio.feed('1', pcm)
    assert not audio.pending
    reader = asyncio.StreamReader()
    screen = Screen(reader, None)
    screen.audio = audio
    reader.feed_data(b'VG-AUDIO 2 1920\n' + pcm + b'VG-AUDIO 2 8194\n')
    try:
        await screen.read()
        assert False
    except CaptureProtocolError:
        pass
    assert audio.pending == pcm
    frame = await audio.recv()
    assert frame.samples == 960 and bytes(frame.planes[0]) == pcm
    for _ in range(100):
        audio.feed('2', pcm)
    assert len(audio.pending) <= 7680
    audio.updated -= 1
    audio.feed("2", pcm[:10])
    assert len(audio.pending) == 10
    audio.request(None)
    assert not audio.pending
    audio.request('3')
    audio.feed('2', pcm)
    assert not audio.pending


async def loopback():
    peers = [RTCPeerConnection(RTCConfiguration(iceServers=[])) for _ in range(2)]
    sender, receiver = peers
    sound = SystemAudio()
    sender.addTrack(VideoStreamTrack())
    sender.addTrack(sound)
    try:
        await sender.setLocalDescription(await sender.createOffer())
        await receiver.setRemoteDescription(sender.localDescription)
        await receiver.setLocalDescription(await receiver.createAnswer())
        await sender.setRemoteDescription(receiver.localDescription)
        tracks = {r.track.kind: r.track for r in receiver.getReceivers()}
        await asyncio.wait_for(tracks["video"].recv(), 3)
        incoming = asyncio.create_task(tracks["audio"].recv())
        await asyncio.sleep(.1)
        assert not incoming.done()
        sound.request("1")
        tone = struct.pack("<960h", *(int(6000 * math.sin(i / 8)) for i in range(960)))
        for _ in range(15):
            sound.feed("1", tone)
            await asyncio.sleep(.021)
        decoded = await asyncio.wait_for(incoming, 2)
        assert decoded.sample_rate == 48000 and any(bytes(decoded.planes[0])[:1920])
        sound.request(None)
        await asyncio.wait_for(tracks["video"].recv(), 3)
    finally:
        await asyncio.gather(*(pc.close() for pc in peers))


if __name__ == '__main__':
    asyncio.run(main())
    asyncio.run(loopback())
