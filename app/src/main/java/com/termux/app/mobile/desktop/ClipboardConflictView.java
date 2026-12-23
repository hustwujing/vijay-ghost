package com.termux.app.mobile.desktop;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.termux.R;
import java.util.function.BiConsumer;

/** In-window so the clipboard session keeps focus. Never receives clipboard text. */
final class ClipboardConflictView extends FrameLayout {
    private final ScrollView panel;
    private final Button phone, mac;

    ClipboardConflictView(Context context, boolean canUsePhone, BiConsumer<ClipboardConflictView, Integer> choose) {
        super(context);
        setBackgroundColor(0x80030912);
        setClickable(true);
        panel = new ScrollView(context);
        panel.setBackground(surface(0xff111c2c, 20, 0xff364558));
        panel.setClipToOutline(true);
        panel.setElevation(dp(8));
        addView(panel, new LayoutParams(-1, -2, Gravity.CENTER));

        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(16), dp(16), dp(4));
        panel.addView(body, new LayoutParams(-1, -2));
        TextView title = new TextView(context);
        title.setText("同步哪一端的剪贴板？");
        title.setTextColor(0xffedf5ff);
        title.setTextSize(18);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        title.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(title, -1, -2);
        TextView hint = new TextView(context);
        hint.setText(canUsePhone ? "所选内容将替换另一端的剪贴板" :
            "手机内容不支持同步。选 Mac 将覆盖手机剪贴板。");
        hint.setTextColor(0xffaac0d9);
        hint.setTextSize(13);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, dp(5), 0, dp(14));
        body.addView(hint, -1, -2);

        LinearLayout sources = new LinearLayout(context);
        sources.setBaselineAligned(false);
        phone = action("use_phone", "用手机内容", 2, choose);
        if (!canUsePhone) {
            phone.setEnabled(false);
            phone.setAlpha(0.45f);
        }
        mac = action("use_mac", "用 Mac 内容", 1, choose);
        LinearLayout.LayoutParams first = new LinearLayout.LayoutParams(0, -1, 1);
        first.setMarginEnd(dp(10));
        sources.addView(phone, first);
        sources.addView(mac, new LinearLayout.LayoutParams(0, -1, 1));
        body.addView(sources, -1, -2);
        body.addView(action("keep_both", "跳过，分别保留", 0, choose), -1, -2);
    }

    private Button action(String tag, String text, int choice, BiConsumer<ClipboardConflictView, Integer> choose) {
        Button b = new Button(getContext());
        b.setTag(tag);
        b.setAllCaps(false);
        b.setText(text);
        b.setTextSize(choice == 0 ? 14 : 15);
        b.setTextColor(choice == 0 ? 0xffaac0d9 : 0xffedf5ff);
        b.setStateListAnimator(null);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x3380e5c3),
            choice == 0 ? null : surface(0xff1e2c40, 14, 0xff364558),
            surface(0xffffffff, 14, 0xffffffff)));
        b.setPadding(dp(4),dp(10),dp(4),dp(10));
        b.setMinHeight(dp(48));
        b.setGravity(Gravity.CENTER);
        b.setCompoundDrawablePadding(dp(6));
        b.setOnClickListener(v -> choose.accept(this, choice));
        return b;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable surface(int fill, int radius, int stroke) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radius));
        shape.setStroke(dp(1), stroke);
        return shape;
    }

    @Override protected void onMeasure(int width, int height) {
        int available = MeasureSpec.getSize(width);
        boolean compact = MeasureSpec.getSize(height) < dp(268);
        LayoutParams card = (LayoutParams) panel.getLayoutParams();
        card.width = Math.min(dp(376), Math.max(0, available - dp(24)));
        card.topMargin = card.bottomMargin = dp(8);
        // The title already asks for the source. Avoid a dangling final character
        // on narrow phones or when accessibility font scaling is enabled.
        int labelWidth = (card.width - dp(42)) / 2 - dp(8);
        boolean concise = Math.max(phone.getPaint().measureText("用手机内容"),
            mac.getPaint().measureText("用 Mac 内容")) > labelWidth;
        if (concise != "手机".contentEquals(phone.getText())) {
            phone.setText(concise ? "手机" : "用手机内容");
            mac.setText(concise ? "Mac" : "用 Mac 内容");
        }
        boolean showIcons = !compact;
        if (showIcons != (phone.getCompoundDrawables()[1] != null)) {
            phone.setCompoundDrawablesWithIntrinsicBounds(0, compact ? 0 : R.drawable.ic_clipboard_phone, 0, 0);
            mac.setCompoundDrawablesWithIntrinsicBounds(0, compact ? 0 : R.drawable.ic_clipboard_mac, 0, 0);
        }
        super.onMeasure(width, height);
    }
}
