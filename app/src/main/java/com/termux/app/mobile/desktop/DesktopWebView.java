package com.termux.app.mobile.desktop;

import android.content.Context;
import android.content.SharedPreferences;
import android.webkit.JavascriptInterface;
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
        addJavascriptInterface(new ToolbarPreferences(context), "DesktopPreferences");
    }

    // No caller-supplied keys or arbitrary text. Only guide, side, height percentage,
    // direct mode and sensitivity in tenths can cross this interface.
    static final class ToolbarPreferences {
        private final SharedPreferences preferences;

        ToolbarPreferences(Context context) {
            preferences = context.getSharedPreferences("desktop_toolbar", Context.MODE_PRIVATE);
        }

        static boolean valid(String state) {
            return state != null && state.length() <= 12 &&
                state.matches("[01],[01],([0-9]{1,2}|100),[01],([5-9]|[12][0-9]|30)");
        }

        @JavascriptInterface public String load() {
            String state = preferences.getString("state", "");
            return valid(state) ? state : "";
        }

        @JavascriptInterface public void save(String state) {
            if (valid(state)) preferences.edit().putString("state", state).apply();
        }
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
