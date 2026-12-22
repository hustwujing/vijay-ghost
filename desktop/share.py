"""Run with uv run share.py --demo -- myphone"""
# /// script
# requires-python = ">=3.11"
# dependencies = [
#   "aiortc==1.17.2",
#   "av==15.1.0; sys_platform == 'darwin' and platform_release < '23'",
#   "av==19.1.0; sys_platform != 'darwin' or platform_release >= '23'",
# ]
# ///
import argparse
import contextlib
import ctypes
import json
import os
import re
import select
import shlex
import signal as signals
import socket
import subprocess
import sys
import tempfile
import time
from fractions import Fraction
from pathlib import Path

# Reject any probe input before loading the worker, including when native imports fail.
PROBING = __name__ == "__main__" and "--probe" in sys.argv
if PROBING:
    if sys.argv[1:] not in (["--stdio", "--probe", "--control"], ["--stdio", "--probe", "--view"]):
        raise SystemExit(2)
    # Allow the supervising launcher to cleanly interrupt a blocked socket accept.
    def stop_probe(*_):
        raise SystemExit(1)

    signals.signal(signals.SIGTERM, stop_probe)
    PROBE_DEADLINE = time.monotonic() + 5
    if not select.select([sys.stdin], [], [], 5)[0] or os.read(sys.stdin.fileno(), 1):
        raise SystemExit(2)

PROBE_FRAMES = {b"VG-PROBE 1 " + state + b"\n" for state in
                b"READY LOCKED LOGIN_WINDOW CLIENT_UNAVAILABLE RUNTIME_UNAVAILABLE PERMISSION_UNAVAILABLE".split()}
CLIENT_UNAVAILABLE = b"VG-PROBE 1 CLIENT_UNAVAILABLE\n"


def peer_uid(peer):
    # Python's macOS socket API does not expose getpeereid directly.
    uid, gid = ctypes.c_uint(), ctypes.c_uint()
    if ctypes.CDLL(None).getpeereid(peer.fileno(), ctypes.byref(uid), ctypes.byref(gid)) != 0:
        raise OSError("Unverified probe peer")
    return uid.value


def probe(control, app, opener="/usr/bin/open", timeout=5):
    """Launch Services routes to the running app or a read-only cold delegate."""
    deadline = time.monotonic() + timeout

    def remaining():
        left = deadline - time.monotonic()
        if left <= 0:
            raise TimeoutError
        return left

    if not app.is_dir():
        return CLIENT_UNAVAILABLE, 0
    try:
        with tempfile.TemporaryDirectory(dir="/tmp") as directory, socket.socket(socket.AF_UNIX) as server:
            path = str(Path(directory) / "probe.sock")
            server.bind(path)
            os.chmod(path, 0o600)
            server.listen(1)
            marker = Path(directory) / ("probe-control.vgsession" if control else "probe-view.vgsession")
            marker.touch(mode=0o600, exist_ok=False)
            process = subprocess.run([opener, "-g", "-a", app, marker, "--args", "--desktop-probe", marker],
                                     stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                                     timeout=remaining())
            if process.returncode:
                return CLIENT_UNAVAILABLE, 0
            server.settimeout(remaining())
            with server.accept()[0] as peer:
                if peer_uid(peer) != os.getuid():
                    return CLIENT_UNAVAILABLE, 0
                peer.shutdown(socket.SHUT_WR)
                frame = bytearray()
                while len(frame) <= 128:
                    peer.settimeout(remaining())
                    chunk = peer.recv(129 - len(frame))
                    if not chunk:
                        break
                    frame.extend(chunk)
                if bytes(frame) in PROBE_FRAMES:
                    return bytes(frame), 0
                # EX_DATAERR lets Android require an update without forwarding unknown app text.
                return CLIENT_UNAVAILABLE, 65
    except (OSError, subprocess.TimeoutExpired):
        return CLIENT_UNAVAILABLE, 0


def probe_cli(deadline):
    try:
        console = os.stat("/dev/console").st_uid
    except OSError:
        console = None
    if console is not None and console != os.getuid():
        frame, status = b"VG-PROBE 1 LOGIN_WINDOW\n", 0
    else:
        app = Path.home() / "Applications/Vijay Ghost Desktop.app"
        frame, status = probe("--control" in sys.argv, app, timeout=deadline - time.monotonic())
    sys.stdout.buffer.write(frame)
    raise SystemExit(status)


# The installed launcher verifies the complete frozen worker digest.
# Avoid loading codecs during the supervisor's bounded probe window.
if PROBING and getattr(sys, "frozen", False):
    probe_cli(PROBE_DEADLINE)

import asyncio

try:
    import av
    from aiortc import AudioStreamTrack, RTCConfiguration, RTCPeerConnection, RTCSessionDescription, VideoStreamTrack
    from aiortc.contrib.media import MediaPlayer
    from aiortc.codecs import vpx
except Exception:
    if PROBING:
        print("VG-PROBE 1 RUNTIME_UNAVAILABLE")
        raise SystemExit(0)
    raise

ROOT = Path(__file__).resolve().parent
PIPE = asyncio.subprocess.PIPE
DIMENSIONS_TIMEOUT = 115


class Quality:
    profiles = ((640, 10, 400_000), (1024, 20, 850_000), (1440, 30, 1_500_000))

    def __init__(self):
        self.level = 1
        self.mode = "auto"
        self.good = self.bad = 0
        self.last = self.report = None
        self.quiet = 0

    def motion_sample(self, changes):
        # Three quiet seconds before a sharp refresh. Resume motion immediately.
        self.quiet = min(3,self.quiet+1) if changes <= 2 else 0

    @property
    def limits(self):
        if self.mode == "save":
            return (800, 8, 350_000)
        if self.mode == "text" or (self.mode == "auto" and self.quiet == 3 and self.level>0):
            return ((1440, 8, 850_000), (1920, 12, 2_200_000), (1920, 16, 3_200_000))[self.level]
        return self.profiles[self.level]

    def observe(self, now, report, rtt, loss, active):
        # aiortc keeps the last receiver report between RTCP packets.
        if report is None or not active or (self.last is not None and now - self.last > 2.5):
            self.good = self.bad = 0
        if report is None or (self.report is not None and report <= self.report):
            return
        self.last, self.report = now, report
        if not active or rtt is None or loss is None or not (0 <= rtt and 0 <= loss <= 1):
            self.good = self.bad = 0
            return
        self.bad = self.bad + 1 if rtt >= .25 or loss >= .05 else 0
        self.good = self.good + 1 if rtt <= .12 and loss <= .01 else 0
        if self.bad >= 2 or self.good >= 5:
            self.level = max(0, min(2, self.level + (1 if self.good else -1)))
            self.good = self.bad = 0


TOKEN = r"[A-F0-9]{8}(?:-[A-F0-9]{4}){3}-[A-F0-9]{12}"


class SystemAudio(AudioStreamTrack):
    """20 ms mono PCM. Sleep while idle and never catch up with a stale burst."""
    def __init__(self):
        super().__init__()
        self.pending = bytearray()
        self.available = asyncio.Event()
        self.token = None
        self.pts = 0
        self.last = self.updated = 0

    def request(self, token):
        self.pending.clear()
        self.available.clear()
        self.token = token

    def feed(self, token, data):
        if token != self.token:
            return
        now = time.monotonic()
        if now - self.updated > .15:
            self.pending.clear()
        self.updated = now
        self.pending.extend(data)
        del self.pending[:-7680]
        if len(self.pending) >= 1920:
            self.available.set()

    async def recv(self):
        while True:
            await self.available.wait()
            await asyncio.sleep(max(0, self.last + .02 - time.monotonic()))
            if time.monotonic() - self.updated > .15:
                self.pending.clear()
            if len(self.pending) < 1920:
                self.available.clear()
                continue
            frame = av.AudioFrame(format="s16", layout="mono", samples=960)
            frame.planes[0].update(bytes(self.pending[:1920]))
            del self.pending[:1920]
            frame.sample_rate = 48000
            frame.pts, frame.time_base = self.pts, Fraction(1, 48000)
            self.pts += 960
            self.last = time.monotonic()
            return frame


class Screen(VideoStreamTrack):
    def __init__(self, reader, wire):
        super().__init__()
        self.reader, self.wire = reader, wire
        self.quality = Quality()
        self.region = None
        self.updates = 0
        self.width = self.height = self.size = None
        self.ready = asyncio.Event()
        self.latest = None
        self.next_display = self.fresh_display = self.before_switch = None
        self.seen_token = None
        self.started = self.last_sent = None
        self.active_until = 0.0
        self.sent_sample = None

    def interact(self):
        # Cursor movement and typing can change only a few pixels.
        self.active_until = time.monotonic() + .75

    @staticmethod
    def sample(raw):
        # An odd, frame-dependent stride avoids repeatedly sampling the same columns.
        stride = max(1, len(raw) // (4 * 4096)) | 1
        return tuple(raw[c::4*stride] for c in range(3))

    def motion(self, raw):
        if self.sent_sample is None or time.monotonic() < self.active_until:
            return True
        if len(raw) < 256 * 144 * 4:
            return True
        # Compare against the last transmitted frame so gradual motion accumulates.
        # Small changes still appear on the next idle refresh.
        for before, after in zip(self.sent_sample, self.sample(raw)):
            if before == after:
                continue
            threshold = max(2, len(after) // 400)
            for a, b in zip(before, after):
                if abs(a - b) >= 6:
                    threshold -= 1
                    if threshold == 0:
                        return True
        return False

    def configure(self, width, height):
        self.width, self.height = width, height
        scale = min(1, self.quality.limits[0] / max(width, height))
        self.size = (max(2, round(width * scale / 2) * 2), max(2, round(height * scale / 2) * 2))
        self.scaler = av.video.reformatter.VideoReformatter()

    async def read(self):
        while True:
            header = await frame_header(self.reader)
            focus = re.fullmatch(rb"VG-FOCUS ([1-9][0-9]{0,8}) (text|secure|none)\n", header)
            if focus:
                if getattr(self, "focus", None):
                    self.focus(focus[1].decode("ascii")+":"+focus[2].decode("ascii"))
                continue
            tools = re.fullmatch(rb"VG-TOOLS ([1-9][0-9]{0,4})\n",header)
            if tools:
                length = int(tools[1])
                if length > 32768: raise CaptureProtocolError("Invalid tools size")
                payload = await asyncio.wait_for(self.reader.readexactly(length),3)
                if getattr(self,"tools",None): self.tools(payload.decode("utf-8"))
                continue
            window = re.fullmatch(rb"VG-WINDOW ((?:normal|fullscreen|maximized|slideshow|unavailable)(?::[0-9]{1,9})?|armed|fullscreenUnsupported|busy|restored|closed|minimized|unsupported|cancelled)\n", header)
            if window:
                if getattr(self, "window_result", None):
                    self.window_result(window[1].decode("ascii"))
                continue
            curtain = re.fullmatch(
                rb"VG-CURTAIN (off|on|pending|unknown) (status|phone|local|display|lost|denied|failed|unauthorized)\n",
                header)
            if curtain:
                if getattr(self, "curtain", None):
                    self.curtain(":".join(field.decode("ascii") for field in curtain.groups()))
                continue
            sound = re.fullmatch(rb"VG-AUDIO ([1-9][0-9]{0,8}) ([0-9]{1,4})\n", header)
            if sound:
                token, length = sound[1].decode(), int(sound[2])
                if length > 8192 or length % 2 or not getattr(self, "audio", None):
                    raise CaptureProtocolError("Invalid audio record")
                if length:
                    self.audio.feed(token, await asyncio.wait_for(self.reader.readexactly(length), 1))
                elif token == self.audio.token:
                    self.audio.request(None)
                    self.sound_ended(token)
                continue
            display = re.fullmatch(
                rf"VG-DISPLAY (single|none|denied|list:{TOKEN}:[2-8]:[1-8]|start:{TOKEN})\n".encode(), header)
            if display:
                value = display[1].decode("ascii")
                if value.startswith("start:"):
                    self.next_display = value[6:]
                else:
                    self.display(value)
                continue
            match = re.fullmatch(rb"VG-CLIP ([0-9]{1,5})\n", header)
            if match:
                length = int(match[1])
                if length > 87500:
                    raise CaptureProtocolError("Invalid clipboard size")
                payload = await asyncio.wait_for(self.reader.readexactly(length), 3)
                if getattr(self, "clipboard", None):
                    self.clipboard(payload.decode("ascii", "replace"))
                continue
            if header in ERROR_HEADERS:
                print(header.decode("ascii"), end="", file=self.wire, flush=True)
                raise CaptureProtocolError("Mac 已结束共享。")
            width, height = dimensions(header)
            raw = await self.reader.readexactly(width * height * 4)
            # Publish dimensions only once the entire new frame is available.
            if (width, height) != (self.width, self.height):
                self.region=None
                self.configure(width, height)
            elif not self.next_display and not self.fresh_display and raw == self.latest:
                # Some displays deliver identical buffers even on an idle desktop.
                continue
            elif not self.next_display and not self.fresh_display and not self.motion(raw):
                self.latest = raw
                continue
            self.latest = raw
            if self.next_display:
                self.fresh_display, self.next_display = self.next_display, None
            self.ready.set()

    async def recv(self):
        loop = asyncio.get_running_loop()
        if self.started is None:
            await self.ready.wait()
            self.started = loop.time()
        else:
            # A slow encoder must never accumulate a queue of stale desktop frames.
            await asyncio.sleep(max(0, self.last_sent + 1 / self.quality.limits[1] - loop.time()))
            if not self.ready.is_set():
                try:
                    wait = max(0, self.last_sent + .5 - loop.time())
                    await asyncio.wait_for(self.ready.wait(), timeout=wait)
                except asyncio.TimeoutError:
                    pass  # Two refresh frames/s when ScreenCaptureKit stops delivering.
        self.last_sent = loop.time()
        self.updates += int(self.ready.is_set())
        self.ready.clear()
        # aiortc pulls serially. At the next pull its last RTP timestamp
        # advances only if the preceding encoded frame was actually sent.
        if self.fresh_display:
            timestamp = self.sender._RTCRtpSender__rtp_timestamp
            if self.before_switch is None:
                self.before_switch = timestamp
                self.sender._send_keyframe()
            elif timestamp != self.before_switch:
                self.seen_token = self.fresh_display
                self.display(f"frame:{self.seen_token}:{timestamp}")
                self.fresh_display = self.before_switch = None
        raw = self.latest
        self.sent_sample = self.sample(raw)
        pts = round((self.last_sent - self.started) * 90000)
        return await asyncio.to_thread(self.convert, raw, pts, self.width, self.height, self.size, self.scaler,
            self.region if self.quality.mode=="text" else None)

    @staticmethod
    def convert(raw, pts, width, height, size, scaler, region=None):
        frame = av.VideoFrame(width, height, "bgra")
        plane = frame.planes[0]
        row = width * 4
        if plane.line_size != row:
            raw = b"".join(raw[i:i+row].ljust(plane.line_size, b"\0") for i in range(0, len(raw), row))
        plane.update(raw)
        frame = scaler.reformat(frame, width=size[0], height=size[1],
                                     format="yuv420p", interpolation="FAST_BILINEAR")
        if region:
            # Preserve the focus area exactly; simplify peripheral detail without
            # changing the full desktop coordinate space or the RTP dimensions.
            small=frame.reformat(width=max(2,size[0]//8*2),height=max(2,size[1]//8*2))
            background=small.reformat(width=size[0],height=size[1])
            for src,dst in zip(frame.planes,background.planes):
                x0,y0,x1,y1=region
                left=max(0,int(src.width*x0/1000)-24)
                right=min(src.width,int(src.width*x1/1000)+24)
                before,after=memoryview(src),memoryview(dst)
                for y in range(max(0,int(src.height*y0/1000)-24),min(src.height,int(src.height*y1/1000)+24)):
                    a,b=y*src.line_size,y*dst.line_size
                    after[b+left:b+right]=before[a+left:a+right]
            frame=background
        frame.pts, frame.time_base = pts, Fraction(1, 90000)
        return frame


# Only these complete status frames may cross the SSH stdio boundary.
STATUS_RECORD = re.compile(rb"VG-(?:STATUS|ERROR) [0-9]+ [A-Z][A-Z0-9_]*\n")
STATUS_HEADERS = {b"VG-STATUS 1 " + code + b"\n" for code in
                  b"AUTHENTICATED DEVICE_ENROLLED POWER_WAKING CAPTURE_STARTING MEDIA_CONNECTING".split()}
ERROR_HEADERS = {b"VG-ERROR 1 " + code + b"\n" for code in (
    b"SSH_UNAVAILABLE HOST_KEY_REJECTED KEYCHAIN_LOCKED PASSWORD_REJECTED DEVICE_PROOF_REJECTED "
    b"POWER_WAKE_FAILED SYSTEM_ASLEEP FILEVAULT_LOGIN_REQUIRED USER_SESSION_LOCKED LID_CLOSED_NO_DISPLAY "
    b"DISPLAY_UNAVAILABLE SCREEN_PERMISSION_REVOKED ACCESSIBILITY_PERMISSION_REVOKED "
    b"CAPTURE_START_FAILED RUNTIME_UNAVAILABLE ICE_DIRECT_FAILED CONTROLLER_BUSY BATTERY_CRITICAL").split()}


class CaptureProtocolError(Exception):
    pass


def curtain_command(raw, authorized):
    if authorized and raw in ("curtain:status", "curtain:on", "curtain:off"):
        return b'{"kind":"curtain","value":"' + raw[8:].encode("ascii") + b'"}\n'
    return None


def clip_chunks(data):
    if len(data) <= 87500 and re.fullmatch(r'[0-9]+:[0-9]+:[A-Za-z0-9+/=-]*', data):
        for start in range(0, len(data), 3000):
            yield f"clip:{int(start+3000 >= len(data))}:" + data[start:start+3000]


async def frame_header(reader):
    # A private record has at most 256 ASCII bytes and a newline. Never scan
    # pixel data for control text: each header scopes exactly one payload.
    data = bytearray()
    for _ in range(257):
        byte = await reader.readexactly(1)
        data.extend(byte)
        if byte == b"\n":
            return bytes(data)
    raise CaptureProtocolError("采集帧头过长。")


def dimensions(header):
    match = re.fullmatch(rb"\[([1-9][0-9]{0,3}),([1-9][0-9]{0,3})\]\n", header)
    if match:
        width, height = map(int, match.groups())
        # Swift emits even dimensions, with at most 8,294,400 BGRA bytes.
        if max(width,height) <= 1920 and width*height <= 1920*1080 and not (width % 2 or height % 2):
            return width, height
    raise CaptureProtocolError("无效的采集帧尺寸。")


async def capture_header(reader, wire):
    while True:
        header = await reader.readline()
        if header in STATUS_HEADERS or header in ERROR_HEADERS:
            print(header.decode("ascii"), end="", file=wire, flush=True)
            if header in ERROR_HEADERS:
                raise CaptureProtocolError("Mac 拒绝连接。")
        elif header.startswith((b"VG-STATUS", b"VG-ERROR", b"VG-UPDATE-REQUIRED")):
            # Match the codecs' 256-byte limit before the newline. Never relay an unknown payload.
            if header != b"VG-UPDATE-REQUIRED\n" and (len(header) > 257 or not STATUS_RECORD.fullmatch(header)):
                continue
            print("VG-UPDATE-REQUIRED", file=wire, flush=True)
            raise CaptureProtocolError("不支持的 Mac 状态消息，请更新手机和 Mac 客户端。")
        else:
            return header


async def verify_capture(stream, capture, reader, proof, wire):
    # No more SSH input is valid until after the offer. Keep one read pending
    # from proof receipt through verification, status frames and stream setup.
    async def watch_disconnect():
        await stream.read(1)
        capture.transport.abort()

    async def exchange():
        if disconnected.done() or stream.at_eof():
            raise CaptureProtocolError("ERROR expired")
        capture.write(proof)
        await capture.drain()
        header = await asyncio.wait_for(capture_header(reader, wire), 120)
        if header == b"VG-VERIFIED\n":
            print("VG-VERIFIED", file=wire, flush=True)
            try:
                header = await asyncio.wait_for(capture_header(reader, wire), DIMENSIONS_TIMEOUT)
            except asyncio.TimeoutError:
                raise CaptureProtocolError("ERROR expired") from None
        return header

    disconnected = asyncio.create_task(watch_disconnect())
    headers = asyncio.create_task(exchange())
    try:
        await asyncio.wait((disconnected, headers), return_when=asyncio.FIRST_COMPLETED)
        if disconnected.done() or stream.at_eof():
            raise CaptureProtocolError("ERROR expired")
        return headers.result()
    finally:
        disconnected.cancel()
        headers.cancel()
        await asyncio.gather(disconnected, headers, return_exceptions=True)


async def signal(pc, stream):
    async for line in stream:
        data = json.loads(line)
        if data["type"] == "stop":
            return
        if data["type"] != "answer" or pc.remoteDescription is not None:
            raise ValueError("Invalid signaling message")
        await pc.setRemoteDescription(RTCSessionDescription(type="answer", sdp=data["sdp"]))


async def wait_for_end(tasks):
    finished, _ = await asyncio.wait(tasks, timeout=1200, return_when=asyncio.FIRST_COMPLETED)
    for task in finished:
        task.result()


async def send_stats(pc, capture, track=None):
    """Report measured outgoing payload kbps and RTCP round-trip time."""
    loop = asyncio.get_running_loop()
    before, previous = loop.time(), 0
    while True:
        await asyncio.sleep(1)
        if pc.connectionState != "connected":
            before = loop.time()
            continue
        stats = (await pc.getStats()).values()
        sent = sum(r.bytesSent for r in stats if r.type == "outbound-rtp" and r.kind == "video")
        remote = next((r for r in stats if r.type == "remote-inbound-rtp"
                       and r.kind == "video"), None)
        now = loop.time()
        rtt = remote.roundTripTime if remote else None
        if track is not None:
            quality = track.quality
            old = quality.limits
            quality.motion_sample(track.updates)
            quality.observe(now, remote.timestamp if remote else None, rtt,
                            remote.fractionLost if remote else None, track.updates >= 3)
            track.updates = 0
            if quality.limits != old:
                vpx.MAX_BITRATE = quality.limits[2]
                if track.width:
                    track.configure(track.width, track.height)
                    track.ready.set()
                    if hasattr(track,"sender"): track.sender._send_keyframe()
        data = dict(kind="stats", payloadBytes=max(0, sent-previous), x=(sent-previous)*8/1000/(now-before),
                    y=-1 if rtt is None else 1000*rtt)
        previous, before = sent, now
        capture.write((json.dumps(data) + "\n").encode())
        await capture.drain()


def write_correlation(directory, session_id):
    if not re.fullmatch("[0-9a-f]{32}", session_id):
        return
    try:
        fd = os.open(directory / "diagnostic-id", os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(fd, "wb") as output:
            output.write(session_id.encode("ascii"))
    except OSError:
        pass  # Optional metadata never gates authentication.


async def main(args):
    session_id = os.environ.pop("VG_SESSION_ID", "")
    pc = RTCPeerConnection(RTCConfiguration(iceServers=[]))
    stop = asyncio.Event()
    children, tasks = [], []
    capture = None
    frame_reader = None
    transport = None
    try:
        if args.demo:
            track = MediaPlayer("testsrc2=size=1280x720:rate=30", format="lavfi").video
        else:
            app = Path.home() / "Applications/Vijay Ghost Desktop.app"
            if not app.exists():
                raise SystemExit("请先运行 ./build-mac.sh")
            connected = asyncio.get_running_loop().create_future()
            def accept(reader, writer):
                if connected.done():
                    writer.close()
                else:
                    connected.set_result((reader, writer))

            with tempfile.TemporaryDirectory(dir="/tmp") as directory:
                path = directory + "/screen.sock"
                server = await asyncio.start_unix_server(accept, path)
                os.chmod(path, 0o600)
                source = "password" if args.password else ("app" if args.stdio else "web")
                mode = "control" if args.control else "view"
                request = Path(directory) / f"{source}-{mode}.vgsession"
                request.touch(mode=0o600)
                if args.password:
                    write_correlation(Path(directory), session_id)
                cmd = ["open", "-g", "-a", str(app), str(request)]
                launcher = await asyncio.create_subprocess_exec(*cmd)
                if await launcher.wait():
                    raise SystemExit("Mac 采集程序启动失败。")
                print("等待 Mac 端连接", flush=True)
                try:
                    reader, capture = await asyncio.wait_for(connected, 120)
                finally:
                    server.close()
                if args.stdio:
                    print("VG-WAIT", file=sys.__stdout__, flush=True)
                print("等待桌面验证", flush=True)
            header = await asyncio.wait_for(capture_header(reader, sys.__stdout__), 120)
            if args.password and header.startswith(b"VG-CHALLENGE "):
                print(header.decode("ascii").strip(), file=sys.__stdout__, flush=True)
                stream = asyncio.StreamReader(limit=65536)
                transport, _ = await asyncio.get_running_loop().connect_read_pipe(
                    lambda: asyncio.StreamReaderProtocol(stream), sys.stdin.buffer)
                try:
                    proof = await asyncio.wait_for(stream.readline(), 90)
                except asyncio.TimeoutError:
                    raise SystemExit("ERROR expired")
                if not proof.endswith(b"\n"):
                    raise SystemExit("ERROR proof")
                header = await verify_capture(stream, capture, reader, proof, sys.__stdout__)
            if header.startswith(b"ERROR "):
                raise SystemExit(header.decode().rstrip("\r\n"))
            if header != b"VG-FRAMES 1\n":
                print("VG-UPDATE-REQUIRED", file=sys.__stdout__, flush=True)
                raise CaptureProtocolError("采集协议版本不匹配，请更新 Mac 客户端。")
            track = Screen(reader, wire=sys.__stdout__)
            frame_reader = asyncio.create_task(track.read())
            tasks.append(frame_reader)
            tasks.append(asyncio.create_task(send_stats(pc, capture, track)))
        sender = pc.addTrack(track)
        if not args.demo:
            # aiortc 1.17.2 uses this process-wide ceiling when applying receiver feedback.
            # Each share runs in its own process. Keep RTX available for retransmissions.
            vpx.MAX_BITRATE = track.quality.limits[2]
            codecs = sender.getCapabilities("video").codecs
            pc.getTransceivers()[0].setCodecPreferences([
                c for c in codecs if c.mimeType.lower() in ("video/vp8", "video/rtx")
            ])
            print("发送尺寸", track.size or "随主屏调整", "自适应", flush=True)
        channel = pc.createDataChannel("desktop")

        sound = SystemAudio() if args.stdio and args.control and capture is not None else None
        last_request = 0
        if sound:
            track.audio = sound
            pc.addTrack(sound)

            def sound_ended(token):
                if channel.readyState == "open":
                    channel.send("audio:off:" + token)
            track.sound_ended = sound_ended

        def request_sound(token):
            if not sound or capture.is_closing():
                return
            sound.request(None if token == "0" else token)
            if capture.transport.get_write_buffer_size() >= 108192:
                stop.set()
                return
            capture.write((json.dumps(dict(kind="audio", value=token)) + "\n").encode())

        if args.control and capture is not None:
            def clipboard(data):
                if channel.readyState == "open" and (data == "0:0:-" or channel.bufferedAmount < 8192):
                    for part in clip_chunks(data):
                        channel.send(part)
            track.clipboard = clipboard
            track.sender = sender

            def display(value):
                if channel.readyState == "open" and channel.bufferedAmount < 108192:
                    channel.send("display:" + value)
                else:
                    stop.set()
            track.display = display
            def window_result(value):
                if channel.readyState == "open" and channel.bufferedAmount < 108192:
                    channel.send("window:" + value)
            track.window_result = window_result
            if args.control:
                def tools(value):
                    if channel.readyState=="open" and channel.bufferedAmount<108192:
                        channel.send("tools:"+value)
                track.tools=tools
            def focus(value):
                if channel.readyState == "open" and channel.bufferedAmount < 108192:
                    channel.send("focus:" + value)
            track.focus = focus
            def curtain(value):
                if channel.readyState == "open" and channel.bufferedAmount < 108192:
                    channel.send("curtain:" + value)
            track.curtain = curtain

        @channel.on("open")
        def input_ready():
            if capture is not None and not capture.is_closing():
                capture.write(b'{"kind":"ready"}\n')

        @channel.on("close")
        def channel_closed():
            request_sound("0")
            stop.set()

        @channel.on("message")
        def message(raw):
            nonlocal last_request
            if not isinstance(raw, str) or len(raw) > 4096:
                return
            if raw.startswith("frames:") and raw[7:].isdigit():
                print("手机解码帧数", int(raw[7:16]), flush=True)
            elif raw == "stop":
                stop.set()
            elif raw.startswith("ping:"):
                channel.send(raw)
            elif raw in ("quality:auto", "quality:text", "quality:save") and isinstance(track, Screen):
                if track.quality.mode == raw[8:]:
                    return
                track.quality.mode = raw[8:]
                vpx.MAX_BITRATE = track.quality.limits[2]
                if track.width:
                    track.configure(track.width, track.height)
                    sender._send_keyframe()
                    track.ready.set()
            elif args.control and "\n" not in raw and "\r" not in raw:
                if raw.startswith("region:") and isinstance(track,Screen):
                    region=None
                    if re.fullmatch(r"region:[0-9]{1,4}(?:,[0-9]{1,4}){3}",raw):
                        a,b,c,d=map(int,raw[7:].split(","))
                        if 0<=a<c<=1000 and 0<=b<d<=1000: region=(a,b,c,d)
                    if region!=track.region:
                        track.region=region
                        if track.latest is not None: track.ready.set()
                    return
                if re.fullmatch(r"tools:(?:health|list|rect|preview:[0-9A-F-]{36}|focus:[0-9a-f-]{36})",raw):
                    if capture is not None and pc.connectionState=="connected" and capture.transport.get_write_buffer_size()<108192:
                        capture.write((json.dumps(dict(kind="tools",value=raw[6:]))+"\n").encode())
                    return
                if raw in ("window:status", "window:arm", "window:armFull", "window:close",
                           "window:minimize", "window:maximize", "window:fullscreen"):
                    if capture is not None and pc.connectionState == "connected" and capture.transport.get_write_buffer_size() < 108192:
                        capture.write((json.dumps(dict(kind="window", value=raw[7:])) + "\n").encode())
                    return
                if raw.startswith("curtain:"):
                    command = curtain_command(raw, capture is not None and pc.connectionState == "connected")
                    if command and capture.transport.get_write_buffer_size() < 108192:
                        capture.write(command)
                    return
                if sound and re.fullmatch(r"audio:(0|[1-9][0-9]{0,8})", raw):
                    token = raw[6:]
                    if token == "0":
                        request_sound(token)
                    elif int(token) > last_request and pc.connectionState == "connected":
                        last_request = int(token)
                        request_sound(token)
                    return
                if raw.startswith("display:"):
                    value = raw[8:]
                    if capture is None or not re.fullmatch(rf"list|{TOKEN}:[1-8]|seen:{TOKEN}", value):
                        return
                    if value.startswith("seen:"):
                        if track.seen_token != value[5:]:
                            return
                        track.seen_token = None
                    if capture.transport.get_write_buffer_size() >= 108192:
                        stop.set()
                    else:
                        capture.write((json.dumps(dict(kind="display", value=value)) + "\n").encode())
                    return
                if raw.startswith("clip:"):
                    if (re.fullmatch(r"clip:[0-9]{1,17}:-?[0-9]{1,17}:[0-9]{1,2}:[01]:[A-Za-z0-9+/=]{0,3000}", raw)
                            and capture.transport.get_write_buffer_size() < 100000):
                        capture.write((json.dumps(dict(kind="clipboard", value=raw[5:])) + "\n").encode())
                    return
                # Reserve input headroom above one bounded clipboard transfer.
                if capture.transport.get_write_buffer_size() < 108192:
                    try:
                        event = json.loads(raw)
                    except ValueError:
                        return
                    if isinstance(event, dict) and event.get("kind") in (
                            "click", "right", "double", "move", "down", "drag", "up",
                            "text", "key", "shortcut", "scroll"):
                        if isinstance(track, Screen):
                            track.interact()
                        capture.write((json.dumps(event, ensure_ascii=False) + "\n").encode("utf-8", "replace"))
                else:
                    # Dropping a button-up could leave a drag active.
                    stop.set()

        disconnect_timer = None

        @pc.on("connectionstatechange")
        def state():
            print("WebRTC", pc.connectionState, flush=True)
            nonlocal disconnect_timer
            if disconnect_timer:
                disconnect_timer.cancel()
            if pc.connectionState in ("disconnected", "failed", "closed"):
                request_sound("0")
            if pc.connectionState == "disconnected":
                disconnect_timer = asyncio.get_running_loop().call_later(3, stop.set)
            elif pc.connectionState in ("failed", "closed"):
                stop.set()

        await pc.setLocalDescription(await pc.createOffer())
        # Capture may already have reported a terminal error during ICE gathering.
        if frame_reader is not None and frame_reader.done():
            frame_reader.result()
        cfg = dict(offer=vars(pc.localDescription), control=args.control, demo=args.demo)
        if args.stdio:
            print("VG1 " + json.dumps(cfg), file=sys.__stdout__, flush=True)
            if transport is None:
                stream = asyncio.StreamReader(limit=65536)
                transport, _ = await asyncio.get_running_loop().connect_read_pipe(
                    lambda: asyncio.StreamReaderProtocol(stream), sys.stdin.buffer)
            tasks.extend([asyncio.create_task(signal(pc, stream)), asyncio.create_task(stop.wait())])
            await wait_for_end(tasks)
            return
        frozen = getattr(sys, "frozen", False)
        html = ROOT / "index.html" if frozen else ROOT.parent / "app/src/main/assets/desktop/index.html"
        page = html.read_text().replace("__CONFIG__", json.dumps(cfg))
        script = (ROOT / "phone.py").read_text()
        cmd = ([sys.executable, "-u", "-c", script, "--local"] if args.local else
               [*args.ssh, "python3 -u -c " + shlex.quote(script)])
        if args.local and frozen:
            cmd = [sys.executable, "--local-page"]
        phone = await asyncio.create_subprocess_exec(*cmd, stdin=PIPE, stdout=PIPE)
        children.append(phone)
        phone.stdin.write((json.dumps(page) + "\n").encode())
        await phone.stdin.drain()
        url = (await asyncio.wait_for(phone.stdout.readline(), 30)).decode().strip()
        if not url.startswith("http://127.0.0.1:"):
            raise SystemExit("手机端未能启动，请检查 SSH 登录和 Python 环境。")
        print("浏览器地址", url, flush=True)
        print("按 Ctrl+C 结束共享。最长 20 分钟。", flush=True)

        tasks.extend([asyncio.create_task(signal(pc, phone.stdout)), asyncio.create_task(stop.wait())])
        await wait_for_end(tasks)
    finally:
        if transport is not None:
            transport.close()
        if capture is not None:
            capture.close()
        for task in tasks:
            task.cancel()
        for child in children:
            if child.returncode is None:
                child.stdin.close()
                child.terminate()
        await pc.close()
        await asyncio.gather(*(child.communicate() for child in children))


def cli():
    if getattr(sys, "frozen", False) and sys.argv[1:] == ["--local-page"]:
        sys.argv[1] = "--local"
        import phone
        return
    if PROBING:
        probe_cli(PROBE_DEADLINE)
    parser = argparse.ArgumentParser()
    mode = parser.add_mutually_exclusive_group(required=True)
    for name in ("demo", "view", "control"):
        mode.add_argument("--" + name, action="store_true")
    parser.add_argument("--password",action="store_true")
    transport = parser.add_mutually_exclusive_group()
    transport.add_argument("--local", action="store_true")
    transport.add_argument("--stdio", action="store_true")
    parser.add_argument("ssh", nargs="*")
    opts = parser.parse_args()
    if opts.password and (not opts.stdio or opts.demo):
        parser.error("Password verification requires a desktop session over SSH")
    if not opts.local and not opts.stdio and not opts.ssh:
        parser.error("请指定手机 SSH 命令，例如 -- myphone")
    try:
        with contextlib.ExitStack() as stack:
            if opts.stdio:
                sink = stack.enter_context(open(os.devnull, "w"))
                stack.enter_context(contextlib.redirect_stdout(sink))
                stack.enter_context(contextlib.redirect_stderr(sink))
            asyncio.run(main(opts))
    except CaptureProtocolError as error:
        raise SystemExit(str(error)) from None
    except asyncio.IncompleteReadError:
        raise SystemExit("Mac 已结束共享。") from None
    except Exception:
        if opts.stdio:
            raise SystemExit("RUNTIME_UNAVAILABLE") from None
        raise
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    cli()
