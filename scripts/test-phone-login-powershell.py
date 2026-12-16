#!/usr/bin/env python3
"""Execute the generated Windows installer/runtime with synthetic SSH in temp USERPROFILE.

Set PWSH to a portable PowerShell binary. On POSIX, Windows ACL and persistent user
PATH operations are removed from the test copy only; cmd.exe/ACL/PowerShell 5.1
integration still requires a Windows machine. No real SSH connections are made.
"""
import errno
import os
from pathlib import Path
import pty
import select
import shutil
import subprocess
import tempfile
import time

REPO = Path(__file__).resolve().parents[1]
SOURCE = REPO / 'app/src/main/java/com/termux/app/mobile/phonekey'
KEY = 'ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIAABAgMEBQYHCAkKCwwNDg8QERITFBUWFxgZGhscHR4f'
PWSH = os.environ.get('PWSH') or shutil.which('pwsh')

def run(path, env, **kwargs):
    return subprocess.run([PWSH, '-NoLogo', '-NoProfile', '-File', str(path)], env=env,
                          capture_output=True, text=True, timeout=12, **kwargs)

def interactive(path, env, answers):
    master, slave = pty.openpty()
    proc = subprocess.Popen([PWSH, '-NoLogo', '-NoProfile', '-File', str(path)],
                            env=env, stdin=slave, stdout=slave, stderr=slave)
    os.close(slave)
    output = b''; sent = 0; deadline = time.monotonic() + 15
    try:
        while time.monotonic() < deadline:
            if select.select([master], [], [], .1)[0]:
                try: chunk = os.read(master, 65536)
                except OSError as e:
                    if e.errno == errno.EIO: break
                    raise
                if not chunk: break
                output += chunk
                if output.count('输入新的回连端口'.encode()) > sent and sent < len(answers):
                    os.write(master, (answers[sent] + '\n').encode()); sent += 1
            if proc.poll() is not None: break
        return proc.wait(timeout=1), output.decode(errors='replace')
    finally:
        if proc.poll() is None: proc.kill(); proc.wait()
        os.close(master)

with tempfile.TemporaryDirectory(prefix='myphone-powershell-') as temp:
    root = Path(temp).resolve(); classes = root/'classes'; classes.mkdir()
    main = root/'Fixture.java'
    main.write_text('''import com.termux.app.mobile.phonekey.PhoneLoginPowerShellInstaller;
public class Fixture {
 public static void main(String[] args) {
  String key = "''' + KEY + '''";
  for (String bad : new String[]{"bad;exit", "-flag", "user\\nname", ""}) {
   try { PhoneLoginPowerShellInstaller.create(bad,44001,"phone",key); throw new AssertionError(); }
   catch (IllegalArgumentException expected) { }
  }
  for (int port : new int[]{0,65536,-1}) {
   try { PhoneLoginPowerShellInstaller.create("tester",port,"phone",key); throw new AssertionError(); }
   catch (IllegalArgumentException expected) { }
  }
  try { PhoneLoginPowerShellInstaller.create("tester",44001,"phone",key+"\\nattack"); throw new AssertionError(); }
  catch (IllegalArgumentException expected) { }
  System.out.print(PhoneLoginPowerShellInstaller.create("tester",44001,"phone",key));
 }
}''')
    subprocess.run(['javac','-d',str(classes),str(SOURCE/'PhoneLoginInstaller.java'),
                    str(SOURCE/'PhoneLoginPowerShellInstaller.java'),str(main)],check=True)
    script = subprocess.check_output(['java','-cp',str(classes),'Fixture']).decode()
    assert 'StrictHostKeyChecking=yes' in script and 'ExecutionPolicy Bypass' not in script
    print('Java compilation and invalid public-input tests passed')
    if not PWSH:
        raise SystemExit('PowerShell execution not run: set PWSH to a portable pwsh binary.')
    original = root/'original.ps1'; original.write_text(script,encoding='utf-8-sig')
    parser = root/'parse.ps1'
    parser.write_text("$e=$null; $t=$null; [void][System.Management.Automation.Language.Parser]::ParseFile('" +
        str(original).replace("'","''") + "',[ref]$t,[ref]$e); if($e.Count){ $e | Out-String | Write-Error; exit 1 }")
    result=run(parser,os.environ); assert result.returncode==0,result.stderr
    if os.name != 'nt':
        script=script.replace("if ($env:OS -ne 'Windows_NT') { throw 'This installer requires Windows PowerShell.' }",'')
        start=script.index('$sid = [Security.Principal.WindowsIdentity]')
        end=script.index("foreach ($file in @('id_ed25519'",start)
        script=script[:start]+script[end:]
        start=script.index('$keyAcl = New-Object'); end=script.index("Write-Atomic (Join-Path $dir 'known_hosts')",start)
        script=script[:start]+script[end:]
        start=script.index('$userPath = [Environment]'); end=script.index("Write-Host '已安装",start)
        script=script[:start]+script[end:]
    installer=root/'install.ps1'; installer.write_text(script,encoding='utf-8-sig')
    home=root/'profile with spaces'; home.mkdir(); fake=root/'tools'; fake.mkdir()
    def executable(name,content):
        p=fake/name;p.write_text(content);p.chmod(0o700)
    executable('ssh-keygen','#!/bin/sh\nwhile [ $# -gt 0 ]; do if [ "$1" = -f ]; then shift; key=$1; fi; shift; done\nprintf private >"$key"\nprintf "ssh-ed25519 synthetic-public\\n" >"$key.pub"\n')
    executable('ssh','#!/bin/sh\nprintf "%s\\n" "$@" >"$USERPROFILE/ssh-args"\nwhile [ $# -gt 0 ]; do if [ "$1" = -p ]; then shift; port=$1; fi; shift; done\nprintf "%s\\n" "$port" >>"$USERPROFILE/attempts"\n[ "${TEST_MODE:-repair}" != fail ] && [ "$port" = 44003 ] && exit 0\nexit 255\n')
    env=dict(os.environ,USERPROFILE=str(home),PATH=str(fake)+os.pathsep+os.environ['PATH'])
    result=run(installer,env);assert result.returncode==0,result.stdout+result.stderr
    device=next((home/'.config/vijay-phone').iterdir());launcher=home/'.local/bin/myphone.ps1'
    assert not (home/'.local/bin/myphone.cmd').read_bytes().startswith(b'\xef\xbb\xbf')
    pinned=(device/'known_hosts').read_bytes();assert pinned.startswith(b'vijay-phone-') and KEY.encode() in pinned
    private=(device/'id_ed25519').read_bytes()
    result=run(installer,env);assert result.returncode==0,result.stderr
    assert (device/'id_ed25519').read_bytes()==private
    code,output=interactive(launcher,env,['44003']);assert code==0,output
    assert (device/'port').read_text().strip()=='44003'
    assert (home/'attempts').read_text().splitlines()==['44001','44003']
    result=run(launcher,env);assert result.returncode==0,result.stderr
    args=(home/'ssh-args').read_text();assert 'StrictHostKeyChecking=yes' in args and 'UserKnownHostsFile=known_hosts' in args
    assert (device/'known_hosts').read_bytes()==pinned
    result=subprocess.run([PWSH,'-NoLogo','-NoProfile','-File',str(launcher),
                           'printf','two words','-t'],env=env,capture_output=True,text=True,timeout=12)
    assert result.returncode==0,result.stderr
    assert (home/'ssh-args').read_text().splitlines()[-3:]==['printf','two words','-t']
    env['TEST_MODE']='fail'
    code,output=interactive(launcher,env,['0','65536','bad']);assert code==255 and '3 次' in output,output
    code,output=interactive(launcher,env,['']);assert code==255,output
    result=run(launcher,env,input='44004\n');assert result.returncode==255 and '非交互' in result.stderr,result.stderr
    assert (device/'port').read_text().strip()=='44003'
    # Interrupted/incomplete keys, unowned commands and symlink targets are preserved.
    public=device/'id_ed25519.pub';public.unlink()
    result=run(installer,env);assert result.returncode!=0 and (device/'id_ed25519').read_bytes()==private
    public.write_text('ssh-ed25519 synthetic-public\n')
    launcher.write_text('# user owned\n')
    result=run(installer,env);assert result.returncode!=0 and launcher.read_text()=='# user owned\n'
    launcher.unlink();outside=root/'outside';outside.write_text('do not change');launcher.symlink_to(outside)
    result=run(installer,env);assert result.returncode!=0 and outside.read_text()=='do not change'
    launcher.unlink()
    portFile=device/'port';portFile.unlink();portFile.symlink_to(outside)
    result=run(installer,env);assert result.returncode!=0 and outside.read_text()=='do not change'
    portFile.unlink();portFile.write_text('44003')
    (device/'.managed').unlink()
    result=run(installer,env);assert result.returncode!=0 and (device/'id_ed25519').read_bytes()==private
    print('PowerShell parser + isolated installer/runtime + PTY repair tests passed')
    print('Windows native ACL, cmd.exe and PowerShell 5.1 remain platform integration checks.')
