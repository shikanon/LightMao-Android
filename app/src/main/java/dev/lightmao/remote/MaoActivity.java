package dev.lightmao.remote;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.*;
import android.os.Bundle;
import android.text.*;
import android.view.*;
import android.widget.*;

abstract class MaoActivity extends Activity {
    int paper, ink, muted, soft, stroke, positive, error;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        paper = getColor(R.color.paper);
        ink = getColor(R.color.ink);
        muted = getColor(R.color.muted);
        soft = getColor(R.color.soft);
        stroke = getColor(R.color.stroke);
        positive = getColor(R.color.positive);
        error = getColor(R.color.error);
    }

    int dp(float n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }

    GradientDrawable box(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    void clickable(View v, int color, int radius, Runnable tap) {
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30888888), box(color, radius), null));
        v.setOnClickListener(e -> tap.run());
        v.setFocusable(true);
    }

    LinearLayout layout(boolean vertical) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        if (!vertical) l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    void add(LinearLayout parent, View v, int gap) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(gap);
        parent.addView(v, p);
    }

    void flex(LinearLayout row, View v) {
        row.addView(v, new LinearLayout.LayoutParams(0, -2, 1));
    }

    TextView text(String value, int size, int color, boolean bold) {
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(size);
        v.setTextColor(color);
        if (bold) v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setLineSpacing(dp(2), 1);
        return v;
    }

    TextView line(String value, int size, int color, boolean bold) {
        TextView v = text(value, size, color, bold);
        v.setSingleLine();
        v.setEllipsize(TextUtils.TruncateAt.END);
        return v;
    }

    TextView centered(String value, int size, int color, boolean bold) {
        TextView v = text(value, size, color, bold);
        v.setGravity(Gravity.CENTER);
        return v;
    }

    ImageView icon(int res, int color, int size) {
        ImageView img = new ImageView(this);
        img.setImageResource(res);
        img.setColorFilter(color);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(size), dp(size));
        p.gravity = Gravity.CENTER;
        img.setLayoutParams(p);
        return img;
    }

    ImageButton tool(int res, String label, Runnable tap) {
        ImageButton b = new ImageButton(this);
        b.setImageResource(res);
        b.setContentDescription(label);
        b.setColorFilter(ink);
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        b.setPadding(dp(12), dp(12), dp(12), dp(12));
        clickable(b, paper, 24, tap);
        return b;
    }

    TextView button(String label, int res, boolean primary, Runnable tap) {
        int color = primary ? paper : ink;
        TextView v = centered(label, 15, color, true);
        if (res != 0) {
            Drawable d = getDrawable(res).mutate();
            d.setBounds(0, 0, dp(20), dp(20));
            d.setTint(color);
            v.setCompoundDrawablesRelative(d, null, null, null);
            v.setCompoundDrawablePadding(dp(8));
        }
        v.setPadding(dp(16), dp(12), dp(16), dp(12));
        v.setMinHeight(dp(50));
        clickable(v, primary ? ink : soft, 28, tap);
        return v;
    }

    EditText field(String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setTextSize(16);
        e.setTextColor(ink);
        e.setHintTextColor(muted);
        e.setBackground(null);
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        e.setMaxLines(5);
        e.setFilters(new InputFilter[] {new InputFilter.LengthFilter(16000)});
        e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        return e;
    }

    void watch(EditText field, Runnable update) {
        field.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable value) { update.run(); }
        });
    }
}
