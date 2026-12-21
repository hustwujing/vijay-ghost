package com.termux.app.mobile.runtime;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import com.termux.shared.termux.TermuxConstants;

/** Persist only enumerated stages and timestamps, never SSH text or credentials. */
public final class AuthTrace {
    private volatile List<String> current=Collections.emptyList();

    // The script can exit before the temporary SSH control socket has been verified.
    public List<String> progress() {
        List<String> stages=new ArrayList<>(current);
        stages.removeAll(Collections.singleton("authenticated"));
        return stages;
    }
    public List<String> finished(boolean verified) {
        List<String> stages=progress();
        if(verified)stages.add("authenticated");
        return stages;
    }
    private final File file;
    private final List<String> entries=new ArrayList<>();
    private final java.util.function.Consumer<String> observer;
    public AuthTrace(File file){this(file,null);}
    private AuthTrace(File file,java.util.function.Consumer<String> observer){this.file=file;this.observer=observer;}
    public static AuthTrace production(java.util.function.Consumer<String> observer){return new AuthTrace(path(),observer);}
    public static AuthTrace production(){return new AuthTrace(path());}
    private static File path(){return new File(TermuxConstants.TERMUX_HOME_DIR,".local/state/mobile-relay/auth-stages");}
    public synchronized void record(String code){
        if(label(code)==null)return;
        if(observer!=null)observer.accept(code);
        if(code.equals("started"))entries.clear();
        if(entries.size()==16)entries.remove(0);
        entries.add(System.currentTimeMillis()+" "+code);
        List<String> codes=new ArrayList<>();for(String entry:entries)codes.add(entry.substring(entry.indexOf(' ')+1));current=Collections.unmodifiableList(codes);
        try{
            file.getParentFile().mkdirs();File staged=new File(file.getPath()+".new");
            try(FileOutputStream out=new FileOutputStream(staged)){out.write(String.join("\n",entries).getBytes(StandardCharsets.US_ASCII));}
            staged.setReadable(false,false);staged.setWritable(false,false);staged.setReadable(true,true);staged.setWritable(true,true);
            staged.renameTo(file);
        }catch(IOException ignored){ }
    }
    public static String read(){return read(path());}
    public static String read(File file){
        if(!file.isFile()||file.length()>4096)return "尚无本次登录阶段记录";
        StringBuilder result=new StringBuilder();
        try(BufferedReader reader=new BufferedReader(new InputStreamReader(new FileInputStream(file),StandardCharsets.US_ASCII))){
            String line;int count=0;
            while((line=reader.readLine())!=null&&count++<16){String[] pair=line.split(" ",2);if(pair.length!=2||!pair[0].matches("[0-9]{1,13}"))continue;String text=label(pair[1]);if(text==null)continue;
                result.append(java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(new Date(Long.parseLong(pair[0])))).append(" · ").append(text).append('\n');}
        }catch(Exception ignored){return "登录阶段记录暂不可用";}
        return result.length()==0?"尚无登录阶段记录":result.toString().trim();
    }
    private static String label(String code){switch(code){
        case "started":return "发起独立 SSH 认证";case "password_prompt":return "收到密码提示";
        case "password_submitted":return "已提交密码";case "otp_prompt":return "收到动态口令提示";
        case "otp_submitted":return "已生成并提交当前口令";case "authenticated":return "SSH 认证完成";
        case "password_rejected":return "服务器明确报告密码无效";case "otp_rejected":return "服务器明确报告口令无效";
        case "auth_rejected":return "认证未通过，服务器未指明具体原因";case "transport_failed":return "SSH 连接未完成";
        case "timeout":return "认证等待超时";case "credential_missing":return "没有已保存的密码";
        case "otp_unavailable":return "无法生成当前动态口令";default:return null;}}
}
