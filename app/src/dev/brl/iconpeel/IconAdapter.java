package dev.brl.iconpeel;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

final class IconAdapter extends BaseAdapter {
    static final int FILTER_ALL = 0;
    static final int FILTER_MONO = 1;
    static final int FILTER_FG = 2;
    static final int FILTER_CUT = 3;
    static final int FILTER_NONE = 4;

    private static final int TEXT = 0xFFF2F2F3;
    private static final int MUTED = 0xFF8E9099;

    private final Context ctx;
    private final List<IconEntry> all;
    private final List<IconEntry> visible = new ArrayList<>();
    private int filter = FILTER_ALL;
    private int shape = MaskUtils.SHAPE_CIRCLE;

    IconAdapter(Context ctx, List<IconEntry> all) {
        this.ctx = ctx;
        this.all = all;
        rebuild();
    }

    void setShape(int s) {
        shape = s;
    }

    void setFilter(int f) {
        filter = f;
        rebuild();
    }

    void rebuild() {
        visible.clear();
        for (IconEntry e : all) {
            if (matches(e)) visible.add(e);
        }
        notifyDataSetChanged();
    }

    /** Re-binds the current rows without rebuilding the filter (keeps scroll position). */
    void refresh() {
        notifyDataSetChanged();
    }

    private boolean matches(IconEntry e) {
        if (filter == FILTER_ALL) return true;
        if (!e.done || e.method == null) return false;
        switch (filter) {
            case FILTER_MONO:
                return e.method == IconExtractor.Method.MONOCHROME;
            case FILTER_FG:
                return e.method == IconExtractor.Method.FOREGROUND
                        || e.method == IconExtractor.Method.SILHOUETTE;
            case FILTER_CUT:
                return e.method == IconExtractor.Method.CUT
                        || e.method == IconExtractor.Method.CUT_LOW;
            default:
                return e.method == IconExtractor.Method.FALLBACK;
        }
    }

    @Override
    public int getCount() {
        return visible.size();
    }

    @Override
    public Object getItem(int pos) {
        return visible.get(pos);
    }

    @Override
    public long getItemId(int pos) {
        return pos;
    }

    @Override
    public View getView(int pos, View convertView, ViewGroup parent) {
        Row row;
        if (convertView instanceof LinearLayout && convertView.getTag() instanceof Row) {
            row = (Row) convertView.getTag();
        } else {
            row = new Row(ctx);
            row.root.setTag(row);
        }
        row.bind(visible.get(pos));
        return row.root;
    }

    private static float dp(Context c, float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics());
    }

    private final class Row {
        final LinearLayout root;
        final ImageView orig;
        final TextView name;
        final TextView method;
        final ThemedIconView result;

        Row(Context c) {
            root = new LinearLayout(c);
            root.setOrientation(LinearLayout.HORIZONTAL);
            root.setGravity(Gravity.CENTER_VERTICAL);
            int ph = (int) dp(c, 18), pv = (int) dp(c, 9);
            root.setPadding(ph, pv, ph, pv);

            int sz = (int) dp(c, 44);
            ImageView origView = new ImageView(c);
            origView.setLayoutParams(new LinearLayout.LayoutParams(sz, sz));
            origView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            orig = origView;
            root.addView(orig);

            LinearLayout col = new LinearLayout(c);
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            clp.setMarginStart((int) dp(c, 14));
            clp.setMarginEnd((int) dp(c, 10));
            col.setLayoutParams(clp);

            name = new TextView(c);
            name.setTextColor(TEXT);
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(name);

            method = new TextView(c);
            method.setTextColor(MUTED);
            method.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            method.setSingleLine(true);
            method.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mlp.topMargin = (int) dp(c, 2);
            method.setLayoutParams(mlp);
            col.addView(method);
            root.addView(col);

            result = new ThemedIconView(c);
            result.setLayoutParams(new LinearLayout.LayoutParams(sz, sz));
            root.addView(result);
        }

        void bind(IconEntry e) {
            name.setText(e.label);
            orig.setImageBitmap(e.original);
            result.setShape(shape);
            int[] spec = IconStyle.spec(ctx, e.packageName, e.accent);
            result.setStyle(spec[0], spec[1], spec[2], spec[3]);
            result.setMask(e.mask);
            if (!e.done || e.method == null) {
                method.setText("Extracting…");
                method.setTextColor(0xFF6A6C75);
                return;
            }
            String txt = e.method.title;
            if (e.method == IconExtractor.Method.CUT || e.method == IconExtractor.Method.CUT_LOW) {
                txt = txt + " · " + Math.round(e.confidence * 100) + "%";
            }
            method.setText(txt);
            method.setTextColor(e.method.color);
        }
    }
}
