package com.termux.app.mobile.files;

import android.app.Activity;
import android.view.View;
import android.widget.Button;
import com.termux.R;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import java.util.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28, application=android.app.Application.class, qualifiers="mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class TransferActionsTest {
    @Test public void huaweiAndRotation() { verify(284,1,true); verify(632,1,true); }
    @Test public void smallPhoneAndLargeFont() { verify(192,1,false); verify(284,1.5f,false); }
    @Test public void largestFont() { verify(192,2,false); }

    @Test public void pausedPairAcceptsTouchOnBothButtons() {
        try (org.robolectric.android.controller.ActivityController<Activity> owner =
                Robolectric.buildActivity(Activity.class).setup()) {
            Activity a=owner.get();
            a.setTheme(R.style.Theme_MobileRelay);
            List<String> calls=new ArrayList<>();
            TransferActions bar=new TransferActions(a);
            a.setContentView(bar);
            assertTrue(bar.isAttachedToWindow());
            bar.addAction("继续",()->calls.add("resume"));
            bar.addAction("取消",()->calls.add("cancel"));
            bar.measure(View.MeasureSpec.makeMeasureSpec(284, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            bar.layout(0,0,284,bar.getMeasuredHeight());
            for (int i=0;i<2;i++) {
                Button b=bar.getAction(i);
                float x=(b.getLeft()+b.getRight())/2f;
                for (int action : new int[]{android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_UP}) {
                    android.view.MotionEvent e=android.view.MotionEvent.obtain(0,action*50,action,x,24,0);
                    try { assertTrue(bar.dispatchTouchEvent(e)); } finally { e.recycle(); }
                }
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            }
            assertEquals(Arrays.asList("resume","cancel"),calls);
        }
    }

    private void verify(int width,float scale,boolean inline) {
        try (org.robolectric.android.controller.ActivityController<Activity> owner =
                Robolectric.buildActivity(Activity.class).setup()) {
            Activity a=owner.get();
            a.setTheme(R.style.Theme_MobileRelay);
            List<String> calls=new ArrayList<>();
            TransferActions bar=new TransferActions(a);
            bar.addAction("打开",()->calls.add("open"));
            bar.addAction("另存为",()->calls.add("save"));
            bar.addAction("删除应用内副本",()->calls.add("delete"));
            Button delete=bar.getAction(2);
            for(int i=0;i<3;i++) bar.getAction(i).setTextSize(14*scale);
            bar.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
            bar.layout(0,0,width,bar.getMeasuredHeight());
            assertEquals(inline,delete.getTop()==0);
            if(inline)assertEquals(10,delete.getLeft()-bar.getChildAt(0).getRight());
            else assertEquals(10,delete.getTop()-bar.getChildAt(0).getBottom());
            for(int i=0;i<3;i++) {
                Button b=bar.getAction(i);
                assertEquals(1,b.getLineCount());
                assertEquals(0,b.getLayout().getEllipsisCount(0));
                assertTrue(b.getWidth()>=48 && b.getHeight()>=48);
                assertTrue(b.getPaint().measureText(b.getText().toString())<=b.getWidth()-b.getCompoundPaddingLeft()-b.getCompoundPaddingRight());
                b.performClick();
            }
            assertEquals(Arrays.asList("open","save","delete"),calls);
        }
    }
}
