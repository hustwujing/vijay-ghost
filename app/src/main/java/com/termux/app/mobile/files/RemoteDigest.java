package com.termux.app.mobile.files;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** A separate, strictly verified SSH channel. No path or file content enters the command. */
final class RemoteDigest implements Closeable {
    interface Source { RemoteDigest open() throws IOException; }

    static final long THRESHOLD = 256 * 1024;
    // A constant command, with a binary stdin request and bounded binary replies. Open each
    // directory relative to its parent descriptor; reject links, devices and changed files.
    static final String COMMAND = "/usr/bin/python3 -I -S -c '\n"
            + "import hashlib,os,stat,struct,sys\n"
            + "if os.open not in os.supports_dir_fd or not hasattr(os,\"O_NOFOLLOW\"): sys.exit(2)\n"
            + "o=sys.stdout.buffer\n"
            + "o.write(b\"VGH1\"); o.flush()\n"
            + "r=sys.stdin.buffer.read(4113)\n"
            + "if not 16<len(r)<=4112: sys.exit(2)\n"
            + "size,mtime=struct.unpack(\">QQ\",r[:16])\n"
            + "parts=r[16:].split(b\"/\")\n"
            + "if any(p in (b\"\",b\".\",b\"..\") for p in parts): sys.exit(2)\n"
            + "flags=os.O_RDONLY|os.O_NOFOLLOW\n"
            + "d=os.open(b\".\",flags|os.O_DIRECTORY)\n"
            + "for p in parts[:-1]:\n"
            + "    n=os.open(p,flags|os.O_DIRECTORY,dir_fd=d); os.close(d); d=n\n"
            + "fd=os.open(parts[-1],flags|os.O_NONBLOCK,dir_fd=d)\n"
            + "s=os.fstat(fd)\n"
            + "if not stat.S_ISREG(s.st_mode) or s.st_size!=size or s.st_mtime_ns//1000000000!=mtime:\n"
            + "    o.write(struct.pack(\">q\",-1)); o.flush(); sys.exit(2)\n"
            + "h=hashlib.sha256(); pos=0\n"
            + "while pos<size:\n"
            + "    b=os.read(fd,min(1048576,size-pos))\n"
            + "    if not b: sys.exit(2)\n"
            + "    h.update(b); pos+=len(b)\n"
            + "    o.write(struct.pack(\">q\",pos)); o.flush()\n"
            + "t=os.stat(parts[-1],dir_fd=d,follow_symlinks=False)\n"
            + "if (s.st_dev,s.st_ino,s.st_size,s.st_mtime_ns,s.st_ctime_ns)!=(t.st_dev,t.st_ino,t.st_size,t.st_mtime_ns,t.st_ctime_ns): sys.exit(2)\n"
            + "o.write(h.digest()); o.flush()\n"
            + "'";

    private final Process process;
    private final DataInputStream input;

    private RemoteDigest(Process p) {
        process = p;
        input = new DataInputStream(p.getInputStream());
    }

    static RemoteDigest open(Process p) throws IOException {
        RemoteDigest remote = new RemoteDigest(p);
        SftpClient.drainErrors(p);
        ScheduledFuture<?> timeout = SftpClient.TIMER.schedule(remote::close, 9, TimeUnit.SECONDS);
        try {
            if (remote.input.readInt() == 0x56474831) return remote;
        } catch (IOException unavailable) {
            // A server restricted to SFTP cannot supply the helper. The existing SFTP
            // connection is still authenticated and can verify the complete file.
        } finally {
            timeout.cancel(false);
        }
        remote.close();
        return null;
    }

    String read(TransferQueue.Job job, String path, long size, TransferQueue.Progress progress)
            throws IOException {
        byte[] name = path.getBytes(StandardCharsets.UTF_8);
        if (name.length > 4096) throw new IOException();
        for (String component : path.split("/", -1)) SftpClient.leaf(component);
        ScheduledFuture<?> watchdog = SftpClient.TIMER.scheduleWithFixedDelay(
                () -> { if (job.stopped) close(); }, 200, 200, TimeUnit.MILLISECONDS);
        ScheduledFuture<?> timeout = SftpClient.TIMER.schedule(this::close, 20, TimeUnit.SECONDS);
        try {
            try (DataOutputStream out = new DataOutputStream(process.getOutputStream())) {
                out.writeLong(size);
                out.writeLong(job.data.optLong("mtime"));
                out.write(name);
            }
            long pos = 0;
            while (pos < size) {
                if (job.stopped) throw new InterruptedIOException();
                long next = input.readLong();
                if (next == -1) throw new TransferQueue.Changed();
                if (next <= pos || next > size || next - pos > 1048576) throw new IOException();
                timeout.cancel(false);
                timeout = SftpClient.TIMER.schedule(this::close, 20, TimeUnit.SECONDS);
                pos = next;
                progress.verifying(pos, size);
            }
            byte[] sum = new byte[32];
            input.readFully(sum);
            if (input.read() != -1) throw new IOException();
            try {
                if (process.waitFor() != 0) throw new IOException();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException();
            }
            return TransferQueue.hex(sum);
        } finally {
            watchdog.cancel(false);
            timeout.cancel(false);
        }
    }

    @Override public void close() { process.destroy(); }
}
