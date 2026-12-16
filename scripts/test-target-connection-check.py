#!/usr/bin/env python3
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

HELPER = Path(__file__).resolve().parents[1] / 'app/src/main/assets/mobile-relay/bin/target-connection-check'


class ConnectionCheckTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.config = self.root / 'config/mobile-relay/targets/mac.conf'
        self.config.parent.mkdir(parents=True)
        self.config.write_text('Host target\n  HostName 10.23.146.33\n')
        self.bin = self.root / 'bin'
        self.bin.mkdir()
        ssh = self.bin / 'ssh'
        ssh.write_text('#!' + sys.executable + '\n' + '''import json, os, subprocess, sys, time
from pathlib import Path
root = Path(os.environ['MOBILE_RELAY_ROOT'])
(root / 'args').write_text(json.dumps(sys.argv[1:]))
if os.environ.get('FAKE_HANG') == '1':
    child = subprocess.Popen([sys.executable, '-c', 'import time; time.sleep(60)'])
    (root / 'child').write_text(str(child.pid))
    time.sleep(60)
print(os.environ.get('FAKE_ERROR', ''), file=sys.stderr)
sys.exit(255)
''')
        ssh.chmod(0o700)
        self.env = dict(os.environ, MOBILE_RELAY_ROOT=str(self.root), PATH=str(self.bin) + os.pathsep + os.environ['PATH'])

    def run_check(self, error='', config=None, hang=False):
        env = dict(self.env, FAKE_ERROR=error, FAKE_HANG='1' if hang else '0')
        return subprocess.run([sys.executable, str(HELPER), str(config or self.config)], env=env,
                              capture_output=True, text=True, timeout=16)

    def test_classifies_without_disclosing_raw_errors_or_sending_credentials(self):
        cases = [
            ('channel 0: open failed: connect failed: Connection refused', '未监听', '远程登录'),
            ('Connection timed out', 'VPN', '路由'),
            ('No route to host', 'VPN', '路由'),
            ('Network is unreachable', 'VPN', '路由'),
            ('open failed: administratively prohibited: open failed', 'Relay 转发策略', '管理员'),
            ('Permission denied (publickey,password).', 'SSH 可达', '账号'),
            ('Connection closed by UNKNOWN port 65535', '无法确定', '上方'),
        ]
        for error, expected, detail in cases:
            with self.subTest(error=error):
                result = self.run_check(error + ' PRIVATE-ERROR-CONTENT')
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertIn(expected, result.stdout)
                self.assertIn(detail, result.stdout)
                self.assertIn('经 Relay', result.stdout)
                self.assertIn('不是手机直连', result.stdout)
                self.assertNotIn('PRIVATE-ERROR-CONTENT', result.stdout + result.stderr)
                if 'VPN' in expected:
                    self.assertNotIn('未监听', result.stdout)
        args = json.loads((self.root / 'args').read_text())
        self.assertEqual(['-F', str(self.config), '-S', 'none'], args[:4])
        for option in ['BatchMode=yes', 'PubkeyAuthentication=no', 'PasswordAuthentication=no',
                       'KbdInteractiveAuthentication=no', 'PreferredAuthentications=none',
                       'ControlMaster=no', 'ControlPath=none', 'ConnectTimeout=5']:
            self.assertIn(option, args)
        self.assertEqual(['target', 'true'], args[-2:])
        self.assertEqual('', result.stderr)

    def test_rejects_paths_outside_target_configs_without_running_ssh(self):
        outside = self.root / 'outside.conf'
        outside.write_text('Host target')
        for candidate in [outside, self.config.parent / '../other.conf']:
            self.assertEqual(2, self.run_check(config=candidate).returncode)
        link = self.config.parent / 'linked.conf'
        link.symlink_to(outside)
        self.assertEqual(2, self.run_check(config=link).returncode)
        self.assertFalse((self.root / 'args').exists())

    def test_timeout_kills_proxy_process_group(self):
        result = self.run_check(hang=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn('超时', result.stdout)
        pid = (self.root / 'child').read_text()
        status = subprocess.run(['ps', '-o', 'stat=', '-p', pid], capture_output=True, text=True)
        self.assertTrue(not status.stdout.strip() or status.stdout.strip().startswith('Z'), status.stdout)


if __name__ == '__main__':
    unittest.main()
