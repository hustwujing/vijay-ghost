#!/usr/bin/env python3
"""Synthetic integration tests; fake adb executes the real phone program locally."""
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / 'sync-bili-totp-to-huawei.sh'
SEED = 'JBSWY3DPEHPK3PXP'
PAYLOAD = {'secret': SEED, 'digits': 6, 'period': 30, 'algorithm': 'SHA1'}

FAKE = '''#!/usr/bin/env python3
import json, os, pathlib, sys
args = sys.argv[1:]
assert args[:2] == ['-s', '2MH0224C24059176']
if args[2:] == ['get-state']:
    print(os.environ.get('FAKE_STATE', 'device')); sys.exit()
if args[2:] == ['shell', 'getprop', 'ro.product.manufacturer']:
    print('HUAWEI'); sys.exit()
assert args[2:4] == ['shell', '-T']
request = json.load(sys.stdin)
assert request['payload']['secret'] not in ' '.join(args)
assert all(otp not in ' '.join(args) for otp in request['codes'])
p = request
program = p['program'].replace('/data/data/com.termux/files/home', os.environ['PHONE_HOME'])
exec(program)
'''
CLI = '''import json, os, base64, hmac, hashlib, struct
def secret_get(account):
    with open(os.path.join(os.environ['PHONE_HOME'], '.config/bili-totp/secrets.json')) as f:
        return json.load(f)[account]
def generate_code(p, now=None):
    key = base64.b32decode(p['secret'])
    digest = hmac.new(key, struct.pack('>Q', int(now // p['period'])), hashlib.sha1).digest()
    offset = digest[-1] & 15
    return str((struct.unpack('>I', digest[offset:offset+4])[0] & 0x7fffffff) % 10**p['digits']).zfill(p['digits']), 0
'''

class SyncTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.home = Path(self.tmp.name)
        self.phone = self.home / 'phone'
        self.local = self.home / '.config/bili-totp/secrets.json'
        self.dest = self.phone / '.config/bili-totp/secrets.json'
        for p in [self.local, self.dest]:
            p.parent.mkdir(parents=True)
        self.local.write_text(json.dumps({'wujing03': PAYLOAD}))
        self.old = {'other': {'secret': 'OTHER'}, 'wujing03': dict(PAYLOAD, secret='GEZDGNBVGY3TQOJQ')}
        self.dest.write_text(json.dumps(self.old))
        self.dest.chmod(0o600)
        cli = self.phone / '.local/bin/bili-totp'
        cli.parent.mkdir(parents=True)
        cli.write_text(CLI)
        adb = self.home / 'adb'
        adb.write_text(FAKE)
        adb.chmod(0o700)
        self.env = dict(os.environ, HOME=str(self.home), PHONE_HOME=str(self.phone), PATH=str(self.home)+os.pathsep+os.environ['PATH'])

    def run_script(self, *args):
        self.assertTrue(SCRIPT.exists(), 'sync script must exist')
        result = subprocess.run(['bash', str(SCRIPT), *args], env=self.env, capture_output=True, text=True)
        self.assertNotIn(SEED, result.stdout + result.stderr)
        self.assertFalse(re.search(r'\b\d{6}\b', result.stdout + result.stderr), 'OTP must never be printed')
        return result

    def test_update_backup_preserves_other_accounts_and_second_run_is_noop(self):
        result = self.run_script()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(self.dest.read_text()), {'other': {'secret': 'OTHER'}, 'wujing03': PAYLOAD})
        backups = list(self.dest.parent.glob('secrets.before-mac-migration-*.json'))
        self.assertEqual(len(backups), 1)
        self.assertEqual(json.loads(backups[0].read_text()), self.old)
        for p in [self.dest, backups[0]]:
            self.assertEqual(p.stat().st_mode & 0o777, 0o600)
        before = self.dest.stat().st_mtime_ns
        self.assertEqual(self.run_script().returncode, 0)
        self.assertEqual(self.dest.stat().st_mtime_ns, before)
        self.assertEqual(len(list(self.dest.parent.glob('secrets.before-*'))), 1)

    def test_check_mismatch_never_writes(self):
        original = self.dest.read_bytes()
        self.assertNotEqual(self.run_script('--check').returncode, 0)
        self.assertEqual(self.dest.read_bytes(), original)
        self.assertEqual(len(list(self.dest.parent.glob('secrets.before-*'))), 0)

    def test_check_matches_without_backup(self):
        self.dest.write_text(self.local.read_text())
        self.assertEqual(self.run_script('--check').returncode, 0)
        self.assertEqual(len(list(self.dest.parent.glob('secrets.before-*'))), 0)

    def test_bad_device_account_or_unavailable_phone_fails_without_writes(self):
        for args in [('--serial', 'emulator-5554'), ('--account', 'x;echo hi')]:
            self.assertNotEqual(self.run_script(*args).returncode, 0)
        self.env['FAKE_STATE'] = 'unauthorized'
        self.assertNotEqual(self.run_script().returncode, 0)
        self.assertEqual(json.loads(self.dest.read_text()), self.old)

    def test_corrupt_destination_is_not_overwritten(self):
        self.dest.write_text('{broken')
        self.assertNotEqual(self.run_script().returncode, 0)
        self.assertEqual(self.dest.read_text(), '{broken')

    def test_missing_or_incompatible_cli_never_writes(self):
        cli = self.phone / '.local/bin/bili-totp'
        cli.unlink()
        self.assertNotEqual(self.run_script().returncode, 0)
        cli.write_text(CLI + '\ndef generate_code(p, now=None): return "bad", 0\n')
        self.assertNotEqual(self.run_script().returncode, 0)
        self.assertEqual(json.loads(self.dest.read_text()), self.old)
        self.assertEqual(len(list(self.dest.parent.glob('secrets.before-*'))), 0)

    def test_missing_account_never_writes(self):
        self.assertNotEqual(self.run_script('--account', 'absent').returncode, 0)
        self.assertEqual(json.loads(self.dest.read_text()), self.old)

    def test_help_does_not_need_a_phone(self):
        self.env['FAKE_STATE'] = 'unauthorized'
        result = self.run_script('--help')
        self.assertEqual(result.returncode, 0)
        self.assertIn('--check', result.stdout)

if __name__ == '__main__':
    unittest.main()
