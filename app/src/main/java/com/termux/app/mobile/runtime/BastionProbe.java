package com.termux.app.mobile.runtime;

import android.content.Context;
import com.termux.app.mobile.OnboardingState;
import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.shortcut.*;
import com.termux.shared.termux.TermuxConstants;
import java.io.*;


/** Explicit, one-shot menu jump. No saved credentials, target commands or persistent terminal. */
public final class BastionProbe {
    public enum Result {
        REACHABLE("可连接","已确认目标终端可连接，测试通道已关闭"),
        MENU("未能进入目标","已返回 Relay 菜单，请核对机器名和访问权限"),
        RELAY("Relay 未就绪","请先连接 Relay，再检测堡垒机"),
        UNKNOWN("待确认","已发送跳转，尚未确认终端。请点「连接终端」查看"),
        DENIED("访问受限","没有访问权限，请核对机器授权"),
        INTERACTIVE("需要交互","目标需要选择账号或进一步验证，请点「连接终端」"),
        UNREACHABLE("连接失败","目标拒绝连接或连接超时，请检查网络和目标服务"),
        CLOSED("通道已结束","目标提示符出现前连接已结束，请点「连接终端」查看"),
        SHELL("终端已响应","目标已返回登录信息，但无法核对机器名。请打开终端确认"),
        SILENT("目标未响应","Relay 未返回目标登录画面，请通过终端查看"),
        TIMEOUT("检测超时","等待 Relay 或目标响应超时，请检查 VPN 后重试"),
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
            case 72:return Result.UNKNOWN;
            case 73:return Result.DENIED;
            case 74:return Result.INTERACTIVE;
            case 75:return Result.UNREACHABLE;
            case 76:return Result.CLOSED;
            case 77:return Result.SHELL;
            case 78:return Result.SILENT;
            case 124:case 137:return Result.TIMEOUT;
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
                ProcessBuilder pb=new ProcessBuilder(bin+"timeout","-k","1s","18s",bin+"expect",
                    new File(root,"bin/bastion-session.exp").getPath(),
                    new File(root,"config/mobile-relay/ssh_config").getPath(),target.getHost(),"9","probe","render")
                    .directory(TermuxConstants.TERMUX_HOME_DIR).redirectErrorStream(true);
                pb.environment().putAll(RuntimeProvisioner.termuxCommandEnvironment());
                pb.environment().put("TERM","xterm-256color");
                process=pb.start();
                process.getOutputStream().close();
            }
            // Match the rendered shell line too: cursor addressing, erase and
            // repaint sequences are not equivalent to stripping ANSI color codes.
            com.termux.terminal.TerminalEmulator screen=new com.termux.terminal.TerminalEmulator(
                new com.termux.terminal.TerminalOutput(){
                    @Override public void write(byte[] b,int o,int n){}
                    @Override public void titleChanged(String previous,String next){}
                    @Override public void onCopyTextToClipboard(String text){}
                    @Override public void onPasteTextFromClipboard(){}
                    @Override public void onBell(){}
                    @Override public void onColorsChanged(){}
                },120,24,8,16,48,null);
            boolean confirmed=false;
            try(InputStream in=process.getInputStream()){
                byte[] buffer=new byte[2048];int n,total=0;
                while((n=in.read(buffer))!=-1){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedException();
                    if((total+=n)>131072)return Result.UNKNOWN;
                    screen.append(buffer,n);
                    if(BastionPrompt.visible(screen,target.getHost())){confirmed=true;break;}
                }
            }
            Result outcome=confirmed?Result.REACHABLE:fromExit(process.waitFor());
            android.util.Log.i("VG-Bastion","manual_check result="+outcome.name());
            return outcome;
        }catch(InterruptedException e){Thread.currentThread().interrupt();return Result.UNKNOWN;}
        catch(IOException|RuntimeException e){return Result.UNAVAILABLE;}
        finally{if(process!=null)process.destroy();}
    }
    private BastionProbe(){}
}
