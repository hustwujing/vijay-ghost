package com.termux.app.mobile.files;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;
import com.termux.R;
import java.io.FileOutputStream;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28, application=android.app.Application.class, qualifiers="mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class TransferProgressViewTest {
    @Test public void keepsTotalAndShowsVerificationSeparately() throws Exception {
        try (org.robolectric.android.controller.ActivityController<Activity> owner =
                Robolectric.buildActivity(Activity.class).setup()) {
            Activity a=owner.get();
            a.setTheme(R.style.Theme_MobileRelay);
            TransferProgressView v = new TransferProgressView(a);
            a.setContentView(v);
            v.show("下载中",3145728,8388608,"512 KB/秒 · 预计还需 26 秒",-1);
            measure(v,284);
            ProgressBar main=(ProgressBar)v.getChildAt(1);
            assertEquals(375,main.getProgress());
            String amounts=((TextView)v.getChildAt(2)).getText().toString();
            assertTrue(amounts.contains(" / "));
            if(System.getenv("VG_TREE_PREVIEW")!=null) {
                Bitmap bitmap=Bitmap.createBitmap(v.getWidth(),v.getHeight(),Bitmap.Config.ARGB_8888);
                bitmap.eraseColor(0xffffffff);
                v.draw(new Canvas(bitmap));
                try(FileOutputStream out=new FileOutputStream(System.getenv("VG_TREE_PREVIEW")+"/download-progress.png")){
                    bitmap.compress(Bitmap.CompressFormat.PNG,100,out);
                }
            }
            v.show("已暂停",3145728,8388608,"",-1);
            assertEquals(375,main.getProgress());
            assertEquals(View.GONE,v.getChildAt(4).getVisibility());
            v.show("校验中 · 25%",8388608,8388608,"512 KB/秒 · 预计还需 12 秒",25);
            measure(v,192);
            assertEquals(1000,main.getProgress());
            assertEquals(250,((ProgressBar)v.getChildAt(3)).getProgress());
            assertEquals(View.VISIBLE,v.getChildAt(3).getVisibility());
            TextView eta=(TextView)v.getChildAt(4);
            assertTrue(eta.getLayout().getHeight()<=eta.getHeight()-eta.getPaddingTop());
        }
    }

    @Test public void failedPublicationDoesNotLookCompleteAndRetryRestoresProgress() {
        try (org.robolectric.android.controller.ActivityController<Activity> owner =
                Robolectric.buildActivity(Activity.class).setup()) {
            Activity a=owner.get();
            a.setTheme(R.style.Theme_MobileRelay);
            TransferProgressView v=new TransferProgressView(a);
            a.setContentView(v);
            TextView percent=(TextView)((android.view.ViewGroup)v.getChildAt(0)).getChildAt(1);
            v.show("远端拒绝访问",26,26,"正在完成",100,true);
            measure(v,192);
            assertEquals("未完成",percent.getText().toString());
            assertTrue(((TextView)v.getChildAt(2)).getText().toString().startsWith("已传 "));
            for (int i:new int[]{1,3,4}) assertEquals(View.GONE,v.getChildAt(i).getVisibility());
            v.show("上传中",13,26,"", -1,false);
            assertEquals("50%",percent.getText().toString());
            assertEquals(View.VISIBLE,v.getChildAt(1).getVisibility());
        }
    }

    private void measure(View v,int width) {
        v.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
        v.layout(0,0,width,v.getMeasuredHeight());
    }
}
