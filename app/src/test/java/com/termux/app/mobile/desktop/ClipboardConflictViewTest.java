package com.termux.app.mobile.desktop;

import android.app.Activity;
import android.graphics.Rect;
import android.view.View;
import android.widget.Button;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import java.util.ArrayList;
import java.util.Arrays;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28, application=android.app.Application.class, qualifiers="mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ClipboardConflictViewTest {
    @Test public void portrait() { verify(372,798,1); }
    @Test public void landscape() { verify(798,320,1); }
    @Test public void narrowLargeText() { verify(280,520,1.5f); }
    @Test public void shortLandscape() { verify(560,208,1); }

    @Test public void excludedPhoneLeavesMacAndSkipEnabled() {
        ClipboardConflictView view = new ClipboardConflictView(
            org.robolectric.RuntimeEnvironment.getApplication(), false, (card, choice) -> {});
        assertFalse(view.findViewWithTag("use_phone").isEnabled());
        assertTrue(view.findViewWithTag("use_mac").isEnabled());
        assertTrue(view.findViewWithTag("keep_both").isEnabled());
    }

    private void verify(int w,int h,float scale) {
        try (org.robolectric.android.controller.ActivityController<Activity> owner =
                 Robolectric.buildActivity(Activity.class).setup()) {
            ArrayList<Integer> choices = new ArrayList<>();
            ClipboardConflictView view = new ClipboardConflictView(owner.get(), true, (card, choice) -> choices.add(choice));
            Button phone = view.findViewWithTag("use_phone");
            Button mac = view.findViewWithTag("use_mac");
            Button skip = view.findViewWithTag("keep_both");
            for (Button b : Arrays.asList(phone,mac,skip)) b.setTextSize(b.getTextSize()*scale);
            view.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));
            view.layout(0,0,w,h);
            assertEquals(h>=268,phone.getCompoundDrawables()[1]!=null);
            assertEquals(1, phone.getLineCount());
            assertEquals(1, mac.getLineCount());
            assertEquals(phone.getHeight(),mac.getHeight());
            assertTrue(Math.abs(phone.getWidth()-mac.getWidth())<=1);
            if (System.getenv("VG_CARD_PREVIEW") != null) {
                android.graphics.Bitmap bitmap=android.graphics.Bitmap.createBitmap(w,h,android.graphics.Bitmap.Config.ARGB_8888);
                bitmap.eraseColor(0xff567184);
                view.draw(new android.graphics.Canvas(bitmap));
                try (java.io.FileOutputStream out=new java.io.FileOutputStream(System.getenv("VG_CARD_PREVIEW")+"/card-"+w+".png")) {
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);
                } catch (java.io.IOException e) { throw new AssertionError(e); }
            }
            Rect prev = new Rect();
            for (Button b : Arrays.asList(phone,mac,skip)) {
                Rect r = new Rect(0,0,b.getWidth(),b.getHeight());
                view.offsetDescendantRectToMyCoords(b,r);
                assertTrue(r.toString(),r.left>=0 && r.right<=w && r.top>=0 && r.bottom<=h);
                assertTrue(r.height()>=48);
                assertFalse(Rect.intersects(prev,r));
                assertTrue(b.getLayout().getHeight()<=b.getHeight()-b.getCompoundPaddingTop()-b.getCompoundPaddingBottom());
                prev=r;
                b.performClick();
            }
            assertEquals(Arrays.asList(2,1,0),choices);
        }
    }
}
