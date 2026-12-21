package com.termux.app.mobile.diagnostics;

import android.app.Activity;
import android.text.InputType;
import android.view.View;
import android.widget.*;
import com.termux.R;
import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.runtime.*;
import com.termux.app.mobile.ui.RelayUi;
import java.util.concurrent.ExecutorService;

/** Configuration is committed only after the new endpoint verifies this phone's host key. */
final class PortSettingsCard {
    private final Activity host;
    private final ExecutorService worker;
    private final Runnable onSaved;
    private final TextView current, result;
    private final RadioButton dynamic, fixed;
    private final EditText number;
    private final Button apply;
    private final OnboardingStateRepository preferences;
    private boolean busy;

    PortSettingsCard(Activity host, LinearLayout body, ExecutorService worker, Runnable onSaved) {
        this.host=host;
        this.worker=worker;
        this.onSaved=onSaved;
        preferences=new OnboardingStateRepository(host);
        int configured=preferences.load().getRelayPort();
        LinearLayout card=RelayUi.card(host);
        body.addView(card);
        card.addView(RelayUi.text(host,"手机回连端口",18,R.color.mr_text,true));
        RelayUi.space(card,6);
        current=RelayUi.text(host,"",14,R.color.mr_secondary,false);
        card.addView(current);
        RadioGroup options=new RadioGroup(host);
        boolean narrow=host.getResources().getConfiguration().screenWidthDp<340 ||
                host.getResources().getConfiguration().fontScale>1.15f;
        options.setOrientation(narrow ? RadioGroup.VERTICAL : RadioGroup.HORIZONTAL);
        dynamic=option(options,"动态分配","relay_port_dynamic");
        fixed=option(options,"固定端口","relay_port_fixed");
        card.addView(options);
        number=RelayUi.field(host,"输入 1–65535",configured==0?"":String.valueOf(configured));
        number.setInputType(InputType.TYPE_CLASS_NUMBER);
        number.setTag("relay_port_number");
        card.addView(number);
        TextView hint=RelayUi.text(host,"",13,R.color.mr_secondary,false);
        RelayUi.space(card,8);
        card.addView(hint);
        options.setOnCheckedChangeListener((group,id)->{
            boolean manual=id==fixed.getId();
            number.setVisibility(manual?View.VISIBLE:View.GONE);
            hint.setText(manual?"先向 Relay 申请端口并验证本机。若端口已被占用或不允许使用，保留原配置。":
                "由 Relay 自动分配。重连后端口可能变化，电脑端需使用新的回连端口。");
        });
        options.check(configured==0?dynamic.getId():fixed.getId());
        RelayUi.space(card,14);
        apply=RelayUi.button(host,"检测并保存",false);
        apply.setTag("relay_port_apply");
        card.addView(apply);
        result=RelayUi.text(host,"",14,R.color.mr_secondary,false);
        result.setVisibility(View.GONE);
        card.addView(result);
        apply.setOnClickListener(v->apply());
        update(null);
    }

    private RadioButton option(RadioGroup group,String name,String tag){
        RadioButton button=new RadioButton(host);
        button.setId(View.generateViewId());
        button.setTag(tag);
        button.setText(name);
        button.setTextColor(RelayUi.color(host,R.color.mr_text));
        button.setMinHeight(RelayUi.dp(host,48));
        if(group.getOrientation()==RadioGroup.HORIZONTAL)group.addView(button,new RadioGroup.LayoutParams(0,-2,1));
        else group.addView(button,new RadioGroup.LayoutParams(-1,-2));
        return button;
    }

    void update(RelayHealthProbe.Snapshot live){
        int port=preferences.load().getRelayPort();
        String label=port==0?"动态分配":"固定 "+port;
        boolean verified=live!=null && live.state==RelayHealthProbe.State.HEALTHY && !RelayTunnelService.isPaused(host);
        current.setText("已保存 · "+label+(verified?"    当前端口 "+live.port:""));
        if(!busy && live!=null && "port_unavailable".equals(live.reason) && port>0) {
            current.setText("固定端口 "+port+" 不可用，请更换端口。");
            current.setTextColor(RelayUi.color(host,R.color.mr_danger));
        } else current.setTextColor(RelayUi.color(host,R.color.mr_secondary));
    }

    private void apply(){
        if(busy)return;
        final int port;
        try { port=RelayPortSettings.parse(fixed.isChecked(),number.getText().toString()); }
        catch(IllegalArgumentException invalid){number.setError(invalid.getMessage());return;}
        setBusy(true);
        result.setVisibility(View.VISIBLE);
        result.setTextColor(RelayUi.color(host,R.color.mr_blue));
        result.setText("正在申请端口并验证回连…");
        worker.execute(()->{
            RelayPortSettings.Result value=RelayPortSettings.apply(host.getApplicationContext(),port);
            if(value==RelayPortSettings.Result.SAVED)RelayTunnelService.retryNow(host.getApplicationContext());
            host.runOnUiThread(()->{
                if(host.isFinishing()||host.isDestroyed())return;
                setBusy(false);
                result.setTextColor(RelayUi.color(host,R.color.mr_danger));
                switch(value){
                    case SAVED:
                        result.setTextColor(RelayUi.color(host,R.color.mr_green));
                        result.setText("回连验证通过，配置已保存。");
                        update(null);
                        onSaved.run();
                        break;
                    case UNAVAILABLE:result.setText("端口 "+port+" 可能已被占用或被 Relay 拒绝，请换一个端口。原配置未变。");break;
                    case OFFLINE:result.setText("Relay 尚未连接，请先连接再检测。");break;
                    case PAUSED:result.setText("请先恢复手机回连，再检测端口。");break;
                    case NOT_READY:result.setText("请先完成账号和运行环境设置。");break;
                    case VERIFY_FAILED:result.setText("新端口未通过手机身份验证，未保存。");break;
                    default:result.setText("无法完成检测，请检查网络后重试。");
                }
            });
        });
    }

    private void setBusy(boolean value){
        busy=value;
        for(View v:new View[]{dynamic,fixed,number,apply})v.setEnabled(!value);
        apply.setText(value?"检测中…":"检测并保存");
    }
}
