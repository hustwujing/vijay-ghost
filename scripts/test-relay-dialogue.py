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
if mode == 'auth-timeout': time.sleep(3); sys.exit(255)
if mode == 'publickey': sys.exit(0)
if mode == 'denied-before-prompt':
    print('Permission denied', flush=True); sys.exit(255)
if '-o' in sys.argv and '-tt' not in sys.argv:
    if 'PreferredAuthentications=publickey,keyboard-interactive,password' not in sys.argv: sys.exit(93)
    if 'PubkeyAuthentication=no' in sys.argv: sys.exit(94)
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
    if mode == 'success':
        print('\\x1b[32mtester@dev-01\\x1b[0m:~$ ',end='',flush=True)
    elif mode == 'wrapped':
        print('\\x1b[?2004h(env) root\\x1b[0m@\\x1b[01;32mdev-\\r\\n01\\x1b[0m:~ # ',end='',flush=True)
    elif mode == 'split':
        print('root@de',end='',flush=True)
        time.sleep(.15)
        print('\\x1b[34mv-01\\x1b[0m:~\\x1b[0m# ',end='',flush=True)
    elif mode == 'multiline':
        print('(base) root@dev-01:~\\r\\n\\x1b[32m#\\x1b[0m ',end='',flush=True)
    elif mode == 'fqdn':
        print('tester@dev-01.corp:~\\x1b[32m$\\x1b[0m ',end='',flush=True)
    elif mode == 'custom-shell':
        print('Last login: today\\r\\n\\x1b[?2004hcustom > ',end='',flush=True)
    elif mode == 'need-user': print('选择账号:',flush=True)
    elif mode == 'no-access': print('Permission denied',flush=True)
    elif mode == 'refused': print('Connection refused',flush=True)
    elif mode == 'closed': sys.exit(255)
    elif mode == 'wrong-host':
        print('tester@dev-012:~$ ',end='',flush=True)
    elif mode == 'short-host':
        print('[root@dev-01 ~]# ',end='',flush=True)
    print('TARGET_READY', flush=True)
    command = sys.stdin.readline().strip()
    print('USER_INPUT=' + command, flush=True)
    sys.exit(0)
attrs = termios.tcgetattr(0); attrs[3] &= ~termios.ECHO; termios.tcsetattr(0, termios.TCSANOW, attrs)
print('Password: ', end='', flush=True)
password = sys.stdin.readline().strip()
print('SERVER_ECHO=' + password, flush=True)
if password != 'test-password': sys.exit(91)
if mode == 'password-repeat':
    print('Password: ', end='', flush=True); time.sleep(1); sys.exit(255)
if mode == 'password-explicit':
    print('Incorrect password', flush=True); sys.exit(255)
if mode == 'reject':
    print('Permission denied', flush=True); sys.exit(255)
print('Vcode: ', end='', flush=True)
otp = sys.stdin.readline().strip()
print('SERVER_ECHO=' + otp, flush=True)
if otp != os.environ.get('EXPECTED_OTP', '123456'): sys.exit(92)
if mode == 'otp-explicit':
    print('Invalid verification code', flush=True); sys.exit(255)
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
        for mode, code in [('success', 0), ('reject', 80), ('otp-reject', 80), ('network', 255),
                           ('password-reject-after-otp', 77), ('ambiguous-reject-after-otp', 80),
                           ('denied-before-prompt', 80), ('password-explicit', 77),
                           ('otp-explicit', 78), ('password-repeat', 80)]:
            with self.subTest(mode=mode):
                result = subprocess.run(['expect', str(BIN/'relay-login.exp'), '/dev/null',
                    str(self.totp), '-MNf', 'relay'], input=b'test-password\n',
                    env=dict(self.env, TEST_MODE=mode), stdout=subprocess.PIPE,
                    stderr=subprocess.STDOUT, timeout=10)
                self.assertEqual(code, result.returncode, result.stdout)
                self.assertNotIn(b'test-password', result.stdout)
                self.assertNotIn(b'123456', result.stdout)
                self.assert_safe_stages(result.stdout)
                final_stage = {0: 'authenticated', 77: 'password_rejected', 78: 'otp_rejected',
                               80: 'auth_rejected', 255: 'transport_failed'}[code]
                self.assertEqual('MR_AUTH_STAGE:' + final_stage,
                                 result.stdout.decode().splitlines()[-1])

    def test_timeout_is_reported_without_ssh_transcript(self):
        script = self.path/'login-short-timeout.exp'
        script.write_text((BIN/'relay-login.exp').read_text().replace('set timeout 60', 'set timeout 1'))
        result = subprocess.run(['expect', str(script), '/dev/null', str(self.totp), 'relay'],
            input=b'test-password\n', env=dict(self.env, TEST_MODE='auth-timeout'),
            capture_output=True, timeout=5)
        self.assertEqual(79, result.returncode, result.stdout)
        self.assertIn(b'MR_AUTH_STAGE:timeout', result.stdout)
        self.assert_safe_stages(result.stdout)

    def assert_safe_stages(self, output):
        allowed = {'started', 'password_prompt', 'password_submitted', 'otp_prompt',
                   'otp_submitted', 'authenticated', 'password_rejected', 'otp_rejected',
                   'auth_rejected', 'transport_failed', 'timeout'}
        lines = output.decode().splitlines()
        self.assertIn('MR_AUTH_STAGE:started', lines)
        for line in filter(None, lines):
            if line == 'MR_AUTH_OTP_REQUEST': continue
            self.assertTrue(line.startswith('MR_AUTH_STAGE:'), line)
            self.assertIn(line.removeprefix('MR_AUTH_STAGE:'), allowed)

    def test_publickey_succeeds_without_password(self):
        result = subprocess.run(['expect', str(BIN/'relay-login.exp'), '/dev/null', str(self.totp), 'relay'],
            input=b'\n', env=dict(self.env, TEST_MODE='publickey'), capture_output=True, timeout=5)
        self.assertEqual(0, result.returncode, result.stdout)
        self.assertIn(b'MR_AUTH_STAGE:authenticated', result.stdout)
        self.assert_safe_stages(result.stdout)

    def test_missing_credentials_and_unavailable_provider(self):
        for password, provider, code in [(b'\n', self.totp, 81),
                                         (b'test-password\n', self.path/'missing-provider', 82)]:
            result = subprocess.run(['expect', str(BIN/'relay-login.exp'), '/dev/null', str(provider), 'relay'],
                input=password, env=self.env, capture_output=True, timeout=5)
            self.assertEqual(code, result.returncode, result.stdout)
            self.assert_safe_stages(result.stdout)

    def test_stdin_otp_requested_at_challenge_without_secret_output(self):
        process = subprocess.Popen(['expect', str(BIN/'relay-login.exp'), '/dev/null',
            str(self.path/'must-not-execute'), 'relay'], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT, env=dict(self.env, MOBILE_RELAY_OTP_STDIN='1', EXPECTED_OTP='654321'))
        output = b''
        try:
            process.stdin.write(b'test-password\n'); process.stdin.flush()
            deadline = time.monotonic() + 5
            while b'MR_AUTH_OTP_REQUEST\n' not in output and time.monotonic() < deadline:
                if select.select([process.stdout], [], [], .1)[0]:
                    data = os.read(process.stdout.fileno(), 4096)
                    if not data: break
                    output += data
            self.assertIn(b'MR_AUTH_STAGE:otp_prompt', output)
            self.assertIn(b'MR_AUTH_OTP_REQUEST\n', output)
            process.stdin.write(b'654321\n'); process.stdin.flush()
            tail, _ = process.communicate(timeout=5)
            output += tail
            self.assertEqual(0, process.returncode, output)
            self.assertNotIn(b'test-password', output)
            self.assertNotIn(b'654321', output)
            self.assert_safe_stages(output)
        finally:
            if process.poll() is None: process.kill(); process.communicate()

    def test_manual_probe_only_confirms_matching_target_and_does_not_type(self):
        for mode,expected in [('success',0),('wrapped',0),('split',0),('multiline',0),('short-host',0),('wrong-host',72),('banner',72),
                              ('returned-menu',71),('early-eof',69),('silent',69),('fqdn',0),('custom-shell',77),
                              ('need-user',74),('no-access',73),('refused',75),('closed',76)]:
            result=subprocess.run(['expect',str(BIN/'bastion-session.exp'),'/dev/null','dev-01','1','probe'],
                stdout=subprocess.PIPE,stderr=subprocess.STDOUT,stdin=subprocess.DEVNULL,
                env=dict(self.env,TEST_MODE=mode),timeout=6)
            self.assertEqual(expected,result.returncode,mode)
            self.assertNotIn(b'TARGET_READY',result.stdout)
            self.assertNotIn(b'USER_INPUT=',result.stdout)
            self.assertNotIn(b'tester',result.stdout)

    def test_bastion_jump_and_interactive_handoff(self):
        self.bastion_session('success', 0, b'USER_INPUT=echo hello')

    def test_bastion_requires_target_prompt_not_a_banner_or_other_host(self):
        for mode in ('wrong-host','banner','short-host','wrapped','split','multiline'):
            self.bastion_session(mode,0,b'USER_INPUT=echo hello')

    def test_bastion_reports_return_to_relay_menu(self):
        self.bastion_session('returned-menu', 69, '已返回 Relay 菜单'.encode())

    def bastion_session(self, mode, expected_code, expected_output):
        master, slave = pty.openpty()
        token = '0123456789abcdef' * 2
        marker = self.path / ('mr-bastion-' + token)
        process = subprocess.Popen(['expect', str(BIN/'bastion-session.exp'), '/dev/null', 'dev-01', '2',token],
            stdin=slave, stdout=slave, stderr=slave, env=dict(self.env, TEST_MODE=mode,TMPDIR=str(self.path)))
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
            self.assertEqual(mode in ('success','short-host','wrapped','split','multiline'), marker.exists(), output)
            if marker.exists():
                self.assertEqual(b'',marker.read_bytes())
                marker.unlink()
            if mode=='success': self.assertIn(b'tester@dev-01',output)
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
