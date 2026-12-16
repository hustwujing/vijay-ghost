package com.termux.app.mobile.background;
import android.content.*;
import android.content.pm.*;
import java.util.*;
/** Resolve actual exported, accessible components rather than a misleading OEM resolver. */
public final class SettingsRoute {
    private SettingsRoute() { }
    public static List<Intent> available(Context context,List<Intent> candidates) {
        List<Intent> output=new ArrayList<>();PackageManager pm=context.getPackageManager();
        for(Intent candidate:candidates) {
            for(ResolveInfo resolved:pm.queryIntentActivities(candidate,PackageManager.MATCH_DEFAULT_ONLY)) {
                ActivityInfo info=resolved.activityInfo;
                if(info==null||!info.exported||!info.enabled||info.applicationInfo==null||!info.applicationInfo.enabled)continue;
                if(info.permission!=null&&!info.permission.isEmpty()&&
                    pm.checkPermission(info.permission,context.getPackageName())!=PackageManager.PERMISSION_GRANTED)continue;
                if(info.name==null||info.packageName==null||info.name.contains("ResolverActivity"))continue;
                output.add(new Intent(candidate).setComponent(new ComponentName(info.packageName,info.name)));
            }
        }
        return output;
    }
}
