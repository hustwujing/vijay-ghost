#!/usr/bin/env python3
"""Auditably relocate the bundled, fixed-size Termux runtime to com.vghost.

This is not a general binary rewriter or a substitute for a custom package repo.
Only equal-length application IDs are supported; native payload sizes stay fixed.
"""
import argparse
import copy
import hashlib
import io
import json
import os
import pathlib
import re
import shutil
import struct
import subprocess
import tempfile
import zipfile
import zlib

OLD='com.termux'
MARKER='etc/vijay-ghost-runtime.json'

def dex_compiler():
    explicit=os.environ.get('D8') or shutil.which('d8')
    if explicit:return explicit
    sdk=pathlib.Path(os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT') or pathlib.Path.home()/'Library/Android/sdk')
    candidates=sorted((sdk/'build-tools').glob('*/d8'),reverse=True)
    if not candidates:raise ValueError('Android SDK d8 is required to rebuild the runtime helper')
    return str(candidates[0])

def validate_dex_strings(data):
    count,offset=struct.unpack_from('<II',data,56)
    strings=[]
    for index in range(count):
        start=struct.unpack_from('<I',data,offset+4*index)[0]
        while data[start]&128:start+=1
        start+=1
        # DEX uses MUTF-8 but sorts by UTF-16 code units, including encoded NUL.
        value=data[start:data.index(b'\0',start)].replace(b'\xc0\x80',b'\0')
        strings.append(value.decode('utf-8','surrogatepass').encode('utf-16-be','surrogatepass'))
    if strings!=sorted(strings):raise ValueError('Unsorted DEX string table')

def replace_paths(data, package):
    old=OLD.encode();new=package.encode()
    for parent in [b'data/data/',b'data/user/0/',b'data/user_de/0/',b'Android/data/',b'Android/media/',b'/apps/']:
        data=data.replace(parent+old,parent+new)
    return data

def patch_dex(data, package):
    if not data.startswith(b'dex\n') or len(data)<112:
        raise ValueError('Unsupported DEX payload')
    updated=replace_paths(data,package).replace(b'\x0a'+OLD.encode()+b'\0',b'\x0a'+package.encode()+b'\0')
    if updated!=data:
        patched=bytearray(updated)
        patched[12:32]=hashlib.sha1(patched[32:]).digest()
        patched[8:12]=struct.pack('<I',zlib.adler32(patched[12:])&0xffffffff)
        updated=bytes(patched)
    if len(updated)!=len(data):raise ValueError('DEX size changed')
    return updated

def helper_apk(data, package):
    # D8 rebuilds sorted string/type tables and all index references after patching.
    # Updating only DEX hashes would produce an invalid string_ids ordering.
    with tempfile.TemporaryDirectory(prefix='vghost-dex-') as directory:
        root=pathlib.Path(directory);source_path=root/'input.apk';out=root/'out';out.mkdir()
        with zipfile.ZipFile(io.BytesIO(data)) as source,zipfile.ZipFile(source_path,'w') as patched:
            for name in source.namelist():
                if name.endswith('.dex'):patched.writestr(name,patch_dex(source.read(name),package))
        subprocess.run([dex_compiler(),'--release','--min-api','24','--output',str(out),str(source_path)],check=True,capture_output=True)
        dex_files={p.name:p.read_bytes() for p in out.glob('*.dex')}
        if not dex_files:raise ValueError('D8 produced no helper DEX')
        for dex in dex_files.values():validate_dex_strings(dex)
    output=io.BytesIO()
    with zipfile.ZipFile(io.BytesIO(data)) as source,zipfile.ZipFile(output,'w') as target:
        for entry in source.infolist():
            # Repacked classpath-only helper is not installed as an Android app.
            if re.match(r'META-INF/(MANIFEST\.MF|.*\.(SF|RSA|DSA|EC))$',entry.filename,re.I):continue
            content=source.read(entry)
            if entry.filename.endswith('.dex'):continue
            target.writestr(copy.copy(entry),content)
        for name,content in dex_files.items():
            entry=zipfile.ZipInfo(name,(1980,1,1,0,0,0));entry.compress_type=zipfile.ZIP_DEFLATED
            target.writestr(entry,content)
    return output.getvalue()

def payload(name,data,package):
    if name=='libexec/termux-am/am.apk':return helper_apk(data,package)
    original=data
    data=replace_paths(data,package)
    old=OLD.encode();new=package.encode()
    if data.startswith(b'\x7fELF'):
        data=data.replace(b'\0'+old+b'\0',b'\0'+new+b'\0')
        if len(original)!=len(data):raise ValueError('Native payload size changed: '+name)
    else:
        if name in ('bin/termux-setup-storage','bin/termux-reload-settings'):
            data=data.replace(b'"'+old+b'"',b'"'+new+b'"')
        data=data.replace(old+b'/'+old+b'.',new+b'/'+old+b'.')
        for suffix in [b'.permission.',b'.files',b'.RUN_COMMAND',b'.service_',
                       b'.app.reload_style',b'.app.request_storage_permissions',b'.app.notify_app_crash',b'.app.failsafe_session']:
            data=data.replace(old+suffix,new+suffix)
    return data

def relocate(source_path,output_path,package,expected_sha256):
    source_path=pathlib.Path(source_path);output_path=pathlib.Path(output_path)
    if len(package.encode())!=len(OLD.encode()) or not re.fullmatch(r'[a-z][a-z0-9]*(?:\.[a-z][a-z0-9]*)+',package) or package==OLD:
        raise ValueError('A distinct equal-length application ID is required')
    if source_path.resolve()==output_path.resolve():raise ValueError('Preserve the source bootstrap')
    digest=hashlib.sha256(source_path.read_bytes()).hexdigest()
    if digest!=expected_sha256:raise ValueError('Source bootstrap checksum mismatch')
    entries={};modes={};changed=[]
    with zipfile.ZipFile(source_path) as source:
        if MARKER in source.namelist():raise ValueError('Input is already relocated')
        for entry in source.infolist():
            path=pathlib.PurePosixPath(entry.filename)
            if path.is_absolute() or '..' in path.parts or '\\' in entry.filename:
                raise ValueError('Unsafe bootstrap member: '+entry.filename)
            if entry.filename in entries:raise ValueError('Duplicate bootstrap member')
            original=source.read(entry);updated=payload(entry.filename,original,package)
            entries[entry.filename]=updated;modes[entry.filename]=copy.copy(entry)
            if updated!=original:changed.append(entry.filename)
    if not changed:raise ValueError('No old runtime paths found')
    prefix='/data/data/'+package+'/files/usr'
    entries['bin/pkg']=(f'#!{prefix}/bin/sh\n'
        "echo 'vijay ghost 的内置运行时随 APK 更新。安装其他软件包请使用独立的 Termux。' >&2\nexit 1\n").encode()
    for name in list(entries):
        if name=='etc/apt/sources.list' or (name.startswith('etc/apt/sources.list.d/') and name.endswith(('.list','.sources'))):
            entries[name]=b'# Managed vijay ghost runtime; upstream com.termux packages use a different prefix.\n'
    entries['etc/apt/apt.conf.d/99vijay-ghost-managed-runtime']=(
        'DPkg::Pre-Invoke { "echo \'vijay ghost runtime is updated with the APK; use Termux for packages.\' >&2; exit 1"; };\n').encode()
    # dpkg's installed-file records describe the relocated bytes, not upstream bytes.
    for name in list(entries):
        if name.startswith('var/lib/dpkg/info/') and name.endswith('.md5sums'):
            lines=[]
            for line in entries[name].decode().splitlines():
                pair=line.split(None,1)
                if len(pair)!=2:continue
                recorded=pair[1];relative=recorded.lstrip('/')
                for root in ['data/data/'+package+'/files/usr/','data/user/0/'+package+'/files/usr/']:
                    if relative.startswith(root):relative=relative[len(root):];break
                md5=hashlib.md5(entries[relative]).hexdigest() if relative in entries else pair[0]
                lines.append(md5+'  '+recorded)
            entries[name]=('\n'.join(lines)+'\n').encode()
    report={'package':package,'source_sha256':digest,'method':'equal-length-storage-prefix-v1',
            'native_offsets_preserved':True,'managed_runtime':True,'relocated_files':changed}
    entries[MARKER]=(json.dumps(report,sort_keys=True,indent=2)+'\n').encode()
    for name,data in entries.items():
        if b'/data/data/com.termux' in data or b'/data/user/0/com.termux' in data:
            raise ValueError('Old storage prefix remains: '+name)
    output_path.parent.mkdir(parents=True,exist_ok=True)
    temporary=output_path.with_suffix(output_path.suffix+'.tmp')
    try:
        with zipfile.ZipFile(temporary,'w',compression=zipfile.ZIP_DEFLATED,compresslevel=6) as target:
            for name,data in entries.items():
                entry=modes.get(name)
                if entry is None:
                    entry=zipfile.ZipInfo(name,(1980,1,1,0,0,0));entry.compress_type=zipfile.ZIP_DEFLATED
                    entry.external_attr=(0o100755 if name=='bin/pkg' else 0o100644)<<16
                target.writestr(entry,data)
        temporary.replace(output_path)
    finally:
        if temporary.exists():temporary.unlink()
    return report

if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source',required=True);parser.add_argument('--output',required=True)
    parser.add_argument('--package',default='com.vghost');parser.add_argument('--source-sha256',required=True)
    args=parser.parse_args()
    report=relocate(args.source,args.output,args.package,args.source_sha256)
    print('Relocated',len(report['relocated_files']),'files for',report['package'])
