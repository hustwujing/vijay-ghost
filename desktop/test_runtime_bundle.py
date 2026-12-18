import hashlib
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import tempfile
import time
import unittest

ROOT = Path(__file__).resolve().parent


class Launcher(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        home = Path(tmp.name)
        self.env = dict(HOME=str(home), PATH="/usr/bin:/bin")
        subprocess.run(["bash", ROOT / "install-launcher.sh"], env=self.env, cwd=home, check=True)
        self.launch = home / ".local/bin/vijay-desktop"
        self.runtime = home / "Applications/Vijay Ghost Desktop.app/Contents/Resources/runtime"
        self.worker = self.runtime / platform.machine() / "vijay-share"

    def invoke(self, arg="--demo"):
        return subprocess.run([self.launch, arg], env=self.env, cwd=self.launch.parent,
                              capture_output=True, text=True, timeout=10)

    def test_release_requires_both_verified_workers(self):
        home = self.launch.parent.parent.parent
        shutil.copytree(ROOT / "runtime", home / "runtime")
        shutil.copy2(ROOT / "probe-supervisor.pl", home)
        for arch in ("arm64", "x86_64"):
            path = home / ".build/runtime" / arch
            path.mkdir(parents=True)
            (path / "vijay-share").write_bytes(b"invalid")
            result = subprocess.run(["bash", "runtime/stage.sh", "stage", "invalid"],
                                    cwd=home, env=self.env, capture_output=True)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn(f"{arch}/vijay-share.sha256".encode(), result.stderr)
            (path / "vijay-share.sha256").write_text("invalid")
        result = subprocess.run(["bash", "runtime/stage.sh", "stage", "invalid"],
                                cwd=home, env=self.env, capture_output=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(b"Invalid arm64 media worker", result.stderr)

    @unittest.skipUnless(os.getenv("VG_TEST_WORKER"), "set VG_TEST_WORKER to native build")
    def test_offline_offer_and_stop(self):
        home = Path(self.env["HOME"])
        shutil.copytree(ROOT / "runtime", home / "runtime")
        shutil.copy2(ROOT / "probe-supervisor.pl", home)
        source = Path(os.environ["VG_TEST_WORKER"])
        native = home / ".build/runtime" / platform.machine()
        native.mkdir(parents=True)
        for file in (source, source.with_suffix(".sha256")):
            shutil.copy2(file, native)
        subprocess.run(["bash", "runtime/stage.sh", self.runtime, "-"], cwd=home,
                       env=dict(self.env, VG_LOCAL_DEVELOPMENT="1"), check=True)
        subprocess.run(["codesign", "--verify", "--strict", self.worker], check=True)
        digest = hashlib.sha256(self.worker.read_bytes()).hexdigest()
        self.assertEqual(json.loads((self.runtime / "runtime-manifest.json").read_text()),
                         dict(v=1, workers={platform.machine(): digest}))
        with tempfile.TemporaryDirectory() as empty:
            # Keep Launch Services out of this test by giving the worker an empty HOME.
            probe = subprocess.run(["/usr/bin/perl", self.runtime / "probe-supervisor.pl",
                                    self.worker, "--stdio", "--probe", "--view"],
                                   cwd=empty, env=dict(self.env, HOME=empty), input="",
                                   capture_output=True, text=True, timeout=5, check=True)
            self.assertIn(probe.stdout, ("VG-PROBE 1 CLIENT_UNAVAILABLE\n",
                                         "VG-PROBE 1 LOGIN_WINDOW\n"))
        # WebRTC gathers local socket candidates. Deny outbound connections.
        with subprocess.Popen(["/usr/bin/sandbox-exec", "-p",
                               "(version 1)(allow default)(deny network-outbound)",
                               self.launch, "--demo"], cwd=self.launch.parent, env=self.env,
                              stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                              stderr=subprocess.PIPE, text=True) as proc:
            try:
                output, errors = proc.communicate('{"type":"stop"}\n', timeout=20)
            finally:
                if proc.poll() is None:
                    proc.kill()
            self.assertEqual(proc.returncode, 0, errors)
            self.assertTrue(output.startswith("VG1 "))
            config = json.loads(output[4:])
            self.assertTrue(config["demo"])
            self.assertEqual(config["offer"]["type"], "offer")
            self.assertTrue(config["offer"]["sdp"].startswith("v=0"))

    def test_release_requires_signing_identity(self):
        for script in ("build-worker.sh", "stage.sh"):
            result = subprocess.run(["bash", ROOT / "runtime" / script, self.runtime, "-"],
                                    cwd=ROOT, env=dict(self.env, VG_RELEASE="1"),
                                    capture_output=True, text=True)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("Developer ID", result.stderr)

    def test_supervisor_termination(self):
        home = Path(self.env["HOME"])
        with subprocess.Popen(["/usr/bin/perl", ROOT / "probe-supervisor.pl", "/bin/bash",
                               "-c", "echo $$ > pid; exec /bin/sleep 10"], cwd=home,
                              env=self.env, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                              stderr=subprocess.PIPE, text=True) as proc:
            for _ in range(100):
                if (home / "pid").exists() and (home / "pid").stat().st_size:
                    break
                time.sleep(0.01)
            pid = int((home / "pid").read_text())
            proc.terminate()
            self.assertEqual(proc.communicate(timeout=2), ("VG-PROBE 1 RUNTIME_UNAVAILABLE\n", ""))
            with self.assertRaises(ProcessLookupError):
                os.kill(pid, 0)

    def test_launcher(self):
        self.assertNotIn(str(ROOT), self.launch.read_text())
        self.assertNotIn("uv ", self.launch.read_text())
        self.assertEqual(self.invoke().stderr, "RUNTIME_UNAVAILABLE\n")
        self.assertEqual(self.invoke("--probe-view").stdout, "VG-PROBE 1 RUNTIME_UNAVAILABLE\n")
        self.worker.parent.mkdir(parents=True)
        self.worker.write_text('#!/bin/bash\necho "$@"\n')
        self.worker.chmod(0o755)
        digest = hashlib.sha256(self.worker.read_bytes()).hexdigest()
        (self.runtime / "runtime-manifest.json").write_text(json.dumps(
            dict(v=1, workers={platform.machine(): digest})))
        self.assertEqual(self.invoke().stdout, "--stdio --demo\n")
        self.worker.write_text("#!/bin/bash\necho tampered\n")
        self.assertNotEqual(self.invoke().returncode, 0)
        self.assertEqual(self.invoke().stderr, "RUNTIME_UNAVAILABLE\n")


if __name__ == "__main__":
    unittest.main()
