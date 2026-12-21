package com.termux.app.mobile.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.termux.R;

/** Shared semantic status treatment; text remains meaningful without color perception. */
public final class StatusCard extends LinearLayout {
    public enum Tone { INFO, PASS, WARNING, FAIL, CHECKING, UNKNOWN }
    private final String icon,title;
    private final LinearLayout iconSlot;
    private final TextView detail,badge;
    public StatusCard(Context context,String icon,String title) {
        super(context);this.icon=icon;this.title=title;
        setOrientation(HORIZONTAL);setGravity(Gravity.CENTER_VERTICAL);
        int pad=RelayUi.cardInset(context);setPadding(pad,RelayUi.dp(context,12),pad,RelayUi.dp(context,12));
        setBackground(RelayUi.surface(context,R.color.mr_surface,18,true));
        LinearLayout.LayoutParams outer=new LinearLayout.LayoutParams(-1,-2);outer.bottomMargin=RelayUi.dp(context,10);setLayoutParams(outer);
        iconSlot=RelayUi.row(context);iconSlot.setGravity(Gravity.CENTER);addView(iconSlot,new LinearLayout.LayoutParams(RelayUi.dp(context,36),RelayUi.dp(context,36)));
        LinearLayout body=RelayUi.column(context);LinearLayout.LayoutParams bodyParams=new LinearLayout.LayoutParams(0,-2,1);bodyParams.leftMargin=RelayUi.dp(context,12);addView(body,bodyParams);
        LinearLayout line=RelayUi.row(context);
        line.addView(RelayUi.text(context,title,15,R.color.mr_text,true),new LinearLayout.LayoutParams(0,-2,1));
        body.addView(line);
        RelayUi.space(body,3);
        detail=RelayUi.text(context,"等待检查",13,R.color.mr_secondary,false);body.addView(detail);
        badge=RelayUi.text(context,"",11,R.color.mr_secondary,true);badge.setPadding(RelayUi.dp(context,8),RelayUi.dp(context,4),RelayUi.dp(context,8),RelayUi.dp(context,4));
        line.addView(badge,new LinearLayout.LayoutParams(-2,-2));
        setStatus("等待检查",Tone.UNKNOWN);
    }
    public void setStatus(String message,Tone tone) {
        Context c=getContext();int color;String label;
        switch(tone){case PASS:color=RelayUi.color(c,R.color.mr_green);label="通过";break;
            case INFO:color=RelayUi.color(c,R.color.mr_secondary);label="参考";break;
            case WARNING:color=RelayUi.color(c,R.color.mr_orange);label="关注";break;
            case FAIL:color=RelayUi.color(c,R.color.mr_danger);label="异常";break;
            case CHECKING:color=RelayUi.color(c,R.color.mr_blue);label="检测中";break;
            default:color=RelayUi.color(c,R.color.mr_secondary);label="未确认";}
        detail.setText(message);badge.setText(label);badge.setTextColor(color);
        GradientDrawable tint=new GradientDrawable();tint.setColor(Color.argb(18,Color.red(color),Color.green(color),Color.blue(color)));tint.setCornerRadius(RelayUi.dp(c,10));iconSlot.setBackground(tint);
        badge.setBackground(tint.getConstantState().newDrawable().mutate());
        iconSlot.removeAllViews();iconSlot.addView(new RelayIconView(c,icon,color),new LinearLayout.LayoutParams(RelayUi.dp(c,30),RelayUi.dp(c,30)));
        setContentDescription(title+"，"+label+"，"+message);
    }
}
