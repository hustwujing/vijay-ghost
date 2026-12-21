"""Stage an already release-signed arm64 APK in the local user's SFTP directory."""
import argparse
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

PIN = 'a8fc6776c9788084249fef8a87a093a98a57bc9390c9d96048de70c908eb66a2'
ROOT = Path.home()/'.local/share/vijay-ghost/updates/android'


def validate(badging, signers):
    if signers != [PIN]:
        raise ValueError('签名不匹配，请使用原正式签名')
    package = re.match(r"package: name='com\.vghost' versionCode='(\d+)' versionName='([0-9][a-zA-Z0-9.+-]{0,79})'", badging)
    if not package or not re.search(r"^native-code: .*'arm64-v8a'", badging, re.M) or 'application-debuggable' in badging:
        raise ValueError('需要正式版 com.vghost arm64 APK')
    return int(package[1]), package[2]


def inspect_apk(apk):
    sdk = Path(os.getenv('ANDROID_HOME', Path.home()/'Library/Android/sdk'))
    tools = Path(os.getenv('ANDROID_BUILD_TOOLS', sdk/'build-tools/36.0.0'))
    cert = subprocess.check_output([tools/'apksigner', 'verify', '--print-certs', apk], text=True)
    signers = re.findall(r'^Signer #\d+ certificate SHA-256 digest: ([a-f0-9]+)', cert, re.M)
    info = subprocess.check_output([tools/'aapt', 'dump', 'badging', apk], text=True)
    return validate(info, signers)


def publish(src, folder, notes):
    if len(notes.encode('utf-16-le')) > 4000 or not notes.strip():
        raise ValueError('请提供 1 到 2000 字的更新说明')
    folder.mkdir(mode=0o700, parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=folder) as tmp, (folder/'.lock').open('a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        apk = Path(tmp)/'release.apk'
        shutil.copyfile(src, apk)
        apk.chmod(0o600)
        size = apk.stat().st_size
        if not 0 < size <= 512*1024*1024:
            raise ValueError('安装包大小异常')
        code, name = inspect_apk(apk)
        latest = folder/'latest.json'
        previous = json.loads(latest.read_text())['code'] if latest.exists() else 13
        if not max(13, previous) < code <= 2100000000:
            raise ValueError('构建号必须高于当前版本')
        digest = hashlib.sha256()
        with apk.open('rb') as stream:
            for chunk in iter(lambda: stream.read(1024*1024), b''):
                digest.update(chunk)
        sha = digest.hexdigest()
        item = dict(code=code, name=name, sha256=sha, size=size, notes=notes)
        manifest = Path(tmp)/'latest.json'
        manifest.write_text(json.dumps(item, ensure_ascii=False), encoding='utf-8')
        manifest.chmod(0o600)
        apk.replace(folder/(sha+'.apk'))
        manifest.replace(latest)
        return latest


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', type=Path)
    parser.add_argument('--notes', required=True)
    args = parser.parse_args()
    try:
        print(publish(args.apk, ROOT, args.notes))
    except (ValueError, OSError, subprocess.CalledProcessError) as exc:
        parser.error(str(exc))
