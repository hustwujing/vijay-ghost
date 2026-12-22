package com.termux.app.mobile.runtime;

import android.content.Context;
import com.termux.app.mobile.OnboardingState;
import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.shortcut.*;
import com.termux.shared.termux.TermuxConstants;
import java.io.*;
import java.util.concurrent.TimeUnit;

/** Explicit, one-shot menu jump. No saved credentials, target commands or persistent terminal. */
public final class BastionProbe {
    public enum Result {
        REACHABLE("可连接","已确认目标终端可连接，测试通道已关闭"),
        MENU("未能进入目标","已返回 Relay 菜单，请核对机器名和访问权限"),
        RELAY("Relay 未就绪","请先连接 Relay，再检测堡垒机"),
        UNKNOWN("状态未知","未识别到目标提示符，请点「连接终端」查看"),
        OFFLINE("手机网络不可用","请检查手机网络和公司 VPN"),
        UNAVAILABLE("暂时无法检测","请检查运行环境和机器配置");
        public final String label,message;
        Result(String label,String message){this.label=label;this.message=message;}
    }
    public static Result fromExit(int exit){
        switch(exit){
            case 0:return Result.REACHABLE;
            case 69:return Result.RELAY;
            case 71:return Result.MENU;
            case 72:case 124:return Result.UNKNOWN;
            default:return Result.UNAVAILABLE;
        }
    }
    public static Result check(Context app,ConnectionShortcut target,String identity){
        Process process=null;
        if(target==null||target.getType()!=ConnectionShortcut.Type.BASTION)return Result.UNAVAILABLE;
        try{
            synchronized(RelayConnectionLock.INSTANCE){
                OnboardingState state=new OnboardingStateRepository(app).load();
                if(!state.isComplete()||!RuntimeReadiness.isReady()||
                    !identity.equals(BastionSessions.identity(state.getAccount(),target))||
                    !new ConnectionShortcutRepository(app).list().contains(target))return Result.UNAVAILABLE;
                if(!new RelayAuthenticator(app).isConnected())return Result.RELAY;
                new RuntimeProvisioner(app).provision();
                if(Thread.currentThread().isInterrupted())return Result.UNKNOWN;
                String bin=TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH+"/";
                File root=new File(TermuxConstants.TERMUX_HOME_DIR,".local");
                ProcessBuilder pb=new ProcessBuilder(bin+"timeout","-k","1s","12s",bin+"expect",
                    new File(root,"bin/bastion-session.exp").getPath(),
                    new File(root,"config/mobile-relay/ssh_config").getPath(),target.getHost(),"5","probe")
                    .directory(TermuxConstants.TERMUX_HOME_DIR).redirectErrorStream(true)
                    .redirectOutput(new File("/dev/null"));
                pb.environment().putAll(RuntimeProvisioner.termuxCommandEnvironment());
                process=pb.start();
                process.getOutputStream().close();
            }
            if(!process.waitFor(15,TimeUnit.SECONDS))return Result.UNKNOWN;
            return fromExit(process.exitValue());
        }catch(InterruptedException e){Thread.currentThread().interrupt();return Result.UNKNOWN;}
        catch(IOException|RuntimeException e){return Result.UNAVAILABLE;}
        finally{if(process!=null)process.destroy();}
    }
    private BastionProbe(){}
}
