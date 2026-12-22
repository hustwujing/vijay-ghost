package com.termux.app.mobile.files;

import android.content.Context;
import android.content.res.ColorStateList;
import android.text.format.Formatter;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import com.termux.R;
import static com.termux.app.mobile.ui.RelayUi.*;

final class TransferProgressView extends LinearLayout {
    private final TextView phase, percent, amounts, estimate;
    private final ProgressBar progress, verification;

    TransferProgressView(Context c) {
        super(c);
        setOrientation(VERTICAL);
        setPadding(0,dp(c,6),0,dp(c,14));
        LinearLayout header = row(c);
        phase = text(c,"",14,R.color.mr_text,true);
        percent = text(c,"",15,R.color.mr_blue,true);
        header.addView(phase,new LayoutParams(0,-2,1));
        header.addView(percent);
        addView(header);
        progress = bar(c,R.color.mr_blue);
        amounts = text(c,"",13,R.color.mr_secondary,false);
        addView(amounts);
        verification = bar(c,R.color.mr_green);
        estimate = text(c,"",13,R.color.mr_secondary,false);
        estimate.setPadding(0,dp(c,5),0,0);
        addView(estimate);
    }

    private ProgressBar bar(Context c,int tint) {
        ProgressBar bar = new ProgressBar(c,null,android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setProgressTintList(ColorStateList.valueOf(color(c,tint)));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(color(c,R.color.mr_border)));
        addView(bar,-1,dp(c,18));
        return bar;
    }

    void show(String status,long bytes,long total,String detail,int verified) {
        show(status,bytes,total,detail,verified,false);
    }

    void show(String status,long bytes,long total,String detail,int verified,boolean failed) {
        phase.setText(status);
        percent.setTextColor(color(getContext(),failed ? R.color.mr_danger : R.color.mr_blue));
        progress.setVisibility(failed ? GONE : VISIBLE);
        boolean known = total >= 0;
        percent.setText(failed ? "未完成" : known ? TransferMeter.percent(bytes,total)+"%" : "");
        progress.setIndeterminate(!known);
        if (known) progress.setProgress(total == 0 ? 1000 : (int)(1000.0 * bytes / total));
        amounts.setText(known ? (failed ? "已传 " : "") + Formatter.formatShortFileSize(getContext(),bytes) + " / "
                + Formatter.formatShortFileSize(getContext(),total) : "");
        amounts.setVisibility(known ? VISIBLE : GONE);
        verification.setVisibility(!failed && verified >= 0 ? VISIBLE : GONE);
        if (verified >= 0) verification.setProgress(verified * 10);
        estimate.setText(detail);
        estimate.setVisibility(failed || detail.isEmpty() ? GONE : VISIBLE);
    }
}
