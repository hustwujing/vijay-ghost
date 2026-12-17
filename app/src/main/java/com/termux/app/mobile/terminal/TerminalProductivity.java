package com.termux.app.mobile.terminal;

import android.app.AlertDialog;
import android.content.Intent;
import com.termux.R;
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
    public void commands() {
        TerminalSettingsData data = new TerminalPreferences(activity).get();
        String[] commands = data.commandList();
        String[] labels = data.names();
        for (int i = 0; i < labels.length; i++) {
            if (labels[i].trim().isEmpty()) labels[i] = commands[i];
        }
        if(commands.length==0) {new AlertDialog.Builder(activity).setTitle("常用命令").setMessage("先在终端设置中添加命令。点击命令只填入，不会自动执行。")
            .setPositiveButton("添加命令",(d,w)->settings()).setNegativeButton("取消",null).show();return;}
        new AlertDialog.Builder(activity).setTitle("填入命令 · 检查后回车执行").setNeutralButton("管理命令",(d,w)->settings()).setItems(labels,(d,index)->{
            if(activity.getCurrentSession()!=null && activity.getCurrentSession().getEmulator()!=null)
                activity.getCurrentSession().getEmulator().paste(commands[index]);
            activity.getTerminalView().requestFocus();
        }).setNegativeButton("取消",null).show();
    }
}
