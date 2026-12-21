package com.termux.app.mobile.runtime;

import java.util.Arrays;

/** Immutable, credential-free snapshot. Monotonic times for durations, wall time for last success. */
public final class RelayProgress {
    public enum Step {
        NETWORK("检查网络"), RELAY("连接 Relay"), PASSWORD("验证账号密码"),
        OTP("验证动态口令"), FORWARD("建立手机回连"), VERIFY("验证回连路径");
        public final String title;
        Step(String title){this.title=title;}
    }
    public final int attempt;
    public final Step step;
    public final long started, lastSuccess;
    public final RelayMaintenance.State state;
    public final RelayHealthProbe.Snapshot health;
    public final String reason;
    private final long[] times;
    private final long ended;

    private RelayProgress(int attempt, Step step, long[] times, long ended, long lastSuccess,
                          RelayMaintenance.State state, RelayHealthProbe.Snapshot health, String reason) {
        this.attempt=attempt;
        this.step=step;
        this.times=times;
        this.started=times[0];
        this.ended=ended;
        this.lastSuccess=lastSuccess;
        this.state=state;
        this.health=health;
        this.reason=reason;
    }
    static RelayProgress begin(int attempt,long now,long lastSuccess) {
        long[] times=new long[Step.values().length];
        Arrays.fill(times,-1);
        times[0]=now;
        return new RelayProgress(attempt,Step.NETWORK,times,0,lastSuccess,RelayMaintenance.State.CONNECTING,null,"");
    }
    public boolean running(){return state==RelayMaintenance.State.CONNECTING;}
    RelayProgress advance(Step next,long now) {
        if(!running() || next.ordinal()<=step.ordinal())return this;
        long[] copy=times.clone();
        copy[next.ordinal()]=now;
        return new RelayProgress(attempt,next,copy,0,lastSuccess,state,null,"");
    }
    RelayProgress resumeVerification(long now){
        long[] copy=times.clone();
        copy[Step.VERIFY.ordinal()]=now;
        return new RelayProgress(attempt,Step.VERIFY,copy,0,lastSuccess,RelayMaintenance.State.CONNECTING,null,"");
    }
    RelayProgress finish(RelayMaintenance.State result,RelayHealthProbe.Snapshot probe,String reason,long now) {
        if(result==RelayMaintenance.State.CONNECTED) {
            if(probe==null || probe.state!=RelayHealthProbe.State.HEALTHY || probe.port<=0)
                throw new IllegalArgumentException("Unverified relay");
            return new RelayProgress(attempt,Step.VERIFY,times,running()?now:ended,probe.checkedAt,result,probe,"verified");
        }
        return new RelayProgress(attempt,step,times,now,lastSuccess,result,probe,reason);
    }
    public long duration(Step stage,long now) {
        int i=stage.ordinal();
        if(times[i]<0)return -1;
        for(int j=i+1;j<times.length;j++)if(times[j]>=0)return times[j]-times[i];
        return (running()?now:ended)-times[i];
    }
    public String description(long now) {
        long seconds=Math.max(0,now-started)/1000;
        return step.title+" · "+seconds+" 秒"+(seconds>=12?" · 耗时较长":"");
    }
}
