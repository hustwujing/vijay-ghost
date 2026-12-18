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
        os.environ["REPLY"] = b"VG-PROBE 1 READY\n".hex()
        with patch.object(share, "peer_uid", return_value=os.getuid() + 1, create=True):
            assert share.probe(True, app, launcher) == (b"VG-PROBE 1 CLIENT_UNAVAILABLE\n", 0)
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
        uv.write_text(r"""#!/bin/bash
printf "%s" "$VG_SESSION_ID" > "$HOME/session"
printf "%s\n" "$@" > "$HOME/args"
printf "%s" "$DIAGNOSTICS" >&2
printf "%s" "$OUTPUT"
if [[ "$HANG" == import ]]; then
    exec "$PYTHON" "$5" "$6" "$7" "$8"
fi
if [[ "$HANG" == yes || "$HANG" == detached ]]; then
    trap '' TERM
    /bin/sleep 8 >/dev/null 2>&1 &
    printf "%s %s" "$$" "$!" > "$HOME/pids"
    if [[ "$HANG" == yes ]]; then wait; fi
fi
exit "${STATUS:-0}"
""")
        uv.chmod(0o700)
        env["PATH"] = str(root) + os.pathsep + env["PATH"]
        subprocess.run(["bash", str(Path(share.__file__).with_name("install-launcher.sh")), "--source"], env=env, check=True)
        installed = root / ".local/bin/vijay-desktop"
        for value in ["a" * 32, "b" * 33, "1" * 32 + ";secret"]:
            subprocess.run([installed, "--password-view"], env=dict(env, VG_SESSION_ID=value), check=True)
            assert (root / "session").read_text() == (value if len(value) == 32 else "")
        for mode in ["view", "control"]:
            output = subprocess.run([installed, f"--probe-{mode}"], input=b"", capture_output=True,
                                    env=dict(env, OUTPUT="VG-PROBE 1 READY\n"), timeout=5)
            assert output.stdout == b"VG-PROBE 1 READY\n" and not output.stderr and output.returncode == 0
            assert (root / "args").read_text().endswith(f"--stdio\n--probe\n--{mode}\n")
        def check_supervisor(fields, frame, code):
            result = subprocess.run([installed, "--probe-view"], env=dict(env, **fields), input=b"",
                                    capture_output=True, timeout=5)
            assert (result.stdout, result.stderr, result.returncode) == (frame, b"", code)

        unavailable = b"VG-PROBE 1 RUNTIME_UNAVAILABLE\n"
        update = b"VG-PROBE 1 CLIENT_UNAVAILABLE\n"
        check_supervisor(dict(OUTPUT="", STATUS="1"), unavailable, 0)
        check_supervisor(dict(OUTPUT="", STATUS="1", DIAGNOSTICS="secret"), unavailable, 0)
        for bad in ["VG-PROBE 2 READY", "VG-PROBE 1 READY", "0", "VG-PROBE 1 READY\nVG-PROBE 1 LOCKED\n",
                    "VG-PROBE 1 READY\nextra", "x"*129]:
            check_supervisor(dict(OUTPUT=bad, STATUS="1", DIAGNOSTICS="secret"), update, 65)
        check_supervisor(dict(OUTPUT="VG-PROBE 1 READY\n", DIAGNOSTICS="secret"), b"VG-PROBE 1 READY\n", 0)
        check_supervisor(dict(OUTPUT="VG-PROBE 1 READY\n", DIAGNOSTICS="secret", STATUS="65"), update, 65)
        check_supervisor(dict(OUTPUT="VG-PROBE 2 READY\n", DIAGNOSTICS="x"*16000), update, 65)
        for bad in ["", "secret", "VG-PROBE 2 READY\n", "VG-PROBE 1 READY\nmore", "z"*10000]:
            check_supervisor(dict(OUTPUT=bad), update, 65)
        check_supervisor(dict(OUTPUT="VG-PROBE 1 CLIENT_UNAVAILABLE\n", STATUS="65"), update, 65)
        def check_group_gone():
            for pid in (root / "pids").read_text().split():
                for _ in range(50):
                    check = subprocess.run(["ps", "-o", "stat=", "-p", pid], capture_output=True)
                    if check.stdout.strip().startswith(b"Z") or not check.stdout.strip():
                        break
                    time.sleep(0.01)
                else:
                    raise AssertionError("TERM-ignoring probe group survived")

        check_supervisor(dict(OUTPUT="VG-PROBE 1 READY\n", DIAGNOSTICS="secret", STATUS="65", HANG="detached"),
                         update, 65)
        check_group_gone()
        started = time.monotonic()
        check_supervisor(dict(HANG="yes"), unavailable, 0)
        assert time.monotonic() - started < 4.6
        check_group_gone()
        # Stall the first native import in the real worker.
        (root / "av.py").write_text("import time, pathlib\npathlib.Path(__file__).with_suffix('.started').touch()\ntime.sleep(20)\n")
        check_supervisor(dict(HANG="import", PYTHONPATH=str(root)), unavailable, 0)
        assert (root / "av.started").exists()
        interrupted = subprocess.Popen([installed, "--probe-view"], env=dict(env, HANG="import", PYTHONPATH=str(root)),
                                       stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        time.sleep(0.5)
        interrupted.terminate()
        assert interrupted.communicate(timeout=2) == (unavailable, b"")
        assert interrupted.returncode == 0
        output = subprocess.run([installed, "--probe-control"], env=env, input=b"proof", capture_output=True, timeout=5)
        assert output.returncode == 2 and not output.stdout and not output.stderr
        for args in [["--probe-view", "--password"], ["--probe-control", "proof"], ["--probe"]]:
            output = subprocess.run([installed, *args], env=env, capture_output=True)
            assert output.returncode == 2 and not output.stdout


if __name__ == "__main__":
    test_probe()
    print("Desktop probe bridge tests passed")
