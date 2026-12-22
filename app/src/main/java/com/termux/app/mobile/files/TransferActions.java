package com.termux.app.mobile.files;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.widget.Button;
import android.widget.LinearLayout;
import com.termux.R;
import static com.termux.app.mobile.ui.RelayUi.*;

/** Keep short actions together. Give the last action its own row if necessary. */
final class TransferActions extends LinearLayout {
    private final LinearLayout pair;
    private final int gap;

    TransferActions(Context context) {
        super(context);
        gap = dp(context, 10);
        pair = new LinearLayout(context);
        pair.setBaselineAligned(false);
        setBaselineAligned(false);
        addView(pair, new LayoutParams(0, -2, 1));
    }

    Button getAction(int index) {
        return (Button) (index < 2 ? pair.getChildAt(index) : getChildAt(1));
    }

    void addAction(String label, Runnable action) {
        Context c = getContext();
        Button button = new Button(c) {
            private float preferred;
            @Override protected void onMeasure(int width, int height) {
                if (preferred == 0) preferred = getTextSize();
                if (MeasureSpec.getMode(width) != MeasureSpec.UNSPECIFIED && MeasureSpec.getSize(width)>0) {
                    int room = MeasureSpec.getSize(width) - dp(c, 8);
                    float required = getPaint().measureText(label) * preferred / getTextSize();
                    float fitted = preferred * Math.min(1f, Math.max(1,room) / required);
                    if (Math.abs(fitted-getTextSize())>.01f)
                        setTextSize(TypedValue.COMPLEX_UNIT_PX,fitted);
                }
                super.onMeasure(width,height);
            }
        };
        button.setAllCaps(false);
        button.setText(label);
        button.setTextSize(14);
        button.setTextColor(color(c, R.color.mr_blue));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x332563eb),
                surface(c, R.color.mr_blue_soft, 12, false), null));
        button.setPadding(0, 0, 0, 0);
        button.setMinWidth(dp(c, 48));
        button.setMinHeight(dp(c, 48));
        button.setOnClickListener(v -> action.run());
        if (pair.getChildCount() < 2) {
            LayoutParams params = new LayoutParams(0, -2, 1);
            if (pair.getChildCount() > 0) params.setMarginStart(gap);
            pair.addView(button, params);
        } else {
            addView(button, new LayoutParams(-2, -2));
        }
    }

    private int needed(Button b) {
        return Math.max(dp(getContext(), 48),
                (int) Math.ceil(b.getPaint().measureText(b.getText().toString())) + dp(getContext(), 20));
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        if (getChildCount() == 2) {
            Button last = getAction(2);
            int width = MeasureSpec.getSize(widthSpec);
            int pairWidth = 2 * Math.max(needed(getAction(0)), needed(getAction(1))) + gap;
            int lastWidth = needed(last);
            boolean stack = width < pairWidth + gap + lastWidth;
            setOrientation(stack ? VERTICAL : HORIZONTAL);
            LayoutParams left = (LayoutParams) pair.getLayoutParams();
            left.width = stack ? -1 : 0;
            left.weight = stack ? 0 : 1;
            LayoutParams right = (LayoutParams) last.getLayoutParams();
            right.leftMargin = stack || getLayoutDirection()==LAYOUT_DIRECTION_RTL ? 0 : gap;
            right.rightMargin = stack || getLayoutDirection()!=LAYOUT_DIRECTION_RTL ? 0 : gap;
            right.topMargin = stack ? gap : 0;
            right.width = stack ? -1 : Math.max(lastWidth, (width - 2 * gap) / 3);
        }
        super.onMeasure(widthSpec, heightSpec);
    }
}
