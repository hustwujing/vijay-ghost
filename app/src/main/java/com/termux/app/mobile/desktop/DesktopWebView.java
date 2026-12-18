package com.termux.app.mobile.desktop;

import android.content.Context;
import android.os.Build;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.webkit.WebSettings;
import android.webkit.WebView;

/** Block dispatch synchronously even while the page is processing an input pause. */
final class DesktopWebView extends WebView {
    private boolean acceptingInput;

    DesktopWebView(Context context) {
        super(context);
        setSaveEnabled(false);
        setSaveFromParentEnabled(false);
        if (Build.VERSION.SDK_INT >= 26) setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        WebSettings settings = getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setDomStorageEnabled(false);
        settings.setSaveFormData(false);
        settings.setSavePassword(false);
        settings.setSupportMultipleWindows(false);
        settings.setJavaScriptEnabled(true);
    }

    void acceptInput(boolean enabled) {
        acceptingInput = enabled;
        if (!enabled) clearFocus();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        return !acceptingInput || super.dispatchTouchEvent(event);
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        return !acceptingInput || super.dispatchGenericMotionEvent(event);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        return !acceptingInput || super.dispatchKeyEvent(event);
    }
}
