import hashlib
import json
import os
import select
import signal
from pathlib import Path
import plistlib
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import install_app as installer


class Install(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.home = Path(tmp.name).resolve()
        self.target = self.home / "Applications/Vijay Ghost Desktop.app"
        self.launch = self.home / ".local/bin/vijay-desktop"
        self.launch.parent.mkdir(parents=True)
        self.old = "#!/bin/bash\n# Vijay Ghost Desktop launcher\nexit 42\n"
        self.launch.write_text(self.old)
        self.launch.chmod(0o700)
        self.new = self.home / "new.app"
        self.contents = self.new / "Contents"
        self.plist("12")
        exe = self.contents / "MacOS/Vijay Ghost Desktop"
        exe.parent.mkdir()
        exe.write_text("#!/bin/bash\nexit 0")
        exe.chmod(0o755)
        runtime = self.contents / "Resources/runtime"
        workers = {}
        for arch in ("arm64", "x86_64"):
            worker = runtime / arch / "vijay-share"
            worker.parent.mkdir(parents=True)
            shutil.copy2(exe, worker)
            workers[arch] = hashlib.sha256(worker.read_bytes()).hexdigest()
        (runtime / "probe-supervisor.pl").touch()
        (runtime / "runtime-manifest.json").write_text(json.dumps(dict(v=1, workers=workers)))
        shutil.copytree(self.new, self.target)
        self.plist("11", root=self.target)
        self.failed = ""
        self.previous_ax = True
        self.observed = False
        self.tx = self.target.parent / ".vijay-recovery"
        mock = patch.object(installer, "output", self.output)
        mock.start()
        self.addCleanup(mock.stop)

    def plist(self, version, identifier="com.vghost.desktop", root=None):
        path = (root or self.new) / "Contents/Info.plist"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(plistlib.dumps(dict(CFBundleIdentifier=identifier, CFBundleVersion=version,
                                            CFBundleShortVersionString="0.5.2", CFBundleExecutable="Vijay Ghost Desktop")))

    def output(self, *args):
        if "--authorize-upgrade" in args:
            self.approvals += 1
            if self.persistent or (args[-1] == "--retry-keychain" and getattr(self,"grant_retry",False)):
                self.failed = ""
            return "authorized"
        if self.failed == "ticket" and "stapler" in args:
            raise ValueError("bad ticket")
        if self.failed == "requirement" and "-r-" in args:
            return "designated => identifier bogus"
        if args[-1] == "--readiness-json":
            self.observed = (self.tx / "previous.app").exists()
            return json.dumps([dict(item=k, state="ACTION" if self.failed == k else "PASS")
                               for k in "install runtime launcher screen accessibility password trustedKeychain".split()])
        if args[-1] == "--check":
            granted = self.failed != "accessibility" if self.tx.exists() else self.previous_ax
            return "screen=true accessibility=" + str(granted).lower()
        if "csreq" in str(args[0]):
            return args[2][1:]
        if "lipo" in str(args[0]):
            return args[-1].parent.name
        if self.failed == "signature":
            raise ValueError("bad signature")
        return "designated => " + installer.requirement("A"*40)

    def install(self):
        installer.install(self.home, self.new, "A"*40)

    def rollback(self):
        with self.assertRaises(ValueError):
            self.install()
        self.assertEqual(self.launch.read_text(), self.old)
        self.assertEqual(plistlib.loads((self.target/"Contents/Info.plist").read_bytes())["CFBundleVersion"], "11")

    def test_private_update(self):
        pin = "A"*40
        self.assertIsNone(installer.check_update(self.home, 11, pin))
        staged = installer.stage_update(self.home, self.new, pin)
        self.assertEqual(staged.parent.stat().st_mode & 0o777, 0o700)
        with self.assertRaises(FileExistsError):
            installer.stage_update(self.home, self.new, pin)
        self.assertEqual(installer.check_update(self.home, 11, pin), dict(build=12, version="0.5.2"))
        self.assertEqual(self.launch.read_text(), self.old)
        self.assertFalse(self.observed)
        self.failed = "trustedKeychain"
        with self.assertRaisesRegex(ValueError, "trustedKeychain"):
            installer.apply_update(self.home, 11, 12, "0.5.2", pin)
        self.assertEqual(self.launch.read_text(), self.old)
        self.assertTrue(self.observed)
        self.failed = ""
        installer.apply_update(self.home, 11, 12, "0.5.2", pin)
        self.assertIsNone(installer.check_update(self.home, 12, pin))
        with self.assertRaises(ValueError):
            installer.stage_update(self.home, self.new, pin)

    @patch.dict(os.environ, VG_INTERACTIVE_UPGRADE="1")
    def test_approval_requires_persistent_access_in_new_process(self):
        self.failed = "password"
        self.approvals = 0
        self.persistent = False
        with self.assertRaisesRegex(ValueError, "password"):
            self.install()
        self.assertEqual(self.launch.read_text(), self.old)
        self.assertEqual(self.approvals, 2)
        self.grant_retry = True
        self.install()
        self.assertEqual(self.approvals, 4)

    def test_revalidate_approved_update(self):
        pin = "A"*40
        staged = installer.stage_update(self.home, self.new, pin)
        self.failed = "signature"
        with self.assertRaises(ValueError):
            installer.check_update(self.home, 11, pin)
        self.failed = ""
        with self.assertRaisesRegex(ValueError, "Approved"):
            installer.apply_update(self.home, 11, 12, "0.5.1", pin)
        with self.assertRaisesRegex(ValueError, "Approved"):
            installer.apply_update(self.home, 10, 12, "0.5.2", pin)
        self.plist("13", root=staged)
        with self.assertRaisesRegex(ValueError, "Approved"):
            installer.apply_update(self.home, 11, 12, "0.5.2", pin)
        with self.assertRaisesRegex(ValueError, "mismatch"):
            installer.check_update(self.home, 11, pin)
        self.assertEqual(self.launch.read_text(), self.old)
        self.assertFalse(self.observed)

    def test_unsafe_update_directory(self):
        pin = "A"*40
        root = installer.updates(self.home, create=True)
        root.chmod(0o755)
        with self.assertRaisesRegex(ValueError, "private"):
            installer.check_update(self.home, 11, pin)
        root.rmdir()
        root.symlink_to(self.home)
        with self.assertRaisesRegex(ValueError, "Unsafe"):
            installer.stage_update(self.home, self.new, pin)

    def test_invalid(self):
        self.plist("12", "wrong")
        self.rollback()
        self.plist("10")
        self.rollback()
        self.plist("12")
        self.failed = "signature"
        self.rollback()
        self.failed = "requirement"
        self.rollback()
        self.failed = ""
        (self.contents/"Resources/runtime/arm64/vijay-share").write_text("broken")
        self.rollback()

    def test_rollback(self):
        for self.failed in ("password", "trustedKeychain", "screen", "accessibility", "runtime"):
            self.rollback()
            self.assertTrue(self.observed)

    def test_view_only(self):
        self.previous_ax = False
        self.failed = "accessibility"
        self.install()
        self.assertTrue(self.observed)

    def test_lost_accessibility(self):
        self.failed = "accessibility"
        self.rollback()
        self.assertTrue(self.observed)

    def test_launcher_conflict(self):
        move = installer.rename_exclusive

        def race(source, destination):
            if destination == self.launch:
                self.launch.write_text("unrelated")
            move(source, destination)

        with patch.object(installer, "rename_exclusive", race):
            with self.assertRaises((ValueError, FileExistsError)):
                self.install()
        self.assertEqual(self.launch.read_text(), "unrelated")
        self.assertEqual((self.tx / "previous-launcher").read_text(), self.old)
        self.assertEqual(plistlib.loads((self.target/"Contents/Info.plist").read_bytes())["CFBundleVersion"], "11")
        self.launch.unlink()
        with patch.object(installer, "rename_exclusive", race):
            with self.assertRaises(FileExistsError):
                self.install()
        self.assertEqual(self.launch.read_text(), "unrelated")
        self.assertEqual((self.tx / "previous-launcher").read_text(), self.old)
        self.launch.unlink()
        self.plist("9")
        self.rollback()

    def test_replaced_recovery_source(self):
        move = installer.rename_exclusive
        failed = self.tx / "failed-previous-launcher"

        def race(source, destination):
            if destination == failed:
                source.rename(self.home / "displaced")
                source.write_text("unrelated")
            move(source, destination)

        self.failed = "runtime"
        with patch.object(installer, "rename_exclusive", race):
            with self.assertRaises(ValueError):
                self.install()
        for _ in range(2):
            self.assertEqual(failed.read_text(), "unrelated")
            self.assertEqual((self.tx / "previous-launcher").read_text(), self.old)
            with self.assertRaises(ValueError):
                self.install()

    def test_unknown_recovery_file(self):
        with patch.object(installer, "probe", side_effect=KeyboardInterrupt):
            with self.assertRaises(KeyboardInterrupt):
                self.install()
        extra = self.tx / "previous.app/unrelated"
        extra.write_text("preserve")
        with self.assertRaises(ValueError):
            self.install()
        self.assertEqual(extra.read_text(), "preserve")

    def test_success(self):
        self.install()
        self.assertTrue(self.observed)
        self.assertFalse(self.tx.exists())
        self.assertNotEqual(self.launch.read_text(), self.old)

    def test_interrupt(self):
        with patch.object(installer, "probe", side_effect=KeyboardInterrupt):
            with self.assertRaises(KeyboardInterrupt):
                self.install()
        self.plist("9")
        self.rollback()

    def test_unknown(self):
        self.plist("11", "unknown", self.target)
        self.rollback()
        self.assertIn(b"unknown", (self.target/"Contents/Info.plist").read_bytes())

    def test_untrusted_paths(self):
        self.launch.write_text("unrelated")
        with self.assertRaises(ValueError):
            self.install()
        self.assertEqual(self.launch.read_text(), "unrelated")
        self.launch.unlink()
        self.launch.symlink_to(self.home / "dangling")
        with self.assertRaises(ValueError):
            self.install()
        self.assertTrue(self.launch.is_symlink())
        self.launch.unlink()
        self.target.chmod(0o777)
        with self.assertRaises(ValueError):
            self.install()
        self.assertTrue(self.target.exists())

    def test_ticket(self):
        plist = self.contents / "Info.plist"
        info = plistlib.loads(plist.read_bytes())
        info["VGDeveloperTeam"] = "ABCD123456"
        plist.write_bytes(plistlib.dumps(info))
        self.failed = "ticket"
        with self.assertRaisesRegex(ValueError, "bad ticket"):
            installer.install(self.home, self.new, "ABCD123456")

    @unittest.skipUnless(os.getenv("VG_TEST_WORKER"), "requires the packaged worker")
    def test_worker_signal(self):
        worker = Path(os.environ["VG_TEST_WORKER"]).resolve()
        with subprocess.Popen([worker, "--stdio", "--demo"], cwd=self.home,
                              env=dict(HOME=str(self.home), TMPDIR=str(self.home), PATH="/usr/bin:/bin"),
                              stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                              start_new_session=True) as proc:
            try:
                self.assertTrue(select.select([proc.stdout], [], [], 30)[0])
                self.assertTrue(proc.stdout.readline().startswith(b"VG1 "))
                proc.terminate()
                _, errors = proc.communicate(timeout=10)
                self.assertEqual(proc.returncode, -signal.SIGTERM, errors)
            finally:
                if proc.poll() is None:
                    os.killpg(proc.pid, signal.SIGKILL)

    def test_release(self):
        result = subprocess.run(["bash", Path(__file__).with_name("build-mac.sh")],
                                env=dict(HOME=str(self.home), VG_RELEASE="1", PATH="/usr/bin:/bin"),
                                capture_output=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(b"VG_DEVELOPER_ID", result.stderr)


if __name__ == "__main__":
    unittest.main()
