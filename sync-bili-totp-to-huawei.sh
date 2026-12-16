#!/usr/bin/env bash
# Secrets travel only through Python memory and adb stdin, never shell arguments.
set +x
set -eu
if ! command -v python3 >/dev/null 2>&1; then
    echo '错误：需要本机 Python 3。' >&2
    exit 1
fi
exec python3 - "$@" <<'PY'
import argparse
import base64
import hashlib
import hmac
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import struct
import subprocess
import sys
import time


def fail(message):
    print('错误：' + message, file=sys.stderr)
    raise SystemExit(1)


def code(payload, timestamp):
    secret = payload['secret']
    key = base64.b32decode(secret + '=' * ((8 - len(secret) % 8) % 8), casefold=True)
    digest = hmac.new(key, struct.pack('>Q', timestamp // int(payload.get('period', 30))),
                      getattr(hashlib, payload.get('algorithm', 'SHA1').lower())).digest()
    offset = digest[-1] & 15
    number = struct.unpack('>I', digest[offset:offset + 4])[0] & 0x7fffffff
    digits = int(payload.get('digits', 6))
    return str(number % (10 ** digits)).zfill(digits)


PHONE_PROGRAM = r'''
import contextlib, io, json, os, runpy, tempfile
base = '/data/data/com.termux/files/home/.config/bili-totp'
path = base + '/secrets.json'
cli_path = '/data/data/com.termux/files/home/.local/bin/bili-totp'
account = p['account']
backup = None
staged = None
try:
    if not os.path.isfile(cli_path):
        raise ValueError('cli_missing')
    if os.path.islink(base) or os.path.islink(path):
        raise ValueError('unsafe_path')
    old_bytes = None
    if os.path.exists(path):
        with open(path, 'rb') as f:
            old_bytes = f.read()
    old = json.loads(old_bytes) if old_bytes is not None else {}
    if not isinstance(old, dict):
        raise ValueError('invalid_store')
    with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
        cli = runpy.run_path(cli_path, run_name='bili_totp_sync')
        candidate_ok = all(cli['generate_code'](p['payload'], t)[0] == expected
                           for t, expected in zip(p['times'], p['codes']))
    if not candidate_ok:
        raise ValueError('cli_mismatch')
    same = old.get(account) == p['payload']
    if p['check'] and not same:
        print(json.dumps({'ok': False, 'reason': 'mismatch'}))
    else:
        if not same:
            os.makedirs(base, mode=0o700, exist_ok=True)
            if old_bytes is not None:
                fd, backup = tempfile.mkstemp(prefix='secrets.before-mac-migration-', suffix='.json', dir=base)
                with os.fdopen(fd, 'wb') as f:
                    f.write(old_bytes)
                    f.flush()
                    os.fsync(f.fileno())
            new = dict(old)
            new[account] = p['payload']
            fd, staged = tempfile.mkstemp(prefix='.secrets-update-', suffix='.json', dir=base)
            with os.fdopen(fd, 'w') as f:
                json.dump(new, f, separators=(',', ':'))
                f.flush()
                os.fsync(f.fileno())
            # Abort if another process changed the store while preparing this update.
            current = None
            if os.path.exists(path):
                with open(path, 'rb') as f:
                    current = f.read()
            if current != old_bytes:
                raise ValueError('concurrent_update')
            os.replace(staged, path)
            staged = None
        with open(path) as f:
            actual = json.load(f)
        with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            stored = cli['secret_get'](account)
            otp_ok = all(cli['generate_code'](stored, t)[0] == expected
                         for t, expected in zip(p['times'], p['codes']))
        other_ok = {k:v for k,v in actual.items() if k != account} == {k:v for k,v in old.items() if k != account}
        permissions_ok = (os.stat(path).st_mode & 0o777) == 0o600
        ok = actual.get(account) == p['payload'] and stored == p['payload'] and otp_ok and other_ok and permissions_ok
        print(json.dumps({'ok': ok, 'updated': not same, 'backup': backup,
                          'parameters_match': actual.get(account) == p['payload'],
                          'otp_two_windows_match': otp_ok, 'other_accounts_preserved': other_ok,
                          'private_permissions_ok': permissions_ok}))
except BaseException:
    print(json.dumps({'ok': False, 'reason': 'phone_validation_failed'}))
finally:
    if staged is not None:
        os.unlink(staged)
'''


def main():
    parser = argparse.ArgumentParser(description='经 USB 将本机 bili-totp 同步到华为独立 Termux；不输出密钥或验证码。')
    parser.add_argument('--check', action='store_true', help='只读检查，不修改手机凭据或生成备份')
    parser.add_argument('--serial', default='2MH0224C24059176', help='华为 USB 序列号（拒绝模拟器与网络地址）')
    parser.add_argument('--account', default='wujing03', help='本机 bili-totp 账号（默认 wujing03）')
    args = parser.parse_args()
    if not re.fullmatch(r'[A-Za-z0-9]{6,64}', args.serial):
        fail('序列号必须是实体手机 USB 序列号，不能是模拟器或网络地址。')
    if not re.fullmatch(r'[A-Za-z0-9_.@-]{1,128}', args.account):
        fail('账号格式无效。')
    home = Path.home()
    candidates = [shutil.which('adb')]
    for root in [os.environ.get('ANDROID_HOME'), os.environ.get('ANDROID_SDK_ROOT'),
                 home / 'Library/Android/sdk', home / 'Android/Sdk']:
        if root:
            candidates.append(str(Path(root) / 'platform-tools/adb'))
    candidates.append(str(home / 'platform-tools/adb'))
    adb = next((p for p in candidates if p and os.path.isfile(p) and os.access(p, os.X_OK)), None)
    if not adb:
        fail('找不到 adb，请安装 Android platform-tools 或加入 PATH。')

    def run(arguments, data=None):
        return subprocess.run([adb, '-s', args.serial] + arguments, input=data,
                              capture_output=True, timeout=30)

    state = run(['get-state'])
    if state.returncode or state.stdout.strip() != b'device':
        fail('华为手机未连接或未授权；请连接 USB 并在手机允许 USB 调试。')
    manufacturer = run(['shell', 'getprop', 'ro.product.manufacturer'])
    if manufacturer.returncode or manufacturer.stdout.strip().lower() != b'huawei':
        fail('指定设备不是已确认的华为手机，已停止。')
    source = home / '.config/bili-totp/secrets.json'
    try:
        with source.open() as f:
            payload = json.load(f)[args.account]
        if not isinstance(payload, dict) or not re.fullmatch(r'[A-Za-z2-7]+=*', payload['secret']):
            raise ValueError()
        if int(payload.get('period', 30)) <= 0 or not 6 <= int(payload.get('digits', 6)) <= 10:
            raise ValueError()
        if payload.get('algorithm', 'SHA1').upper() not in ('SHA1', 'SHA256', 'SHA512'):
            raise ValueError()
        timestamp = int(time.time())
        times = [timestamp, timestamp + int(payload.get('period', 30))]
        codes = [code(payload, t) for t in times]
    except Exception:
        fail('本机凭据文件不存在、账号未配置或 TOTP 参数无效。')
    request = dict(program=PHONE_PROGRAM, account=args.account, payload=payload,
                   times=times, codes=codes, check=args.check)
    remote = ['run-as', 'com.termux', '/data/data/com.termux/files/usr/bin/env',
              'HOME=/data/data/com.termux/files/home', '/data/data/com.termux/files/usr/bin/python3',
              '-c', 'import json,sys; p=json.load(sys.stdin); exec(p["program"])']
    response = run(['shell', '-T', shlex.join(remote)], json.dumps(request).encode())
    try:
        report = json.loads(response.stdout)
    except Exception:
        fail('无法运行独立 Termux：请检查 com.termux 的 run-as、Python 与 bili-totp 安装。')
    if response.returncode or report.get('ok') is not True:
        if report.get('reason') == 'mismatch':
            fail('只读校验不一致；执行不带 --check 的命令同步。')
        fail('手机凭据或 CLI 校验失败；未输出敏感详情。如发生更新，旧凭据保留于手机私有备份。')
    label = '只读校验通过' if args.check else ('同步完成' if report.get('updated') else '内容一致，已跳过写入和备份')
    print(label + '。')
    for key in ['parameters_match', 'otp_two_windows_match', 'other_accounts_preserved', 'private_permissions_ok']:
        print(key + '=' + str(report.get(key) is True).lower())
    if report.get('backup'):
        print('手机私有备份：' + report['backup'])


try:
    main()
except subprocess.TimeoutExpired:
    fail('USB 命令超时；请检查连接。若写入已发生，重试会校验并跳过重复同步。')
except KeyboardInterrupt:
    fail('已中止。')
except Exception:
    fail('同步失败；敏感错误详情已隐藏。')
PY
