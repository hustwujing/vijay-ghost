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
            } finally {
                release.countDown();
                work.submit(()->{}).get(5,TimeUnit.SECONDS);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
            }
            assertFalse(tasks.containsKey(first.value("id")));
            assertTrue(tasks.containsKey(second.value("id")));
        }
    }
}
