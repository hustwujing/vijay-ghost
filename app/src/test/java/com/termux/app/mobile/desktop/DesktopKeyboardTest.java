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
