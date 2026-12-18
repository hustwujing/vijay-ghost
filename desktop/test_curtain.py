"""Only synthetic reports and a local page; no display, password or keychain access."""
import asyncio
import io
from share import Screen, curtain_command


async def check():
    assert curtain_command("curtain:on", True) == b'{"kind":"curtain","value":"on"}\n'
    for invalid in ("curtain:other", "curtain:on\n", "curtain:off:extra", "curtain:ON"):
        assert curtain_command(invalid, True) is None
    assert curtain_command("curtain:on", False) is None
    reader = asyncio.StreamReader()
    track = Screen(reader, io.StringIO())
    received = []
    track.curtain = received.append
    payload = b"VG-CURTAIN on status\n[2,2]\n" + bytes(16) + b"VG-CURTAIN off local\n"
    for byte in payload:
        reader.feed_data(bytes([byte]))
    reader.feed_eof()
    try:
        await track.read()
    except asyncio.IncompleteReadError:
        pass
    assert received == ["on:status", "off:local"]
    assert track.latest == bytes(16)
    assert not track.wire.getvalue()


if __name__ == "__main__":
    asyncio.run(check())
    print("Curtain command and frame isolation passed")
