#!/usr/bin/env python3
"""Exercise real Expect dialogues with a deterministic local SSH stand-in."""
import os
import pathlib
import pty
import select
import subprocess
import tempfile
import time
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
BIN = ROOT / 'app/src/main/assets/mobile-relay/bin'

FAKE_SSH = '''#!/usr/bin/env python3
import os, sys, termios, time
mode = os.environ.get('TEST_MODE', 'success')
if '-O' in sys.argv:
    sys.exit(1 if mode == 'missing-master' else 0)
if mode == 'network': sys.exit(255)
if '-tt' in sys.argv:
    if mode == 'early-eof': sys.exit(1)
    if mode == 'silent': time.sleep(3); sys.exit(0)
    print('欢迎使用哔哩哔哩科技堡垒机平台', flush=True)
    time.sleep(.1)
    prompt = '\\x1b[33mtester\\x1b[0m\\x1b[37m@\\x1b[0m\\x1b[32mrelay\\x1b[0m -> '
    print(prompt, end='', flush=True)
    command = sys.stdin.readline().strip()
    if command != 's dev-01': sys.exit(90)
    if mode == 'returned-menu':
        print('No matching host', flush=True)
        print(prompt, end='', flush=True)
        time.sleep(3); sys.exit(0)
    print('TARGET_READY', flush=True)
    command = sys.stdin.readline().strip()
    print('USER_INPUT=' + command, flush=True)
    sys.exit(0)
attrs = termios.tcgetattr(0); attrs[3] &= ~termios.ECHO; termios.tcsetattr(0, termios.TCSANOW, attrs)
print('Password: ', end='', flush=True)
password = sys.stdin.readline().strip()
if password != 'test-password': sys.exit(91)
if mode == 'reject':
    print('Permission denied', flush=True); sys.exit(255)
print('Vcode: ', end='', flush=True)
if sys.stdin.readline().strip() != '123456': sys.exit(92)
if mode == 'otp-reject':
    print('Vcode: ', end='', flush=True); time.sleep(1); sys.exit(255)
if mode == 'password-reject-after-otp':
    print('Incorrect password', flush=True); sys.exit(255)
if mode == 'ambiguous-reject-after-otp':
    print('Permission denied', flush=True); sys.exit(255)
sys.exit(0)
'''

class RelayDialogueTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.path = pathlib.Path(self.tmp.name)
        self.executable('ssh', FAKE_SSH)
        self.totp = self.executable('totp', '#!/bin/sh\nprintf 123456\n')
        self.env = dict(os.environ, PATH=str(self.path) + os.pathsep + os.environ['PATH'])

    def executable(self, name, text):
        path = self.path / name
        path.write_text(text)
        path.chmod(0o700)
        return path

    def test_login_and_failure_categories_without_secret_output(self):
        for mode, code in [('success', 0), ('reject', 77), ('otp-reject', 78), ('network', 255),
                           ('password-reject-after-otp', 77), ('ambiguous-reject-after-otp', 78)]:
            with self.subTest(mode=mode):
                result = subprocess.run(['expect', str(BIN/'relay-login.exp'), '/dev/null',
                    str(self.totp), '-MNf', 'relay'], input=b'test-password\n',
                    env=dict(self.env, TEST_MODE=mode), stdout=subprocess.PIPE,
                    stderr=subprocess.STDOUT, timeout=10)
                self.assertEqual(code, result.returncode, result.stdout)
                self.assertNotIn(b'test-password', result.stdout)
                self.assertNotIn(b'123456', result.stdout)

    def test_bastion_jump_and_interactive_handoff(self):
        self.bastion_session('success', 0, b'USER_INPUT=echo hello')

    def test_bastion_reports_return_to_relay_menu(self):
        self.bastion_session('returned-menu', 69, '已返回 Relay 菜单'.encode())

    def bastion_session(self, mode, expected_code, expected_output):
        master, slave = pty.openpty()
        process = subprocess.Popen(['expect', str(BIN/'bastion-session.exp'), '/dev/null', 'dev-01', '2'],
            stdin=slave, stdout=slave, stderr=slave, env=dict(self.env, TEST_MODE=mode))
        os.close(slave)
        output = b''
        try:
            deadline = time.monotonic() + 8
            sent = False
            while time.monotonic() < deadline:
                if select.select([master], [], [], .1)[0]:
                    try: data = os.read(master, 16384)
                    except OSError: break
                    if not data: break
                    output += data
                    if b'TARGET_READY' in output and not sent:
                        os.write(master, b'echo hello\n'); sent = True
                if process.poll() is not None: break
            self.assertIn(expected_output, output)
            self.assertEqual(expected_code, process.wait(timeout=3), output)
        finally:
            if process.poll() is None: process.kill(); process.wait()
            os.close(master)

    def test_bastion_rejects_injection_and_missing_menu(self):
        for name in ['-bad', 'dev;id', 'dev name', 'dev\nq', '../dev']:
            result = subprocess.run(['expect', str(BIN/'bastion-session.exp'), '/dev/null', name, '1'],
                env=self.env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=5)
            self.assertEqual(2, result.returncode, result.stdout)
        for mode in ['early-eof', 'silent']:
            result = subprocess.run(['expect', str(BIN/'bastion-session.exp'), '/dev/null', 'dev-01', '1'],
                env=dict(self.env, TEST_MODE=mode), stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=8)
            self.assertEqual(69, result.returncode, result.stdout)

if __name__ == '__main__': unittest.main()
