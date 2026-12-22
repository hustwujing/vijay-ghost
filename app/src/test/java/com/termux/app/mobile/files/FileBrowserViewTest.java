package com.termux.app.mobile.files;

import android.app.Activity;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import com.termux.R;
import org.robolectric.util.ReflectionHelpers;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import java.util.*;
import java.io.*;
import static org.junit.Assert.*;
import static com.termux.app.mobile.files.FileTreeTest.entry;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,application=android.app.Application.class,qualifiers="mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class FileBrowserViewTest {
    @Test public void deniedFolderCanRetryOrSwitchWithoutStartingTransfers() throws Exception {
        try (org.robolectric.android.controller.ActivityController<Activity> owner =
                Robolectric.buildActivity(Activity.class).setup()) {
            Activity a=owner.get();
            a.setTheme(R.style.Theme_MobileRelay);
            FileTree tree=new FileTree();
            tree.loaded("",Arrays.asList(entry("Downloads/"),entry("Vijay-Transfer/")));
            tree.toggle("Downloads/");
            tree.denied("Downloads/");
            List<String> requests=new ArrayList<>();
            FileBrowserView ui=new FileBrowserView(a,"Mac",tree,requests::add,()->fail(),()->fail());
            a.setContentView(ui);
            layout(ui,320,530);
            for(String tag : Arrays.asList("file_access_retry","file_access_alternate")) {
                ui.list.performItemClick(ui.list.getChildAt(1),1,1);
                android.app.AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
                assertTrue(dialog.isShowing());
                dialog.getWindow().getDecorView().findViewWithTag(tag).performClick();
            }
            assertEquals(Arrays.asList("Downloads/","Vijay-Transfer/"),requests);
            assertEquals("Vijay-Transfer/",tree.folder);
            assertTrue(tree.selected.isEmpty());
        }
    }

    @Test public void sameNamesStayDistinctAndSelectionOnlyChangesOnDone() {
        try (org.robolectric.android.controller.ActivityController<Activity> owner =
                 Robolectric.buildActivity(Activity.class).setup()) {
            Activity a=owner.get();
            a.setTheme(R.style.Theme_MobileRelay);
            FileTree tree=new FileTree();
            tree.selected.add("first/note.txt");
            tree.selected.add("second/note.txt");
            FileBrowserView ui=new FileBrowserView(a,"Mac",tree,x->fail(),()->fail(),()->fail());
            for(boolean commit:new boolean[]{false,true}) {
                ui.selectionSheet();
                android.app.AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
                ListView list=dialog.getListView();
                assertEquals(2,list.getCount());
                String keep=list.getItemAtPosition(1).toString();
                list.performItemClick(list.getAdapter().getView(0,null,list),0,0);
                assertEquals(2,tree.selected.size());
                if(commit)dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
                else dialog.cancel();
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                assertEquals(commit?1:2,tree.selected.size());
                assertTrue(tree.selected.contains(keep));
            }
        }
    }

    @Test public void pdfFailureShowsReasonWithoutPageActions() {
        try (org.robolectric.android.controller.ActivityController<Activity> owner =
                 Robolectric.buildActivity(Activity.class).setup()) {
            Activity a=owner.get();
            a.setTheme(R.style.Theme_MobileRelay);
            FilePreview preview=new FilePreview(a,"large.pdf");
            LinearLayout navigation=ReflectionHelpers.getField(preview,"navigation");
            assertEquals(View.GONE,navigation.getVisibility());
            navigation.setVisibility(View.VISIBLE);
            ReflectionHelpers.callInstanceMethod(preview,"fail",ReflectionHelpers.ClassParameter.from(String.class,"32 MiB"));
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertEquals(View.GONE,navigation.getVisibility());
            TextView status=ReflectionHelpers.getField(preview,"status");
            assertEquals("32 MiB",status.getText().toString());
            org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().dismiss();
        }
    }

    @Test public void fileWindowAllowsScreenshots() {
        android.content.Context c = org.robolectric.RuntimeEnvironment.getApplication();
        new com.termux.app.mobile.shortcut.ConnectionShortcutRepository(c).save(
                new com.termux.app.mobile.shortcut.ConnectionShortcut("files","Files","host","tester"));
        android.content.Intent intent = new android.content.Intent(c,RemoteFilesActivity.class)
                .putExtra("shortcut","files");
        try (org.robolectric.android.controller.ActivityController<RemoteFilesActivity> owner =
                Robolectric.buildActivity(RemoteFilesActivity.class,intent).create()) {
            assertFalse(owner.get().isFinishing());
            assertEquals(0,owner.get().getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE);
        }
    }

    @Test public void transferCenterReflowsAndOnlyRemovesConfirmedSubset() throws Exception {
        android.content.Context c=org.robolectric.RuntimeEnvironment.getApplication();
        new com.termux.app.mobile.shortcut.ConnectionShortcutRepository(c).save(
            new com.termux.app.mobile.shortcut.ConnectionShortcut("jobs","Studio","host","demo"));
        android.content.Intent intent=new android.content.Intent(c,RemoteFilesActivity.class).putExtra("shortcut","jobs");
        try(org.robolectric.android.controller.ActivityController<RemoteFilesActivity> owner=
                Robolectric.buildActivity(RemoteFilesActivity.class,intent).create()){
            RemoteFilesActivity a=owner.get();
            java.util.concurrent.ExecutorService metadata=ReflectionHelpers.getStaticField(RemoteFilesActivity.class,"WORK");
            metadata.submit(()->{}).get(3,java.util.concurrent.TimeUnit.SECONDS);
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            TransferQueue queue=new TransferQueue(c,"demo",new javax.crypto.spec.SecretKeySpec(new byte[32],"AES"));
            ReflectionHelpers.setField(a,"queue",queue);
            Map<String,TransferQueue.Job> tasks=ReflectionHelpers.getField(a,"tasks");
            TransferQueue.Job paused=queue.add("","notes.pdf",null);
            paused.data.put("size",4096).put("bytes",2048);
            tasks.put(paused.value("id"),paused);
            for(String name:new String[]{"report.pdf","slides.pdf"}){
                TransferQueue.Job job=queue.add("",name,null);
                job.data.put("done","ok").put("size",1024);
                queue.save(job);
                tasks.put(job.value("id"),job);
            }
            FileBrowserView ui=ReflectionHelpers.getField(a,"browser");
            ui.showTransfers(true);
            ReflectionHelpers.callInstanceMethod(a,"render");
            for(int[] size:new int[][]{{280,520},{372,788},{790,320}}){
                int w=size[0],h=size[1];layout(ui,w,h);
                Button filter=ui.findViewWithTag("transfer_filter"),batch=ui.findViewWithTag("transfer_batch");
                assertTrue(filter.getHeight()>=48 && batch.getHeight()>=48);
                assertTrue(filter.getRight()+10<=batch.getLeft()||filter.getBottom()+10<=batch.getTop());
                if(System.getenv("VG_TREE_PREVIEW")!=null){
                    Bitmap bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
                    ui.draw(new Canvas(bitmap));
                    try(FileOutputStream out=new FileOutputStream(System.getenv("VG_TREE_PREVIEW")+"/transfers-"+w+".png")){
                        bitmap.compress(Bitmap.CompressFormat.PNG,100,out);
                    }
                }
            }
            ReflectionHelpers.setField(a,"filter","已完成");
            ReflectionHelpers.callInstanceMethod(a,"render");
            ui.findViewWithTag("transfer_batch").performClick();
            android.app.AlertDialog menu=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertEquals(1,menu.getListView().getCount());
            org.robolectric.Shadows.shadowOf(menu).clickOnItem(0);
            android.app.AlertDialog confirm=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertEquals(3,tasks.size());
            confirm.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            java.util.concurrent.ExecutorService deletes=ReflectionHelpers.getStaticField(RemoteFilesActivity.class,"DOWNLOAD_REMOVAL");
            deletes.submit(()->{}).get(3,java.util.concurrent.TimeUnit.SECONDS);
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertEquals(1,tasks.size());
            assertTrue(queue.record(paused).getBaseFile().exists());
        }
    }

    @Test public void portrait() throws Exception { verify(390,780); }
    @Test public void landscape() throws Exception { verify(790,320); }
    @Test public void narrow() throws Exception { verify(280,496); }

    private void verify(int width,int height) throws Exception {
        try (org.robolectric.android.controller.ActivityController<Activity> owner =
                Robolectric.buildActivity(Activity.class).setup()) {
            Activity a=owner.get();
            a.setTheme(R.style.Theme_MobileRelay);
            FileTree tree=new FileTree();
            tree.loaded("",Arrays.asList(entry("Desktop/"),entry("Downloads/"),entry("Documents/"),
                entry("Pictures/"),entry("Music/"),entry("Movies/"),entry(".ssh/"),entry("notes.txt")));
            List<String> requests=new ArrayList<>();
            FileBrowserView ui=new FileBrowserView(a,"Studio Mac",tree,requests::add,()->{},()->{});
            a.setContentView(ui);
            layout(ui,width,height);
            assertEquals(7,ui.list.getCount());
            ui.list.performItemClick(ui.list.getChildAt(1),1,1);
            assertEquals(Collections.singletonList("Documents/"),requests);
            tree.loaded("Documents/",Arrays.asList(entry("Archive/"),entry("报告.pdf"),entry("项目计划与相关资料汇总 2026 December.xlsx")));
            tree.toggle("Documents/Archive/");
            tree.loaded("Documents/Archive/",Arrays.asList(entry("notes.txt"),entry("项目说明.pdf")));
            tree.toggle("Documents/报告.pdf");
            tree.toggle("Documents/Archive/notes.txt");
            ui.refresh();
            layout(ui,width,height);
            assertEquals(12,ui.list.getCount());
            assertTrue(ui.list.getHeight()>96);
            if(System.getenv("VG_TREE_PREVIEW")!=null) {
                Bitmap bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
                ui.draw(new Canvas(bitmap));
                try(FileOutputStream out=new FileOutputStream(System.getenv("VG_TREE_PREVIEW")+"/tree-"+width+".png")){
                    bitmap.compress(Bitmap.CompressFormat.PNG,100,out);
                }
            }
            ui.showTransfers(true);
            assertEquals(View.GONE,ui.list.getVisibility());
            ui.showTransfers(false);
            assertEquals(2,tree.selected.size());
            ui.list.performItemClick(ui.list.getChildAt(1),1,1);
            assertEquals(7,ui.list.getCount());
            assertEquals("",tree.folder);
            assertEquals(2,tree.selected.size());
        }
    }
    private void layout(View v,int w,int h){
        v.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));
        v.layout(0,0,w,h);
    }
}
