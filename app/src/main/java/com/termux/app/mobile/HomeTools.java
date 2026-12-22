package com.termux.app.mobile;

import com.termux.app.mobile.ui.RelaySheet;

import android.app.AlertDialog;
import android.content.*;
import android.content.pm.*;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.view.*;
import android.widget.*;
import com.termux.R;
import com.termux.app.MobileRelaySessions;
import com.termux.app.TermuxActivity;
import com.termux.app.mobile.files.RemoteFilesActivity;
import com.termux.app.mobile.runtime.BastionSessions;
import com.termux.app.mobile.shortcut.*;
import com.termux.app.mobile.terminal.*;
import java.util.*;
import static com.termux.app.mobile.ui.RelayUi.*;

final class HomeTools {
    private final MobileRelayActivity host;
    private final SharedPreferences home;
    private static final String PIN="com.vghost.action.PINNED_MACHINE";
    HomeTools(MobileRelayActivity host){
        this.host=host;
        home=host.getSharedPreferences("machine_home",0);
    }
    String group(ConnectionShortcut m){return home.getString("group."+m.getId(),"");}
    private String identity(ConnectionShortcut m){
        return BastionSessions.identity(new OnboardingStateRepository(host).load().getAccount(),m);
    }
    boolean live(ConnectionShortcut m){return MobileRelaySessions.running(identity(m));}
    void resume(ConnectionShortcut m){
        if(!live(m)){toast("会话已结束");host.renderShortcuts();return;}
        host.startActivity(new Intent(host,TermuxActivity.class)
            .putExtra(TermuxActivity.EXTRA_MOBILE_RELAY_COMMAND,"")
            .putExtra(TermuxActivity.EXTRA_MOBILE_RELAY_SHOW_KEYBOARD,true)
            .putExtra(TermuxActivity.EXTRA_MOBILE_RELAY_CONNECTION_ID,identity(m))
            .putExtra("resumeOnly",true));
    }
    private void toast(String msg){Toast.makeText(host,msg,Toast.LENGTH_SHORT).show();}
    private List<ConnectionShortcut> machines(){return new ConnectionShortcutRepository(host).list();}
    void organize(){
        List<ConnectionShortcut> cards=machines();
        if(cards.isEmpty()){toast("请先添加机器");return;}
        String[] entries=new String[cards.size()];
        for(int i=0;i<entries.length;i++){
            ConnectionShortcut m=cards.get(i);
            entries[i]=m.getName()+" · "+(group(m).isEmpty()?"未分组":group(m));
        }
        sheet(new RelaySheet(host).setTitle("分组、排序与快捷方式")
            .setItems(entries,(dialog,i)->organize(cards.get(i))).setNegativeButton("关闭",null).create());
    }
    void organize(ConnectionShortcut m){
        LinearLayout form=column(host);
        EditText group=field(host,"工作、个人、服务器…",group(m));
        label(form,"分组名称（留空移出分组）",group);
        EditText order=field(host,"数字小的排在前面",String.valueOf(home.getInt("order."+m.getId(),100)));
        order.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        label(form,"组内顺序（0–999）",order);
        space(form,14);
        Button commands=button(host,"这台机器的常用命令",false);
        form.addView(commands);
        commands.setOnClickListener(v->manage(m.getId()));
        if(Build.VERSION.SDK_INT>=26){
            space(form,10);
            Button pin=button(host,"添加到手机桌面",false);form.addView(pin);
            pin.setOnClickListener(v->{
                String[] options=m.getType()==ConnectionShortcut.Type.SSH?new String[]{"终端","仅查看桌面","控制桌面"}:new String[]{"终端"};
                sheet(new RelaySheet(host).setTitle("创建快捷方式").setItems(options,(d,i)->pin(m,i,options[i])).create());
            });
        }
        AlertDialog dialog=new RelaySheet(host).setTitle(m.getName()).setView(formScroll(host,form))
            .setNegativeButton("取消",null).setPositiveButton("保存",null).create();
        sheet(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String g=group.getText().toString().trim();
            if(!g.matches("[^\\p{Cntrl}]{0,24}")){group.setError("最多 24 个字符");return;}
            String n=order.getText().toString().trim();
            if(!n.matches("[0-9]{1,3}")){order.setError("请输入 0–999");return;}
            home.edit().putString("group."+m.getId(),g).putInt("order."+m.getId(),Integer.parseInt(n)).apply();
            dialog.dismiss();host.renderShortcuts();
        });
    }
    @android.annotation.TargetApi(26)
    private void pin(ConnectionShortcut m,int mode,String label){
        ShortcutManager manager=host.getSystemService(ShortcutManager.class);
        if(manager==null||!manager.isRequestPinShortcutSupported()){toast("当前桌面不支持添加快捷方式");return;}
        String key="pinLaunch."+m.getId()+"."+mode;
        String previous=home.getString(key,"");
        String token=previous.endsWith("|"+identity(m))&&previous.indexOf('|')==36?
            previous.substring(0,36):UUID.randomUUID().toString();
        Intent intent=new Intent(host,MobileRelayActivity.class).setAction(PIN)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("pinToken",token);
        ShortcutInfo info=new ShortcutInfo.Builder(host,"vg-"+m.getId()+"-"+mode).setShortLabel(m.getName()+" · "+label)
            .setIcon(Icon.createWithResource(host,R.mipmap.ic_launcher)).setIntent(intent).build();
        try{
            if(manager.requestPinShortcut(info,null))home.edit().putString(key,token+"|"+identity(m)).apply();
            else toast("桌面未接受快捷方式");
        }catch(RuntimeException unavailable){toast("无法添加快捷方式，请检查桌面权限");}
    }
    void launch(Intent intent){
        if(intent==null||!PIN.equals(intent.getAction()))return;
        String token=intent.getStringExtra("pinToken");
        intent.setAction(null);intent.removeExtra("pinToken");
        if(token==null||token.length()!=36)return;
        for(ConnectionShortcut m:machines()){
            for(int mode=0;mode<=(m.getType()==ConnectionShortcut.Type.SSH?2:0);mode++){
                if(!(token+"|"+identity(m)).equals(home.getString("pinLaunch."+m.getId()+"."+mode,"")))continue;
                host.launchPinned(m,mode);
                return;
            }
        }
        toast("机器或账号已变更，请重新添加快捷方式");
    }
    private void manage(String id){
        host.startActivity(new Intent(host,TerminalSettingsActivity.class).putExtra("machine",id));
    }
    private static final class Result {
        final String title,keywords;
        final Runnable action;
        Result(String title,String more,Runnable action){
            this.title=title;keywords=(title+" "+more).toLowerCase(Locale.ROOT);this.action=action;
        }
    }
    void search(){
        LinearLayout form=column(host);
        EditText query=field(host,"机器、分组、会话、传输或命令","");
        query.setSaveEnabled(false);
        form.addView(query);space(form,10);
        LinearLayout results=column(host);form.addView(results);
        AlertDialog dialog=new RelaySheet(host).setTitle("搜索").setView(formScroll(host,form))
            .setNegativeButton("关闭",null).create();
        List<Result> entries=new ArrayList<>();
        List<ConnectionShortcut> machines=machines();
        for(ConnectionShortcut m:machines){
            String name=m.getName(), keywords=m.getHost()+" "+m.getUser()+" "+group(m);
            if(live(m))entries.add(new Result("会话 · "+name,keywords,()->resume(m)));
            entries.add(new Result("机器 · "+name,keywords,()->{
                View card=host.getWindow().getDecorView().findViewWithTag("machine_"+m.getId());
                if(card!=null)card.post(()->card.requestRectangleOnScreen(new android.graphics.Rect(0,0,card.getWidth(),card.getHeight()),true));
            }));
            if(host.getSharedPreferences("command_set."+m.getId(),0).contains("commands"))addCommands(entries,m.getId(),name);
        }
        addCommands(entries,"","全局");
        Runnable refresh=()->{
            results.removeAllViews();
            String term=query.getText().toString().trim().toLowerCase(Locale.ROOT);
            for(Result r:entries){
                if(!r.keywords.contains(term))continue;
                TextView row=text(host,r.title,15,R.color.mr_text,false);
                row.setGravity(Gravity.CENTER_VERTICAL);row.setMinHeight(dp(host,48));
                row.setOnClickListener(v->{dialog.dismiss();r.action.run();});
                results.addView(row,-1,-2);divider(results,0);
                if(results.getChildCount()>=100)break;
            }
            if(results.getChildCount()==0)results.addView(text(host,"未找到匹配项",14,R.color.mr_secondary,false));
        };
        query.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){refresh.run();}
            public void afterTextChanged(android.text.Editable e){}
        });
        refresh.run();sheet(dialog);
        Runnable deferred=refresh;
        RemoteFilesActivity.searchTasks(host,machines,(m,job,name)->{
            if(!dialog.isShowing())return;
            entries.add(new Result("传输 · "+name,m.getName(),()->host.startActivity(
                new Intent(host,RemoteFilesActivity.class).putExtra("shortcut",m.getId()).putExtra("transfer",job))));
            query.removeCallbacks(deferred);query.post(deferred);
        });
    }
    private void addCommands(List<Result> entries,String id,String name){
        TerminalSettingsData data=new TerminalPreferences(host).forMachine(host,id);
        String[] names=data.names(),values=data.commandList();
        for(int i=0;i<values.length;i++){
            String title=names[i].isEmpty()?values[i]:names[i];
            entries.add(new Result("命令 · "+title+" · "+name,values[i],()->manage(id)));
        }
    }
}
