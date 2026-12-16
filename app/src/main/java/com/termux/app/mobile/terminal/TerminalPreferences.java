package com.termux.app.mobile.terminal;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONException;
import org.json.JSONObject;

public final class TerminalPreferences {
    private final SharedPreferences prefs;
    private final java.io.File propertiesFile;
    public TerminalPreferences(Context context) {
        prefs=context.getSharedPreferences("mobile_relay_terminal", Context.MODE_PRIVATE);
        propertiesFile=new java.io.File(context.getFilesDir(), "home/.termux/termux.properties");
    }
    public TerminalSettingsData get() {
        return new TerminalSettingsData(prefs.getInt("fontSize",14), prefs.getString("shortcutKeys",TerminalSettingsData.DEFAULT_KEYS),
            prefs.getString("commands",""), prefs.getBoolean("remoteTmux",false));
    }
    public void save(TerminalSettingsData data) {
        if (!data.shortcutKeys.equals(get().shortcutKeys)) {
            try { NativeTerminalKeys.write(propertiesFile, data.shortcutKeys); }
            catch (java.io.IOException error) { throw new IllegalArgumentException("无法保存终端快捷键配置", error); }
        }
        prefs.edit().putInt("fontSize",data.fontSize).putString("shortcutKeys",data.shortcutKeys)
            .putString("commands",data.commands).putBoolean("remoteTmux",data.remoteTmux).apply();
    }
    public JSONObject exportSettings() throws JSONException {
        TerminalSettingsData d=get();
        return new JSONObject().put("fontSize",d.fontSize).put("shortcutKeys",d.shortcutKeys).put("commands",d.commands).put("remoteTmux",d.remoteTmux);
    }
    private static TerminalSettingsData decode(JSONObject json) throws JSONException {
        Object size=json.get("fontSize");
        if (!(size instanceof Integer) || !(json.get("shortcutKeys") instanceof String) || !(json.get("commands") instanceof String) || !(json.get("remoteTmux") instanceof Boolean))
            throw new IllegalArgumentException("终端设置格式无效");
        return new TerminalSettingsData((Integer)size,json.getString("shortcutKeys"),json.getString("commands"),json.getBoolean("remoteTmux"));
    }
    public static void validate(JSONObject json) throws JSONException { decode(json); }
    public void importSettings(JSONObject json) throws JSONException { save(decode(json)); }
}
