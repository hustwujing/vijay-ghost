package com.termux.app.mobile.runtime;
import android.content.Context;
import android.content.SharedPreferences;
public final class ChannelControls {
    private final SharedPreferences prefs;
    private final Context context;
    public ChannelControls(Context context) { this.context=context.getApplicationContext();prefs=context.getSharedPreferences("relay_channel_controls",Context.MODE_PRIVATE); }
    public boolean isPaused() { return prefs.getBoolean("paused",false); }
    public void setPaused(boolean value) { prefs.edit().putBoolean("paused",value).apply(); }
    private String account() { return new com.termux.app.mobile.OnboardingStateRepository(context).load().getAccount(); }
    public boolean isAuthBlocked() { return prefs.getBoolean("auth_blocked",false) && prefs.getString("blocked_account","").equals(account()); }
    public void setAuthBlocked(boolean value) { prefs.edit().putBoolean("auth_blocked",value).putString("blocked_account",account()).apply(); }
    public void blockAuth(String reason) {
        String code=allowedReason(reason);
        prefs.edit().putBoolean("auth_blocked",true).putString("blocked_account",account()).putString("block_reason",code).putInt("auth_evidence_version",2).apply();
    }
    public String blockReason() {
        if(!isAuthBlocked())return "relay_unavailable";
        String code=prefs.getString("block_reason","credential_missing");
        if("password_rejected".equals(code)&&prefs.getInt("auth_evidence_version",0)<2)return "auth_rejected";
        return allowedReason(code);
    }
    private static String allowedReason(String code){switch(code){case "password_rejected":case "otp_rejected":case "auth_rejected":case "otp_unavailable":return code;default:return "credential_missing";}}
}
