package com.termux.app.mobile.files;

import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.widget.LinearLayout;
import com.termux.app.mobile.files.TransferQueue.Job;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.shortcut.ConnectionShortcutRepository;
import java.util.Map;
import java.util.concurrent.*;
import javax.crypto.spec.SecretKeySpec;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28, application=android.app.Application.class)
public class PausedTransferTest {
    private static TransferActions controls(LinearLayout jobs, int index) {
        LinearLayout card = (LinearLayout) jobs.getChildAt(index + 1);
        return (TransferActions) card.getChildAt(card.getChildCount()-1);
    }

    @Test public void cancellingOnePausedDownloadDoesNotDisableTheOther() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        new ConnectionShortcutRepository(c).save(new ConnectionShortcut("files","Files","host","tester"));
        Intent intent = new Intent(c,RemoteFilesActivity.class).putExtra("shortcut","files");
        ExecutorService work = ReflectionHelpers.getStaticField(RemoteFilesActivity.class,"WORK");
        CountDownLatch release = new CountDownLatch(1);
        try (org.robolectric.android.controller.ActivityController<RemoteFilesActivity> owner =
                Robolectric.buildActivity(RemoteFilesActivity.class,intent).create()) {
            work.submit(()->{}).get(5,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            RemoteFilesActivity a = owner.get();
            TransferQueue q = new TransferQueue(c,ReflectionHelpers.callInstanceMethod(a,"owner"),
                    new SecretKeySpec(new byte[32],"AES"));
            ReflectionHelpers.setField(a,"queue",q);
            Map<String,Job> tasks = ReflectionHelpers.getField(a,"tasks");
            Map<Job,String> status = ReflectionHelpers.getField(a,"status");
            Job first = q.add("","one.bin",null);
            Job second = q.add("","two.bin",null);
            for (Job j : new Job[]{first,second}) {
                j.stopped=true;
                j.data.put("size",1024).put("bytes",256);
                q.save(j);
                tasks.put(j.value("id"),j);
                status.put(j,"已暂停");
            }
            ReflectionHelpers.callInstanceMethod(a,"render");
            LinearLayout jobs = ReflectionHelpers.getField(a,"jobs");
            work.submit(() -> { release.await(8,TimeUnit.SECONDS);return null; });
            try {
                assertTrue(controls(jobs,1).getAction(0).performClick());
                assertFalse(second.stopped);
                assertEquals("等待续传",status.get(second));
                assertTrue(controls(jobs,0).getAction(1).performClick());
                assertEquals("正在取消…",status.get(first));
                // No file/network queue progress is required to cancel a paused download.
                ExecutorService deletes=ReflectionHelpers.getStaticField(RemoteFilesActivity.class,"DOWNLOAD_REMOVAL");
                deletes.submit(()->{}).get(3,TimeUnit.SECONDS);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                assertFalse(tasks.containsKey(first.value("id")));
                assertFalse(q.record(first).getBaseFile().exists());
                assertTrue(q.record(second).getBaseFile().exists());
                assertFalse(second.stopped);
                assertEquals("等待续传",status.get(second));
                assertTrue(controls(jobs,0).getAction(0).performClick());
                assertEquals("已暂停", status.get(second));
                assertTrue(controls(jobs,0).getAction(0).performClick());
                assertEquals("等待续传", status.get(second));
                assertFalse(second.stopped);
                // Withdraw the last queued retry before unblocking metadata. Network
                // workers now outlive the metadata queue and the containing screen.
                controls(jobs,0).getAction(0).performClick();
                assertEquals("已暂停",status.get(second));
            } finally {
                release.countDown();
                work.submit(()->{}).get(5,TimeUnit.SECONDS);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
            }
            assertFalse(tasks.containsKey(first.value("id")));
            assertTrue(tasks.containsKey(second.value("id")));
        }
    }

    @Test public void deletingCompletedCopiesDoesNotWaitForBusyTransferWorker() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        new ConnectionShortcutRepository(c).save(new ConnectionShortcut("files","Files","host","tester"));
        Intent intent = new Intent(c,RemoteFilesActivity.class).putExtra("shortcut","files");
        ExecutorService work = ReflectionHelpers.getStaticField(RemoteFilesActivity.class,"WORK");
        CountDownLatch release = new CountDownLatch(1);
        try (org.robolectric.android.controller.ActivityController<RemoteFilesActivity> owner =
                Robolectric.buildActivity(RemoteFilesActivity.class,intent).create()) {
            work.submit(()->{}).get(5,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            RemoteFilesActivity a = owner.get();
            TransferQueue q = new TransferQueue(c,ReflectionHelpers.callInstanceMethod(a,"owner"),
                    new SecretKeySpec(new byte[32],"AES"));
            ReflectionHelpers.setField(a,"queue",q);
            Map<String,Job> tasks = ReflectionHelpers.getField(a,"tasks");
            Job first = q.add("", "same.bin", null);
            Job second = q.add("", "same.bin", null);
            Job exporting = q.add("", "export.bin", null);
            Job downloading = q.add("", "active.bin", null);
            assertTrue(q.part(downloading).createNewFile());
            for (Job j : new Job[]{first,second,exporting}) {
                j.data.put("done","verified").put("size",0).put("downloadUri","content://downloads/42");
                assertTrue(q.result(j).getParentFile().mkdirs());
                assertTrue(q.result(j).createNewFile());
                q.save(j);
                tasks.put(j.value("id"),j);
            }
            tasks.put(downloading.value("id"),downloading);
            ReflectionHelpers.callInstanceMethod(a,"render");
            LinearLayout jobs = ReflectionHelpers.getField(a,"jobs");
            ExecutorService deletes=ReflectionHelpers.getStaticField(RemoteFilesActivity.class,"DOWNLOAD_REMOVAL");
            ReflectionHelpers.setField(a,"filter","已完成");
            ReflectionHelpers.callInstanceMethod(a,"render");
            assertEquals(4,jobs.getChildCount());
            ReflectionHelpers.setField(a,"filter","已暂停");
            ReflectionHelpers.callInstanceMethod(a,"render");
            assertEquals(2,jobs.getChildCount());
            ReflectionHelpers.setField(a,"filter","全部");
            ReflectionHelpers.callInstanceMethod(a,"render");
            Future<Boolean> busy=work.submit(()->release.await(15,TimeUnit.SECONDS));
            try {
                ReflectionHelpers.setField(a,"exportId",exporting.value("id"));
                a.onActivityResult(18,android.app.Activity.RESULT_OK,
                        new Intent().setData(android.net.Uri.parse("content://documents/export")));
                java.util.Set<Job> saving=ReflectionHelpers.getField(a,"saving");
                assertTrue(saving.contains(exporting));
                ReflectionHelpers.callInstanceMethod(a,"cancel",
                        ReflectionHelpers.ClassParameter.from(Job.class,exporting));
                for (Job j : new Job[]{first,second}) {
                    assertTrue(controls(jobs,0).getAction(2).performClick());
                    android.app.AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
                    dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
                    Shadows.shadowOf(Looper.getMainLooper()).idle();
                    deletes.submit(()->{}).get(3,TimeUnit.SECONDS);
                    Shadows.shadowOf(Looper.getMainLooper()).idle();
                    assertFalse(busy.isDone());
                    assertFalse(tasks.containsKey(j.value("id")));
                    assertFalse(q.result(j).exists());
                    assertFalse(q.record(j).getBaseFile().exists());
                    assertTrue(q.part(downloading).exists());
                    assertTrue(q.record(downloading).getBaseFile().exists());
                    if (j==first) assertTrue(q.result(second).exists());
                }
                assertEquals(2,tasks.size());
                assertTrue(q.result(exporting).exists());
                assertTrue(q.record(exporting).getBaseFile().exists());
            } finally {
                release.countDown();
                work.submit(()->{}).get(5,TimeUnit.SECONDS);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
            }
        }
    }
}
