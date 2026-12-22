package com.termux.app.mobile.files;

import static org.junit.Assert.*;

import android.content.*;
import android.net.Uri;

import com.termux.app.mobile.files.TransferQueue.Job;

import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

import java.io.*;
import java.nio.file.Files;
import java.util.*;

import javax.crypto.spec.SecretKeySpec;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class TransferTest {
    @Rule public org.junit.rules.TemporaryFolder tmp = new org.junit.rules.TemporaryFolder();

    TransferQueue queue(String owner) {
        return new TransferQueue(
                RuntimeEnvironment.getApplication(), owner, new SecretKeySpec(new byte[32], "AES"));
    }

    @Test
    public void missingKeyCannotReplaceEncryptedState() throws Exception {
        TransferQueue q = queue("one");
        File empty = tmp.newFolder();
        assertSame(q.key, TransferQueue.resolveKey(empty, null, () -> q.key));
        for (String name : Arrays.asList("a.job", "a.job.bak", "grants", "grants.bak", "a.job.new", "")) {
            File dir = tmp.newFolder();
            if (name.isEmpty()) assertTrue(dir.delete());
            else assertTrue(new File(dir, name).createNewFile());
            try {
                TransferQueue.resolveKey(dir, null, () -> { throw new AssertionError(); });
                fail();
            } catch (IOException expected) {
            }
            assertSame(q.key, TransferQueue.resolveKey(dir, q.key, () -> { throw new AssertionError(); }));
        }
    }

    @Test
    public void incompleteScanKeepsGrantUntilReadable() throws Exception {
        TransferQueue q = queue("one");
        File grants = new File(q.dir, "grants");
        String uri = "content://example/file";
        Files.write(grants.toPath(), TransferQueue.seal(q.key, new org.json.JSONObject().put(uri, true).toString()));
        File job = new File(q.dir, "a.job");
        Files.write(job.toPath(), new byte[1]);
        q.releaseUnused();
        assertTrue(TransferQueue.unseal(q.key, Files.readAllBytes(grants.toPath())).contains("example"));
        assertTrue(job.delete());
        q.releaseUnused();
        assertEquals("{}", TransferQueue.unseal(q.key, Files.readAllBytes(grants.toPath())));
    }

    @Test
    public void strictCommand() {
        List<String> args =
                SftpClient.command(
                                new com.termux.app.mobile.shortcut.ConnectionShortcut(
                                        "mac", "Mac", "raw_host", "raw_user"))
                        .command();
        assertEquals(
                Arrays.asList("-s", "target", "sftp"), args.subList(args.size() - 3, args.size()));
        assertTrue(
                args.containsAll(
                        Arrays.asList(
                                "StrictHostKeyChecking=yes",
                                "BatchMode=yes",
                                "IdentitiesOnly=yes",
                                "ControlPath=none")));
        assertFalse(args.toString().contains("raw_"));
    }

    @Test
    public void restartAfterPublishWithDamagedSibling() throws Exception {
        TransferQueue q = queue("one");
        Job healthy = q.add("", "ok.apk", null),
                bad = q.add("", "bad", null),
                stale = q.add("", "stale", null);
        stale.data.put("start", 1);
        q.save(stale);
        assertTrue(q.part(stale).createNewFile());
        Files.write(q.record(bad).getBaseFile().toPath(), new byte[3]);
        byte[] data = {1, 2, 3};
        String hash =
                TransferQueue.hex(java.security.MessageDigest.getInstance("SHA-256").digest(data));
        healthy.data.put("size", 3).put("pending", hash);
        q.save(healthy);
        Files.write(q.part(healthy).toPath(), data);
        q.result(healthy).getParentFile().mkdirs();
        assertTrue(q.part(healthy).renameTo(q.result(healthy)));
        TransferQueue restarted = queue("one");
        List<Job> jobs = restarted.restore();
        assertTrue(restarted.partialRecovery);
        assertFalse(q.part(stale).exists());
        assertEquals(1, jobs.size());
        assertEquals(hash, jobs.get(0).value("done"));
        restarted.discard(jobs.get(0));
        assertFalse(q.result(healthy).exists());
    }

    @Test
    public void alteredPendingPublishNeverOpensAndCanBeRemoved() throws Exception {
        TransferQueue q = queue("one");
        Job j = q.add("", "app.apk", null);
        j.data.put("size", 3)
                .put(
                        "pending",
                        TransferQueue.hex(
                                java.security.MessageDigest.getInstance("SHA-256")
                                        .digest(new byte[] {1, 2, 3})));
        q.save(j);
        q.result(j).getParentFile().mkdirs();
        Files.write(q.result(j).toPath(), new byte[] {1, 2, 4});
        TransferQueue restarted = queue("one");
        Job recovered = restarted.restore().get(0);
        assertTrue(restarted.partialRecovery);
        assertFalse(recovered.data.has("done"));
        restarted.discard(recovered);
        assertFalse(q.result(j).exists());
    }

    @Test public void shareChooserOnlyGrantsReadAccessToSelectedCopy() throws Exception {
        try (org.robolectric.android.controller.ActivityController<android.app.Activity> host =
                 Robolectric.buildActivity(android.app.Activity.class).setup()) {
            android.app.Activity owner=host.get();
            File folder=new File(owner.getFilesDir(),"received/"+UUID.randomUUID());
            assertTrue(folder.mkdirs());
            File selected=new File(folder,"selected.txt");
            byte[] payload={11,22,33};
            Files.write(selected.toPath(),payload);
            FilePreview.share(owner,selected);
            Intent chooser=Shadows.shadowOf(owner).getNextStartedActivity();
            assertEquals(Intent.ACTION_CHOOSER,chooser.getAction());
            Intent send=chooser.getParcelableExtra(Intent.EXTRA_INTENT);
            assertEquals(Intent.ACTION_SEND,send.getAction());
            Uri uri=send.getParcelableExtra(Intent.EXTRA_STREAM);
            assertEquals("content",uri.getScheme());
            assertEquals(owner.getPackageName()+".received",uri.getAuthority());
            for(Intent intent:new Intent[]{chooser,send}){
                assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,intent.getFlags());
                assertEquals(1,intent.getClipData().getItemCount());
                assertEquals(uri,intent.getClipData().getItemAt(0).getUri());
            }
            try (InputStream in=owner.getContentResolver().openInputStream(uri)) {
                assertArrayEquals(payload,in.readAllBytes());
            }
        }
    }

    @Test
    public void readOnlyInstaller() {
        Intent i = RemoteFilesActivity.view(Uri.parse("content://example/build.apk"), true);
        assertEquals(Intent.ACTION_VIEW, i.getAction());
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK, i.getFlags());
        assertEquals("application/vnd.android.package-archive", i.getType());
        Intent document = RemoteFilesActivity.view(Uri.parse("content://example/note.txt"), false);
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, document.getFlags());
    }

    SftpClient server() throws Exception {
        File server = new File("/usr/libexec/sftp-server");
        if (!server.exists()) server = new File("/usr/lib/openssh/sftp-server");
        Assume.assumeTrue(server.canExecute());
        return new SftpClient(
                new ProcessBuilder(server.getPath()).directory(tmp.getRoot()).start());
    }

    // Observe only SSH_FXP_READ offsets on the isolated SFTP test server.
    private SftpClient tracingServer(List<Long> offsets) throws Exception {
        File binary = new File("/usr/libexec/sftp-server");
        if (!binary.exists()) binary = new File("/usr/lib/openssh/sftp-server");
        Assume.assumeTrue(binary.canExecute());
        Process child = new ProcessBuilder(binary.getPath()).directory(tmp.getRoot()).start();
        return new SftpClient(new Process() {
            public OutputStream getOutputStream() {
                return new ByteArrayOutputStream() {
                    @Override public void flush() throws IOException {
                        DataInputStream packet = new DataInputStream(new ByteArrayInputStream(buf, 0, count));
                        packet.readInt();
                        if (packet.readUnsignedByte() == 5) {
                            packet.readInt();
                            packet.skipBytes(packet.readInt());
                            offsets.add(packet.readLong());
                        }
                        writeTo(child.getOutputStream());
                        child.getOutputStream().flush();
                        reset();
                    }
                };
            }
            public InputStream getInputStream() { return child.getInputStream(); }
            public InputStream getErrorStream() { return child.getErrorStream(); }
            public int waitFor() throws InterruptedException { return child.waitFor(); }
            public int exitValue() { return child.exitValue(); }
            public void destroy() { child.destroy(); }
        });
    }

    private RemoteDigest localHash() throws IOException {
        return RemoteDigest.open(new ProcessBuilder("/bin/sh","-c",RemoteDigest.COMMAND)
                .directory(tmp.getRoot()).start());
    }

    @Test public void serverDigestDoesNotReadBackTheDownload() throws Exception {
        byte[] bytes = new byte[8*1024*1024 + 13];
        new Random(22).nextBytes(bytes);
        String name = "有 空格 $HOME ' & ; test.bin";
        Files.write(tmp.newFile(name).toPath(), bytes);
        TransferQueue q=queue("digest");
        Job job=q.add("",name,null);
        List<Long> offsets=new ArrayList<>();
        List<Long> verified=new ArrayList<>();
        try (SftpClient s=tracingServer(offsets)) {
            s.digestSource = this::localHash;
            q.run(job,s,new TransferQueue.Progress() {
                public void update(long done,long total) {}
                public void verifying(long done,long total) { verified.add(done); }
            });
        }
        assertEquals(257,offsets.size());
        assertEquals(1,Collections.frequency(offsets,0L));
        assertEquals((long)bytes.length,(long)verified.get(verified.size()-1));
        assertArrayEquals(bytes,qBytes(q.result(job)));
    }

    @Test public void digestMismatchCannotPublishOrSilentlyFallBack() throws Exception {
        byte[] bytes=new byte[1024*1024];
        File src=tmp.newFile("changed.bin");
        Files.write(src.toPath(),bytes);
        long time=src.lastModified();
        TransferQueue q=queue("mismatch");
        Job j=q.add("",src.getName(),null);
        List<Long> offsets=new ArrayList<>();
        try (SftpClient s=tracingServer(offsets)) {
            s.digestSource = () -> {
                try (RandomAccessFile edit=new RandomAccessFile(src,"rw")) { edit.write(42); }
                assertTrue(src.setLastModified(time));
                return localHash();
            };
            assertThrows(TransferQueue.Changed.class,()->q.run(j,s,(pos,total)->{}));
        }
        assertFalse(q.result(j).exists());
        assertEquals(1,Collections.frequency(offsets,0L));
    }

    @Test public void checksumRejectsLinksAndParentTraversal() throws Exception {
        File original=tmp.newFile("source.bin");
        java.nio.file.Path alias=tmp.getRoot().toPath().resolve("link.bin");
        Files.createSymbolicLink(alias,original.toPath());
        Job j=queue("links").add("",original.getName(),null);
        j.data.put("mtime",original.lastModified()/1000);
        for (String name : new String[]{"link.bin","../source.bin","/source.bin"}) {
            try (RemoteDigest helper=localHash()) {
                assertNotNull(helper);
                assertThrows(IOException.class,()->helper.read(j,name,0,(pos,total)->{}));
            }
        }
    }

    @Test public void closingFilesPageDuringDigestDoesNotStopVerification() throws Exception {
        android.app.Application context = RuntimeEnvironment.getApplication();
        com.termux.app.mobile.shortcut.ConnectionShortcut machine =
                new com.termux.app.mobile.shortcut.ConnectionShortcut("transfer", "Studio","host","tester");
        new com.termux.app.mobile.shortcut.ConnectionShortcutRepository(context).save(machine);
        Intent intent = new Intent(context,RemoteFilesActivity.class).putExtra("shortcut","transfer");
        org.robolectric.android.controller.ActivityController<RemoteFilesActivity> owner =
                Robolectric.buildActivity(RemoteFilesActivity.class,intent).setup();
        org.robolectric.android.controller.ServiceController<TransferService> service =
                Robolectric.buildService(TransferService.class).create();
        java.util.concurrent.CountDownLatch hashing = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch background = new java.util.concurrent.CountDownLatch(1);
        byte[] data = new byte[1024*1024 + 3];
        Files.write(tmp.newFile("background.bin").toPath(), data);
        TransferQueue q=queue("background");
        Job job=q.add("","background.bin",null);
        try (TransferService.Lease lease=TransferService.begin(context,"文件"); SftpClient s=server()) {
            service.get().onStartCommand(new Intent(context,TransferService.class),0,1);
            java.lang.reflect.Constructor<?> constructor = Class.forName(
                    RemoteFilesActivity.class.getName()+"$Transfer").getDeclaredConstructor(
                    RemoteFilesActivity.class,TransferService.Lease.class,Job.class,String.class,Uri.class);
            constructor.setAccessible(true);
            TransferQueue.Progress progress=(TransferQueue.Progress)constructor.newInstance(
                    owner.get(),lease,job,null,null);
            s.digestSource=()->{
                hashing.countDown();
                try {
                    if(!background.await(10,java.util.concurrent.TimeUnit.SECONDS)) throw new IOException();
                } catch(InterruptedException e){ throw new InterruptedIOException(); }
                return localHash();
            };
            java.util.concurrent.FutureTask<Void> task=new java.util.concurrent.FutureTask<>(()->{
                q.run(job,s,progress);
                return null;
            });
            new Thread(task).start();
            assertTrue(hashing.await(10,java.util.concurrent.TimeUnit.SECONDS));
            owner.pause().stop().destroy();
            assertTrue(service.get().cpuHeld());
            background.countDown();
            task.get(10,java.util.concurrent.TimeUnit.SECONDS);
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            android.app.Notification last=org.robolectric.Shadows.shadowOf(service.get()).getLastForegroundNotification();
            assertTrue(last.extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString().contains("校验中"));
            assertEquals(100,last.extras.getInt(android.app.Notification.EXTRA_PROGRESS));
            assertArrayEquals(data,qBytes(q.result(job)));
        } finally {
            background.countDown();
            service.destroy();
        }
        assertFalse(service.get().cpuHeld());
    }

    @Test public void verifiedPublicationCanWaitWithoutBlockingAnotherDownload() throws Exception {
        TransferQueue q=queue("parallel");
        byte[] file={1,2,3,4};
        Files.write(tmp.newFile("first.bin").toPath(),file);
        Files.write(tmp.newFile("second.bin").toPath(),file);
        Job first=q.add("","first.bin",null),second=q.add("","second.bin",null);
        try(SftpClient one=server(); SftpClient two=server()){
            TransferQueue.Verification pending=q.transfer(first,one,(pos,total)->{});
            assertFalse(q.result(first).exists());
            q.run(second,two,(pos,total)->{});
            assertArrayEquals(file,qBytes(q.result(second)));
            first.stopped=true;
            try{pending.finish();fail("paused job published");}catch(java.io.InterruptedIOException expected){}
            assertFalse(q.result(first).exists());
            assertTrue(q.part(first).exists());
            first.stopped=false;
            q.run(first,one,(pos,total)->{});
            assertArrayEquals(file,qBytes(q.result(first)));
        }
    }

    @Test public void noRemoteInterpreterFallsBackToSftp() throws Exception {
        byte[] bytes=new byte[1024*1024];
        Files.write(tmp.newFile("compat.bin").toPath(),bytes);
        TransferQueue q=queue("compat");
        Job j=q.add("","compat.bin",null);
        List<Long> offsets=new ArrayList<>();
        try(SftpClient s=tracingServer(offsets)){
            s.digestSource=()->RemoteDigest.open(new ProcessBuilder("/usr/bin/false").start());
            q.run(j,s,(p,total)->{});
        }
        assertEquals(2,Collections.frequency(offsets,0L));
        assertArrayEquals(bytes,qBytes(q.result(j)));
    }

    @Test public void repeatedPauseResumesAtSavedRemoteOffset() throws Exception {
        byte[] data = new byte[TransferQueue.BLOCK * 9 + 57];
        new Random(904).nextBytes(data);
        Files.write(tmp.newFile("resume.bin").toPath(), data);
        TransferQueue q = queue("resume");
        Job job = q.add("", "resume.bin", null);
        for (int block : new int[]{3, 7, 10}) {
            List<Long> offsets = new ArrayList<>();
            List<Long> shown = new ArrayList<>();
            long start = q.part(job).length();
            final Job current = job;
            try (SftpClient s = tracingServer(offsets)) {
                q.run(current, s, (pos,total) -> {
                    shown.add(pos);
                    if (pos >= block * TransferQueue.BLOCK) current.stopped = true;
                });
                assertEquals(10, block);
            } catch (InterruptedIOException expected) {
                assertNotEquals(10, block);
            }
            assertEquals(start, (long) offsets.get(0));
            assertFalse(shown.isEmpty());
            assertTrue(shown.get(0) >= start);
            if (block != 10) {
                job = q.restore().get(0);
                assertEquals(block * TransferQueue.BLOCK, q.part(job).length());
            }
        }
        assertArrayEquals(data, qBytes(q.result(job)));
    }

    @Test public void corruptedSavedBlockStopsBeforeNetworkRead() throws Exception {
        byte[] data = new byte[TransferQueue.BLOCK * 3];
        Files.write(tmp.newFile("corrupt.bin").toPath(),data);
        TransferQueue q = queue("corrupt");
        Job job = q.add("", "corrupt.bin", null);
        try (SftpClient s = server()) {
            try {
                q.run(job, s, (pos,total) -> job.stopped = true);
                fail();
            } catch (InterruptedIOException expected) { }
        }
        try (RandomAccessFile file = new RandomAccessFile(q.part(job),"rw")) {
            file.write(1);
        }
        List<Long> offsets = new ArrayList<>();
        try (SftpClient s = tracingServer(offsets)) {
            try {
                q.run(q.restore().get(0), s, (pos,total) -> fail());
                fail();
            } catch (TransferQueue.Changed expected) { }
        }
        assertTrue(offsets.isEmpty());
        assertFalse(q.result(job).exists());
    }

    @Test
    public void processDeathChangedSourceAndCancel() throws Exception {
        File src = tmp.newFile("app.apk");
        byte[] bytes = new byte[90000];
        new Random(41).nextBytes(bytes);
        Files.write(src.toPath(), bytes);
        TransferQueue q = queue("one");
        Job j = q.add("", src.getName(), null);
        try (SftpClient s = server()) {
            try {
                q.run(j, s, (p, total) -> j.stopped = true);
                fail();
            } catch (InterruptedIOException expected) {
            }
        }
        assertFalse(q.result(j).exists());
        assertEquals(32768, q.part(j).length());
        assertTrue(queue("other").restore().isEmpty());
        TransferQueue restored = queue("one");
        Job r = restored.restore().get(0);
        long time = src.lastModified();
        bytes[4]++;
        Files.write(src.toPath(), bytes);
        assertTrue(src.setLastModified(time));
        try (SftpClient s = server()) {
            try {
                restored.run(r, s, (p, total) -> {});
                fail();
            } catch (TransferQueue.Changed expected) {
            }
        }
        assertFalse(q.result(j).exists());
        bytes[4]--;
        Files.write(src.toPath(), bytes);
        assertTrue(src.setLastModified(time));
        try (SftpClient s = server()) {
            restored.run(r, s, (p, total) -> {});
        }
        assertArrayEquals(bytes, qBytes(restored.result(r)));
        assertEquals(64, r.value("done").length());
        restored.discard(r);
        assertTrue(restored.restore().isEmpty());
    }

    private static byte[] qBytes(File f) throws Exception {
        return Files.readAllBytes(f.toPath());
    }

    @Test
    public void uploadResumeAndCollision() throws Exception {
        byte[] data = new byte[80314];
        new Random(48).nextBytes(data);
        Uri uri = Uri.parse("content://sample/build");
        ContentResolver resolver = RuntimeEnvironment.getApplication().getContentResolver();
        org.robolectric.shadows.ShadowContentResolver shadow = Shadows.shadowOf(resolver);
        shadow.registerInputStreamSupplier(uri, () -> new ByteArrayInputStream(data));
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(
                "sample",
                new ContentProvider() {
                    public boolean onCreate() {
                        return true;
                    }

                    public String getType(Uri u) {
                        return null;
                    }

                    public Uri insert(Uri u, ContentValues v) {
                        return null;
                    }

                    public int delete(Uri u, String w, String[] args) {
                        return 0;
                    }

                    public int update(Uri u, ContentValues v, String w, String[] args) {
                        return 0;
                    }

                    public android.database.Cursor query(
                            Uri u,
                            String[] projection,
                            String selection,
                            String[] args,
                            String sort) {
                        android.database.MatrixCursor c =
                                new android.database.MatrixCursor(projection);
                        c.addRow(new Object[] {"app.apk", data.length, 1234L});
                        return c;
                    }
                });
        File original = tmp.newFile("app.apk");
        TransferQueue q = queue("one");
        Job j = q.add("", null, uri);
        assertFalse(resolver.getPersistedUriPermissions().isEmpty());
        Job second = queue("two").add("", null, uri);
        queue("two").discard(second);
        assertFalse(resolver.getPersistedUriPermissions().isEmpty());
        try (SftpClient s = server()) {
            try {
                q.run(j, s, (p, total) -> j.stopped = true);
                fail();
            } catch (InterruptedIOException expected) {
            }
        }
        assertEquals(0, original.length());
        assertFalse(new File(tmp.getRoot(), "app (1).apk").exists());
        Job restored = q.restore().get(0);
        try (SftpClient s = server()) {
            q.run(restored, s, (p, total) -> {});
        }
        assertEquals(0, original.length());
        assertArrayEquals(data, qBytes(new File(tmp.getRoot(), "app (1).apk")));
        assertTrue(resolver.getPersistedUriPermissions().isEmpty());
        try {
            q.retain(restored, Uri.parse("content://sample/wrong"));
            fail();
        } catch (TransferQueue.Changed expected) {
        }
        assertTrue(resolver.getPersistedUriPermissions().isEmpty());
        try(SftpClient s=server()){
            Job skip=q.add("",null,uri);
            skip.data.put("collision",1);
            q.run(skip,s,(n,total)->{});
            assertTrue(skip.data.getBoolean("skipped"));
            assertEquals(0,original.length());
            Job replace=q.add("",null,uri);
            replace.data.put("collision",2);
            q.run(replace,s,(n,total)->{});
            assertArrayEquals(data,Files.readAllBytes(original.toPath()));
        }
        Job cancelled = q.add("", null, uri);
        q.cancelUpload(cancelled);
        q.releaseUnused();
        assertTrue(resolver.getPersistedUriPermissions().isEmpty());
        Job old = q.add("", null, uri);
        old.data.put("start", 1);
        q.save(old);
        q.restore();
        assertTrue(resolver.getPersistedUriPermissions().isEmpty());
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        Job partial = q.add("", null, uri);
        try (SftpClient s = server()) {
            try {
                q.run(partial, s, (p, total) -> partial.stopped = true);
                fail();
            } catch (InterruptedIOException expected) {
            }
        }
        partial.stopped = false;
        try (SftpClient s = server()) {
            q.cleanup(partial, s);
        }
        assertFalse(new File(tmp.getRoot(), partial.temp()).exists());
        assertFalse(resolver.getPersistedUriPermissions().isEmpty());
    }

    @Test public void folderOperationsStayWithinTargetAndUseAtomicReplacement() throws Exception {
        try(SftpClient client=server()){
            client.ensureDirectory("reports");
            client.ensureDirectory("reports/weekly");
            client.ensureDirectory("reports/weekly");
            assertTrue(client.stat("reports/weekly").dir());
            assertThrows(IOException.class,()->client.ensureDirectory("reports/../unsafe"));
            File dir=new File(tmp.getRoot(),"reports/weekly");
            Files.write(new File(dir,"name").toPath(),new byte[]{1});
            Files.write(new File(dir,"new").toPath(),new byte[]{2});
            client.replace("reports/weekly/new","reports/weekly/name");
            assertArrayEquals(new byte[]{2},Files.readAllBytes(new File(dir,"name").toPath()));
            assertFalse(client.exists("reports/weekly/new"));
            assertThrows(IOException.class,()->client.ensureDirectory("reports/weekly/name"));
        }
    }

    @Test public void expiryOnlyRemovesTheExpiredAppCopyAndItsRecord() throws Exception {
        TransferQueue q=queue("expiry");
        byte[] bytes={1,2,3,4};
        File source=tmp.newFile("same.txt");
        Files.write(source.toPath(),bytes);
        Job old=q.add("","same.txt",null), recent=q.add("","same.txt",null);
        try (SftpClient client=server()) {
            q.run(old,client,(pos,total)->{});
            q.run(recent,client,(pos,total)->{});
        }
        File saved=new File(tmp.newFolder(),"same.txt");
        Files.copy(q.result(old).toPath(),saved.toPath());
        old.data.put("downloadUri",Uri.fromFile(saved).toString());
        old.data.put("start",System.currentTimeMillis()-TransferQueue.TTL+60000L);
        q.save(old);
        assertEquals(2,q.restore().size());
        assertTrue(q.result(old).exists());
        old.data.put("start",System.currentTimeMillis()-TransferQueue.TTL);
        q.save(old);
        assertFalse(q.restore().isEmpty());
        assertFalse(q.result(old).exists());
        List<Job> remaining=q.restore();
        assertEquals(1,remaining.size());
        assertEquals(recent.value("id"),remaining.get(0).value("id"));
        for (File f:new File[]{source,saved,q.result(recent)}) assertArrayEquals(bytes,qBytes(f));
    }

    @Test
    public void expiredLocalPartRemoved() throws Exception {
        TransferQueue q = queue("one");
        Job j = q.add("", "hidden", null);
        j.data.put("start", 1);
        q.save(j);
        assertTrue(q.part(j).createNewFile());
        assertTrue(q.restore().isEmpty());
        assertFalse(q.part(j).exists());
    }
}
