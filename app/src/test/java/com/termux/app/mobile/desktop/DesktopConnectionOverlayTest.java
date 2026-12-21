package com.termux.app.mobile.desktop;

import android.app.Activity;
import android.graphics.Rect;
import android.view.View;
import android.widget.TextView;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,application=android.app.Application.class,qualifiers="mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class DesktopConnectionOverlayTest {
    @Test public void loadingTextFitsPortrait() { verify(372,750,1f); }
    @Test public void loadingTextFitsLandscape() { verify(750,310,1f); }
    @Test public void loadingTextFitsShortViewport() { verify(600,230,1.3f); }
    @Test public void loadingTextFitsNarrowViewport() { verify(300,450,1.5f); }
    private Rect bounds(DesktopConnectionOverlay overlay,View view) {
        Rect r=new Rect(0,0,view.getWidth(),view.getHeight());
        overlay.offsetDescendantRectToMyCoords(view,r);
        return r;
    }
    private void verify(int w,int h,float font) {
        try (org.robolectric.android.controller.ActivityController<Activity> owner =
                Robolectric.buildActivity(Activity.class).setup()) {
            DesktopConnectionOverlay overlay=new DesktopConnectionOverlay(owner.get(),()->{});
            TextView status=overlay.findViewWithTag("desktop_loading");
            status.setTextSize(15*font);
            overlay.tip.setTextSize(14*font);
            overlay.tip.show(ConnectionTipView.Tip.SELECTING,2500);
            for (String message:new String[]{"正在检查 Mac 的连接状态…","正在连接 Mac…",
                    "正在连接 Mac，使用已保存的密码前需要验证身份。"}) {
                overlay.show(message,null);
                overlay.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));
                overlay.layout(0,0,w,h);
                Rect text=bounds(overlay,status);
                assertTrue("clipped: "+text+" layout "+status.getLayout().getHeight(),
                    status.getLayout().getHeight()<=status.getHeight()-status.getTotalPaddingTop()-status.getTotalPaddingBottom());
                if(overlay.tip.getVisibility()==View.VISIBLE)
                    assertFalse("overlap: "+text+" "+bounds(overlay,overlay.tip),Rect.intersects(text,bounds(overlay,overlay.tip)));
                assertTrue(text.toString(),text.top>=0&&text.bottom<=h);
            }
        }
    }
}
