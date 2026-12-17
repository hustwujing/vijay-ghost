package com.termux.app.mobile.totp;

/** One wall-clock snapshot keeps the visible code, timer and clipboard lifetime consistent. */
public final class TotpDisplay {
    public final String code;
    public final int remainingSeconds,periodSeconds;
    public final long remainingMillis;
    private TotpDisplay(String code,int period,long remaining){this.code=code;periodSeconds=period;remainingMillis=remaining;remainingSeconds=(int)((remaining+999)/1000);}
    public static TotpDisplay at(TotpConfiguration config,long nowMillis){
        if(config==null||config.getPeriodSeconds()<=0||nowMillis<0)throw new IllegalArgumentException("Invalid TOTP display clock/configuration");
        long periodMillis=config.getPeriodSeconds()*1000L;
        return new TotpDisplay(TotpGenerator.generate(config,nowMillis/1000),config.getPeriodSeconds(),periodMillis-nowMillis%periodMillis);
    }
}
