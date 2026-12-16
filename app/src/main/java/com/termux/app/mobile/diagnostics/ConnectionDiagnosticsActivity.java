package com.termux.app.mobile.diagnostics;

import android.os.*;
import android.content.*;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import com.termux.R;
import com.termux.app.mobile.ui.RelayUi;
import com.termux.app.mobile.ui.StatusCard;
import com.termux.app.mobile.runtime.*;
import com.termux.app.mobile.background.BackgroundSettingsActivity;
import java.util.concurrent.*;

public final class ConnectionDiagnosticsActivity extends AppCompatActivity {
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler handler=new Handler(Looper.getMainLooper());
    private TextView status,details;private Button pause,diagnose;
    private String report="";
    private final StatusCard[] checks=new StatusCard[5];
    private final Runnable update=new Runnable(){public void run(){
        boolean paused=RelayTunnelService.isPaused(ConnectionDiagnosticsActivity.this);
        pause.setText(paused?"恢复手机回连":"暂停手机回连");
        RelayMaintenance.State state=RelayTunnelService.currentState();
        status.setTextColor(RelayUi.color(ConnectionDiagnosticsActivity.this,paused?R.color.mr_secondary:state==RelayMaintenance.State.CONNECTED?R.color.mr_green:state==RelayMaintenance.State.CREDENTIAL_REQUIRED?R.color.mr_orange:R.color.mr_blue));
        status.setText(paused?"已暂停":state==RelayMaintenance.State.CONNECTED?"通道已连通":
            state==RelayMaintenance.State.CREDENTIAL_REQUIRED?"认证已暂停，请更新登录凭证或动态口令":
            "正在维护连接 · 下次检查 / 重试 "+RelayTunnelService.retrySeconds()+" 秒");
        if(paused&&checks[4]!=null)checks[4].setStatus("已暂停，不再维持手机回连",StatusCard.Tone.UNKNOWN);
        handler.postDelayed(this,1000);
    }};
    @Override public void onCreate(Bundle state){
        super.onCreate(state);RelayUi.prepare(this);LinearLayout body=RelayUi.column(this);setContentView(RelayUi.scroll(this,body));
        android.view.View back=RelayUi.iconButton(this,"back","返回");back.setOnClickListener(v->finish());body.addView(back);
        RelayUi.space(body,16);body.addView(RelayUi.text(this,"连接与诊断",28,R.color.mr_text,true));
        RelayUi.space(body,16);status=RelayUi.text(this,"",16,R.color.mr_blue,true);body.addView(status);
        RelayUi.space(body,12);body.addView(RelayUi.text(this,"逐层检查手机与 Relay 的连接。暂停回连不会主动关闭已有的堡垒机会话。",14,R.color.mr_secondary,false));
        RelayUi.space(body,20);
        String[] icons={"network","shield","globe","terminal","phone"};String[] titles={"网络连接","VPN 检测","Relay 域名","Relay SSH 端口","手机回连"};
        for(int i=0;i<checks.length;i++){checks[i]=new StatusCard(this,icons[i],titles[i]);body.addView(checks[i]);}
        add(body,"立即重试",()->{RelayTunnelService.retryNow(this);runDiagnosis();});
        pause=add(body,"暂停手机回连",()->{RelayTunnelService.setPaused(this,!RelayTunnelService.isPaused(this));handler.removeCallbacks(update);update.run();runDiagnosis();});
        diagnose=add(body,"检查连接",this::runDiagnosis);
        add(body,"后台运行设置",()->startActivity(new Intent(this,BackgroundSettingsActivity.class)));
        RelayUi.space(body,20);details=RelayUi.text(this,"点击检查连接，定位网络、认证和手机回连问题。",14,R.color.mr_text,false);body.addView(details);
        add(body,"复制脱敏诊断",()->{
            if(report.isEmpty()){Toast.makeText(this,"诊断尚未完成，请稍后复制",Toast.LENGTH_SHORT).show();runDiagnosis();return;}
            try{((ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("连接诊断",report));Toast.makeText(this,"已复制脱敏诊断",Toast.LENGTH_SHORT).show();}
            catch(RuntimeException denied){Toast.makeText(this,"复制失败，请保持应用在前台后重试",Toast.LENGTH_LONG).show();}
        });
        runDiagnosis();
    }
    private Button add(LinearLayout body,String label,Runnable action){RelayUi.space(body,14);Button b=RelayUi.button(this,label,false);b.setOnClickListener(v->action.run());body.addView(b);return b;}
    private void runDiagnosis(){
        if(diagnose==null||!diagnose.isEnabled())return;diagnose.setEnabled(false);details.setText("正在检查网络与通道…");
        for(StatusCard c:checks)c.setStatus("正在检测",StatusCard.Tone.CHECKING);
        worker.execute(()->{ConnectionDiagnostics.Report result=null;try{result=ConnectionDiagnostics.run(getApplicationContext());}catch(RuntimeException failed){ }
            ConnectionDiagnostics.Report value=result;handler.post(()->{if(isFinishing()||isDestroyed())return;
                if(value==null){report="";details.setText("诊断暂不可用，请稍后重试。");for(StatusCard c:checks)c.setStatus("检测未完成",StatusCard.Tone.UNKNOWN);}
                else{report=value.text();renderChecks(value);details.setText(ConnectionDiagnosis.message(value.reason));}
                diagnose.setEnabled(true);});});
    }
    private void renderChecks(ConnectionDiagnostics.Report r){
        checks[0].setStatus(r.network?"已检测到互联网连接":"请检查 Wi-Fi 或移动数据",r.network?StatusCard.Tone.PASS:StatusCard.Tone.FAIL);
        checks[1].setStatus(r.vpn?"检测到 VPN，请确认已连接公司网络":"未检测到 VPN；公司内网可能无需 VPN",r.vpn?StatusCard.Tone.PASS:StatusCard.Tone.WARNING);
        checks[2].setStatus(r.dns?"域名解析成功":r.network?"无法解析域名":"等待网络恢复",r.dns?StatusCard.Tone.PASS:r.network?StatusCard.Tone.FAIL:StatusCard.Tone.UNKNOWN);
        checks[3].setStatus(r.tcp?"SSH 端口可达":r.dns?"端口不可达，检查 VPN / 防火墙":"等待域名解析",r.tcp?StatusCard.Tone.PASS:r.dns?StatusCard.Tone.FAIL:StatusCard.Tone.UNKNOWN);
        boolean healthy=r.health!=null&&r.health.state==RelayHealthProbe.State.HEALTHY;
        boolean paused=RelayTunnelService.isPaused(this);
        checks[4].setStatus(paused?"已暂停":healthy?"已验证手机身份与回连路径":ConnectionDiagnosis.message(r.reason),paused?StatusCard.Tone.UNKNOWN:healthy?StatusCard.Tone.PASS:StatusCard.Tone.WARNING);
    }
    @Override protected void onResume(){super.onResume();if(pause!=null)update.run();}
    @Override protected void onPause(){handler.removeCallbacks(update);super.onPause();}
    @Override protected void onDestroy(){worker.shutdownNow();handler.removeCallbacksAndMessages(null);super.onDestroy();}
}
