package com.termux.app.mobile.totp;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.os.SystemClock;
import java.util.UUID;

/** Clipboard export marked sensitive, with best-effort expiry and resume cleanup. */
public final class SensitiveClipboard {
    private static final String OWNER="vijay-ghost.clipboard.owner";
    private static final String EXPIRY="vijay-ghost.clipboard.expiry";
    private SensitiveClipboard(){ }
    public static void copy(Context context,String value){
        copy(context,value,"vijay ghost · 动态口令密钥",60_000);
    }
    public static void copy(Context context,String value,String label,long lifetimeMillis){
        long lifetime=Math.max(1,Math.min(60_000,lifetimeMillis));
        Context application=context.getApplicationContext();
        ClipboardManager manager=(ClipboardManager)application.getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData data=ClipData.newPlainText(label,value);
        PersistableBundle extras=new PersistableBundle();
        String identity=UUID.randomUUID().toString();
        extras.putBoolean("android.content.extra.IS_SENSITIVE",true);
        extras.putString(OWNER,identity);extras.putLong(EXPIRY,SystemClock.elapsedRealtime()+lifetime);
        data.getDescription().setExtras(extras);manager.setPrimaryClip(data);
        new Handler(Looper.getMainLooper()).postDelayed(()->clearExpired(application,identity),lifetime);
    }
    public static void clearExpired(Context context){clearExpired(context,null);}
    private static void clearExpired(Context context,String identity){
        try {
            ClipboardManager manager=(ClipboardManager)context.getApplicationContext().getSystemService(Context.CLIPBOARD_SERVICE);
            ClipDescription description=manager.getPrimaryClipDescription();
            if(description==null||description.getExtras()==null)return;
            PersistableBundle extras=description.getExtras();
            String owner=extras.getString(OWNER);
            if(owner==null||(identity!=null&&!identity.equals(owner))||
                extras.getLong(EXPIRY,Long.MAX_VALUE)>SystemClock.elapsedRealtime())return;
            if(Build.VERSION.SDK_INT>=28)manager.clearPrimaryClip();
            else manager.setPrimaryClip(ClipData.newPlainText("",""));
        } catch(RuntimeException unavailable){
            // Android may deny clipboard access in the background; retry on resume.
        }
    }
}
