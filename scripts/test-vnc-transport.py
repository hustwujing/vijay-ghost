"""Loopback-only SSH stdio test. The stream handler never opens a real VNC port."""
# /// script
# requires-python = ">=3.11"
# dependencies = ["asyncssh==2.24.2"]
# ///
import asyncio,asyncssh,pathlib,tempfile,os
class Server(asyncssh.SSHServer):
    def begin_auth(self, name):
        return True
    def public_key_auth_supported(self):
        return True
    def validate_public_key(self,name,key):
        return name=='test' and key==public
    def connection_requested(self, dest_host,dest_port,orig_host,orig_port):
        if (dest_host,dest_port)!=('127.0.0.1',5900): return False
        async def rfb(reader,writer):
            writer.write(b'RFB 003.889\n')
            req=await reader.readexactly(12)
            assert req==b'RFB 003.008\n'
            writer.write(bytes(range(256))*256)
            await writer.drain()
            writer.close()
        return rfb
async def run():
    global public
    with tempfile.TemporaryDirectory() as d:
        path=pathlib.Path(d)
        host=asyncssh.generate_private_key('ssh-ed25519')
        client=asyncssh.generate_private_key('ssh-ed25519')
        public=client.convert_to_public()
        client.write_private_key(path/'test')
        os.chmod(path/'test',0o600)
        async with asyncssh.listen('127.0.0.1',0,server_factory=Server,server_host_keys=[host],encoding=None) as server:
            port=server.get_port()
            (path/'known_hosts').write_text('[127.0.0.1]:%d '%port+host.export_public_key().decode())
            (path/'config').write_text('Host target\n Hostname 127.0.0.1\n Port %d\n User test\n UserKnownHostsFile %s/known_hosts\n IdentityFile %s/test\n'%(port,path,path))
            p=await asyncio.create_subprocess_exec('ssh','-T','-F',str(path/'config'),'-o','BatchMode=yes','-o','IdentitiesOnly=yes','-o','StrictHostKeyChecking=yes','-o','ConnectTimeout=12','-o','ControlMaster=no','-o','ExitOnForwardFailure=yes','-W','127.0.0.1:5900','target',stdin=-1,stdout=-1,stderr=-1)
            try:
                assert await p.stdout.readexactly(12)==b'RFB 003.889\n'
                p.stdin.write(b'RFB 003.008\n')
                await p.stdin.drain()
                assert await p.stdout.readexactly(65536)==bytes(range(256))*256
                print('SSH stdio tunnel: RFB version + 65536 binary bytes verified')
            finally:
                p.stdin.close()
                if p.returncode is None: p.terminate()
                await p.wait()
asyncio.run(asyncio.wait_for(run(),12))
