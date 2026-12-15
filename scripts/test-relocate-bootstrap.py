#!/usr/bin/env python3
import hashlib
import importlib.util
import io
import json
import pathlib
import struct
import subprocess
import tempfile
import unittest
import zipfile
import zlib

SCRIPT=pathlib.Path(__file__).with_name('relocate-bootstrap.py')

class RelocationTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        spec=importlib.util.spec_from_file_location('relocation',SCRIPT)
        tool=importlib.util.module_from_spec(spec);spec.loader.exec_module(tool)
        with tempfile.TemporaryDirectory() as directory:
            root=pathlib.Path(directory)
            # Real DEX includes adjacent strings whose ordering changes on relocation.
            source=root/'Fixture.java'
            source.write_text('class Fixture { static String[] values() { return new String[]{"com.termux", "com.termux.termuxam", "commonPrefixWith"}; } }')
            subprocess.run(['javac','-source','8','-target','8',str(source)],check=True,capture_output=True)
            subprocess.run([tool.dex_compiler(),'--min-api','24','--output',str(root),str(root/'Fixture.class')],check=True,capture_output=True)
            cls.fixture_dex=(root/'classes.dex').read_bytes()

    def setUp(self):
        self.assertTrue(SCRIPT.is_file(),'The audited relocation tool must exist')
        spec=importlib.util.spec_from_file_location('relocation',SCRIPT)
        self.tool=importlib.util.module_from_spec(spec);spec.loader.exec_module(self.tool)
        self.tmp=tempfile.TemporaryDirectory();self.addCleanup(self.tmp.cleanup)
        self.source=pathlib.Path(self.tmp.name)/'source.zip';self.output=self.source.with_name('ghost.zip')
        self.elf=b'\x7fELF'+b'header\0/data/data/com.termux/files/usr/lib\0com.termux\0trailer'
        self.dex=self.fixture_dex
        nested=io.BytesIO()
        with zipfile.ZipFile(nested,'w') as z:
            z.writestr('classes.dex',self.dex);z.writestr('META-INF/CERT.SF',b'old signature')
        with zipfile.ZipFile(self.source,'w') as z:
            entry=zipfile.ZipInfo('bin/bash');entry.external_attr=0o100755<<16
            z.writestr(entry,self.elf)
            z.writestr('bin/termux-open',b'#!/data/data/com.termux/files/usr/bin/sh\nam -n com.termux/com.termux.app.TermuxOpenReceiver\n')
            for name in ('termux-setup-storage','termux-reload-settings'):
                z.writestr('bin/'+name,b'am broadcast -a "com.termux.app.reload_style" "com.termux"\n')
            z.writestr('SYMLINKS.txt','/data/data/com.termux/files/usr/bin/bash\u2190bin/sh\n')
            z.writestr('libexec/termux-am/am.apk',nested.getvalue())
            z.writestr('var/lib/dpkg/info/bash.md5sums','bad  data/data/com.termux/files/usr/bin/bash\n')
            z.writestr('etc/apt/sources.list','deb https://example.invalid stable main')

    def run_tool(self,package='com.vghost',digest=None):
        return self.tool.relocate(self.source,self.output,package,
            digest or hashlib.sha256(self.source.read_bytes()).hexdigest())

    def test_offsets_modes_symlinks_and_provenance(self):
        self.run_tool()
        with zipfile.ZipFile(self.output) as z:
            result=z.read('bin/bash')
            self.assertEqual(len(self.elf),len(result));self.assertNotIn(b'com.termux',result)
            self.assertIn(b'/data/data/com.vghost/files/usr/lib',result)
            self.assertEqual(0o755,(z.getinfo('bin/bash').external_attr>>16)&0o777)
            self.assertIn(b'/data/data/com.vghost',z.read('SYMLINKS.txt'))
            self.assertIn(b'com.vghost/com.termux.app.TermuxOpenReceiver',z.read('bin/termux-open'))
            self.assertIn(hashlib.md5(result).hexdigest().encode(),z.read('var/lib/dpkg/info/bash.md5sums'))
            self.assertEqual('com.vghost',json.loads(z.read('etc/vijay-ghost-runtime.json'))['package'])

    def test_dex_package_constant_changes_without_changing_java_namespace(self):
        self.run_tool()
        with zipfile.ZipFile(self.output) as z,zipfile.ZipFile(io.BytesIO(z.read('libexec/termux-am/am.apk'))) as nested:
            data=nested.read('classes.dex')
            self.tool.validate_dex_strings(data)
            self.assertIn(b'\x0acom.vghost\0',data);self.assertIn(b'com.termux.termuxam',data)
            self.assertEqual(hashlib.sha1(data[32:]).digest(),data[12:32])
            self.assertEqual(zlib.adler32(data[12:])&0xffffffff,struct.unpack('<I',data[8:12])[0])
            self.assertNotIn('META-INF/CERT.SF',nested.namelist())

    def test_helper_broadcasts_target_independent_app(self):
        self.run_tool()
        with zipfile.ZipFile(self.output) as z:
            for name in ('termux-setup-storage','termux-reload-settings'):
                self.assertIn(b'"com.vghost"',z.read('bin/'+name))
                self.assertNotIn(b'com.termux',z.read('bin/'+name))

    def test_official_package_upgrade_is_guarded(self):
        self.run_tool()
        with zipfile.ZipFile(self.output) as z:
            self.assertNotIn(b'deb https',z.read('etc/apt/sources.list'))
            self.assertIn(b'DPkg::Pre-Invoke',z.read('etc/apt/apt.conf.d/99vijay-ghost-managed-runtime'))
            self.assertIn(b'exit 1',z.read('bin/pkg'))

    def test_wrong_hash_and_unequal_length_fail_before_output(self):
        for package,digest in [('com.vijay.ghost',None),('com.vghost','0'*64)]:
            with self.assertRaises(ValueError):self.run_tool(package,digest)
            self.assertFalse(self.output.exists())

    def test_path_traversal_is_rejected(self):
        with zipfile.ZipFile(self.source,'a') as z:z.writestr('../escape',b'bad')
        with self.assertRaises(ValueError):self.run_tool()

    def test_already_relocated_input_is_rejected(self):
        self.run_tool();self.source=self.output;self.output=self.source.with_name('again.zip')
        with self.assertRaises(ValueError):self.run_tool()

if __name__=='__main__':unittest.main()
