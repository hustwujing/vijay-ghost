package com.termux.app.mobile.diagnostics;

import android.content.Context;
import android.net.*;
import com.termux.app.mobile.runtime.*;
import java.net.*;
import java.util.concurrent.*;

/** Bounded, unauthenticated reachability checks; never collect terminal or credential output. */
public final class ConnectionDiagnostics {
    public static final class Report {
        public boolean network,vpn,dns,tcp;
        public String reason="unknown";
        public RelayHealthProbe.Snapshot health;
        public String authStages="";
        public String text() {
            return "vijay ghost 连接诊断\n"+ConnectionDiagnosis.message(reason)+
                "\n\n网络："+(network?"可用":"不可用")+"\nVPN："+(vpn?"检测到（不代表公司路由可用）":"未检测到")+
                "\nRelay 域名解析："+(dns?"成功":"未通过")+"\nRelay SSH 端口："+(tcp?"可达":"未通过")+
                "\n手机 → Relay 会话："+(health==null?"待确认":health.sessionLabel())+
                "\n手机回连："+(health!=null&&health.state==RelayHealthProbe.State.HEALTHY?"已验证":"未验证")+
                "\n\n历史登录阶段（含自动登录）：\n"+authStages+"\n\n报告不包含账号、IP 地址、密码、密钥或终端内容。";
        }
    }
    public static Report run(Context context) {
        Report r=new Report();ConnectivityManager cm=(ConnectivityManager)context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if(cm!=null){
            Network active=cm.getActiveNetwork();NetworkCapabilities cap=active==null?null:cm.getNetworkCapabilities(active);
            r.network=cap!=null&&cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
            for(Network n:cm.getAllNetworks()){NetworkCapabilities c=cm.getNetworkCapabilities(n);if(c!=null&&c.hasTransport(NetworkCapabilities.TRANSPORT_VPN))r.vpn=true;}
        }
        RelayProgress live=RelayTunnelService.progress();
        r.health=live!=null && live.health!=null?live.health:new RelayHealthProbe().check();
        r.authStages=AuthTrace.read();
        if(r.network){
            ExecutorService resolver=Executors.newSingleThreadExecutor(task->{Thread t=new Thread(task,"relay-dns-check");t.setDaemon(true);return t;});
            Future<InetAddress[]> addresses=resolver.submit(()->InetAddress.getAllByName("relay.bilibili.co"));
            try {
                InetAddress[] resolved=addresses.get(4,TimeUnit.SECONDS);r.dns=resolved.length>0;
                if(r.dns)try(Socket socket=new Socket()){socket.connect(new InetSocketAddress(resolved[0],22),4000);r.tcp=true;}
            } catch(Exception unavailable){if(unavailable instanceof InterruptedException)Thread.currentThread().interrupt();}
            finally{addresses.cancel(true);resolver.shutdownNow();}
        }
        if(RelayTunnelService.isPaused(context))r.reason="paused";
        else if(r.health.state==RelayHealthProbe.State.RUNTIME_UNAVAILABLE)r.reason="runtime_missing";
        else if(r.health.state==RelayHealthProbe.State.HEALTHY)r.reason="verified";
        else if(!r.network)r.reason="network_offline";
        else if(!r.dns)r.reason="dns_failed";
        else if(!r.tcp)r.reason="tcp_failed";
        else if(new ChannelControls(context).isAuthBlocked())r.reason=new ChannelControls(context).blockReason();
        else if(RelayTunnelService.failureReason().startsWith("credential_"))r.reason=RelayTunnelService.failureReason();
        else r.reason=r.health.reason;
        return r;
    }
}
