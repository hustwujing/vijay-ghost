package com.termux.app.mobile.terminal;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.mobile.ui.RelayUi;

/** Adds controls around the existing terminal, preserving its session and keyboard handling. */
public final class TerminalProductivity {
    private final TermuxActivity activity;
    private Button control, alt;
    public TerminalProductivity(TermuxActivity activity) {
        this.activity=activity;
        activity.findViewById(R.id.mr_terminal_sessions).setOnClickListener(v->activity.getDrawer().openDrawer(android.view.Gravity.LEFT));
        activity.findViewById(R.id.mr_terminal_settings).setOnClickListener(v->settings());
        activity.findViewById(R.id.mr_terminal_commands).setOnClickListener(v->commands());
    }
    private void settings() { activity.startActivity(new Intent(activity,TerminalSettingsActivity.class)); }
    public void refresh(boolean visible) {
        activity.findViewById(R.id.mr_terminal_shortcuts).setVisibility(visible?View.VISIBLE:View.GONE);
        if (!visible) return;
        TerminalSettingsData data=new TerminalPreferences(activity).get();
        activity.getTerminalView().setTextSize(Math.round(data.fontSize*activity.getResources().getDisplayMetrics().scaledDensity));
        LinearLayout row=activity.findViewById(R.id.mr_terminal_shortcut_keys); row.removeAllViews(); control=null;alt=null;
        for(String key:data.keys()) {
            Button b=new Button(activity);b.setText(key);b.setTextSize(12);b.setTextColor(Color.rgb(200,217,246));b.setFocusable(false);
            b.setMinWidth(0);b.setMinimumWidth(0);b.setPadding(0,0,0,0);
            row.addView(b,new LinearLayout.LayoutParams(RelayUi.dp(activity,56),-1));
            if(key.equals("CTRL")) {control=b;b.setOnClickListener(v->toggle(b));}
            else if(key.equals("ALT")) {alt=b;b.setOnClickListener(v->toggle(b));}
            else b.setOnClickListener(v->{int code=keyCode(key);activity.getTerminalView().onKeyDown(code,new KeyEvent(KeyEvent.ACTION_DOWN,code));});
        }
    }
    private void toggle(Button b) { b.setSelected(!b.isSelected());b.setTextColor(b.isSelected()?Color.GREEN:Color.rgb(200,217,246)); }
    public boolean consumeControl() {return consume(control);}
    public boolean consumeAlt() {return consume(alt);}
    private boolean consume(Button b) {if(b==null||!b.isSelected())return false;toggle(b);return true;}
    public void changeFont(boolean increase) {
        TerminalPreferences prefs=new TerminalPreferences(activity);TerminalSettingsData d=prefs.get();
        prefs.save(new TerminalSettingsData(Math.max(8,Math.min(32,d.fontSize+(increase?1:-1))),d.shortcutKeys,d.commands,d.remoteTmux));
        refresh(true);
    }
    private void commands() {
        String[] commands=new TerminalPreferences(activity).get().commandList();
        if(commands.length==0) {new AlertDialog.Builder(activity).setTitle("常用命令").setMessage("先在终端设置中添加命令。点击命令只填入，不会自动执行。")
            .setPositiveButton("添加命令",(d,w)->settings()).setNegativeButton("取消",null).show();return;}
        new AlertDialog.Builder(activity).setTitle("填入命令 · 检查后回车执行").setItems(commands,(d,index)->{
            if(activity.getCurrentSession()!=null && activity.getCurrentSession().getEmulator()!=null)
                activity.getCurrentSession().getEmulator().paste(commands[index]);
            activity.getTerminalView().requestFocus();
        }).setNegativeButton("取消",null).show();
    }
    private static int keyCode(String key) {
        switch(key) {
            case "ESC":return KeyEvent.KEYCODE_ESCAPE;case "TAB":return KeyEvent.KEYCODE_TAB;
            case "LEFT":return KeyEvent.KEYCODE_DPAD_LEFT;case "RIGHT":return KeyEvent.KEYCODE_DPAD_RIGHT;
            case "UP":return KeyEvent.KEYCODE_DPAD_UP;case "DOWN":return KeyEvent.KEYCODE_DPAD_DOWN;
            case "HOME":return KeyEvent.KEYCODE_MOVE_HOME;case "END":return KeyEvent.KEYCODE_MOVE_END;
            case "PGUP":return KeyEvent.KEYCODE_PAGE_UP;default:return KeyEvent.KEYCODE_PAGE_DOWN;
        }
    }
}
