package com.termux.app.mobile.desktop;

import android.app.Activity;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33, application=android.app.Application.class)
public class DesktopKeyboardTest {
    @Test public void padSnapshotPreservesLiftedIndexAndPointerIds() {
        android.view.MotionEvent.PointerCoords[] coords = new android.view.MotionEvent.PointerCoords[2];
        for (int i = 0; i < coords.length; i++) {
            coords[i] = new android.view.MotionEvent.PointerCoords();
            coords[i].x = 30 + i * 80;
            coords[i].y = 50;
        }
        android.view.MotionEvent event = android.view.MotionEvent.obtain(1, 2,
            android.view.MotionEvent.ACTION_POINTER_UP | (1 << android.view.MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            2, new int[]{4, 9}, coords, 0, 1, 1, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
        try {
            assertTrue(DesktopWebView.padScript(event).endsWith("(6,1,[[4,30,50],[9,110,50]])"));
            event.setAction(android.view.MotionEvent.ACTION_CANCEL);
            assertTrue(DesktopWebView.padScript(event).endsWith("(3,0,[])"));
        } finally { event.recycle(); }
    }

    @Test public void rootInsetsNotifyEvenWhenParentConsumedIme() {
        try (org.robolectric.android.controller.ActivityController<Activity> owner=
                 Robolectric.buildActivity(Activity.class).setup()) {
            DesktopWebView viewer=new DesktopWebView(owner.get());
            owner.get().setContentView(viewer);
            viewer.acceptInput(true);
            int ime=android.view.WindowInsets.Type.ime();
            android.view.WindowInsets shown=new android.view.WindowInsets.Builder()
                .setVisible(ime,true).build();
            android.view.WindowInsets hidden=new android.view.WindowInsets.Builder()
                .setVisible(ime,false).build();
            viewer.observeRootInsets(shown);
            viewer.observeRootInsets(null);
            assertNull(shadowOf(viewer).getLastEvaluatedJavascript());
            viewer.observeRootInsets(hidden);
            assertTrue(shadowOf(viewer).getLastEvaluatedJavascript().contains("desktopimehidden"));
        }
    }

    @Test public void androidKeyboardDismissalClosesOnlyTheActiveToolbar() {
        try (org.robolectric.android.controller.ActivityController<Activity> owner=
                 Robolectric.buildActivity(Activity.class).setup()) {
            DesktopWebView viewer=new DesktopWebView(owner.get());
            owner.get().setContentView(viewer);
            viewer.updateKeyboardVisibility(true);
            viewer.updateKeyboardVisibility(false);
            assertNull("inactive",shadowOf(viewer).getLastEvaluatedJavascript());
            viewer.acceptInput(true);
            viewer.updateKeyboardVisibility(false);
            assertNull("hidden",shadowOf(viewer).getLastEvaluatedJavascript());
            viewer.updateKeyboardVisibility(true);
            assertNull(shadowOf(viewer).getLastEvaluatedJavascript());
            viewer.updateKeyboardVisibility(false);
            assertTrue(shadowOf(viewer).getLastEvaluatedJavascript().contains("desktopimehidden"));
        }
    }
}
