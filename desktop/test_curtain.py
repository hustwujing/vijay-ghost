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
    windows, displays = [], []
    focus = []
    tools=[]
    track.tools=tools.append
    track.focus = focus.append
    track.window_result = windows.append
    track.display = displays.append
    track.curtain = received.append
    payload = b"VG-FOCUS 12 text\nVG-WINDOW maximized\nVG-DISPLAY single\nVG-CURTAIN on status\n[2,2]\n" + bytes(16) + b"VG-CURTAIN off local\n"
    for byte in payload:
        reader.feed_data(bytes([byte]))
    reader.feed_data(b"VG-WINDOW fullscreen\nVG-WINDOW slideshow:12\nVG-WINDOW normal:13\nVG-WINDOW restored\n")
    payload=b'{"kind":"health","protocol":1}'
    reader.feed_data(f"VG-TOOLS {len(payload)}\n".encode()+payload)
    reader.feed_eof()
    try:
        await track.read()
    except asyncio.IncompleteReadError:
        pass
    assert received == ["on:status", "off:local"]
    assert windows == ["maximized","fullscreen","slideshow:12","normal:13","restored"] and displays == ["single"]
    assert tools==[payload.decode()]
    assert focus == ["12:text"]
    assert track.latest == bytes(16)
    assert not track.wire.getvalue()


if __name__ == "__main__":
    asyncio.run(check())
    print("Curtain command and frame isolation passed")
