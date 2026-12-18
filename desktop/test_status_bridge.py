import asyncio
import io
import socket
from share import CaptureProtocolError, capture_header, verify_capture


async def run():
    reader = asyncio.StreamReader()
    reader.feed_data(b"VG-STATUS 1 AUTHENTICATED\nVG-STATUS 1 DEVICE_ENROLLED\n[640,480]\nframe")
    reader.feed_eof()
    wire = io.StringIO()
    assert await capture_header(reader, wire) == b"[640,480]\n"
    assert wire.getvalue() == "VG-STATUS 1 AUTHENTICATED\nVG-STATUS 1 DEVICE_ENROLLED\n"
    assert await reader.read() == b"frame"
    for header, expected in [(b"VG-ERROR 1 KEYCHAIN_LOCKED\n", "VG-ERROR 1 KEYCHAIN_LOCKED\n"),
                             (b"VG-ERROR 1 PRIVATE_DETAIL\n", "")]:
        reader = asyncio.StreamReader()
        reader.feed_data(header)
        reader.feed_eof()
        wire = io.StringIO()
        try:
            await capture_header(reader, wire)
        except CaptureProtocolError:
            pass
        else:
            raise AssertionError("capture must terminate on failure")
        assert wire.getvalue() == expected


async def check_already_closed_input():
    left, right = socket.socketpair()
    right.setblocking(False)
    reader, writer = await asyncio.open_unix_connection(sock=left)
    phone = asyncio.StreamReader()
    phone.feed_eof()
    try:
        try:
            await verify_capture(phone, writer, reader, b"proof\n", io.StringIO())
        except CaptureProtocolError:
            pass
        else:
            raise AssertionError("closed SSH input must reject verification")
        assert await asyncio.wait_for(asyncio.get_running_loop().sock_recv(right, 40), 2) == b""
    finally:
        right.close()
        writer.close()
        await writer.wait_closed()


asyncio.run(check_already_closed_input())
asyncio.run(run())


async def check_stdio_offer(disconnect_during_verification=False):
    import contextlib
    import json
    import os
    import sys
    import tempfile
    from pathlib import Path

    # Run the real SSH bridge and WebRTC offer path with a synthetic capture process.
    with tempfile.TemporaryDirectory() as directory:
        root = Path(directory)
        (root / "Applications/Vijay Ghost Desktop.app").mkdir(parents=True)
        launcher = root / "open"
        launcher.write_text("""#!/bin/sh
"$BRIDGE_PYTHON" "$BRIDGE_PEER" "$4" >/dev/null 2>&1 </dev/null &
""")
        launcher.chmod(0o700)
        peer = root / "capture.py"
        peer.write_text("""
import os, socket, sys
from pathlib import Path
with socket.socket(socket.AF_UNIX) as sock:
    sock.settimeout(10)
    sock.connect(str(Path(sys.argv[1]).with_name("screen.sock")))
    sock.sendall(b"VG-CHALLENGE test\\n")
    assert sock.makefile("rb").readline() == b"proof\\n"
    if marker := os.environ.get("BRIDGE_DELAY_VERIFY"):
        Path(marker).touch()
        assert sock.recv(1) == b""
        Path(marker + ".closed").touch()
        sys.exit()
    sock.sendall(b"VG-VERIFIED\\nVG-STATUS 1 AUTHENTICATED\\nVG-STATUS 1 DEVICE_ENROLLED\\n[2,2]\\n")
    while sock.recv(256):
        pass
""")
        env = dict(os.environ, HOME=str(root), PATH=str(root) + os.pathsep + os.environ["PATH"],
                   BRIDGE_PYTHON=sys.executable, BRIDGE_PEER=str(peer))
        marker = root / "received"
        if disconnect_during_verification:
            env["BRIDGE_DELAY_VERIFY"] = str(marker)
        proc = await asyncio.create_subprocess_exec(
            sys.executable, str(Path(__file__).with_name("share.py")), "--view", "--password", "--stdio",
            env=env, stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE)
        async def line():
            return await asyncio.wait_for(proc.stdout.readline(), 10)
        try:
            assert await line() == b"VG-WAIT\n"
            assert await line() == b"VG-CHALLENGE test\n"
            proc.stdin.write(b"proof\n")
            await proc.stdin.drain()
            if disconnect_during_verification:
                async def wait_for_file(path):
                    while not path.is_file():
                        await asyncio.sleep(0.01)
                await asyncio.wait_for(wait_for_file(marker), 3)
                proc.stdin.close()
                await asyncio.wait_for(wait_for_file(root / "received.closed"), 2)
                assert await asyncio.wait_for(proc.wait(), 2) != 0
                assert await line() == b""
                return
            assert await line() == b"VG-VERIFIED\n"
            assert await line() == b"VG-STATUS 1 AUTHENTICATED\n"
            assert await line() == b"VG-STATUS 1 DEVICE_ENROLLED\n"
            offer = await line()
            assert offer.startswith(b"VG1 ") and json.loads(offer[4:])["offer"]["type"] == "offer"
            proc.stdin.write(b'{"type":"stop"}\n')
            await proc.stdin.drain()
            assert await asyncio.wait_for(proc.wait(), 10) == 0
        finally:
            if proc.returncode is None:
                with contextlib.suppress(ProcessLookupError):
                    proc.kill()
                await proc.wait()


asyncio.run(check_stdio_offer(disconnect_during_verification=True))
asyncio.run(check_stdio_offer())
print("Disconnect before VG-VERIFIED, SSH status/error forwarding, dimensions and WebRTC offer passed")
