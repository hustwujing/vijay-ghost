"""Single-user, same-volume installer. Journal both renames before touching live files."""
import ctypes
import fcntl
import hashlib
import json
import os
from pathlib import Path
import platform
import plistlib
import re
import shutil
import stat
import subprocess
import sys
import tempfile

NAME = "Vijay Ghost Desktop"
ID = "com.vghost.desktop"


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def output(*args):
    # Probe the signed app in its own GUI context. Direct child processes can
    # inherit Terminal's privacy attribution and report the wrong TCC grants.
    if (len(args) >= 2 and isinstance(args[0], Path) and args[1:] in (
            ("--check",), ("--readiness-json",), ("--authorize-upgrade",),
            ("--authorize-upgrade", "--retry-keychain"))):
        bundle = args[0].parents[2]
        require(args[0] == bundle / "Contents/MacOS" / NAME, "Unexpected probe executable")
        with tempfile.TemporaryDirectory() as directory:
            report = Path(directory) / "report"
            subprocess.run(["/usr/bin/open", "-n", "-W", "--stdout", report, bundle,
                            "--args", *args[1:]], check=True, timeout=240 if args[1] == "--authorize-upgrade" else 90)
            return report.read_text().strip()
    stderr = subprocess.STDOUT if "-r-" in args else subprocess.PIPE
    return subprocess.check_output(args, stderr=stderr, text=True, timeout=90).strip()


def requirement(pin):
    if re.fullmatch("[A-Z0-9]{10}", pin):
        return (f'identifier "{ID}" and anchor apple generic and '
                'certificate leaf[field.1.2.840.113635.100.6.1.13] exists and '
                f'certificate leaf[subject.OU] = "{pin}"')
    require(re.fullmatch("[A-F0-9]{40}", pin), "Invalid signing fingerprint")
    return f'identifier "{ID}" and certificate leaf = H"{pin}"'


def safe(path):
    info = path.lstat()
    require(info.st_uid == os.getuid() and not info.st_mode & 0o022 and
            (stat.S_ISDIR(info.st_mode) or stat.S_ISREG(info.st_mode)),
            f"Unsafe owner, permissions or file type: {path}")


def tree(path):
    safe(path)
    if path.is_dir():
        for child in path.iterdir():
            tree(child)


def verify(app, pin, candidate):
    tree(app)
    contents = app / "Contents"
    info = plistlib.loads((contents / "Info.plist").read_bytes())
    require(info["CFBundleIdentifier"] == ID and info["CFBundleExecutable"] == NAME,
            "Unknown application")
    version = info["CFBundleVersion"]
    require(re.fullmatch("[0-9]+", version), "Invalid build number")
    dr = requirement(pin)
    signing = ["/usr/bin/codesign", "--verify", "--strict", "--all-architectures"]
    output(*signing, "--deep", "-R=" + dr, app)
    if not candidate:
        return int(version)
    # Compare the embedded DR with our own compiled expression, independently of -R.
    release = len(pin) == 10
    if release:
        require(info.get("VGDeveloperTeam") == pin, "Unexpected Developer ID team")
        output("/usr/bin/xcrun", "stapler", "validate", app)
        output("/usr/sbin/spctl", "--assess", "--type", "execute", app)
    else:
        require("VGDeveloperTeam" not in info, "Wrong signing mode")
    runtime = contents / "Resources/runtime"
    manifest = json.loads((runtime / "runtime-manifest.json").read_bytes())
    arches = {"arm64", "x86_64"}
    if not release and os.getenv("VG_LOCAL_DEVELOPMENT") == "1":
        arches = {platform.machine()}
    require(manifest["v"] == 1 and set(manifest["workers"]) == arches and
            (runtime / "probe-supervisor.pl").is_file(), "Invalid runtime manifest")
    expected = output("/usr/bin/csreq", "-r", "=" + dr, "-t")
    for arch in arches:
        worker = runtime / arch / "vijay-share"
        require(os.access(worker, os.X_OK) and output("/usr/bin/lipo", "-archs", worker) == arch
                and hashlib.sha256(worker.read_bytes()).hexdigest() == manifest["workers"][arch],
                f"Invalid {arch} runtime")
        output(*signing, "-R=" + dr.split(" and ", 1)[1], worker)
        description = output("/usr/bin/codesign", "-d", "--arch", arch, "-r-", app)
        require(("designated => " + expected) in description.splitlines(), "Unexpected designated requirement")
    return int(version)


def check_permissions(app):
    check = output(app / "Contents/MacOS" / NAME, "--check")
    match = re.search(r"^screen=(true|false) accessibility=(true|false)(?:\s|$)", check, re.M)
    require(match, "Invalid --check")
    return match.groups()


def probe(app, prior):
    exe = app / "Contents/MacOS" / NAME
    screen, accessibility = check_permissions(app)
    optional = set()
    if prior is None:
        optional.update(("password", "trustedKeychain", "screen", "accessibility"))
    elif prior[1] == "false":
        optional.add("accessibility")
    rows = json.loads(output(exe, "--readiness-json"))
    states = {row["item"]: row["state"] for row in rows}
    require(len(states) == len(rows), "Duplicate readiness result")
    for attempt in range(2):
        if prior is None or os.environ.get("VG_INTERACTIVE_UPGRADE") != "1":
            break
        if not any(states.get(k) == "ACTION" for k in ("password", "trustedKeychain")):
            break
        if not all(states.get(k) == "PASS" for k in ("install", "launcher", "runtime", "screen")):
            break
        extra = ("--retry-keychain",) if attempt else ()
        require(output(exe, "--authorize-upgrade", *extra) == "authorized", "Keychain approval cancelled")
        # One-time access is insufficient. Verify again in a fresh, non-interactive process.
        rows = json.loads(output(exe, "--readiness-json"))
        states = {row["item"]: row["state"] for row in rows}
        require(len(states) == len(rows), "Duplicate readiness result")
    for key in ("install", "launcher", "runtime", "screen", "accessibility", "password", "trustedKeychain"):
        require(states.get(key) == "PASS" or (key in optional and states.get(key) == "ACTION"),
                "Readiness failed for " + key)
    if prior is not None:
        require(screen == "true" and (prior[1] == "false" or accessibility == "true"), "TCC check failed")


def rename_exclusive(source, destination):
    # Darwin renamex_np with RENAME_EXCL fails atomically if destination exists.
    rename = ctypes.CDLL(None, use_errno=True).renamex_np
    rename.argtypes = [ctypes.c_char_p, ctypes.c_char_p, ctypes.c_uint]
    if rename(os.fsencode(source), os.fsencode(destination), 0x00000004):
        error = ctypes.get_errno()
        raise OSError(error, os.strerror(error), destination)


def inode(path):
    return path.lstat().st_ino if os.path.lexists(path) else None


def inventory(path):
    tree(path)
    return {str(p.relative_to(path)): inode(p) for p in [path, *path.rglob("*")]}


def audit(tx, records):
    # A partial transaction may have moved entries out, never added unknown entries.
    allowed = {".": records["root"], "journal": records["journal"],
               ".local": records["local"], ".local/bin": records["bin"]}
    for name, item in records["moves"].items():
        for base, snapshot in ((name, item["old"]), ("failed-" + name, item["new"]),
                               (item["stage"], item["new"])):
            for relative, number in snapshot.items():
                allowed[str(Path(base) / relative)] = number
    require(inventory(tx).items() <= allowed.items(), "Recovery contents changed")


def recover(tx, targets):
    if not inode(tx):
        return
    tree(tx)
    require(tx.stat().st_mode & 0o777 == 0o700, "Recovery directory must be private")
    journal = tx / "journal"
    require(journal.is_file(), "Unknown recovery directory")
    records = json.loads(journal.read_bytes())
    require(set(records["moves"]) == {b for _, b in targets}, "Unknown recovery journal")
    audit(tx, records)
    for target, backup in targets:
        item = records["moves"][backup]
        old, new = item["old"].get("."), item["new"]["."]
        failed = tx / ("failed-" + backup)
        saved = tx / backup
        require(type(new) is int and new > 0, "Invalid recovery entry")
        if inode(target) == new:
            require(inventory(target) == item["new"], "Changed recovery source")
            rename_exclusive(target, failed)
            require(inventory(failed) == item["new"], "Recovery source replaced")
        if inode(saved):
            require(inode(saved) == old and inode(target) is None, "Recovery conflict")
            require(inventory(saved) == item["old"], "Changed backup")
            rename_exclusive(saved, target)
            require(inventory(target) == item["old"], "Backup replaced")
        require(inode(target) == old, "Recovery destination changed")
    audit(tx, records)
    shutil.rmtree(tx)


def updates(home, create=False):
    safe(home)
    root = home / "Library/Application Support" / NAME / "Updates"
    for folder in (root.parents[2], root.parents[1], root.parent, root):
        if create:
            folder.mkdir(mode=0o700, exist_ok=True)
        elif inode(folder) is None:
            return None
        safe(folder)
    require(root.stat().st_mode & 0o777 == 0o700, "Updates must be private")
    return root


def short_version(app):
    value = plistlib.loads((app / "Contents/Info.plist").read_bytes())["CFBundleShortVersionString"]
    require(re.fullmatch(r"[0-9]{1,9}(?:[.][0-9]{1,9}){2}", value), "Invalid release version")
    return value


def stage_update(home, source, pin):
    current = home / "Applications" / (NAME + ".app")
    previous = verify(current, pin, False)
    root = updates(home, create=True)
    tree(source)
    with tempfile.TemporaryDirectory(dir=root) as work:
        staged = Path(work) / "candidate.app"
        subprocess.run(["/usr/bin/ditto", source, staged], check=True)
        version = verify(staged, pin, True)
        short_version(staged)
        require(previous < version < 10**18, "Build number must increase")
        target = root / f"{version}.app"
        rename_exclusive(staged, target)
        return target


def check_update(home, current, pin):
    root = updates(home)
    if not root:
        return None
    builds = [int(p.stem) for p in root.iterdir() if re.fullmatch(r"[1-9][0-9]{0,17}[.]app", p.name)]
    newest = max(builds, default=0)
    if newest <= current:
        return None
    app = home / "Applications" / (NAME + ".app")
    require(verify(app, pin, False) == current, "Installed application changed")
    candidate = root / f"{newest}.app"
    require(verify(candidate, pin, True) == newest, "Staged build mismatch")
    return {"build": newest, "version": short_version(candidate)}


def apply_update(home, current, build, version, pin):
    root = updates(home)
    require(root and 0 < current < build < 10**18, "Invalid update")
    install(home, root / f"{build}.app", pin, approved=(current, build, version))


def install(home, source, pin, approved=None):
    safe(home)
    apps = home / "Applications"
    local = home / ".local"
    for folder in (apps, local, local / "bin"):
        folder.mkdir(exist_ok=True)
        safe(folder)
        require(folder.stat().st_dev == apps.stat().st_dev, "Different install volumes")
    app = apps / (NAME + ".app")
    launcher = local / "bin/vijay-desktop"
    targets = [(app, "previous.app"), (launcher, "previous-launcher")]
    tx = apps / ".vijay-recovery"
    fd = os.open(apps, os.O_RDONLY)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        recover(tx, targets)
        old = {b: inode(p) for p, b in targets}
        if inode(launcher):
            safe(launcher)
            require(launcher.read_bytes().startswith(b"#!/bin/bash\n# Vijay Ghost Desktop launcher\n"),
                    "Unknown launcher")
        previous = verify(app, pin, False) if inode(app) else None
        tree(source)
        with tempfile.TemporaryDirectory(dir=apps) as work:
            staging = Path(work) / "stage"
            staging.mkdir(mode=0o700)
            new = staging / "candidate.app"
            subprocess.run(["/usr/bin/ditto", source, new], check=True)
            version = verify(new, pin, True)
            require(previous is None or version > previous, "Build number must increase")
            if approved is not None:
                require(approved == (previous, version, short_version(new)), "Approved update changed")
            subprocess.run(["/bin/bash", Path(__file__).with_name("install-launcher.sh")],
                           env=dict(HOME=str(staging), PATH="/usr/bin:/bin"), check=True)
            prior = check_permissions(app) if previous is not None else None
            staged = [new, staging / ".local/bin/vijay-desktop"]
            moves = {b: dict(old=inventory(p) if old[b] else {}, new=inventory(s),
                             stage=str(s.relative_to(staging)))
                     for (p, b), s in zip(targets, staged)}
            journal = staging / "journal"
            journal.touch()
            records = dict(moves=moves, root=inode(staging), journal=inode(journal),
                           local=inode(staging / ".local"), bin=inode(staging / ".local/bin"))
            journal.write_text(json.dumps(records))
            rename_exclusive(staging, tx)
        try:
            staged = [tx / "candidate.app", tx / ".local/bin/vijay-desktop"]
            for (target, backup), candidate in zip(targets, staged):
                require(inode(target) == old[backup], "Destination changed")
                if old[backup]:
                    rename_exclusive(target, tx / backup)
                    require(inode(tx / backup) == old[backup], "Backup changed")
                rename_exclusive(candidate, target)
                require(inventory(target) == moves[backup]["new"], "Candidate changed")
            probe(app, prior)
            audit(tx, records)
            for target, backup in targets:
                require(inventory(target) == moves[backup]["new"], "Installed files changed")
                if old[backup]:
                    require(inventory(tx / backup) == moves[backup]["old"], "Backup changed")
            # Atomic commit point. A crash during cleanup cannot trigger partial rollback.
            with tempfile.TemporaryDirectory(dir=apps) as cleanup:
                rename_exclusive(tx, Path(cleanup) / "committed")
        except Exception:
            recover(tx, targets)
            raise
    finally:
        os.close(fd)


if __name__ == "__main__":
    try:
        home = Path.home()
        if os.getenv("VG_RELEASE") == "1":
            pin = os.getenv("VG_TEAM_ID", "")
            require(len(pin) == 10, "Set VG_TEAM_ID to the trusted Developer ID team")
        else:
            print("Development only", file=sys.stderr)
            fingerprint = home / "Library/Application Support" / NAME / "signing.sha1"
            safe(fingerprint)
            pin = fingerprint.read_text().strip()
            require(len(pin) == 40, "Invalid local certificate fingerprint")
        requirement(pin)
        args = sys.argv[1:]
        if len(args) == 2 and args[0] == "--stage-update":
            print(stage_update(home, Path(args[1]).absolute(), pin))
        elif len(args) == 2 and args[0] == "--check-update":
            print(json.dumps(check_update(home, int(args[1]), pin) or {}))
        elif len(args) == 4 and args[0] == "--apply-update":
            apply_update(home, int(args[1]), int(args[2]), args[3], pin)
        else:
            require(len(args) == 1, "Usage: install-app.sh candidate.app")
            install(home, Path(args[0]).absolute(), pin)
    except (ValueError, OSError, KeyError, TypeError, subprocess.SubprocessError) as error:
        sys.exit(f"Installation failed: {error}")
