package com.termux.app.mobile.diagnostics;

import com.termux.app.mobile.ui.RelaySheet;

import android.os.*;
import android.content.*;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import com.termux.R;
import com.termux.app.mobile.ui.RelayUi;
import com.termux.app.mobile.ui.StatusCard;
import com.termux.app.mobile.runtime.*;
import com.termux.app.mobile.credential.AndroidKeystoreRelayCredentialStore;
import com.termux.app.mobile.background.BackgroundSettingsActivity;
import java.util.concurrent.*;

public final class ConnectionDiagnosticsActivity extends AppCompatActivity {
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler handler=new Handler(Looper.getMainLooper());
    private TextView status,details,stages;private Button pause,diagnose,verify;
    private TextView loginResult;
    private static final String NO_PASSWORD="未保存 AD 密码，无法独立验证。已有连接可以继续使用。请在设置 → 登录凭证中更新密码。";
    private String report="";
    private PortSettingsCard ports;
    private RelayProgress displayed;
    private long observedRetry;
    private boolean awaitingRetry;
    private Button retry;
    private com.termux.app.mobile.ui.AuthProgressView authProgress;
    private boolean validating;
    private AuthTrace verification;
    private long verificationStartedAt;
    private long lastCheckStarted;
    private RelayMaintenance.State lastObservedState;
    private final StatusCard[] checks=new StatusCard[6];
    private final Runnable update=new Runnable(){public void run(){
        boolean paused=RelayTunnelService.isPaused(ConnectionDiagnosticsActivity.this);
        pause.setText(paused?"恢复手机回连":"暂停手机回连");
        RelayMaintenance.State state=RelayTunnelService.currentState();
        status.setTextColor(RelayUi.color(ConnectionDiagnosticsActivity.this,paused?R.color.mr_secondary:state==RelayMaintenance.State.CONNECTED?R.color.mr_green:state==RelayMaintenance.State.CREDENTIAL_REQUIRED?R.color.mr_danger:state==RelayMaintenance.State.RETRYING?R.color.mr_orange:R.color.mr_blue));
        status.setText(paused?"手机回连已暂停":state==RelayMaintenance.State.CONNECTED?"手机回连已连通":
            state==RelayMaintenance.State.CREDENTIAL_REQUIRED?"认证已暂停，请更新登录凭证或动态口令":
            state==RelayMaintenance.State.RETRYING?"回连未通过 · "+RelayTunnelService.retrySeconds()+" 秒后自动重试":"正在检查回连通道…");
        if(paused&&checks[4]!=null)checks[4].setStatus("已暂停，不再维持手机回连",StatusCard.Tone.UNKNOWN);
        if(validating){
            java.util.List<String> observed=verification.progress();
            authProgress.setStages(observed,true);
            long seconds=(SystemClock.elapsedRealtime()-verificationStartedAt)/1000;
            String step=observed.contains("otp_submitted")?"已提交动态口令，正在等待验证结果":
                observed.isEmpty()?"正在准备独立验证":"正在验证已保存的 AD 密码";
            loginResult.setText(step+" · "+seconds+" 秒");
        }
        RelayProgress live=RelayTunnelService.progress();
        boolean pending = !paused && RelayTunnelService.reconnecting();
        if(!pending && !paused && live!=null && (live!=displayed || awaitingRetry)){
            displayed=live;
            renderTunnel(live.health,live.reason);
            details.setText(ConnectionDiagnosis.message(live.reason));
        }
        long revision = RelayTunnelService.retryRevision();
        retry.setEnabled(!pending && !paused);
        retry.setText(pending?"重连中…":"立即重试");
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
        body.addView(RelayUi.pageHeader(this,"连接与诊断",this::finish));
        RelayUi.space(body,16);
        LinearLayout overview=RelayUi.card(this);
        body.addView(overview);
        status=RelayUi.text(this,"正在检查连接…",16,R.color.mr_blue,true);
        overview.addView(status);
        RelayUi.space(overview,8);
        overview.addView(RelayUi.text(this,"暂停手机回连不会关闭已有的堡垒机会话。",13,R.color.mr_secondary,false));
        retry=RelayUi.button(this,"立即重试",true);
        retry.setOnClickListener(v->{RelayTunnelService.retryNow(this);markRetry();});
        pause=RelayUi.button(this,"暂停手机回连",false);
        pause.setOnClickListener(v->{RelayTunnelService.setPaused(this,!RelayTunnelService.isPaused(this));handler.removeCallbacks(update);update.run();runDiagnosis();});
        RelayUi.space(overview,12);
        overview.addView(RelayUi.actionRow(this,retry,pause));
        RelayUi.space(body,20);
        LinearLayout heading=RelayUi.row(this);
        heading.addView(RelayUi.text(this,"连接检查",18,R.color.mr_text,true),new LinearLayout.LayoutParams(0,-2,1));
        diagnose=RelayUi.button(this,"检查连接",false);
        diagnose.setOnClickListener(v->runDiagnosis());
        heading.addView(diagnose,new LinearLayout.LayoutParams(-2,-2));
        body.addView(heading);
        RelayUi.space(body,10);
        String[] icons={"network","shield","globe","terminal","phone","terminal"};String[] titles={"网络连接","VPN 检测","Relay 域名","Relay SSH 端口","手机回连","手机 → Relay 会话"};
        for(int i=0;i<checks.length;i++){checks[i]=new StatusCard(this,icons[i],titles[i]);body.addView(checks[i]);}
        LinearLayout reportCard=RelayUi.card(this);
        body.addView(reportCard);
        reportCard.addView(RelayUi.text(this,"诊断结果",18,R.color.mr_text,true));
        RelayUi.space(reportCard,10);
        details=RelayUi.text(this,"点击检查连接，定位网络、认证和手机回连问题。",14,R.color.mr_text,false);
        reportCard.addView(details);
        RelayUi.space(reportCard,8);
        stages=RelayUi.text(this,"",13,R.color.mr_secondary,false);
        reportCard.addView(stages);
        RelayUi.space(body,16);
        ports=new PortSettingsCard(this,body,worker,this::markRetry);
        RelayUi.space(body,16);LinearLayout authentication=RelayUi.card(this);body.addView(authentication);
        authentication.addView(RelayUi.text(this,"独立登录验证",18,R.color.mr_text,true));RelayUi.space(authentication,8);
        authentication.addView(RelayUi.text(this,"顶部显示已有通道的状态。这里单独验证保存的 AD 密码，不影响已有终端。",13,R.color.mr_secondary,false));
        loginResult=RelayUi.text(this,"",14,R.color.mr_secondary,true);
        loginResult.setTag("login_result");
        RelayUi.space(authentication,10);
        authentication.addView(loginResult);
        authProgress=new com.termux.app.mobile.ui.AuthProgressView(this);authProgress.setVisibility(android.view.View.GONE);authentication.addView(authProgress,new LinearLayout.LayoutParams(-1,RelayUi.dp(this,224)));
        verify=add(authentication,"重新验证登录",()->new RelaySheet(this).setTitle("独立验证当前凭据")
            .setMessage("建立一次全新的临时 Relay 连接，验证当前保存的凭据和动态口令。不会复用或关闭已有终端，也不会删除已保存密码。")
            .setNegativeButton("取消",null).setPositiveButton("开始验证",(d,w)->verifyLogin()).show());
        verify.setTag("verify_saved");
        add(body,"桌面客户端版本",()->com.termux.app.mobile.desktop.DesktopInsights.versions(this));
        add(body,"桌面接收流量 · 近 30 天",()->com.termux.app.mobile.desktop.DesktopInsights.history(this));
        add(body,"后台运行设置",()->startActivity(new Intent(this,BackgroundSettingsActivity.class)));
        add(reportCard,"复制脱敏诊断",()->{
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
        RelayProgress live=RelayTunnelService.progress();
        status.setText(live!=null && live.running()?live.description(SystemClock.elapsedRealtime()):"正在重连并验证回连通道…");
        status.setTextColor(RelayUi.color(this,R.color.mr_blue));
        checks[4].setStatus("等待本次重连验证",StatusCard.Tone.CHECKING);
        checks[5].setStatus("检查 Relay 会话",StatusCard.Tone.CHECKING);
        details.setText("验证完成后将自动更新。");
    }
    private void runDiagnosis(){
        runDiagnosis(true);
    }
    private void runDiagnosis(boolean interactive){
        if(RelayTunnelService.reconnecting()){markRetry();return;}
        long revision=RelayTunnelService.retryRevision();
        if(diagnose==null||!diagnose.isEnabled()||validating)return;diagnose.setEnabled(false);lastCheckStarted=SystemClock.elapsedRealtime();
        if(interactive){details.setText("正在检查网络与通道…");for(StatusCard c:checks)c.setStatus("正在检测",StatusCard.Tone.CHECKING);}
        worker.execute(()->{ConnectionDiagnostics.Report result=null;try{result=ConnectionDiagnostics.run(getApplicationContext());}catch(RuntimeException failed){ }
            ConnectionDiagnostics.Report value=result;handler.post(()->{if(isFinishing()||isDestroyed())return;
                if(RelayTunnelService.reconnecting() || revision!=RelayTunnelService.retryRevision()){
                    diagnose.setEnabled(true);
                    awaitingRetry=true;
                    if(RelayTunnelService.reconnecting())markRetry();
                    return;
                }
                if(value==null){report="";details.setText("诊断暂不可用，请稍后重试。");for(StatusCard c:checks)c.setStatus("检测未完成",StatusCard.Tone.UNKNOWN);}
                else{
                    RelayProgress latest=RelayTunnelService.progress();
                    if(latest!=null && !latest.running() && !RelayTunnelService.isPaused(this)){
                        value.health=latest.health;
                        value.reason=latest.reason;
                    }
                    report=value.text();renderChecks(value);details.setText(ConnectionDiagnosis.message(value.reason));stages.setText("历史登录阶段（含自动登录）\n"+value.authStages);}
                diagnose.setEnabled(true);});});
    }
    private boolean saved() {
        String account=new com.termux.app.mobile.OnboardingStateRepository(this).load().getAccount();
        return AndroidKeystoreRelayCredentialStore.hasSaved(this,account);
    }
    private void refreshCredentialState() {
        boolean exists=saved();
        verify.setEnabled(exists && !validating);
        verify.setAlpha(exists ? 1f : .5f);
        if(!exists || loginResult.length()==0 || NO_PASSWORD.contentEquals(loginResult.getText())){
            authProgress.setVisibility(android.view.View.GONE);
            loginResult.setText(exists ? "AD 密码已保存，本次尚未验证。" : NO_PASSWORD);
            loginResult.setTextColor(RelayUi.color(this,exists?R.color.mr_secondary:R.color.mr_orange));
        }
    }
    private void verifyLogin(){
        refreshCredentialState();
        if(!verify.isEnabled())return;
        final AuthTrace attempt=AuthTrace.production();
        verification=attempt;
        verify.setEnabled(false);validating=true;verificationStartedAt=SystemClock.elapsedRealtime();
        authProgress.setVisibility(android.view.View.VISIBLE);
        authProgress.setStages(java.util.Collections.emptyList(),true);
        loginResult.setTextColor(RelayUi.color(this,R.color.mr_blue));
        loginResult.setText("正在独立验证已保存的 AD 密码…");
        worker.execute(()->{
            String result;boolean success=false;
            synchronized(RelayConnectionLock.INSTANCE){
                try{
                    android.content.Context c=getApplicationContext();
                    String account=new com.termux.app.mobile.OnboardingStateRepository(c).load().getAccount();
                    RuntimeProvisioner runtime=new RuntimeProvisioner(c);runtime.provision();runtime.configureRelay(account);
                    RelayConnectionController controller=new RelayConnectionController(new AndroidKeystoreRelayCredentialStore(c),new RelayAuthenticator(c,attempt));
                    RelayConnectionController.Outcome outcome=controller.verifySaved(account);
                    success=outcome==RelayConnectionController.Outcome.CONNECTED;
                    result=success?"独立认证成功，已有终端未受影响。":ConnectionDiagnosis.message(controller.failureReason());
                    ChannelControls controls=new ChannelControls(c);
                    if(success)controls.setAuthBlocked(false);
                    else if(outcome!=RelayConnectionController.Outcome.ERROR)controls.blockAuth(controller.failureReason());
                }catch(RuntimeException failed){success=false;result="无法完成验证，请确认运行环境和账号配置。";}
            }
            String message=result;boolean passed=success;
            handler.post(()->{if(isFinishing()||isDestroyed()||verification!=attempt)return;
                validating=false;
                refreshCredentialState();
                if(!verify.isEnabled())return;
                authProgress.setStages(attempt.finished(passed),false);
                long elapsed=SystemClock.elapsedRealtime()-verificationStartedAt;
                loginResult.setText(message+"（耗时 "+elapsed+" 毫秒）");
                loginResult.setTextColor(RelayUi.color(this,passed?R.color.mr_green:R.color.mr_orange));
                if(passed)RelayTunnelService.ensureStarted(this,true);
                Toast.makeText(this,passed?"独立登录验证成功":"验证未通过，请查看认证阶段",Toast.LENGTH_LONG).show();});
        });
    }
    private void renderChecks(ConnectionDiagnostics.Report r){
        checks[0].setStatus(r.network?"已检测到互联网连接":"请检查 Wi-Fi 或移动数据",r.network?StatusCard.Tone.PASS:StatusCard.Tone.FAIL);
        boolean healthy=r.health!=null&&r.health.state==RelayHealthProbe.State.HEALTHY;

        checks[1].setStatus(r.vpn?"检测到 VPN，请确认已连接公司网络":healthy?"未检测到 VPN，回连已通过验证":"未检测到 VPN，请检查公司网络",
            r.vpn?StatusCard.Tone.PASS:healthy?StatusCard.Tone.INFO:StatusCard.Tone.WARNING);
        checks[2].setStatus(r.dns?"域名解析成功":r.network?"无法解析域名":"等待网络恢复",r.dns?StatusCard.Tone.PASS:r.network?StatusCard.Tone.FAIL:StatusCard.Tone.UNKNOWN);
        checks[3].setStatus(r.tcp?"SSH 端口可达":r.dns?"端口不可达，检查 VPN / 防火墙":"等待域名解析",r.tcp?StatusCard.Tone.PASS:r.dns?StatusCard.Tone.FAIL:StatusCard.Tone.UNKNOWN);
        renderTunnel(r.health,r.reason);
    }
    private void renderTunnel(RelayHealthProbe.Snapshot health,String reason){
        ports.update(health);
        boolean healthy=health!=null && health.state==RelayHealthProbe.State.HEALTHY;
        boolean paused=RelayTunnelService.isPaused(this);
        RelayHealthProbe.Session session=health==null?RelayHealthProbe.Session.UNKNOWN:health.session;
        checks[5].setStatus(session==RelayHealthProbe.Session.PRESENT?"SSH 主连接在运行，目标机器单独检查":
            session==RelayHealthProbe.Session.MISSING?"未检测到 SSH 主连接":"当前会话状态待确认",
            session==RelayHealthProbe.Session.PRESENT?StatusCard.Tone.PASS:StatusCard.Tone.UNKNOWN);
        checks[4].setStatus(paused?"已暂停":healthy?"已验证手机身份与回连路径 · "+health.port:ConnectionDiagnosis.message(reason),paused?StatusCard.Tone.UNKNOWN:healthy?StatusCard.Tone.PASS:StatusCard.Tone.WARNING);
    }
    @Override protected void onResume(){super.onResume();refreshCredentialState();if(pause!=null)update.run();}
    @Override protected void onPause(){handler.removeCallbacks(update);super.onPause();}
    @Override protected void onDestroy(){worker.shutdownNow();handler.removeCallbacksAndMessages(null);super.onDestroy();}
}
