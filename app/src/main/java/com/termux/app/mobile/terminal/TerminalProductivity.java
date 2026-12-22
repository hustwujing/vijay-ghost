package com.termux.app.mobile.terminal;

import com.termux.app.mobile.ui.RelaySheet;
import com.termux.app.mobile.ui.RelayUi;

import android.app.AlertDialog;
import android.content.Intent;
import com.termux.R;
import android.view.View;
import android.widget.*;
import com.termux.app.MobileRelaySessions;
import com.termux.terminal.TerminalSession;
import java.util.*;
import java.util.regex.*;
import com.termux.app.TermuxActivity;

/** Adds controls around the existing terminal, preserving its session and keyboard handling. */
public final class TerminalProductivity {
    private final TermuxActivity activity;
    public TerminalProductivity(TermuxActivity activity) {
        this.activity=activity;
        activity.findViewById(R.id.settings_button).setOnClickListener(v->settings());
        activity.findViewById(R.id.mr_footer_commands).setOnClickListener(v->commands());
        activity.findViewById(R.id.mr_terminal_commands).setOnClickListener(v->commands());
    }
    public void settings() { activity.startActivity(new Intent(activity,TerminalSettingsActivity.class)); }
    public void refresh(boolean visible) {
        activity.refreshNativeExtraKeys();
        if (!visible) return;
        TerminalSettingsData data=new TerminalPreferences(activity).get();
        activity.getTerminalView().setTextSize(Math.round(data.fontSize*activity.getResources().getDisplayMetrics().scaledDensity));
    }
    public void changeFont(boolean increase) {
        TerminalPreferences prefs=new TerminalPreferences(activity);TerminalSettingsData d=prefs.get();
        prefs.save(new TerminalSettingsData(Math.max(8,Math.min(32,d.fontSize+(increase?1:-1))),d.shortcutKeys,d.commands,d.remoteTmux,d.commandNames));
        refresh(true);
    }
    private void manage(String id){
        Intent intent=new Intent(activity,TerminalSettingsActivity.class);
        if(!id.isEmpty())intent.putExtra("machine",id);
        activity.startActivity(intent);
    }

    public void commands() {
        TerminalSession session=activity.getCurrentSession();
        String id=MobileRelaySessions.machine(session);
        TerminalSettingsData data=new TerminalPreferences(activity).forMachine(activity,id);
        String[] commands=data.commandList(),names=data.names();
        Map<String,List<Integer>> groups=new LinkedHashMap<>();
        for(int i=0;i<commands.length;i++){
            int end=names[i].indexOf(']');
            String group=names[i].startsWith("[")&&end>1?names[i].substring(1,end):"常用";
            groups.computeIfAbsent(group,k->new ArrayList<>()).add(i);
        }
        List<String> labels=new ArrayList<>();
        List<Integer> indices=new ArrayList<>();
        for(List<Integer> group:groups.values())for(int i:group){
            labels.add(names[i].trim().isEmpty()?commands[i]:names[i]);indices.add(i);
        }
        AlertDialog.Builder dialog=new RelaySheet(activity).setTitle("填入命令 · 检查后回车执行")
            .setNeutralButton(id.isEmpty()?"管理命令":"本机命令",(d,w)->manage(id))
            .setPositiveButton("搜索输出",(d,w)->search(session)).setNegativeButton("取消",null);
        if(labels.isEmpty())dialog.setMessage("在终端设置里添加常用命令。");
        else dialog.setItems(labels.toArray(new String[0]),(d,i)->fill(session,commands[indices.get(i)]));
        dialog.show();
    }

    // Android ICU requires both closing braces to be escaped. Keep template
    // handling out of terminal startup even on devices with a different regex engine.
    static Matcher parameters(String value){
        return Pattern.compile(Pattern.quote("{{")+"([\\p{L}0-9_.-]{1,30})"+Pattern.quote("}}")).matcher(value);
    }
    private void fill(TerminalSession session,String value){
        if(session==null||activity.getCurrentSession()!=session||!session.isRunning()||session.getEmulator()==null)return;
        Matcher m=parameters(value);
        Map<String,EditText> fields=new LinkedHashMap<>();
        LinearLayout form=new LinearLayout(activity);form.setOrientation(LinearLayout.VERTICAL);
        while(m.find()){
            if(fields.containsKey(m.group(1)))continue;
            if(!fields.isEmpty())RelayUi.space(form,12);
            String name=m.group(1);
            TextView label=RelayUi.text(activity,name,13,R.color.mr_secondary,true);
            EditText input=RelayUi.field(activity,"输入参数值","");
            input.setId(View.generateViewId());
            input.setSaveEnabled(false);
            label.setLabelFor(input.getId());
            form.addView(label);
            RelayUi.space(form,6);
            fields.put(name,input);
            form.addView(input,-1,-2);
        }
        if(fields.isEmpty()){session.getEmulator().paste(value);activity.getTerminalView().requestFocus();return;}
        ScrollView scroll=RelayUi.formScroll(activity,form);
        AlertDialog dialog=new RelaySheet(activity).setTitle("填写参数").setMessage(value)
            .setView(scroll).setNegativeButton("取消",null).setPositiveButton("仅填入",null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            Matcher slots=parameters(value);
            StringBuffer out=new StringBuffer();
            while(slots.find()){
                EditText input=fields.get(slots.group(1));
                String text=input.getText().toString();
                if(text.isEmpty()||text.matches("(?s).*[\\p{Cc}\\p{Zl}\\p{Zp}].*")){
                    input.setError("请填写单行参数");return;
                }
                slots.appendReplacement(out,Matcher.quoteReplacement(text));
            }
            slots.appendTail(out);
            if(activity.getCurrentSession()==session&&session.isRunning()&&session.getEmulator()!=null){
                session.getEmulator().paste(out.toString());activity.getTerminalView().requestFocus();
            }
            dialog.dismiss();
        });
    }
    private void search(TerminalSession session){
        if(session==null||session.getEmulator()==null)return;
        com.termux.terminal.TerminalEmulator emulator=session.getEmulator();
        String snapshot=emulator.getScreen().getSelectedText(0,-emulator.getScreen().getActiveTranscriptRows(),
            emulator.mColumns,emulator.mRows-1,false);
        LinearLayout box=new LinearLayout(activity);box.setOrientation(LinearLayout.VERTICAL);
        EditText query=RelayUi.field(activity,"搜索当前终端历史","");
        query.setSaveEnabled(false);
        box.addView(query,-1,-2);
        TextView hit=RelayUi.text(activity,"",14,R.color.mr_text,false);
        hit.setTextIsSelectable(true);hit.setMaxLines(9);
        RelayUi.space(box,10);box.addView(hit);
        AlertDialog dialog=new RelaySheet(activity).setTitle("搜索输出").setView(RelayUi.formScroll(activity,box))
            .setNeutralButton("上一个",null).setPositiveButton("下一个",null).setNegativeButton("关闭",null).show();
        int[] start={-1};
        java.util.function.Consumer<Boolean> step=forward->{
            if(activity.getCurrentSession()!=session){dialog.dismiss();return;}
            String q=query.getText().toString();
            if(q.isEmpty()){query.setError("请输入关键词");return;}
            int index=forward?snapshot.indexOf(q,start[0]+1):snapshot.lastIndexOf(q,start[0]-1);
            if(index<0)index=forward?snapshot.indexOf(q):snapshot.lastIndexOf(q);
            start[0]=index;
            if(index<0){hit.setText("未找到匹配内容");return;}
            int base=Math.max(0,index-120);
            android.text.SpannableString text=new android.text.SpannableString(snapshot.substring(base,
                Math.min(snapshot.length(),index+q.length()+160)));
            text.setSpan(new android.text.style.BackgroundColorSpan(0xffefa631),index-base,index-base+q.length(),33);
            hit.setText(text);
            int row=0;
            for(int i=index;i<snapshot.length();i++)if(snapshot.charAt(i)=='\n')row++;
            activity.getTerminalView().setTopRow(Math.max(-emulator.getScreen().getActiveTranscriptRows(),
                Math.min(0,emulator.mRows/2-row)));
            activity.getTerminalView().invalidate();
        };
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->step.accept(false));
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->step.accept(true));
        query.setOnEditorActionListener((v,key,event)->{step.accept(true);return true;});
    }
}
