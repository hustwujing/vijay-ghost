package com.termux.app.mobile.backup;

import android.content.*;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.terminal.TerminalSettingsData;
import org.json.*;
import java.util.*;

/** Explicitly portable settings. Credentials, pinned launch tokens, session and usage data stay local. */
final class PortablePreferences {
    private static final Set<String> DESKTOP=new HashSet<>(Arrays.asList(
        "state","geometry","center","geometryWide","geometryTall","centerWide","centerTall",
        "padWide","padTall","trayWide","trayTall","meter","display","quality","acceleration","shortcuts","combos"));
    private static boolean desktopKey(String key){
        return DESKTOP.contains(key)||key.matches("appCombos[.][0-9a-f]{24}");
    }
    private static boolean valid(String k,Object v) {
        if(k.matches("appCombos[.][0-9a-f]{24}"))k="combos";
        String s=v instanceof String?(String)v:"";
        int n=v instanceof Integer?(Integer)v:-1;
        switch(k){
            case "group":return v instanceof String&&s.matches("[^\\p{Cntrl}]{0,24}");
            case "order":return n>=0&&n<=999;
            case "pin":return v instanceof Boolean;
            case "commands":case "commandNames":return v instanceof String;
            case "state":return s.matches("[01],[01],([0-9]{1,2}|100),[01],([5-9]|[12][0-9]|30)");
            case "geometry":case "geometryWide":case "geometryTall":
                if(!s.matches("(fit|original|free),[1-9][0-9]{6,7},(trackpad|direct|pan)"))return false;
                int z=Integer.parseInt(s.split(",")[1]);return z<=64000000&&(s.startsWith("free,")||z==1000000);
            case "center":case "centerWide":case "centerTall":return s.matches("([0-9]{1,6}|1000000),([0-9]{1,6}|1000000)");
            case "padWide":return n==0||n>=26&&n<=53;
            case "padTall":return n==0||n>=34&&n<=68;
            case "trayWide":case "trayTall":return s.matches("[ksop]{4}:[01]{4}:[01]{2}")&&s.substring(0,4).chars().distinct().count()==4;
            case "meter":return s.matches("[01],([0-9]{1,2}|100),([0-9]{1,2}|100)");
            case "display":return n>0&&n<=8;
            case "quality":return s.matches("network|auto|text|save");
            case "acceleration":return n>=0&&n<=20;
            case "shortcuts":return v instanceof String&&s.length()<=160&&s.matches("[A-Za-z0-9+,]*");
            case "combos":
                if(!(v instanceof String)||s.length()>256||s.split(",",-1).length>6)return false;
                if(!s.isEmpty())for(String c:s.split(",",-1))
                    if(!c.matches("(?:(?:Cmd|Ctrl|Option|Shift)[+]){1,4}(?:[A-Z0-9]|Space|Tab|Left|Right|Up|Down)"))return false;
                return true;
            default:return false;
        }
    }
    static JSONObject capture(Context c,ConnectionShortcut m)throws JSONException{
        String id=m.getId();
        JSONObject data=new JSONObject();
        Map<String,?> home=c.getSharedPreferences("machine_home",0).getAll();
        for(String k:new String[]{"group","order","pin"})data.put(k,home.get(k+"."+id));
        Map<String,?> commands=c.getSharedPreferences("command_set."+id,0).getAll();
        for(String k:new String[]{"commands","commandNames"})data.put(k,commands.get(k));
        if(m.getType()==ConnectionShortcut.Type.SSH){
            Map<String,?> desk=c.getSharedPreferences("desktop_toolbar."+id,0).getAll();
            for(String k:desk.keySet())if(desktopKey(k))data.put(k,desk.get(k));
        }
        return data;
    }
    static void validate(JSONObject data,ConnectionShortcut m)throws JSONException{
        for(Iterator<String> it=data.keys();it.hasNext();){
            String k=it.next();
            if(!valid(k,data.get(k))||desktopKey(k)&&m.getType()!=ConnectionShortcut.Type.SSH)
                throw new IllegalArgumentException("操作偏好无效");
        }
        new TerminalSettingsData(14,TerminalSettingsData.DEFAULT_KEYS,data.optString("commands",""),false,data.optString("commandNames",""));
    }
    static void restore(Context c,ConnectionShortcut m,JSONObject data)throws JSONException{
        validate(data,m);
        String id=m.getId();
        SharedPreferences.Editor home=c.getSharedPreferences("machine_home",0).edit();
        SharedPreferences.Editor commands=c.getSharedPreferences("command_set."+id,0).edit();
        SharedPreferences.Editor desk=c.getSharedPreferences("desktop_toolbar."+id,0).edit();
        for(Iterator<String> it=data.keys();it.hasNext();){
            String k=it.next();Object v=data.get(k);
            SharedPreferences.Editor e=desktopKey(k)?desk:k.startsWith("command")?commands:home;
            String name=e==home?k+"."+id:k;
            if(v instanceof Integer)e.putInt(name,(Integer)v);
            else if(v instanceof Boolean)e.putBoolean(name,(Boolean)v);
            else e.putString(name,(String)v);
        }
        home.apply();commands.apply();desk.apply();
    }
}
