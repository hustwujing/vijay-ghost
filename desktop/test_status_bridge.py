import asyncio
import io
import socket
from share import CaptureProtocolError, capture_header, verify_capture


async def run():
    reader = asyncio.StreamReader()
    reader.feed_data(b"VG-STATUS 1 AUTHENTICATED\nVG-STATUS 1 DEVICE_ENROLLED\nVG-FRAMES 1\nframe")
    reader.feed_eof()
    wire = io.StringIO()
    assert await capture_header(reader, wire) == b"VG-FRAMES 1\n"
    assert wire.getvalue() == "VG-STATUS 1 AUTHENTICATED\nVG-STATUS 1 DEVICE_ENROLLED\n"
    assert await reader.read() == b"frame"
    for header, expected in [(b"VG-ERROR 1 KEYCHAIN_LOCKED\n", "VG-ERROR 1 KEYCHAIN_LOCKED\n"),
                             (b"VG-ERROR 1 ACCESSIBILITY_PERMISSION_REVOKED\n",
                              "VG-ERROR 1 ACCESSIBILITY_PERMISSION_REVOKED\n"),
                             (b"VG-ERROR 1 PRIVATE_DETAIL\n", "VG-UPDATE-REQUIRED\n"),
                             (b"VG-STATUS 2 AUTHENTICATED\n", "VG-UPDATE-REQUIRED\n"),
                             (b"VG-UPDATE-REQUIRED\n", "VG-UPDATE-REQUIRED\n"),
                             (b"VG-STATUS 1 FUTURE_STAGE\n", "VG-UPDATE-REQUIRED\n"),
                             (b"VG-ERROR 2 FUTURE_FAILURE\n", "VG-UPDATE-REQUIRED\n")]:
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

    reader = asyncio.StreamReader()
    reader.feed_data(b"VG-ERROR 2 bad\nVG-STATUS 1 UNKNOWN extra\nVG-ERROR 1 _INVALID\nVG-UPDATE-REQUIRED extra\n"
                     + b"VG-STATUS 1 " + b"A" * 245 + b"\nVG-FRAMES 1\n")
    reader.feed_eof()
    wire = io.StringIO()
    assert await capture_header(reader, wire) == b"VG-FRAMES 1\n"
    assert wire.getvalue() == ""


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


async def check_stdio_offer(disconnect_during_verification=False, stall_before_dimensions=False, terminal=None,
                            live_failure=False, after_verification=None):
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
    assert "VG_SESSION_ID" not in os.environ
    assert Path(sys.argv[1]).with_name("diagnostic-id").read_bytes() == b"0123456789abcdef"*2
    sock.settimeout(10)
    sock.connect(str(Path(sys.argv[1]).with_name("screen.sock")))
    sock.sendall(b"VG-CHALLENGE test\\n")
    assert sock.makefile("rb").readline() == b"proof\\n"
    if terminal := os.environ.get("BRIDGE_TERMINAL"):
        sock.sendall(terminal.encode("ascii") + b"\\n")
        sys.exit()
    if marker := os.environ.get("BRIDGE_DELAY_VERIFY"):
        Path(marker).touch()
        assert sock.recv(1) == b""
        Path(marker + ".closed").touch()
        sys.exit()
    if outcome := os.environ.get("BRIDGE_AFTER_VERIFICATION"):
        sock.sendall(b"VG-VERIFIED\\n")
        if outcome == "instant":
            sock.sendall(b"VG-FRAMES 1\\nVG-ERROR 1 BATTERY_CRITICAL\\n")
        elif outcome == "denied":
            sock.sendall(b"VG-ERROR 1 SCREEN_PERMISSION_REVOKED\\n")
        sys.exit()
    if os.environ.get("BRIDGE_STALL_DIMENSIONS"):
        sock.sendall(b"VG-VERIFIED\\n")
        assert sock.recv(1) == b""
        sys.exit()
    sock.sendall(b"VG-VERIFIED\\nVG-STATUS 1 AUTHENTICATED\\nVG-STATUS 1 DEVICE_ENROLLED\\n"
                 b"VG-STATUS 1 POWER_WAKING\\nVG-STATUS 1 CAPTURE_STARTING\\nVG-FRAMES 1\\n"
                 b"[2,2]\\n" + bytes(16))
    if os.environ.get("BRIDGE_LIVE_FAILURE"):
        # Input must be ready when the channel opens, before periodic statistics.
        assert sock.makefile("rb").readline() == b'{"kind":"ready"}\\n'
        sock.sendall(b"[4,2]\\n" + bytes(32) + b"VG-ERROR 1 BATTERY_CRITICAL\\n")
        sys.exit()
    while sock.recv(256):
        pass
""")
        env = dict(os.environ, HOME=str(root), PATH=str(root) + os.pathsep + os.environ["PATH"],
                   VG_SESSION_ID="0123456789abcdef"*2, BRIDGE_PYTHON=sys.executable, BRIDGE_PEER=str(peer))
        marker = root / "received"
        if after_verification:
            env["BRIDGE_AFTER_VERIFICATION"] = after_verification
        if live_failure:
            env["BRIDGE_LIVE_FAILURE"] = "1"
        if disconnect_during_verification:
            env["BRIDGE_DELAY_VERIFY"] = str(marker)
        if terminal:
            env["BRIDGE_TERMINAL"] = terminal
        entry = [str(Path(__file__).with_name("share.py").resolve())]
        if stall_before_dimensions:
            env["BRIDGE_STALL_DIMENSIONS"] = "1"
            entry = ["-c", "import share; share.DIMENSIONS_TIMEOUT = 0.05; share.cli()"]
        proc = await asyncio.create_subprocess_exec(
            sys.executable, *entry, "--view", "--password", "--stdio", cwd=Path(__file__).resolve().parent,
            env=env, stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE)
        async def line():
            return await asyncio.wait_for(proc.stdout.readline(), 10)
        try:
            assert await line() == b"VG-WAIT\n"
            assert await line() == b"VG-CHALLENGE test\n"
            proc.stdin.write(b"proof\n")
            await proc.stdin.drain()
            if terminal:
                assert await asyncio.wait_for(proc.wait(), 3) != 0
                diagnostics = await proc.stderr.read()
                assert b"Traceback" not in diagnostics
                if terminal == "ERROR expired":
                    assert diagnostics.splitlines()[-1] == b"ERROR expired"
                else:
                    assert await line() == b"VG-UPDATE-REQUIRED\n"
                    assert b"PRIVATE_" not in diagnostics
                assert await line() == b""
                return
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
            if after_verification:
                expected = {"eof": b"VG-UPDATE-REQUIRED\n", "instant": b"VG-ERROR 1 BATTERY_CRITICAL\n",
                            "denied": b"VG-ERROR 1 SCREEN_PERMISSION_REVOKED\n"}
                assert await asyncio.wait_for(proc.wait(), 5) != 0
                assert await proc.stdout.read() == expected[after_verification], after_verification
                assert b"Traceback" not in await proc.stderr.read()
                return
            if stall_before_dimensions:
                assert await asyncio.wait_for(proc.wait(), 3) != 0
                diagnostics = await proc.stderr.read()
                assert diagnostics.splitlines()[-1] == b"ERROR expired", diagnostics
                assert b"Traceback" not in diagnostics
                return
            assert await line() == b"VG-STATUS 1 AUTHENTICATED\n"
            assert await line() == b"VG-STATUS 1 DEVICE_ENROLLED\n"
            assert await line() == b"VG-STATUS 1 POWER_WAKING\n"
            assert await line() == b"VG-STATUS 1 CAPTURE_STARTING\n"
            offer = await line()
            assert offer.startswith(b"VG1 ") and json.loads(offer[4:])["offer"]["type"] == "offer"
            if live_failure:
                # The synthetic Mac waits for the data channel before failing.
                from share import RTCPeerConnection, RTCConfiguration, RTCSessionDescription
                pc = RTCPeerConnection(RTCConfiguration(iceServers=[]))
                try:
                    await pc.setRemoteDescription(RTCSessionDescription(**json.loads(offer[4:])["offer"]))
                    await pc.setLocalDescription(await pc.createAnswer())
                    proc.stdin.write((json.dumps(vars(pc.localDescription)) + "\n").encode())
                    await proc.stdin.drain()
                    assert await line() == b"VG-ERROR 1 BATTERY_CRITICAL\n"
                    assert await asyncio.wait_for(proc.wait(), 5) != 0
                    assert b"Traceback" not in await proc.stderr.read()
                    return
                finally:
                    await pc.close()
            proc.stdin.write(b'{"type":"stop"}\n')
            await proc.stdin.drain()
            assert await asyncio.wait_for(proc.wait(), 10) == 0
            diagnostics = await proc.stderr.read()
            assert not any(token in diagnostics for token in [b"0123456789abcdef", b"proof", b"sdp", b"candidate:"])
        finally:
            if proc.returncode is None:
                with contextlib.suppress(ProcessLookupError):
                    proc.kill()
                await proc.wait()


for outcome in ("denied", "eof", "instant"):
    asyncio.run(check_stdio_offer(after_verification=outcome))
for terminal in ("[2,2]\nPRIVATE_PIXELS", "VG-FRAMES 2", "VG-STATUS 2 PRIVATE_STAGE", "VG-ERROR 1 PRIVATE_FAILURE", "ERROR expired"):
    asyncio.run(check_stdio_offer(terminal=terminal))
asyncio.run(check_stdio_offer(stall_before_dimensions=True))
asyncio.run(check_stdio_offer(disconnect_during_verification=True))
asyncio.run(check_stdio_offer())
asyncio.run(check_stdio_offer(live_failure=True))
print("Verified capture timeout, disconnect before VG-VERIFIED, SSH status/error forwarding, dimensions and WebRTC offer passed")
