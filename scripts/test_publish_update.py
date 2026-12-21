import hashlib
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
import publish_update as p


class Publishing(unittest.TestCase):
    def test_refuses_debug_and_wrong_package(self):
        for pkg, signer in [('com.vghost', '0'*64), ('com.other', p.PIN)]:
            with self.assertRaises(ValueError):
                p.validate(f"package: name='{pkg}' versionCode='14' versionName='0.5.1'\nnative-code: 'arm64-v8a'", [signer])

    def test_monotonic_and_atomic(self):
        with tempfile.TemporaryDirectory() as tmp:
            src = Path(tmp)/'file.apk'
            src.write_bytes(b'abc')
            folder = Path(tmp)/'updates'
            with patch.object(p, 'inspect_apk', return_value=(14, '0.5.1')):
                p.publish(src, folder, '说明')
                src.write_bytes(b'bad')
                with self.assertRaises(ValueError):
                    p.publish(src, folder, '重发')
            item = json.loads((folder/'latest.json').read_text())
            self.assertEqual(item['notes'], '说明')
            self.assertEqual(item['sha256'], hashlib.sha256(b'abc').hexdigest())
            self.assertEqual((folder/(item['sha256']+'.apk')).read_bytes(), b'abc')


if __name__ == '__main__':
    unittest.main()
