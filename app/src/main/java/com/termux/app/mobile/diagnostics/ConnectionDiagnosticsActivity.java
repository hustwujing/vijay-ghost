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
    private TextView status,details,stages;private Button pause,diagnose,verify;
    private String report="";
    private PortSettingsCard ports;
    private long observedRetry;
    private boolean awaitingRetry;
    private Button retry;
    private com.termux.app.mobile.ui.AuthProgressView authProgress;
    private boolean validating;
    private long verificationStartedAt;
    private long lastCheckStarted;
    private RelayMaintenance.State lastObservedState;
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
        if(authProgress!=null)authProgress.setStages(AuthTrace.startedAt()>=verificationStartedAt?AuthTrace.currentStages():java.util.Collections.emptyList(),validating);
        boolean pending = !paused && RelayTunnelService.retryPending();
        long revision = RelayTunnelService.retryRevision();
        retry.setEnabled(!pending && !paused);
        if (pending) {
            markRetry();
        } else if (!validating && diagnose!=null && diagnose.isEnabled() &&
            (awaitingRetry || revision!=observedRetry || state!=lastObservedState || SystemClock.elapsedRealtime()-lastCheckStarted>=15000)) {
            awaitingRetry=false;
            observedRetry=revision;
            lastObservedState=state;
            runDiagnosis(false);
        }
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
        retry=add(body,"立即重试",()->{RelayTunnelService.retryNow(this);markRetry();});
        pause=add(body,"暂停手机回连",()->{RelayTunnelService.setPaused(this,!RelayTunnelService.isPaused(this));handler.removeCallbacks(update);update.run();runDiagnosis();});
        diagnose=add(body,"检查连接",this::runDiagnosis);
        RelayUi.space(body,16);
        ports=new PortSettingsCard(this,body,worker,this::markRetry);
        RelayUi.space(body,16);LinearLayout authentication=RelayUi.card(this);body.addView(authentication);
        authentication.addView(RelayUi.text(this,"独立登录验证",18,R.color.mr_text,true));RelayUi.space(authentication,8);
        authentication.addView(RelayUi.text(this,"只有手动验证才提交凭据。节点按实际发生的步骤点亮，已有终端保持连接。",13,R.color.mr_secondary,false));
        authProgress=new com.termux.app.mobile.ui.AuthProgressView(this);authProgress.setVisibility(android.view.View.GONE);authentication.addView(authProgress,new LinearLayout.LayoutParams(-1,RelayUi.dp(this,224)));
        verify=add(authentication,"重新验证登录",()->new android.app.AlertDialog.Builder(this).setTitle("独立验证当前凭据")
            .setMessage("建立一次全新的临时 Relay 连接，验证当前保存的凭据和动态口令。不会复用或关闭已有终端，也不会删除已保存密码。")
            .setNegativeButton("取消",null).setPositiveButton("开始验证",(d,w)->verifyLogin()).show());
        add(body,"后台运行设置",()->startActivity(new Intent(this,BackgroundSettingsActivity.class)));
        RelayUi.space(body,20);details=RelayUi.text(this,"点击检查连接，定位网络、认证和手机回连问题。",14,R.color.mr_text,false);body.addView(details);
        RelayUi.space(body,16);stages=RelayUi.text(this,"",13,R.color.mr_secondary,false);body.addView(stages);
        add(body,"复制脱敏诊断",()->{
            if(report.isEmpty()){Toast.makeText(this,"诊断尚未完成，请稍后复制",Toast.LENGTH_SHORT).show();runDiagnosis();return;}
            try{((ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("连接诊断",report));Toast.makeText(this,"已复制脱敏诊断",Toast.LENGTH_SHORT).show();}
            catch(RuntimeException denied){Toast.makeText(this,"复制失败，请保持应用在前台后重试",Toast.LENGTH_LONG).show();}
        });
        runDiagnosis();
    }
    private Button add(LinearLayout body,String label,Runnable action){RelayUi.space(body,14);Button b=RelayUi.button(this,label,false);b.setOnClickListener(v->action.run());body.addView(b);return b;}
    private void markRetry(){
        awaitingRetry=true;
        report="";
        retry.setEnabled(false);
        status.setText("正在重连并验证回连通道…");
        status.setTextColor(RelayUi.color(this,R.color.mr_blue));
        checks[4].setStatus("等待本次重连验证",StatusCard.Tone.CHECKING);
        details.setText("验证完成后将自动更新。");
    }
    private void runDiagnosis(){
        runDiagnosis(true);
    }
    private void runDiagnosis(boolean interactive){
        if(RelayTunnelService.retryPending()){markRetry();return;}
        long revision=RelayTunnelService.retryRevision();
        if(diagnose==null||!diagnose.isEnabled()||validating)return;diagnose.setEnabled(false);lastCheckStarted=SystemClock.elapsedRealtime();
        if(interactive){details.setText("正在检查网络与通道…");for(StatusCard c:checks)c.setStatus("正在检测",StatusCard.Tone.CHECKING);}
        worker.execute(()->{ConnectionDiagnostics.Report result=null;try{result=ConnectionDiagnostics.run(getApplicationContext());}catch(RuntimeException failed){ }
            ConnectionDiagnostics.Report value=result;handler.post(()->{if(isFinishing()||isDestroyed())return;
                if(RelayTunnelService.retryPending() || revision!=RelayTunnelService.retryRevision()){
                    diagnose.setEnabled(true);
                    markRetry();
                    return;
                }
                if(value==null){report="";details.setText("诊断暂不可用，请稍后重试。");for(StatusCard c:checks)c.setStatus("检测未完成",StatusCard.Tone.UNKNOWN);}
                else{report=value.text();renderChecks(value);details.setText(ConnectionDiagnosis.message(value.reason));stages.setText("最近一次独立认证\n"+value.authStages);}
                diagnose.setEnabled(true);});});
    }
    private void verifyLogin(){
        if(!verify.isEnabled())return;verify.setEnabled(false);validating=true;verificationStartedAt=System.currentTimeMillis();authProgress.setVisibility(android.view.View.VISIBLE);authProgress.setStages(java.util.Collections.emptyList(),true);details.setText("正在建立临时连接并验证登录…");
        worker.execute(()->{
            String result;boolean success=false;
            synchronized(RelayConnectionLock.INSTANCE){
                try{
                    android.content.Context c=getApplicationContext();
                    String account=new com.termux.app.mobile.OnboardingStateRepository(c).load().getAccount();
                    RuntimeProvisioner runtime=new RuntimeProvisioner(c);runtime.provision();runtime.configureRelay(account);
                    RelayConnectionController controller=new RelayConnectionController(new com.termux.app.mobile.credential.AndroidKeystoreRelayCredentialStore(c),new RelayAuthenticator(c));
                    RelayConnectionController.Outcome outcome=controller.verifySaved(account);
                    success=outcome==RelayConnectionController.Outcome.CONNECTED;
                    result=success?"独立认证成功，已有终端未受影响。":ConnectionDiagnosis.message(controller.failureReason());
                    ChannelControls controls=new ChannelControls(c);
                    if(success)controls.setAuthBlocked(false);
                    else if(outcome!=RelayConnectionController.Outcome.ERROR)controls.blockAuth(controller.failureReason());
                }catch(RuntimeException failed){result="无法开始验证，请确认运行环境和账号配置。";}
            }
            String message=result;boolean passed=success;
            handler.post(()->{if(isFinishing()||isDestroyed())return;validating=false;authProgress.setStages(AuthTrace.startedAt()>=verificationStartedAt?AuthTrace.currentStages():java.util.Collections.emptyList(),false);verify.setEnabled(true);details.setText(message);stages.setText("本次认证阶段\n"+AuthTrace.read());
                if(passed)RelayTunnelService.ensureStarted(this,true);
                Toast.makeText(this,passed?"独立登录验证成功":"验证未通过，请查看认证阶段",Toast.LENGTH_LONG).show();});
        });
    }
    private void renderChecks(ConnectionDiagnostics.Report r){
        checks[0].setStatus(r.network?"已检测到互联网连接":"请检查 Wi-Fi 或移动数据",r.network?StatusCard.Tone.PASS:StatusCard.Tone.FAIL);
        boolean healthy=r.health!=null&&r.health.state==RelayHealthProbe.State.HEALTHY;
        ports.update(r.health);
        checks[1].setStatus(r.vpn?"检测到 VPN，请确认已连接公司网络":healthy?"未检测到 VPN，回连已通过验证":"未检测到 VPN，请检查公司网络",
            r.vpn?StatusCard.Tone.PASS:healthy?StatusCard.Tone.INFO:StatusCard.Tone.WARNING);
        checks[2].setStatus(r.dns?"域名解析成功":r.network?"无法解析域名":"等待网络恢复",r.dns?StatusCard.Tone.PASS:r.network?StatusCard.Tone.FAIL:StatusCard.Tone.UNKNOWN);
        checks[3].setStatus(r.tcp?"SSH 端口可达":r.dns?"端口不可达，检查 VPN / 防火墙":"等待域名解析",r.tcp?StatusCard.Tone.PASS:r.dns?StatusCard.Tone.FAIL:StatusCard.Tone.UNKNOWN);
        boolean paused=RelayTunnelService.isPaused(this);
        checks[4].setStatus(paused?"已暂停":healthy?"已验证手机身份与回连路径 · "+r.health.port:ConnectionDiagnosis.message(r.reason),paused?StatusCard.Tone.UNKNOWN:healthy?StatusCard.Tone.PASS:StatusCard.Tone.WARNING);
    }
    @Override protected void onResume(){super.onResume();if(pause!=null)update.run();}
    @Override protected void onPause(){handler.removeCallbacks(update);super.onPause();}
    @Override protected void onDestroy(){worker.shutdownNow();handler.removeCallbacksAndMessages(null);super.onDestroy();}
}
