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
        String commands = prefs.getString("commands","");
        String names = prefs.getString("commandNames","");
        // Legacy installations have no names key. Once saved, even an empty list is intentional.
        if (!prefs.contains("commandNames")) {
            java.util.List<String> values = new java.util.ArrayList<>();
            java.util.List<String> labels = new java.util.ArrayList<>();
            for (String value : commands.split("\n")) {
                if (!value.trim().isEmpty()) values.add(value);
            }
            String[] defaults = {"ls -a", "codex --dangerously-bypass-approvals-and-sandbox", "herdr"};
            for (String value : defaults) {
                if (values.size() < 20 && !values.contains(value)) values.add(value);
            }
            for (String value : values) {
                labels.add(value.equals(defaults[1]) ? "Codex（跳过审批和沙箱）" : "");
            }
            commands = android.text.TextUtils.join("\n",values);
            names = android.text.TextUtils.join("\n",labels);
        }
        return new TerminalSettingsData(prefs.getInt("fontSize",14), prefs.getString("shortcutKeys",TerminalSettingsData.DEFAULT_KEYS),
            commands, prefs.getBoolean("remoteTmux",false), names);
    }
    public TerminalSettingsData forMachine(Context context,String id){
        TerminalSettingsData defaults=get();
        if(id==null||id.isEmpty())return defaults;
        SharedPreferences local=context.getSharedPreferences("command_set."+id,0);
        if(!local.contains("commands"))return defaults;
        return new TerminalSettingsData(defaults.fontSize,defaults.shortcutKeys,local.getString("commands",""),
            defaults.remoteTmux,local.getString("commandNames",""));
    }
    public void save(TerminalSettingsData data) {
        if (!data.shortcutKeys.equals(get().shortcutKeys)) {
            try { NativeTerminalKeys.write(propertiesFile, data.shortcutKeys); }
            catch (java.io.IOException error) { throw new IllegalArgumentException("无法保存终端快捷键配置", error); }
        }
        prefs.edit().putInt("fontSize",data.fontSize).putString("shortcutKeys",data.shortcutKeys)
            .putString("commands",data.commands).putString("commandNames",data.commandNames).putBoolean("remoteTmux",data.remoteTmux).apply();
    }
    public JSONObject exportSettings() throws JSONException {
        TerminalSettingsData d=get();
        return new JSONObject().put("fontSize",d.fontSize).put("shortcutKeys",d.shortcutKeys).put("commands",d.commands).put("commandNames",d.commandNames).put("remoteTmux",d.remoteTmux);
    }
    private static TerminalSettingsData decode(JSONObject json) throws JSONException {
        Object size=json.get("fontSize");
        if ((json.has("commandNames") && !(json.get("commandNames") instanceof String)) || !(size instanceof Integer) || !(json.get("shortcutKeys") instanceof String) || !(json.get("commands") instanceof String) || !(json.get("remoteTmux") instanceof Boolean))
            throw new IllegalArgumentException("终端设置格式无效");
        return new TerminalSettingsData((Integer)size,json.getString("shortcutKeys"),json.getString("commands"),json.getBoolean("remoteTmux"),json.optString("commandNames",""));
    }
    public static void validate(JSONObject json) throws JSONException { decode(json); }
    public void importSettings(JSONObject json) throws JSONException { save(decode(json)); }
}
