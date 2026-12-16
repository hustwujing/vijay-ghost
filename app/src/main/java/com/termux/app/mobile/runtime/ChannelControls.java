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
        String code="password_rejected".equals(reason)||"otp_rejected".equals(reason)?reason:"credential_missing";
        prefs.edit().putBoolean("auth_blocked",true).putString("blocked_account",account()).putString("block_reason",code).apply();
    }
    public String blockReason() {
        if(!isAuthBlocked())return "relay_unavailable";
        String code=prefs.getString("block_reason","credential_missing");
        return "password_rejected".equals(code)||"otp_rejected".equals(code)?code:"credential_missing";
    }
}
