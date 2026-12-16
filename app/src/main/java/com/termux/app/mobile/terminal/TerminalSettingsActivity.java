package com.termux.app.mobile.terminal;

import android.os.Bundle;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import com.termux.R;
import com.termux.app.mobile.ui.RelayUi;

public final class TerminalSettingsActivity extends AppCompatActivity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state); RelayUi.prepare(this);
        TerminalPreferences prefs=new TerminalPreferences(this);
        TerminalSettingsData data=prefs.get();
        LinearLayout page=RelayUi.column(this);
        android.view.View back=RelayUi.iconButton(this,"back","返回"); back.setOnClickListener(v->finish());
        page.addView(back);RelayUi.space(page,16);page.addView(RelayUi.text(this,"终端设置",28,R.color.mr_text,true)); RelayUi.space(page,20);
        LinearLayout card=RelayUi.card(this); page.addView(card);
        EditText font=RelayUi.field(this,"8–32",String.valueOf(data.fontSize)); font.setInputType(2);
        RelayUi.label(card,"字体大小",font);
        EditText keys=RelayUi.field(this,TerminalSettingsData.DEFAULT_KEYS,data.shortcutKeys);
        RelayUi.label(card,"快捷键顺序（英文逗号分隔）",keys);
        RelayUi.space(card,8);card.addView(RelayUi.text(this,"使用 Termux 原生快捷键，每行最多 9 个。支持 ESC、TAB、CTRL、ALT、LEFT、DOWN、UP、RIGHT、HOME、END、PGUP、PGDN、KEYBOARD、DRAWER。修改顺序后保存会更新 ~/.termux/termux.properties 的 extra-keys；只改字号会保留已有配置。",13,R.color.mr_secondary,false));
        EditText commands=RelayUi.field(this,"git status\nls -la",data.commands); commands.setSingleLine(false); commands.setMinLines(4);
        commands.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        RelayUi.label(card,"常用命令（每行一条，最多 20 条）",commands);
        RelayUi.space(card,8);card.addView(RelayUi.text(this,"点击命令仅填入终端，请检查后自行回车执行。不要在此保存密码或令牌。",13,R.color.mr_secondary,false));
        Switch tmux=new Switch(this);tmux.setText("远端 tmux 会话恢复");tmux.setChecked(data.remoteTmux);RelayUi.label(card,"SSH 连接",tmux);
        RelayUi.space(card,8);card.addView(RelayUi.text(this,"新建直连 SSH 终端时生效。Linux / macOS 已安装 tmux 时恢复同一连接的会话；未安装则进入普通终端。堡垒机菜单不受影响。",13,R.color.mr_secondary,false));
        RelayUi.space(page,20);Button save=RelayUi.button(this,"保存",true);page.addView(save);
        save.setOnClickListener(v->{try {
            prefs.save(new TerminalSettingsData(Integer.parseInt(font.getText().toString().trim()),keys.getText().toString().trim(),commands.getText().toString(),tmux.isChecked()));
            finish();
        } catch(IllegalArgumentException error) {Toast.makeText(this,error.getMessage(),Toast.LENGTH_LONG).show();}});
        setContentView(RelayUi.scroll(this,page));
    }
}
