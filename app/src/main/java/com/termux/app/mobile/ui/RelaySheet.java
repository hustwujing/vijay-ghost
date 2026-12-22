package com.termux.app.mobile.ui;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.termux.R;

/** Keeps Android's cancel, accessibility, button and list callbacks. */
public final class RelaySheet extends AlertDialog.Builder {
    private boolean destructive;
    public RelaySheet destructive() { destructive = true; return this; }

    @Override public AlertDialog create() {
        AlertDialog dialog = super.create();
        if (destructive) dialog.setOnShowListener(d -> RelayUi.danger(dialog));
        return dialog;
    }
    public RelaySheet progress() {
        Context c = getContext();
        android.widget.ProgressBar bar = new android.widget.ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal);
        bar.setTag("sheet_progress");
        bar.setIndeterminate(true);
        android.content.res.ColorStateList blue = android.content.res.ColorStateList.valueOf(RelayUi.color(c, R.color.mr_blue));
        bar.setProgressTintList(blue);
        bar.setIndeterminateTintList(blue);
        int pad = RelayUi.dp(c,20);
        bar.setPadding(pad,0,pad,0);
        setView(bar);
        return this;
    }

    private String subtitle = "";
    private int warning = -1;
    private String[] notes;

    public RelaySheet(Context context) { super(context); }

    public RelaySheet subtitle(String text) { subtitle = text; return this; }
    public RelaySheet options(int warningIndex, String... details) {
        warning = warningIndex;
        notes = details;
        return this;
    }

    @Override public RelaySheet setTitle(int id) { return setTitle(getContext().getText(id)); }

    @Override public RelaySheet setTitle(CharSequence title) {
        super.setTitle(title);
        super.setCustomTitle(ChoiceSheet.heading(getContext(), title == null ? "" : title.toString(), subtitle));
        return this;
    }

    @Override public RelaySheet setItems(CharSequence[] labels, DialogInterface.OnClickListener listener) {
        Context c = getContext();
        setAdapter(new BaseAdapter() {
            public int getCount() { return labels.length; }
            public Object getItem(int i) { return labels[i]; }
            public long getItemId(int i) { return i; }
            public View getView(int i, View recycled, ViewGroup parent) {
                String detail = notes != null && i < notes.length ? notes[i] : null;
                LinearLayout line = ChoiceSheet.item(c, labels[i].toString(), detail, i == warning);
                TextView arrow = RelayUi.text(c, "›", 22, R.color.mr_secondary, false);
                arrow.setPaddingRelative(RelayUi.dp(c,12), 0, 0, 0);
                arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                line.addView(arrow);
                return line;
            }
        }, listener);
        return this;
    }

    @Override public AlertDialog show() {
        AlertDialog dialog = create();
        RelayUi.sheet(dialog);
        return dialog;
    }
}
