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
        page.addView(RelayUi.pageHeader(this,"终端设置",this::finish));
        RelayUi.space(page,16);
        LinearLayout card=RelayUi.card(this); page.addView(card);
        card.addView(RelayUi.text(this,"显示与输入",18,R.color.mr_text,true));
        EditText font=RelayUi.field(this,"8–32",String.valueOf(data.fontSize)); font.setInputType(2);
        RelayUi.label(card,"字体大小",font);
        EditText keys=RelayUi.field(this,TerminalSettingsData.DEFAULT_KEYS,data.shortcutKeys);
        RelayUi.label(card,"快捷键顺序（英文逗号分隔）",keys);
        RelayUi.space(card,8);
        card.addView(RelayUi.text(this,"每行最多 9 个快捷键。只调整字号时会保留原快捷键配置。",13,R.color.mr_secondary,false));
        TextView namesHint=RelayUi.text(this,"ESC、TAB、CTRL、ALT、LEFT、DOWN、UP、RIGHT、HOME、END、PGUP、PGDN、KEYBOARD、DRAWER",13,R.color.mr_secondary,false);
        namesHint.setVisibility(android.view.View.GONE);
        TextView help=RelayUi.text(this,"查看可用快捷键  ▾",14,R.color.mr_blue,true);
        help.setGravity(android.view.Gravity.CENTER_VERTICAL);
        help.setMinHeight(RelayUi.dp(this,48));
        help.setOnClickListener(v->{
            boolean open=namesHint.getVisibility()!=android.view.View.VISIBLE;
            namesHint.setVisibility(open?android.view.View.VISIBLE:android.view.View.GONE);
            help.setText(open?"收起可用快捷键  ▴":"查看可用快捷键  ▾");
        });
        card.addView(help);
        card.addView(namesHint);
        RelayUi.space(page,16);
        LinearLayout section = RelayUi.card(this);
        page.addView(section);
        section.addView(RelayUi.text(this,"常用命令",18,R.color.mr_text,true));
        RelayUi.space(section,6);
        section.addView(RelayUi.text(this,"最多 20 条。名称留空时显示命令原文。点击只填入，回车才执行。请勿保存密码或令牌。",13,R.color.mr_secondary,false));
        LinearLayout rows = RelayUi.column(this);
        section.addView(rows);
        String[] commands = data.commandList(), names = data.names();
        for (int i = 0; i < commands.length; i++) {
            if (!commands[i].trim().isEmpty()) rows.addView(new CommandRow(names[i],commands[i]));
        }
        if (rows.getChildCount() == 0) rows.addView(new CommandRow("",""));
        RelayUi.space(section,16);
        Button add = RelayUi.button(this,"＋ 添加命令",false);
        section.addView(add);
        add.setOnClickListener(v -> {
            if (rows.getChildCount() >= 20) {
                Toast.makeText(this,"最多保存 20 条命令",Toast.LENGTH_SHORT).show();
                return;
            }
            CommandRow row = new CommandRow("","");
            rows.addView(row);
            row.name.requestFocus();
        });
        RelayUi.space(page,16);
        card = RelayUi.card(this);
        page.addView(card);
        Switch tmux=new Switch(this);tmux.setText("远端 tmux 会话恢复");tmux.setChecked(data.remoteTmux);RelayUi.checkbox(tmux);card.addView(tmux);
        RelayUi.space(card,8);card.addView(RelayUi.text(this,"新建直连 SSH 终端时生效。Linux / macOS 已安装 tmux 时恢复同一连接的会话；未安装则进入普通终端。堡垒机菜单不受影响。",13,R.color.mr_secondary,false));
        RelayUi.space(page,20);Button save=RelayUi.button(this,"保存",true);page.addView(save);
        save.setOnClickListener(v->{try {
            java.util.List<String> values = new java.util.ArrayList<>();
            java.util.List<String> labels = new java.util.ArrayList<>();
            for (int i = 0; i < rows.getChildCount(); i++) {
                CommandRow row = (CommandRow) rows.getChildAt(i);
                String value = row.command.getText().toString();
                String label = row.name.getText().toString().trim();
                if (value.trim().isEmpty()) {
                    if (label.isEmpty()) continue;
                    row.command.setError("请输入命令");
                    row.command.requestFocus();
                    return;
                }
                values.add(value);
                labels.add(label);
            }
            prefs.save(new TerminalSettingsData(Integer.parseInt(font.getText().toString().trim()),keys.getText().toString().trim(),android.text.TextUtils.join("\n",values),tmux.isChecked(),android.text.TextUtils.join("\n",labels)));
            finish();
        } catch(IllegalArgumentException error) {Toast.makeText(this,error.getMessage(),Toast.LENGTH_LONG).show();}});
        setContentView(RelayUi.scroll(this,page));
    }

    private final class CommandRow extends LinearLayout {
        final EditText name, command;

        CommandRow(String label, String value) {
            super(TerminalSettingsActivity.this);
            setOrientation(VERTICAL);
            android.content.Context context = getContext();
            LinearLayout header = RelayUi.row(context);
            name = RelayUi.field(context,"显示名称（选填）",label);
            header.addView(name,new LayoutParams(0,-2,1));
            TextView remove = RelayUi.text(context,"移除",14,R.color.mr_danger,false);
            remove.setGravity(android.view.Gravity.CENTER);
            remove.setOnClickListener(v -> ((LinearLayout)getParent()).removeView(this));
            remove.setMinHeight(RelayUi.dp(context,48));
            remove.setMinWidth(RelayUi.dp(context,48));
            header.addView(remove,-2,-2);
            RelayUi.space(this,18);
            addView(header);
            command = RelayUi.field(context,"命令，例如 git status",value);
            command.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            command.setTypeface(android.graphics.Typeface.MONOSPACE);
            command.setTextSize(14);
            addView(command);
            android.text.InputFilter singleLine = (source,start,end,dest,dstart,dend) ->
                source.subSequence(start,end).toString().contains("\n") ? dest.subSequence(dstart,dend) : null;
            name.setFilters(new android.text.InputFilter[]{singleLine});
            command.setFilters(new android.text.InputFilter[]{singleLine});
        }
    }
}
