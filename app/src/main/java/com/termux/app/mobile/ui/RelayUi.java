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
    public static int inset(Context c) {
        int width = c.getResources().getConfiguration().screenWidthDp;
        return dp(c, width < 340 ? 12 : width < 600 ? 16 : 24);
    }

    public static int cardInset(Context c) {
        return dp(c,c.getResources().getConfiguration().screenWidthDp < 340 ? 12 : 16);
    }

    public static LinearLayout card(Context c) {
        LinearLayout v = column(c);
        int pad = cardInset(c);
        v.setPadding(pad,pad,pad,pad);
        v.setBackground(surface(c,R.color.mr_surface,18,true));
        return v;
    }

    public static LinearLayout pageHeader(Activity a, String title, Runnable onBack) {
        LinearLayout header = row(a);
        header.setTag("page_header");
        View back = iconButton(a,"back","返回");
        back.setOnClickListener(v -> onBack.run());
        header.addView(back);
        TextView label = text(a,title,28,R.color.mr_text,true);
        if (Build.VERSION.SDK_INT >= 28) label.setAccessibilityHeading(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,-2,1);
        lp.setMarginStart(dp(a,12));
        header.addView(label,lp);
        return header;
    }

    public static void divider(LinearLayout parent, int start) {
        Context c = parent.getContext();
        View line = new View(c);
        line.setBackgroundColor(color(c,R.color.mr_border));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1,Math.max(1,dp(c,.5f)));
        p.setMarginStart(dp(c,start));
        parent.addView(line,p);
    }

    public static ScrollView formScroll(Context c, LinearLayout form) {
        ScrollView view = new ScrollView(c);
        // Keep form fields aligned with the sheet heading and action row.
        form.setPadding(dp(c,20),dp(c,8),dp(c,20),dp(c,8));
        view.addView(form, new ScrollView.LayoutParams(-1,-2));
        return view;
    }

    private static int actionWidth(TextView child) {
        return Math.max(dp(child.getContext(),80), (int)Math.ceil(child.getPaint().measureText(
                child.getText().toString())) + child.getPaddingLeft()+child.getPaddingRight()+dp(child.getContext(),4));
    }

    public static boolean fitsRow(Context c,TextView... buttons) {
        int width = dp(c,c.getResources().getConfiguration().screenWidthDp);
        int available = Math.min(dp(c,640),width-2*inset(c))-2*cardInset(c);
        int needed = 0;
        for(TextView b : buttons) needed = Math.max(needed,actionWidth(b));
        return available >= needed*buttons.length+dp(c,10)*(buttons.length-1);
    }

    /** Equal touch targets and gutters. Stack instead of squeezing text. */
    public static LinearLayout actionRow(Context c, TextView... buttons) {
        LinearLayout actions = new LinearLayout(c) {
            @Override protected void onMeasure(int width, int height) {
                int available = MeasureSpec.getSize(width);
                int wanted = 0;
                for (int i=0;i<getChildCount();i++) {
                    TextView child = (TextView)getChildAt(i);
                    wanted = Math.max(wanted,actionWidth(child));
                }
                boolean stack = available < getChildCount()*wanted + dp(c,10)*(getChildCount()-1);
                setOrientation(stack ? VERTICAL : HORIZONTAL);
                for (int i=0;i<getChildCount();i++) {
                    LayoutParams p = (LayoutParams)getChildAt(i).getLayoutParams();
                    p.width = stack ? -1 : 0;
                    p.weight = stack ? 0 : 1;
                    int gap = i>0 && !stack ? dp(c,10) : 0;
                    p.leftMargin = getLayoutDirection()==LAYOUT_DIRECTION_RTL ? 0 : gap;
                    p.rightMargin = getLayoutDirection()==LAYOUT_DIRECTION_RTL ? gap : 0;
                    p.topMargin = i>0 && stack ? dp(c,10) : 0;
                }
                super.onMeasure(width,height);
            }
        };
        actions.setBaselineAligned(false);
        for (TextView b : buttons) actions.addView(b,new LinearLayout.LayoutParams(0,-2,1));
        return actions;
    }
    public static ScrollView scroll(Context c,LinearLayout content){
        ScrollView s = new ScrollView(c) {
            @Override protected void onMeasure(int width,int height) {
                int horizontal = Math.max(inset(c), (MeasureSpec.getSize(width)-dp(c,640))/2);
                int top = dp(c, c.getResources().getConfiguration().screenHeightDp < 450 ? 10 : 16);
                if (content.getPaddingLeft()!=horizontal || content.getPaddingTop()!=top)
                    content.setPadding(horizontal,top,horizontal,dp(c,28));
                super.onMeasure(width,height);
            }
        };
        s.setFillViewport(true);
        s.setClipToPadding(false);
        s.setVerticalScrollBarEnabled(false);
        s.addView(content,new ScrollView.LayoutParams(-1,-2));
        return s;
    }

    public static Button button(Context c,String title,boolean primary){
        MaterialButton b=new MaterialButton(c);b.setText(title);b.setAllCaps(false);b.setTextSize(16);
        b.setCornerRadius(dp(c,12));b.setInsetTop(0);b.setInsetBottom(0);b.setMinHeight(dp(c,48));
        b.setMinWidth(0);
        b.setLetterSpacing(0);
        b.setPaddingRelative(dp(c,10),dp(c,10),dp(c,10),dp(c,10));
        b.setGravity(Gravity.CENTER);
        b.setBackgroundTintList(ColorStateList.valueOf(color(c,primary?R.color.mr_blue:R.color.mr_blue_soft)));
        boolean night=(c.getResources().getConfiguration().uiMode&48)==32;
        b.setTextColor(primary?(night?Color.rgb(16,32,68):Color.WHITE):color(c,R.color.mr_blue));
        b.setElevation(0);b.setStateListAnimator(null);
        b.setLayoutParams(new LinearLayout.LayoutParams(-1,-2));
        return b;
    }
    public static View iconButton(Context c,String icon,String description){
        RelayIconView v=new RelayIconView(c,icon,color(c,R.color.mr_blue));v.setPadding(dp(c,8),dp(c,8),dp(c,8),dp(c,8));
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x182563EB),surface(c,R.color.mr_surface,14,false),null));
        v.setContentDescription(description);v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);v.setFocusable(true);v.setClickable(true);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(c,48),dp(c,48)));return v;
    }
    public static LinearLayout heading(Context c,String title,View... actions){
        LinearLayout row=row(c);TextView t=text(c,title,32,R.color.mr_text,true);
        row.addView(t,new LinearLayout.LayoutParams(0,-2,1));
        for(View v:actions){
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(c,48),dp(c,48));
            params.setMarginStart(dp(c,8));
            row.addView(v,params);
        }
        return row;
    }
    public static EditText field(Context c,String hint,String value){
        EditText e=new EditText(c);e.setSingleLine(true);e.setTextSize(16);e.setTextColor(color(c,R.color.mr_text));e.setHintTextColor(color(c,R.color.mr_secondary));
        e.setHint(hint);e.setText(value);e.setPadding(dp(c,16),dp(c,14),dp(c,16),dp(c,14));
        android.graphics.drawable.StateListDrawable states=new android.graphics.drawable.StateListDrawable();
        GradientDrawable focus=surface(c,R.color.mr_surface,12,false);
        focus.setStroke(dp(c,2),color(c,R.color.mr_blue));
        states.addState(new int[]{android.R.attr.state_focused},focus);
        states.addState(new int[0],surface(c,R.color.mr_background,12,true));
        e.setBackground(states);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(c,8);e.setLayoutParams(lp);e.setMinHeight(dp(c,54));return e;
    }
    public static void label(LinearLayout form,String label,View input){
        if (form.getChildCount()>0) space(form,14);
        form.addView(text(form.getContext(),label,13,R.color.mr_secondary,true));
        form.addView(input);
    }
    public static void checkbox(android.widget.CompoundButton v) {
        Context c=v.getContext();
        v.setTextSize(14);
        v.setTextColor(color(c,R.color.mr_text));
        v.setMinHeight(dp(c,48));
        v.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        v.setPaddingRelative(dp(c,6),dp(c,6),0,dp(c,6));
    }

    // Preserve the platform button instances and their original click listeners.
    // Leave vendor-specific panels alone if they contain additional controls.
    private static void alignSheetActions(AlertDialog dialog) {
        java.util.List<Button> visible=new java.util.ArrayList<>();
        LinearLayout panel=null;
        for(int id:new int[]{AlertDialog.BUTTON_NEUTRAL,AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_POSITIVE}) {
            Button b=dialog.getButton(id);
            if(b==null || b.getVisibility()!=View.VISIBLE)continue;
            if(!(b.getParent() instanceof LinearLayout))return;
            if(panel!=null && panel!=b.getParent())return;
            panel=(LinearLayout)b.getParent();
            visible.add(b);
        }
        if(panel==null)return;
        for(int i=0;i<panel.getChildCount();i++) {
            View child=panel.getChildAt(i);
            if(child.getVisibility()==View.VISIBLE && !(child instanceof android.widget.Space)
                    && !visible.contains(child)) return;
        }
        Context c=dialog.getContext();
        for(Button b:visible)panel.removeView(b);
        for(int i=0;i<panel.getChildCount();i++) panel.getChildAt(i).setVisibility(View.GONE);
        panel.setPadding(dp(c,20),dp(c,8),dp(c,20),dp(c,14));
        LinearLayout actions=actionRow(c,visible.toArray(new TextView[0]));
        panel.addView(actions,new LinearLayout.LayoutParams(-1,-2));
    }

    static void danger(AlertDialog dialog){
        Button action=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if(action==null)return;
        Context c=action.getContext();
        action.setBackground(new RippleDrawable(ColorStateList.valueOf(0x24ffffff),
            surface(c,R.color.mr_danger,13,false),null));
        action.setTextColor(color(c,R.color.mr_surface));
    }
    public static void sheet(AlertDialog dialog){
        dialog.show();Window w=dialog.getWindow();if(w==null)return;
        Context c=dialog.getContext();w.setBackgroundDrawable(surface(c,R.color.mr_surface,26,false));
        w.setLayout(Math.min(c.getResources().getDisplayMetrics().widthPixels,dp(c,600)),ViewGroup.LayoutParams.WRAP_CONTENT);
        w.setGravity(Gravity.BOTTOM);
        int mode = w.getAttributes().softInputMode & ~android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST;
        w.setSoftInputMode(mode | android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if(dialog.getListView()!=null)dialog.getListView().setDividerHeight(0);
        TextView message=dialog.findViewById(android.R.id.message);
        if(message!=null){
            message.setTextColor(color(c,R.color.mr_text));message.setTextSize(15);
            message.setLineSpacing(dp(c,4),1);
        }
        for(int id:new int[]{AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_NEUTRAL}){
            Button b=dialog.getButton(id);
            if(b==null||b.getVisibility()!=View.VISIBLE)continue;
            boolean primary=id==AlertDialog.BUTTON_POSITIVE;
            int fill=primary?R.color.mr_blue:R.color.mr_blue_soft;
            b.setBackgroundTintList(null);
            b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x243260d0),
                surface(c,fill,13,false),null));
            int ink=color(c,primary?R.color.mr_surface:R.color.mr_blue);
            b.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled},{}},
                new int[]{(ink & 0x00ffffff) | 0x99000000,ink}));
            b.setPaddingRelative(dp(c,13),dp(c,8),dp(c,13),dp(c,8));
            b.setAllCaps(false);
            b.setSingleLine(false);
            b.setMaxLines(2);
            b.setTextSize(15);
            b.setLetterSpacing(0);
            b.setMinHeight(dp(c,48));
            b.setMinimumHeight(dp(c,48));
            b.setStateListAnimator(null);
        }
        alignSheetActions(dialog);
    }
}
