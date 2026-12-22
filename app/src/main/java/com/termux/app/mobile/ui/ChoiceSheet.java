package com.termux.app.mobile.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.RippleDrawable;
import android.view.*;
import android.widget.*;
import com.termux.R;
import static com.termux.app.mobile.ui.RelayUi.*;

/** Shared sheet header and two-line rows. Keep actions outside the scrollable list. */
public final class ChoiceSheet {
    private ChoiceSheet(){}
    public static LinearLayout heading(Context c,String title,String subtitle){
        LinearLayout header=column(c);
        int inset=dp(c,20);
        header.setPadding(inset,dp(c,10),inset,dp(c,12));
        View grip=new View(c);
        grip.setBackground(surface(c,R.color.mr_border,4,false));
        LinearLayout.LayoutParams handle=new LinearLayout.LayoutParams(dp(c,36),dp(c,4));
        handle.gravity=Gravity.CENTER_HORIZONTAL;
        header.addView(grip,handle);space(header,16);
        TextView label=text(c,title,20,R.color.mr_text,true);
        label.setMaxLines(3);label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        header.addView(label);
        if(subtitle!=null&&!subtitle.isEmpty()){
            space(header,5);
            TextView detail=text(c,subtitle,13,R.color.mr_secondary,false);
            detail.setSingleLine(true);
            detail.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            header.addView(detail);
        }
        return header;
    }

    public static LinearLayout item(Context c,String title,String note,boolean warning){
        LinearLayout line=row(c);
        line.setMinimumHeight(dp(c,56));
        line.setPaddingRelative(dp(c,20),dp(c,10),dp(c,20),dp(c,10));
        line.setBackground(new RippleDrawable(ColorStateList.valueOf(color(c,R.color.mr_blue_soft)),null,
            surface(c,R.color.mr_surface,12,false)));
        LinearLayout info=column(c);
        TextView name=text(c,title,16,warning?R.color.mr_danger:R.color.mr_text,true);
        info.addView(name);
        if(note!=null&&!note.isEmpty()){
            space(info,4);info.addView(text(c,note,13,R.color.mr_secondary,false));
        }
        line.addView(info,new LinearLayout.LayoutParams(0,-2,1));
        return line;
    }
}
