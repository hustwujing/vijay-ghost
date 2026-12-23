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
    private volatile boolean acceptingInput;
    private volatile android.graphics.RectF padBounds;
    private boolean padStream;
    private boolean imeVisible;

    // A decor view using adjustResize may consume IME insets before they reach
    // the WebView. Observe the window itself after layout, including IME gestures.
    private final android.view.ViewTreeObserver.OnGlobalLayoutListener keyboardLayout =
        () -> observeRootInsets(getRootWindowInsets());

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getViewTreeObserver().addOnGlobalLayoutListener(keyboardLayout);
    }

    @Override protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnGlobalLayoutListener(keyboardLayout);
        imeVisible = false;
        super.onDetachedFromWindow();
    }

    void observeRootInsets(android.view.WindowInsets root) {
        if (root != null && Build.VERSION.SDK_INT >= 30)
            updateKeyboardVisibility(root.isVisible(android.view.WindowInsets.Type.ime()));
    }

    @Override public android.view.WindowInsets onApplyWindowInsets(android.view.WindowInsets insets) {
        if (Build.VERSION.SDK_INT >= 30) observeRootInsets(getRootWindowInsets());
        else updateKeyboardVisibility(androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(insets, this)
            .isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()));
        return super.onApplyWindowInsets(insets);
    }

    void updateKeyboardVisibility(boolean visible) {
        // Android Back can dismiss the IME while the HTML input retains focus.
        // Only a visible-to-hidden transition should close the shortcut strip.
        if (imeVisible && !visible && acceptingInput && isShown()) {
            evaluateJavascript("window.dispatchEvent(new Event('desktopimehidden'))", null);
        }
        imeVisible = visible;
    }

    DesktopWebView(Context context) {
        this(context, null);
    }

    DesktopWebView(Context context, com.termux.app.mobile.shortcut.ConnectionShortcut machine) {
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
        String suffix = machine == null ? "" : "." + machine.getId();
        addJavascriptInterface(new ToolbarPreferences(context, suffix, this), "DesktopPreferences");
    }

    // Only bounded display preferences. The native side selects the machine namespace.
    static final class ToolbarPreferences {
        private final SharedPreferences preferences;
        private final DesktopWebView viewer;

        ToolbarPreferences(Context context) {
            this(context, "", null);
        }

        ToolbarPreferences(Context context, String suffix, DesktopWebView view) {
            preferences = context.getSharedPreferences("desktop_toolbar" + suffix, Context.MODE_PRIVATE);
            viewer = view;
        }

        private long previousBytes;
        @JavascriptInterface public void trackpadBounds(float left, float top, float right, float bottom) {
            if (viewer != null) viewer.padBounds = left < right && top < bottom
                ? new android.graphics.RectF(left, top, right, bottom) : null;
        }
        private RemoteDesktopActivity host(){
            return viewer!=null && viewer.getContext() instanceof RemoteDesktopActivity ?
                (RemoteDesktopActivity)viewer.getContext():null;
        }
        @JavascriptInterface public void received(long total){
            RemoteDesktopActivity a=host();
            if(a==null||a.insights==null||total<0)return;
            if(viewer.acceptingInput)a.insights.add(total>=previousBytes?total-previousBytes:total);
            previousBytes=total;
        }
        @JavascriptInterface public void macHealth(String data){
            RemoteDesktopActivity a=host();
            if(a!=null && viewer.acceptingInput && a.insights!=null)a.insights.accept(data);
        }
        @JavascriptInterface public void keyboard(boolean open){
            RemoteDesktopActivity a=host();
            if(a!=null && viewer.acceptingInput)a.keyboardOpen=open;
        }
        @JavascriptInterface public String scene(){return host()==null?"auto":host().sceneChoice;}
        @JavascriptInterface public void saveScene(String value){
            if(host()!=null && value!=null && value.matches("auto|video|document|code"))host().sceneChoice=value;
        }
        @JavascriptInterface public String geometryFor(boolean wide){
            return preferences.getString(wide?"geometryWide":"geometryTall","");
        }
        @JavascriptInterface public String centerFor(boolean wide){
            return preferences.getString(wide?"centerWide":"centerTall","500000,500000");
        }
        @JavascriptInterface public void saveView(boolean wide,String value,int u,int v){
            if(value==null||!value.matches("(free|original|fit),[1-9][0-9]{6,7},(trackpad|direct|pan)")||
               u<0||u>1000000||v<0||v>1000000)return;
            int zoom=Integer.parseInt(value.split(",")[1]);
            if(zoom>64000000||(!value.startsWith("free,")&&zoom!=1000000))return;
            preferences.edit().putString(wide?"geometryWide":"geometryTall",value)
                .putString(wide?"centerWide":"centerTall",u+","+v).apply();
        }
        @JavascriptInterface public int padSize(boolean wide){
            return preferences.getInt(wide?"padWide":"padTall",0);
        }
        @JavascriptInterface public void savePadSize(boolean wide,int ratio){
            if(ratio==0||ratio>=(wide?26:34)&&ratio<=(wide?53:68))
                preferences.edit().putInt(wide?"padWide":"padTall",ratio).apply();
        }
        @JavascriptInterface public String combos(){return preferences.getString("combos","");}
        @JavascriptInterface public String appCombos(String tag){
            if(tag==null||!tag.matches("[0-9a-f]{24}"))return "";
            return preferences.getString("appCombos."+tag,"");
        }
        @JavascriptInterface public void saveAppCombos(String tag,String value){
            if(tag==null||!tag.matches("[0-9a-f]{24}"))return;
            writeCombos("appCombos."+tag,value);
        }
        @JavascriptInterface public void saveCombos(String value){writeCombos("combos",value);}
        private void writeCombos(String key,String value){
            if(value==null||value.length()>256||value.split(",",-1).length>6)return;
            if(!value.isEmpty())for(String c:value.split(",",-1))
                if(!c.matches("(?:(?:Cmd|Ctrl|Option|Shift)[+]){1,4}(?:[A-Z0-9]|Space|Tab|Left|Right|Up|Down)"))return;
            if(value.isEmpty())preferences.edit().remove(key).apply();
            else preferences.edit().putString(key,value).apply();
        }
        @JavascriptInterface public String center(){return preferences.getString("center","500000,500000");}
        @JavascriptInterface public void saveCenter(int x,int y){
            if(x>=0&&x<=1000000&&y>=0&&y<=1000000)preferences.edit().putString("center",x+","+y).apply();
        }
        @JavascriptInterface public int acceleration(){return preferences.getInt("acceleration",10);}
        @JavascriptInterface public void saveAcceleration(int value){
            if(value>=0&&value<=20)preferences.edit().putInt("acceleration",value).apply();
        }
        @JavascriptInterface public String shortcuts(){return preferences.getString("shortcuts","");}
        @JavascriptInterface public void saveShortcuts(String value){
            if(value!=null && value.length()<=160 && value.matches("[A-Za-z0-9+,]*"))
                preferences.edit().putString("shortcuts",value).apply();
        }
        @JavascriptInterface public boolean slideControls() {
            return viewer!=null && viewer.getContext() instanceof RemoteDesktopActivity &&
                ((RemoteDesktopActivity)viewer.getContext()).slideControls;
        }
        @JavascriptInterface public boolean manualSlideControls() {
            return viewer!=null && viewer.getContext() instanceof RemoteDesktopActivity &&
                ((RemoteDesktopActivity)viewer.getContext()).manualSlideControls;
        }
        @JavascriptInterface public void setSlideControls(boolean enabled, boolean manual) {
            if(viewer!=null && viewer.getContext() instanceof RemoteDesktopActivity) {
                RemoteDesktopActivity session=(RemoteDesktopActivity)viewer.getContext();
                session.slideControls=enabled;
                session.manualSlideControls=manual;
            }
        }
        @JavascriptInterface public String loadMachine() { return preferences.getString("geometry", ""); }
        @JavascriptInterface public void saveMachine(String state) {
            if (state == null || state.length()>36 ||
                !state.matches("(fit|original|free),[1-9][0-9]{6,7},(trackpad|direct|pan)")) return;
            int zoom=Integer.parseInt(state.split(",")[1]);
            if (zoom<=64000000 && (state.startsWith("free,") || zoom==1000000))
                preferences.edit().putString("geometry",state).apply();
        }
        @JavascriptInterface public int display() { return preferences.getInt("display",0); }
        @JavascriptInterface public String tray(boolean wide) {
            return preferences.getString(wide ? "trayWide" : "trayTall","ksop:1111:11");
        }
        @JavascriptInterface public void saveTray(boolean wide,String state) {
            if (state == null || state.length()!=12 || !state.matches("[ksop]{4}:[01]{4}:[01]{2}")) return;
            for (char action : "ksop".toCharArray()) if (state.indexOf(action)<0) return;
            preferences.edit().putString(wide ? "trayWide" : "trayTall",state).apply();
        }
        @JavascriptInterface public String meter() { return preferences.getString("meter","0,0,100"); }
        @JavascriptInterface public void saveMeter(String state) {
            if (state != null && state.length()<=9 && state.matches("[01],([0-9]{1,2}|100),([0-9]{1,2}|100)"))
                preferences.edit().putString("meter",state).apply();
        }
        @JavascriptInterface public String routeReason() {
            if (viewer == null || !(viewer.getContext() instanceof RemoteDesktopActivity)) return "";
            return ((RemoteDesktopActivity)viewer.getContext()).routeReason();
        }
        @JavascriptInterface public void saveDisplay(int index) {
            if (index>=1 && index<=8) preferences.edit().putInt("display",index).apply();
        }
        @JavascriptInterface public String quality() { return preferences.getString("quality","network"); }
        @JavascriptInterface public void saveQuality(String mode) {
            if (mode!=null && mode.matches("network|auto|text|save"))
                preferences.edit().putString("quality",mode).apply();
        }
        @JavascriptInterface public boolean metered() {
            if (viewer == null) return false;
            android.net.ConnectivityManager cm=viewer.getContext().getSystemService(android.net.ConnectivityManager.class);
            return DesktopNetworkPolicy.conserve(cm);
        }
        @JavascriptInterface public void haptic(int kind) {
            if (viewer==null || kind<0 || kind>3) return;
            viewer.post(()->{
                if (!viewer.acceptingInput || !viewer.isShown()) return;
                int[] types={android.view.HapticFeedbackConstants.VIRTUAL_KEY,
                    android.view.HapticFeedbackConstants.LONG_PRESS,
                    android.view.HapticFeedbackConstants.KEYBOARD_TAP,
                    Build.VERSION.SDK_INT>=27?android.view.HapticFeedbackConstants.VIRTUAL_KEY_RELEASE:
                        android.view.HapticFeedbackConstants.VIRTUAL_KEY};
                viewer.performHapticFeedback(types[kind]);
            });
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

    void restoreKeyboard(){
        post(()->{
            if(!acceptingInput || !isShown())return;
            evaluateJavascript("window.desktopRestoreKeyboard?.()",value->{
                if("true".equals(value))showFocusedKeyboard();
            });
        });
    }

    void showFocusedKeyboard() {
        // WebView may focus the HTML input without opening Android's IME for
        // an asynchronous data-channel callback. Recheck focus on the UI thread.
        post(() -> {
            if (!acceptingInput || !isShown() || !hasWindowFocus() || !requestFocus()) return;
            evaluateJavascript("document.activeElement.matches('#keyDock input') && !document.hidden", result -> {
                if (!"true".equals(result) || !acceptingInput || !hasFocus() || !isShown() || !hasWindowFocus()) return;
                android.view.inputmethod.InputMethodManager ime =
                    getContext().getSystemService(android.view.inputmethod.InputMethodManager.class);
                if (ime != null) ime.showSoftInput(this, 0);
            });
        });
    }

    void acceptInput(boolean enabled) {
        acceptingInput = enabled;
        if (!enabled) {
            padStream = false;
            clearFocus();
        }
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (!acceptingInput) return true;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            android.graphics.RectF bounds = padBounds;
            padStream = bounds != null && event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER
                && bounds.contains(event.getX(), event.getY());
        }
        if (padStream) {
            evaluateJavascript(padScript(event), null);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                    || event.getPointerCount() > 3) padStream = false;
        }
        // Keep normal dispatch for overlapping menus and accessibility. Only the
        // pad ignores duplicate DOM touch events when using the native stream.
        return super.dispatchTouchEvent(event);
    }

    static String padScript(MotionEvent event) {
        StringBuilder js = new StringBuilder("window.desktopPadInput && window.desktopPadInput(");
        if (event.getPointerCount() > 3 || event.getActionMasked() == MotionEvent.ACTION_CANCEL)
            return js.append("3,0,[])").toString();
        js.append(event.getActionMasked()).append(',').append(event.getActionIndex()).append(",[");
        for (int i = 0; i < event.getPointerCount(); i++) {
            if (i != 0) js.append(',');
            js.append('[').append(event.getPointerId(i)).append(',')
                .append(Math.round(event.getX(i))).append(',').append(Math.round(event.getY(i))).append(']');
        }
        return js.append("])").toString();
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        return !acceptingInput || super.dispatchGenericMotionEvent(event);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        return !acceptingInput || super.dispatchKeyEvent(event);
    }
}
