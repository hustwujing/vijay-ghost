package com.termux.app.mobile.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.content.ContextCompat;
import com.google.android.material.button.MaterialButton;
import com.termux.R;

public final class RelayUi {
    private RelayUi() {}
    public static int dp(Context c,float value){return Math.round(value*c.getResources().getDisplayMetrics().density);}
    public static int color(Context c,int id){return ContextCompat.getColor(c,id);}
    public static GradientDrawable surface(Context c,int fill,int radius,boolean border){
        GradientDrawable d=new GradientDrawable(); d.setColor(color(c,fill)); d.setCornerRadius(dp(c,radius));
        if(border)d.setStroke(dp(c,1),color(c,R.color.mr_border)); return d;
    }
    public static void prepare(Activity activity){
        Window w=activity.getWindow(); w.setStatusBarColor(color(activity,R.color.mr_background));
        w.setNavigationBarColor(color(activity,R.color.mr_background));
        boolean night=(activity.getResources().getConfiguration().uiMode&48)==32;
        int flags=night?0:View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if(Build.VERSION.SDK_INT>=26&&!night)flags|=View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        w.getDecorView().setSystemUiVisibility(flags);
    }
    public static LinearLayout column(Context c){LinearLayout v=new LinearLayout(c);v.setOrientation(LinearLayout.VERTICAL);return v;}
    public static LinearLayout row(Context c){LinearLayout v=new LinearLayout(c);v.setGravity(Gravity.CENTER_VERTICAL);return v;}
    public static void space(LinearLayout parent,int height){View v=new View(parent.getContext());parent.addView(v,new LinearLayout.LayoutParams(1,dp(parent.getContext(),height)));}
    public static TextView text(Context c,String value,int size,int color,boolean bold){
        TextView v=new TextView(c);v.setText(value);v.setTextSize(size);v.setTextColor(color(c,color));
        v.setFontFeatureSettings("kern");v.setIncludeFontPadding(false);
        if(bold)v.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        v.setLineSpacing(dp(c,3),1);return v;
    }
    public static LinearLayout card(Context c){LinearLayout v=column(c);v.setPadding(dp(c,20),dp(c,20),dp(c,20),dp(c,20));v.setBackground(surface(c,R.color.mr_surface,22,true));return v;}
    public static ScrollView scroll(Context c,LinearLayout content){
        ScrollView s=new ScrollView(c);s.setFillViewport(true);s.setClipToPadding(false);s.setVerticalScrollBarEnabled(false);
        content.setPadding(dp(c,24),dp(c,20),dp(c,24),dp(c,28));s.addView(content,new ScrollView.LayoutParams(-1,-2));return s;
    }
    public static Button button(Context c,String title,boolean primary){
        MaterialButton b=new MaterialButton(c);b.setText(title);b.setAllCaps(false);b.setTextSize(16);
        b.setCornerRadius(dp(c,15));b.setInsetTop(0);b.setInsetBottom(0);b.setMinHeight(dp(c,52));
        b.setBackgroundTintList(ColorStateList.valueOf(color(c,primary?R.color.mr_blue:R.color.mr_blue_soft)));
        boolean night=(c.getResources().getConfiguration().uiMode&48)==32;
        b.setTextColor(primary?(night?Color.rgb(16,32,68):Color.WHITE):color(c,R.color.mr_blue));
        b.setElevation(0);b.setStateListAnimator(null);
        b.setLayoutParams(new LinearLayout.LayoutParams(-1,dp(c,52)));
        return b;
    }
    public static View iconButton(Context c,String icon,String description){
        RelayIconView v=new RelayIconView(c,icon,color(c,R.color.mr_blue));v.setPadding(dp(c,8),dp(c,8),dp(c,8),dp(c,8));
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x182563EB),surface(c,R.color.mr_surface,16,false),null));
        v.setContentDescription(description);v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);v.setFocusable(true);v.setClickable(true);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(c,48),dp(c,48)));return v;
    }
    public static LinearLayout heading(Context c,String title,View... actions){
        LinearLayout row=row(c);TextView t=text(c,title,32,R.color.mr_text,true);
        row.addView(t,new LinearLayout.LayoutParams(0,-2,1));for(View v:actions)row.addView(v);return row;
    }
    public static EditText field(Context c,String hint,String value){
        EditText e=new EditText(c);e.setSingleLine(true);e.setTextSize(16);e.setTextColor(color(c,R.color.mr_text));e.setHintTextColor(color(c,R.color.mr_secondary));
        e.setHint(hint);e.setText(value);e.setPadding(dp(c,16),dp(c,14),dp(c,16),dp(c,14));
        e.setBackground(surface(c,R.color.mr_background,14,true));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(c,8);e.setLayoutParams(lp);e.setMinHeight(dp(c,54));return e;
    }
    public static void label(LinearLayout form,String label,View input){
        space(form,16);form.addView(text(form.getContext(),label,13,R.color.mr_secondary,true));form.addView(input);
    }
    public static void sheet(AlertDialog dialog){
        dialog.show();Window w=dialog.getWindow();if(w==null)return;
        Context c=dialog.getContext();w.setBackgroundDrawable(surface(c,R.color.mr_surface,26,false));
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
        w.setGravity(Gravity.BOTTOM);w.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        for(int id:new int[]{AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEGATIVE}){
            Button b=dialog.getButton(id);if(b!=null){b.setTextColor(color(c,R.color.mr_blue));b.setAllCaps(false);b.setMinHeight(dp(c,48));}
        }
    }
}
