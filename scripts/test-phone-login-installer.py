#!/usr/bin/env python3
"""Execute generated installers in a temporary HOME using synthetic SSH tools only."""
import errno
import os
from pathlib import Path
import pty
import select
import subprocess
import tempfile
import time

REPO = Path(__file__).resolve().parents[1]
SOURCE = REPO / "app/src/main/java/com/termux/app/mobile/phonekey/PhoneLoginInstaller.java"
KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIAABAgMEBQYHCAkKCwwNDg8QERITFBUWFxgZGhscHR4f"


def executable(path, text):
    path.write_text(text)
    path.chmod(0o700)


def interactive(script, env, answers):
    master, slave = pty.openpty()
    process = subprocess.Popen(["/bin/sh", str(script)], stdin=slave, stdout=slave, stderr=slave, env=env)
    os.close(slave)
    output = b""
    sent = 0
    deadline = time.monotonic() + 10
    prompt = "输入新的回连端口".encode()
    try:
        while time.monotonic() < deadline:
            if select.select([master], [], [], 0.1)[0]:
                try:
                    block = os.read(master, 65536)
                except OSError as error:
                    if error.errno == errno.EIO:
                        break
                    raise
                if not block:
                    break
                output += block
                if output.count(prompt) > sent and sent < len(answers):
                    os.write(master, (answers[sent] + "\n").encode())
                    sent += 1
            if process.poll() is not None:
                break
        result = process.wait(timeout=1)
        return result, output.decode(errors="replace")
    finally:
        if process.poll() is None:
            process.kill()
            process.wait()
        os.close(master)


with tempfile.TemporaryDirectory(prefix="myphone-installer-") as temporary:
    root = Path(temporary)
    classes, home, fake = root / "classes", root / "home", root / "tools"
    for directory in (classes, home, fake):
        directory.mkdir()
    main = root / "InstallerFixture.java"
    main.write_text('import com.termux.app.mobile.phonekey.PhoneLoginInstaller;\n'
                    'public class InstallerFixture { public static void main(String[] args) {\n'
                    f'System.out.print(PhoneLoginInstaller.create("tester",44001,"phone","{KEY}"));\n'
                    '} }\n')
    subprocess.run(["javac", "-d", str(classes), str(SOURCE), str(main)], check=True)
    installer = root / "install.sh"
    installer.write_bytes(subprocess.check_output(["java", "-cp", str(classes), "InstallerFixture"]))
    executable(fake / "uname", '#!/bin/sh\necho "${TEST_OS:-Linux}"\n')
    executable(fake / "ssh-keygen", '#!/bin/sh\nwhile [ $# -gt 0 ]; do if [ "$1" = -f ]; then shift; key=$1; fi; shift; done\nprintf synthetic-private >"$key"\nprintf "ssh-ed25519 synthetic-public\\n" >"$key.pub"\n')
    executable(fake / "ssh", '#!/bin/sh\nprintf "%s\\n" "$@" >"$HOME/ssh-args"\nwhile [ $# -gt 0 ]; do if [ "$1" = -p ]; then shift; port=$1; fi; shift; done\nprintf "%s\\n" "$port" >>"$HOME/attempts"\n[ "${TEST_MODE:-repair}" != fail ] && [ "$port" = 44003 ] && exit 0\nexit 255\n')
    env = dict(os.environ, HOME=str(home), PATH=str(fake) + ":/usr/bin:/bin", TEST_MODE="repair")
    subprocess.run(["/bin/sh", str(installer)], env=env, check=True, capture_output=True, timeout=5)
    launcher = home / ".local/bin/myphone"
    device = next((home / ".config/vijay-phone").iterdir())
    pinned = (device / "known_hosts").read_bytes()
    assert KEY.encode() in pinned
    assert (device.stat().st_mode & 0o777) == 0o700
    assert ((device / "id_ed25519").stat().st_mode & 0o777) == 0o600
    code, output = interactive(launcher, env, ["44003"])
    assert code == 0, output
    assert (device / "port").read_text().strip() == "44003"
    assert (home / "attempts").read_text().splitlines() == ["44001", "44003"]
    assert ((device / "port").stat().st_mode & 0o777) == 0o600
    assert (device / "known_hosts").read_bytes() == pinned
    subprocess.run(["/bin/sh", str(launcher)], env=env, check=True, capture_output=True, timeout=3)
    assert (home / "attempts").read_text().splitlines()[-1] == "44003"
    args = (home / "ssh-args").read_text()
    assert "StrictHostKeyChecking=yes" in args and "HostKeyAlias=vijay-phone-" in args
    env["TEST_MODE"] = "fail"
    code, output = interactive(launcher, env, ["0", "65536", "bad"])
    assert code == 255 and "无效端口" in output and "3 次" in output, output
    assert (device / "port").read_text().strip() == "44003"
    code, output = interactive(launcher, env, [""])
    assert code == 255, output
    result = subprocess.run(["/bin/sh", str(launcher)], env=env, input="44004\n", capture_output=True, text=True, timeout=3)
    assert result.returncode == 255 and "非交互" in result.stderr
    assert (device / "port").read_text().strip() == "44003"
    assert (device / "known_hosts").read_bytes() == pinned
    launcher.write_text("#!/bin/sh\necho user-owned\n")
    result = subprocess.run(["/bin/sh", str(installer)], env=env, capture_output=True, text=True, timeout=3)
    assert result.returncode != 0 and "非本工具管理" in result.stderr
    assert launcher.read_text() == "#!/bin/sh\necho user-owned\n"
print("myphone installer isolated execution and PTY repair tests passed")
