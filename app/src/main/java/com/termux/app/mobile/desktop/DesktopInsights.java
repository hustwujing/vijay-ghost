package com.termux.app.mobile.desktop;

import com.termux.app.mobile.ui.RelaySheet;

import android.app.*;
import android.content.*;
import android.text.format.Formatter;
import android.widget.*;
import com.termux.R;
import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.shortcut.*;
import com.termux.app.mobile.ui.RelayUi;
import java.text.SimpleDateFormat;
import java.util.*;
import org.json.*;

/** Received payload counters only, grouped by local day and anonymous session ID. */
public final class DesktopInsights {
    private static final String STORE="desktop_usage";
    private final SharedPreferences prefs;
    private final String machine,session;
    private final long started=System.currentTimeMillis();
    private static String machineKey(Context context, ConnectionShortcut target){
        String account=new OnboardingStateRepository(context).load().getAccount();
        return UUID.nameUUIDFromBytes((account+"|"+target.getId()+"|"+target.endpoint()+"|"+target.getUser())
            .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }
    private static String resolve(Context context,String id){
        for(ConnectionShortcut target:new ConnectionShortcutRepository(context).list())
            if(target.getType()==ConnectionShortcut.Type.SSH && target.getId().equals(id))return machineKey(context,target);
        return null;
    }
    private final Context context;
    private long bytes,lastWrite;
    private String day;
    private volatile String peer="Mac 版本待确认";
    volatile JSONArray events;
    private volatile long checked;

    DesktopInsights(Context c,String id,String session){
        context=c.getApplicationContext();
        prefs=context.getSharedPreferences(STORE,0);
        machine=resolve(context,id);this.session=session;
        day=date(System.currentTimeMillis());
        String oldest=date(System.currentTimeMillis()-29L*86400000);
        SharedPreferences.Editor edit=prefs.edit();
        for(String key:prefs.getAll().keySet())if(key.compareTo(oldest)<0)edit.remove(key);
        edit.apply();
    }
    private static String date(long time){
        return new SimpleDateFormat("yyyy-MM-dd",Locale.ROOT).format(new Date(time));
    }
    synchronized void add(long delta){
        if(delta<=0 || delta>2_147_483_648L)return;
        long now=System.currentTimeMillis();
        if(now-lastWrite>=5000 || now<lastWrite){
            String next=date(now);
            if(!next.equals(day)){flush();day=next;bytes=0;}
            lastWrite=now;
            bytes+=delta;
            flush();
        }else bytes+=delta;
    }
    synchronized void flush(){
        if(bytes>0 && machine!=null)prefs.edit().putLong(day+"|"+machine+"|"+started+"|"+session,bytes).apply();
    }
    void accept(String json){
        if(json==null||json.length()>32768)return;
        try {
            JSONObject data=new JSONObject(json);
            if(!session.equals(data.optString("session")))return;
            String version=data.getString("version"),build=data.getString("build"),update=data.getString("update");
            if(!version.matches("[0-9]{1,9}([.][0-9]{1,9}){2}")||!build.matches("[0-9]{1,18}"))return;
            if(!update.matches("未检查|正在检查|检查失败|无本机更新包|可更新至 [0-9.]{1,30} [(][0-9]{1,18}[)]"))return;
            peer="Mac "+version+" ("+build+") · "+(data.getInt("protocol")==1?"协议兼容":"请更新客户端")+
                "\n本机更新 · "+update+"\n录屏"+(data.getBoolean("screen")?"已授权":"未授权")+
                " · 辅助功能"+(data.getBoolean("access")?"已授权":"未授权");
            if(machine!=null){
                SharedPreferences versions=context.getSharedPreferences("desktop_versions",0);
                if(!peer.equals(versions.getString(machine,"")) || System.currentTimeMillis()-versions.getLong(machine+".time",0)>60000)
                    versions.edit().putString(machine,peer).putLong(machine+".time",System.currentTimeMillis()).apply();
            }
            checked=android.os.SystemClock.elapsedRealtime();
            events=data.optJSONArray("events");
        }catch(JSONException ignored){}
    }
    String report(){
        flush();
        long total=0,today=0;
        String date=date(System.currentTimeMillis());
        for(Map.Entry<String,?> e:prefs.getAll().entrySet()){
            if(!(e.getValue() instanceof Long))continue;
            if(e.getKey().endsWith("|"+session))total+=(Long)e.getValue();
            if(e.getKey().startsWith(date+"|"+machine+"|"))today+=(Long)e.getValue();
        }
        return peer+(checked>0 && android.os.SystemClock.elapsedRealtime()-checked>17000?"（上次报告）":"")+
            "\n接收流量 · 本次 "+Formatter.formatShortFileSize(context,total)+" · 这台机器今天 "+Formatter.formatShortFileSize(context,today);
    }

    public static void versions(Activity host){
        SharedPreferences versions=host.getSharedPreferences("desktop_versions",0);
        LinearLayout body=RelayUi.column(host);
        body.addView(RelayUi.text(host,"仅显示已收到的 Mac 报告。更新状态以 Mac 本机暂存包为准。",14,R.color.mr_secondary,false));
        int count=0;
        for(ConnectionShortcut m:new ConnectionShortcutRepository(host).list()){
            if(m.getType()!=ConnectionShortcut.Type.SSH)continue;
            String key=machineKey(host,m);
            if(!versions.contains(key))continue;
            count++;
            LinearLayout card=RelayUi.card(host);
            RelayUi.space(body,12);body.addView(card);
            card.addView(RelayUi.text(host,m.getName(),16,R.color.mr_text,true));
            RelayUi.space(card,8);
            card.addView(RelayUi.text(host,versions.getString(key,""),14,R.color.mr_text,false));
            RelayUi.space(card,6);
            String time=new SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.ROOT).format(new Date(versions.getLong(key+".time",0)));
            card.addView(RelayUi.text(host,"最近报告 · "+time,13,R.color.mr_secondary,false));
        }
        if(count==0){RelayUi.space(body,12);body.addView(RelayUi.text(host,"通过低延迟连接控制 Mac 后，版本信息会显示在这里。",14,R.color.mr_text,false));}
        RelayUi.sheet(new RelaySheet(host).setTitle("桌面客户端版本").setView(RelayUi.formScroll(host,body))
            .setPositiveButton("关闭",null).create());
    }

    public static void history(Activity host){
        SharedPreferences prefs=host.getSharedPreferences(STORE,0);
        Map<String,String> names=new HashMap<>();
        for(ConnectionShortcut m:new ConnectionShortcutRepository(host).list())
            if(m.getType()==ConnectionShortcut.Type.SSH)names.put(machineKey(host,m),m.getName());
        Map<String,Long> totals=new TreeMap<>(Collections.reverseOrder());
        Map<String,List<String>> sessions=new HashMap<>();
        String oldest=date(System.currentTimeMillis()-29L*86400000);
        for(Map.Entry<String,?> entry:prefs.getAll().entrySet()){
            String[] parts=entry.getKey().split("[|]");
            if(parts.length!=4||!parts[2].matches("[0-9]{1,13}")||parts[0].compareTo(oldest)<0||!names.containsKey(parts[1])||!(entry.getValue() instanceof Long))continue;
            String group=parts[0]+"|"+parts[1];
            long n=(Long)entry.getValue();
            totals.put(group,totals.getOrDefault(group,0L)+n);
            String at=new SimpleDateFormat("HH:mm:ss",Locale.ROOT).format(new Date(Long.parseLong(parts[2])));
            sessions.computeIfAbsent(group,k->new ArrayList<>()).add(at+"  ·  "+Formatter.formatShortFileSize(host,n));
        }
        LinearLayout body=RelayUi.column(host);
        body.addView(RelayUi.text(host,totals.isEmpty()?"近 30 天暂无桌面流量记录":"近 30 天 · VNC 接收数据和 WebRTC 接收视频，未计音频及网络开销。点按查看各次会话。",14,R.color.mr_secondary,false));
        totals.forEach((key,n)->{
            String title=key.substring(0,10)+" · "+names.get(key.substring(11));
            LinearLayout card=RelayUi.card(host);
            RelayUi.space(body,12);body.addView(card);
            card.addView(RelayUi.text(host,title,15,R.color.mr_text,true));
            List<String> values=sessions.get(key);
            values.sort(Collections.reverseOrder());
            card.addView(RelayUi.text(host,values.size()+" 次会话 · "+Formatter.formatShortFileSize(host,n),14,R.color.mr_blue,false));
            StringBuilder lines=new StringBuilder();
            for(String value:values)lines.append("•  ").append(value).append("\n");
            TextView detail=RelayUi.text(host,lines.toString().trim(),14,R.color.mr_secondary,false);
            detail.setVisibility(android.view.View.GONE);card.addView(detail);
            card.setOnClickListener(v->detail.setVisibility(detail.isShown()?android.view.View.GONE:android.view.View.VISIBLE));
        });
        RelayUi.sheet(new RelaySheet(host).setTitle("桌面接收流量").setView(RelayUi.formScroll(host,body))
            .setNegativeButton("关闭",null).setNeutralButton("清空记录",(d,i)->RelayUi.sheet(new RelaySheet(host).destructive()
                .setTitle("清空桌面流量记录？").setNegativeButton("取消",null)
                .setPositiveButton("清空",(x,y)->prefs.edit().clear().apply()).create())).create());
    }
}
