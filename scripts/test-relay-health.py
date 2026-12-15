#!/usr/bin/env python3
"""Real subprocess boundary tests, without credentials or remote changes."""
import json
import os
import pathlib
import subprocess
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parents[1] / 'app/src/main/assets/mobile-relay/bin/relay-health'
FAKE = '''#!/usr/bin/env python3
import os,sys,time
mode=os.environ['TEST_HEALTH']
if '-O' in sys.argv:
    sys.exit(1 if mode=='offline' else 0)
assert 'PubkeyAuthentication=no' in sys.argv
assert 'PasswordAuthentication=no' in sys.argv
assert 'StrictHostKeyChecking=yes' in sys.argv
assert 'PreferredAuthentications=none' in sys.argv
if mode=='timeout': time.sleep(10)
if mode=='wrong-key':
    print('REMOTE HOST IDENTIFICATION HAS CHANGED!',file=sys.stderr); sys.exit(255)
if mode=='relay-died':
    print('relay: Permission denied (publickey).',file=sys.stderr); sys.exit(255)
print("debug1: Host 'mobile-relay-phone' is known and matches the ED25519 host key.",file=sys.stderr)
print('probe@127.0.0.1: Permission denied (publickey).',file=sys.stderr)
sys.exit(255)
'''

class HealthTest(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory(); self.addCleanup(self.tmp.cleanup)
        self.root=pathlib.Path(self.tmp.name)
        (self.root/'config/mobile-relay').mkdir(parents=True)
        (self.root/'state/mobile-relay').mkdir(parents=True)
        (self.root/'config/mobile-relay/ssh_config').write_text('Host relay\n')
        (self.root/'state/mobile-relay/allocated-port').write_text('43127\n')
        self.key=self.root/'phone.pub'; self.key.write_text('ssh-ed25519 AAAATEST phone\n')
        ssh=self.root/'ssh'; ssh.write_text(FAKE); ssh.chmod(0o700)

    def probe(self, mode):
        env=dict(os.environ, MOBILE_RELAY_ROOT=str(self.root), MOBILE_RELAY_PHONE_HOST_KEY=str(self.key),
                 PATH=str(self.root)+os.pathsep+os.environ['PATH'], TEST_HEALTH=mode)
        result=subprocess.run(['python3',str(SCRIPT)],env=env,capture_output=True,timeout=12)
        self.assertEqual(0,result.returncode,result.stderr)
        return json.loads(result.stdout)

    def test_verified_phone_auth_denial_proves_round_trip(self):
        self.assertEqual('healthy',self.probe('healthy')['state'])
    def test_dead_master_is_offline_even_with_stored_port(self):
        self.assertEqual('offline',self.probe('offline')['state'])
    def test_missing_port_cannot_be_green(self):
        (self.root/'state/mobile-relay/allocated-port').unlink()
        self.assertEqual('partial',self.probe('healthy')['state'])
    def test_invalid_port_cannot_be_green(self):
        (self.root/'state/mobile-relay/allocated-port').write_text('70000')
        self.assertEqual('partial',self.probe('healthy')['state'])
    def test_different_host_key_cannot_be_green(self):
        self.assertEqual('partial',self.probe('wrong-key')['state'])
    def test_nested_relay_auth_failure_cannot_be_green(self):
        self.assertEqual('partial',self.probe('relay-died')['state'])
    def test_missing_phone_key_cannot_be_green(self):
        self.key.unlink()
        self.assertEqual('partial',self.probe('healthy')['state'])
    def test_probe_timeout_is_bounded(self):
        self.assertEqual('partial',self.probe('timeout')['state'])

if __name__=='__main__': unittest.main()
