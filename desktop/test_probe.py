"""Probe the real local socket and launcher with an isolated fake Desktop app."""
import os
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from unittest.mock import patch

import share


@patch.dict(os.environ)
def test_probe():
    with tempfile.TemporaryDirectory() as temp:
        root = Path(temp)
        app = root / "Vijay Ghost Desktop.app"
        assert share.probe(False, app) == (b"VG-PROBE 1 CLIENT_UNAVAILABLE\n", 0)
        app.mkdir()
        launcher = root / "open"
        launcher.write_text("""#!/bin/sh
"$PYTHON" "$FAKE_APP" "$@" &
""")
        launcher.chmod(0o700)
        peer = root / "app.py"
        peer.write_text("""
import os, socket, stat, sys
from pathlib import Path
_, background, flag, app, path, args, probe, expected = sys.argv
assert (background, flag, args, probe) == ("-g", "-a", "--args", "--desktop-probe")
assert path == expected
marker = Path(path)
assert marker.name == os.environ["MARKER"] and marker.read_bytes() == b""
assert stat.S_IMODE(marker.stat().st_mode) == 0o600
assert stat.S_IMODE(marker.parent.stat().st_mode) == 0o700
sock = marker.with_name("probe.sock")
assert stat.S_IMODE(sock.stat().st_mode) == 0o600
Path(os.environ["CLEANUP"]).write_text(str(marker.parent))
with socket.socket(socket.AF_UNIX) as connection:
    connection.connect(str(sock))
    assert connection.recv(1) == b""
    connection.sendall(bytes.fromhex(os.environ["REPLY"]))
""")
        cleanup = root / "cleanup"
        os.environ.update(PYTHON=sys.executable, FAKE_APP=str(peer), CLEANUP=str(cleanup))
        for control, mode in [(False, "view"), (True, "control")]:
            os.environ["MARKER"] = f"probe-{mode}.vgsession"
            for state in ["READY", "LOCKED", "LOGIN_WINDOW", "PERMISSION_UNAVAILABLE",
                          "CLIENT_UNAVAILABLE", "RUNTIME_UNAVAILABLE"]:
                frame = f"VG-PROBE 1 {state}\n".encode()
                os.environ["REPLY"] = frame.hex()
                assert share.probe(control, app, launcher) == (frame, 0)
                assert not Path(cleanup.read_text()).exists()
        for reply in [b"VG-PROBE 2 READY\n", b"VG-PROBE 1 UNKNOWN\n", b"VG-PROBE 1 READY\nx",
                      b"VG-PROBE 1 READY\nVG-PROBE 1 READY\n", b"x"*129, b"VG-PROBE 1 READY", b"\xff"]:
            os.environ["REPLY"] = reply.hex()
            assert share.probe(True, app, launcher) == (b"VG-PROBE 1 CLIENT_UNAVAILABLE\n", 65)
        launcher.write_text("#!/bin/sh\nexec /bin/sleep 5\n")
        started = time.monotonic()
        assert share.probe(False, app, launcher, timeout=0.1) == (b"VG-PROBE 1 CLIENT_UNAVAILABLE\n", 0)
        assert time.monotonic() - started < 1
        env = dict(os.environ, HOME=str(root))
        cmd = [sys.executable, str(Path(share.__file__)), "--stdio", "--probe", "--view"]
        for args, data in [(["--password"], b""), (["--control"], b""), ([], b"proof\n")]:
            output = subprocess.run(cmd + args, input=data, env=env, capture_output=True, timeout=5)
            assert output.returncode != 0 and not output.stdout and b"proof" not in output.stderr
        output = subprocess.run([sys.executable, "-S", *cmd[1:]], input=b"proof\n", env=env, capture_output=True)
        assert output.returncode == 2 and not output.stdout and not output.stderr
        output = subprocess.run([sys.executable, "-S", *cmd[1:]], input=b"", env=env, capture_output=True)
        assert output.stdout == b"VG-PROBE 1 RUNTIME_UNAVAILABLE\n" and not output.stderr

        uv = root / "uv"
        uv.write_text('#!/bin/bash\nprintf "%s\\n" "$@"\n')
        uv.chmod(0o700)
        env["PATH"] = str(root) + os.pathsep + env["PATH"]
        subprocess.run(["bash", str(Path(share.__file__).with_name("install-launcher.sh"))], env=env, check=True)
        installed = root / ".local/bin/vijay-desktop"
        for mode in ["view", "control"]:
            output = subprocess.check_output([installed, f"--probe-{mode}"], env=env)
            assert output.endswith(f"--stdio\n--probe\n--{mode}\n".encode())
        for args in [["--probe-view", "--password"], ["--probe-control", "proof"], ["--probe"]]:
            output = subprocess.run([installed, *args], env=env, capture_output=True)
            assert output.returncode == 2 and not output.stdout


if __name__ == "__main__":
    test_probe()
    print("Desktop probe bridge tests passed")
