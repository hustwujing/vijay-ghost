package com.termux.app.mobile.files;

import android.app.Activity;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import com.termux.R;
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
