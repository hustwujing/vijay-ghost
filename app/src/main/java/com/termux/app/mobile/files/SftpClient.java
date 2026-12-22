package com.termux.app.mobile.files;

import android.content.Context;

import com.termux.app.mobile.*;
import com.termux.app.mobile.runtime.*;
import com.termux.app.mobile.shortcut.*;
import com.termux.app.mobile.sshkey.DeviceSshKeyManager;
import com.termux.shared.termux.TermuxConstants;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** Single outstanding request, SSH_FXP version 3. Paths are relative to the login directory. */
final class SftpClient implements Closeable {
    static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor();

    static SftpClient connect(Context c, ConnectionShortcut m) throws IOException {
        return connect(c, m, null);
    }

    static SftpClient connect(Context c, ConnectionShortcut m, String expectedIdentity) throws IOException {
        SftpClient s = start(c,m,expectedIdentity,command(m),SftpClient::new);
        if (expectedIdentity != null) {
            s.digestSource = () -> start(c,m,expectedIdentity,checksumCommand(m),RemoteDigest::open);
        }
        return s;
    }

    RemoteDigest.Source digestSource;

    private interface Handshake<T> { T run(Process process) throws IOException; }

    private static <T> T start(Context c, ConnectionShortcut m, String expectedIdentity,
                               ProcessBuilder command, Handshake<T> handshake) throws IOException {
        synchronized (RelayConnectionLock.INSTANCE) {
            OnboardingState state = new OnboardingStateRepository(c).load();
            if (!state.isComplete()
                    || (expectedIdentity != null && !expectedIdentity.equals(
                            UpdateController.identity(state.getAccount(), m)))
                    || m.getType() != ConnectionShortcut.Type.SSH
                    || !new ConnectionShortcutRepository(c).list().contains(m))
                throw new IOException();
            new RuntimeProvisioner(c).configureConnection(state.getAccount(), m);
            if (!new RelayAuthenticator(c).isConnected()) throw new IOException();
            DeviceSshKeyManager key = new DeviceSshKeyManager(c);
            try {
                key.stageExistingPrivateKey();
                return handshake.run(command.start());
            } finally {
                key.clearStagedPrivateKey();
            }
        }
    }

    static ProcessBuilder command(ConnectionShortcut m) {
        ProcessBuilder builder = ssh(m);
        builder.command().addAll(Arrays.asList("-s","target","sftp"));
        return builder;
    }

    static ProcessBuilder checksumCommand(ConnectionShortcut m) {
        ProcessBuilder builder = ssh(m);
        builder.command().addAll(Arrays.asList("target",RemoteDigest.COMMAND));
        return builder;
    }

    private static ProcessBuilder ssh(ConnectionShortcut m) {
        File config =
                new File(
                        TermuxConstants.TERMUX_HOME_DIR,
                        ".local/config/mobile-relay/targets/" + m.getId() + ".conf");
        ProcessBuilder b =
                new ProcessBuilder(
                        new File(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH, "ssh").getPath(),
                        "-T",
                        "-F",
                        config.getPath(),
                        "-o",
                        "BatchMode=yes",
                        "-o",
                        "ConnectTimeout=8",
                        "-o",
                        "IdentitiesOnly=yes",
                        "-o",
                        "StrictHostKeyChecking=yes",
                        "-o",
                        "ControlMaster=no",
                        "-o",
                        "ControlPath=none",
                        "-o",
                        "ServerAliveInterval=10",
                        "-o",
                        "ServerAliveCountMax=2");
        b.environment().putAll(RuntimeProvisioner.termuxCommandEnvironment());
        return b;
    }

    final long handshakeMillis;
    final Process process;
    final DataInputStream input;
    final DataOutputStream output;
    int id;

    SftpClient(Process p) throws IOException {
        this(p, 9000);
    }

    SftpClient(Process p, long handshakeMillis) throws IOException {
        this.handshakeMillis = handshakeMillis;
        process = p;
        input = new DataInputStream(p.getInputStream());
        output = new DataOutputStream(p.getOutputStream());
        drainErrors(p);
        try {
            request(1, 2);
        } catch (IOException e) {
            close();
            throw e;
        }
    }

    static void drainErrors(Process p) {
        new Thread(
                        () -> {
                            try (InputStream err = p.getErrorStream()) {
                                byte[] discard = new byte[1024];
                                while (err.read(discard) >= 0) {}
                            } catch (IOException ignored) {
                            }
                        })
                .start();
    }

    public void close() {
        process.destroy();
    }

    static class Status extends IOException {
        final int code;

        Status(int n) {
            code = n;
        }
    }

    private DataInputStream request(int op, int expected, Object... fields) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(bytes);
        d.writeByte(op);
        d.writeInt(op == 1 ? 3 : ++id);
        for (Object field : fields) {
            if (field instanceof Integer) d.writeInt((int) field);
            else if (field instanceof Long) d.writeLong((long) field);
            else {
                byte[] b =
                        field instanceof String
                                ? ((String) field).getBytes(StandardCharsets.UTF_8)
                                : (byte[]) field;
                d.writeInt(b.length);
                d.write(b);
            }
        }
        ScheduledFuture<?> timeout =
                TIMER.schedule(
                        this::close, op == 1 ? handshakeMillis : 20000, TimeUnit.MILLISECONDS);
        try {
            output.writeInt(bytes.size());
            output.write(bytes.toByteArray());
            output.flush();
            int n = input.readInt();
            if (n < 5 || n > 1024 * 1024) throw new IOException();
            byte[] reply = new byte[n];
            input.readFully(reply);
            DataInputStream r = new DataInputStream(new ByteArrayInputStream(reply));
            int type = r.readUnsignedByte();
            if (r.readInt() != (op == 1 ? 3 : id)) throw new IOException();
            if (type == 101) {
                int status = r.readInt();
                if (status != 0) throw new Status(status);
            }
            if (type != expected) throw new IOException();
            return r;
        } finally {
            timeout.cancel(false);
        }
    }

    static byte[] blob(DataInputStream r) throws IOException {
        int n = r.readInt();
        if (n < 0 || n > r.available()) throw new IOException();
        byte[] b = new byte[n];
        r.readFully(b);
        return b;
    }

    static class Entry {
        String name;
        long size = -1, mtime = -1;
        int mode;

        boolean dir() {
            return (mode & 0170000) == 0040000;
        }

        boolean file() {
            return (mode & 0170000) == 0100000;
        }

        Entry(String name, DataInputStream r) throws IOException {
            this.name = name;
            int flags = r.readInt();
            if ((flags & 1) != 0) size = r.readLong();
            if ((flags & 2) != 0) r.readLong();
            if ((flags & 4) != 0) mode = r.readInt();
            if ((flags & 8) != 0) {
                r.readInt();
                mtime = r.readInt() & 0xffffffffL;
            }
            if (flags < 0) {
                int count = r.readInt();
                if (count < 0) throw new IOException();
                while (count-- > 0) {
                    blob(r);
                    blob(r);
                }
            }
        }
    }

    static void leaf(String s) throws IOException {
        if (s.isEmpty()
                || s.equals(".")
                || s.equals("..")
                || s.contains("/")
                || s.contains("\0")
                || !StandardCharsets.UTF_8.newEncoder().canEncode(s)) throw new IOException();
    }

    Entry stat(String p) throws IOException {
        return new Entry(p, request(7, 105, p));
    }

    void check(String p) throws IOException {
        String prefix = "";
        for (String part : p.split("/", -1)) {
            leaf(part);
            prefix += part;
            Entry e = stat(prefix);
            if (!e.dir() && (!prefix.equals(p) || !e.file())) throw new IOException();
            prefix += "/";
        }
    }

    void parent(String p) throws IOException {
        int at = p.lastIndexOf('/');
        leaf(p.substring(at + 1));
        if (at >= 0) check(p.substring(0, at));
    }

    List<Entry> list(String p) throws IOException {
        if (!p.equals(".")) check(p);
        byte[] h = blob(request(11, 102, p));
        List<Entry> result = new ArrayList<>();
        try {
            while (true) {
                DataInputStream r = request(12, 104, h);
                int n = r.readInt();
                if (n <= 0) throw new IOException();
                while (n-- > 0) {
                    byte[] raw = blob(r);
                    blob(r);
                    String name = new String(raw, StandardCharsets.UTF_8);
                    Entry e = new Entry(name, r);
                    if (!Arrays.equals(raw, name.getBytes(StandardCharsets.UTF_8))
                            || name.equals(".")
                            || name.equals("..")) continue;
                    leaf(name);
                    if (e.dir() || e.file()) result.add(e);
                    if (result.size() > 10000) throw new IOException();
                }
            }
        } catch (Status end) {
            if (end.code != 1) throw end;
        } finally {
            closeHandle(h);
        }
        return result;
    }

    byte[] create(String p) throws IOException {
        parent(p);
        return blob(request(3, 102, p, 42, 4, 0600));
    }

    byte[] open(String p, boolean write) throws IOException {
        check(p);
        if (!stat(p).file()) throw new IOException();
        return blob(request(3, 102, p, write ? 2 : 1, 0));
    }

    void closeHandle(byte[] h) throws IOException {
        request(4, 101, h);
    }

    byte[] read(byte[] h, long pos, int n) throws IOException {
        byte[] b = blob(request(5, 103, h, pos, n));
        if (b.length == 0 || b.length > n) throw new IOException();
        return b;
    }

    void write(byte[] h, long pos, byte[] b) throws IOException {
        request(6, 101, h, pos, b);
    }

    boolean exists(String path)throws IOException{
        parent(path);
        try{stat(path);return true;}catch(Status e){if(e.code==2)return false;throw e;}
    }
    void ensureDirectory(String path)throws IOException{
        if(!exists(path))request(14,101,path,4,0700);
        check(path);
        if(!stat(path).dir())throw new IOException();
    }
    void replace(String from,String to)throws IOException{
        check(from);check(to);
        if(!stat(from).file()||!stat(to).file())throw new IOException();
        request(200,101,"posix-rename@openssh.com",from,to);
    }

    void rename(String from, String to) throws IOException {
        check(from);
        parent(to);
        request(18, 101, from, to);
    }

    void remove(String p) throws IOException {
        check(p);
        request(13, 101, p);
    }
}
