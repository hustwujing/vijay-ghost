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

async def test_quiet_detail():
    reader = asyncio.StreamReader()
    track = Screen(reader, wire=io.StringIO())
    task = asyncio.create_task(track.read())
    header = b"[640,360]\n"
    raw = bytearray(640*360*4)
    try:
        reader.feed_data(header + raw)
        first = await track.recv()
        # A blinking caret or small menu icon must not keep the encoder at full rate.
        for y in range(20):
            raw[y*640*4:y*640*4+16] = bytes([255])*16
        reader.feed_data(header + raw)
        await asyncio.sleep(.04)
        assert not track.ready.is_set(), "tiny idle changes woke the encoder"
        idle = await track.recv()
        assert .46 <= idle.time - first.time < .7
        assert bytes(idle.planes[0])[0] > 200, "idle refresh lost latest pixels"
        raw[0:640*20*4] = bytes([128])*(640*20*4)
        reader.feed_data(header + raw)
        await asyncio.wait_for(track.ready.wait(),.2)
        await track.recv()
        track.interact()
        raw[0:4] = bytes([255])*4
        reader.feed_data(header + raw)
        await asyncio.wait_for(track.ready.wait(),.2)
        print("Idle detail, latest pixels, motion and interactive wake passed")
    finally:
        task.cancel()
        await asyncio.gather(task,return_exceptions=True)

asyncio.run(test_quiet_detail())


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
    reader.feed_data(header + payload)
    await asyncio.sleep(.03)
    assert not track.ready.is_set()
    reader.feed_data(header + payload[:-1] + b"\xff")
    await asyncio.wait_for(track.ready.wait(), 1)
    reader.feed_data(b"VG-ERROR 1 BATTERY_CRITICAL\n")
    try:
        await asyncio.wait_for(task, 2)
    except CaptureProtocolError:
        assert wire.getvalue() == "VG-ERROR 1 BATTERY_CRITICAL\n"
    else:
        raise AssertionError("active capture failure was dropped")

    for bad in [b"VG-ERROR 1 PRIVATE_DETAIL\n", b"VG-STATUS 1 POWER_WAKING\n",
                b"[]\n", b"[0,2]\n", b"[-2,2]\n", b"[2,3.5]\n", b"[2,true]\n",
                b"[99999999,2]\n", b"[4096,4096]\n", b"[1922,2]\n", b"[2,1922]\n",
                b"[1920,1082]\n", b"[1442,1440]\n", b"x" * 258]:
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
assert dimensions(b"[1920,1080]\n") == (1920,1080)
assert dimensions(b"[1080,1920]\n") == (1080,1920)
detail=Screen(None,io.StringIO())
detail.quality.mode="text"
detail.configure(1920,1080)
assert detail.size==(1920,1080)
detail.configure(1280,720)
assert detail.size==(1280,720)
for level, edge in enumerate((640,1024,1440)):
    track = Screen(None, wire=io.StringIO())
    track.quality.level = level
    track.configure(900,1440)
    assert track.size == (edge*5//8,edge)
    track.configure(320,180)
    assert track.size == (320,180)

async def display_test():
    reader = asyncio.StreamReader()
    screen = Screen(reader, io.StringIO())
    sent = []
    screen.display = sent.append
    class Sender:
        _RTCRtpSender__rtp_timestamp = 321
        def _send_keyframe(self): pass
    screen.sender = Sender()
    token = 'AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE'
    pixels = b'[2,2]\n'+bytes(16)
    reader.feed_data(pixels + f'VG-DISPLAY start:{token}\n'.encode())
    task = asyncio.create_task(screen.read())
    await asyncio.sleep(.02)
    await screen.recv()
    assert not sent
    reader.feed_data(pixels)
    await screen.recv()
    assert not sent
    screen.sender._RTCRtpSender__rtp_timestamp = 456
    await screen.recv()
    assert sent == [f'frame:{token}:456']
    task.cancel()

asyncio.run(display_test())


async def display_loopback():
    from share import RTCPeerConnection, RTCConfiguration
    sender, receiver = (RTCPeerConnection(RTCConfiguration(iceServers=[])) for _ in range(2))
    reader = asyncio.StreamReader()
    screen = Screen(reader, io.StringIO())
    screen.sender = sender.addTrack(screen)
    signal = asyncio.Queue()
    screen.display = signal.put_nowait
    task = asyncio.create_task(screen.read())
    try:
        reader.feed_data(b'[64,64]\n' + bytes(64*64*4))
        await sender.setLocalDescription(await sender.createOffer())
        await receiver.setRemoteDescription(sender.localDescription)
        await receiver.setLocalDescription(await receiver.createAnswer())
        await sender.setRemoteDescription(receiver.localDescription)
        incoming = receiver.getReceivers()[0].track
        await incoming.recv()
        token = 'AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE'
        reader.feed_data(f'VG-DISPLAY start:{token}\n[64,64]\n'.encode() + bytes([255])*64*64*4)
        message = await signal.get()
        assert message.startswith(f'frame:{token}:')
        assert 0 <= int(message.split(':')[-1]) < 2**32
        while True:
            frame = await incoming.recv()
            if bytes(frame.planes[0])[0] > 200:
                break
        print("Selected display RTP marker and new pixels passed")
        reader.feed_data(b'[1920,1080]\n' + bytes(1920*1080*4))
        for mode, expected in [('auto',(1024,576)),('text',(1920,1080)),('auto',(1024,576))]:
            if mode != screen.quality.mode:
                screen.quality.mode = mode
                screen.configure(screen.width,screen.height)
                screen.sender._send_keyframe()
                screen.ready.set()
            while True:
                frame = await incoming.recv()
                if (frame.width,frame.height)==expected:
                    break
            print("Decoded",mode,frame.width,frame.height)
    finally:
        task.cancel()
        await sender.close()
        await receiver.close()


asyncio.run(asyncio.wait_for(display_loopback(), 18))

def region_check():
    import av, random
    source=random.Random(17).randbytes(640*360*4)
    scale=av.video.reformatter.VideoReformatter()
    a=Screen.convert(source,0,640,360,(640,360),scale)
    b=Screen.convert(source,0,640,360,(640,360),scale,(300,300,700,700))
    for before,after in zip(a.planes,b.planes):
        y=before.height//2
        x=before.width//2
        assert bytes(before)[y*before.line_size+x:y*before.line_size+x+20]==bytes(after)[y*after.line_size+x:y*after.line_size+x+20]
        assert bytes(before)[:32]!=bytes(after)[:32]
    print("Viewport detail preserved, peripheral high frequencies reduced")
region_check()
