package dev.brl.iconpeel;

import android.app.Activity;
import android.app.Dialog;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity implements IconRepository.Listener {
    private static final int BG = 0xFF0A0A0C;
    private static final int SURFACE = 0xFF15161A;
    private static final int STROKE = 0xFF26272D;
    private static final int TEXT = 0xFFF2F2F3;
    private static final int MUTED = 0xFF8E9099;
    private static final int ACCENT = 0xFFE53935;

    private static final String PREFS = "iconpeel";
    private static final String KEY_MARGIN_ON = "margin_on";
    private static final String KEY_MARGIN_PCT = "margin_pct";
    private static final String KEY_SHAPE = "shape";

    private IconRepository repo;
    private IconAdapter adapter;
    private SharedPreferences prefs;
    private boolean marginOn;
    private int marginPct;
    private int shape;
    private int effect;
    private int colorMode;
    private int customColor;

    private TextView stats;
    private TextView marginValue;
    private TextView exportBtn;
    private TextView applyBtn;
    private ProgressBar progress;
    private SeekBar marginBar;
    private Switch marginSwitch;
    private final TextView[] chips = new TextView[5];
    private final TextView[] shapeChips = new TextView[2];
    private final TextView[] effectChips = new TextView[3];
    private final TextView[] colorChips = new TextView[3];
    private LinearLayout customPanel;
    private SeekBar hueBar;
    private SeekBar lightBar;
    private View colorDot;
    private final float[] customHsv = new float[3];
    private int filter = IconAdapter.FILTER_ALL;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean flushScheduled;
    private volatile boolean publishPending;
    private volatile boolean stylePublishPending;

    private final Runnable flushRunnable = new Runnable() {
        @Override
        public void run() {
            flushScheduled = false;
            adapter.rebuild();
            refreshHeader();
        }
    };

    private final Runnable marginApplyRunnable = new Runnable() {
        @Override
        public void run() {
            refreshMasks();
        }
    };

    private final Runnable publishRunnable = new Runnable() {
        @Override
        public void run() {
            publishPending = false;
            publishNow();
        }
    };

    private final Runnable stylePublishRunnable = new Runnable() {
        @Override
        public void run() {
            stylePublishPending = false;
            publishStyleNow();
        }
    };

    private void publishStyleNow() {
        final android.content.Context app = getApplicationContext();
        repo.io.execute(() -> {
            try {
                MaskStore.styleChanged(app);
            } catch (Throwable t) {
                android.util.Log.w("IconPeel", "publish style", t);
            }
        });
    }

    private void scheduleStylePublish() {
        stylePublishPending = true;
        ui.removeCallbacks(stylePublishRunnable);
        ui.postDelayed(stylePublishRunnable, 260);
    }

    private void onStyleChanged() {
        adapter.refresh();
        scheduleStylePublish();
    }

    /** Re-publishes masks for the injected icon module using the current settings. */
    private void publishNow() {
        final android.content.Context app = getApplicationContext();
        final List<IconEntry> snapshot = new ArrayList<>(repo.entries);
        repo.io.execute(() -> {
            try {
                MaskStore.publishEntries(app, snapshot);
            } catch (Throwable t) {
                android.util.Log.w("IconPeel", "publish masks", t);
            }
        });
    }

    private void schedulePublish(long delayMs) {
        publishPending = true;
        ui.removeCallbacks(publishRunnable);
        ui.postDelayed(publishRunnable, delayMs);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        marginOn = prefs.getBoolean(KEY_MARGIN_ON, false);
        marginPct = prefs.getInt(KEY_MARGIN_PCT, MaskUtils.DEFAULT_MARGIN_PCT);
        if (marginPct < 0) marginPct = 0;
        if (marginPct > 30) marginPct = 30;
        shape = prefs.getInt(KEY_SHAPE, MaskUtils.SHAPE_CIRCLE);
        if (shape != MaskUtils.SHAPE_SQUARE) shape = MaskUtils.SHAPE_CIRCLE;
        effect = IconStyle.globalEffect(this);
        colorMode = IconStyle.colorMode(this);
        customColor = IconStyle.customColor(this);

        Window window = getWindow();
        window.setDecorFitsSystemWindows(false);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        window.setNavigationBarContrastEnforced(false);

        repo = IconRepository.get();
        buildUi();
        repo.setListener(this);
        repo.startOnce(getApplicationContext());
        adapter.rebuild();
        refreshHeader();
        refreshMasks();
    }

    @Override
    protected void onDestroy() {
        repo.setListener(null);
        ui.removeCallbacks(publishRunnable);
        if (publishPending) {
            publishPending = false;
            publishNow();
        }
        ui.removeCallbacks(stylePublishRunnable);
        if (stylePublishPending) {
            stylePublishPending = false;
            publishStyleNow();
        }
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public void onEntryDone(IconEntry e) {
        e.mask = MaskUtils.composeMask(e.subject, shape, marginPct, marginOn);
        if (!flushScheduled) {
            flushScheduled = true;
            ui.postDelayed(flushRunnable, 120);
        }
    }

    @Override
    public void onFinished() {
        if (flushScheduled) {
            ui.removeCallbacks(flushRunnable);
            flushScheduled = false;
        }
        adapter.rebuild();
        refreshHeader();
        schedulePublish(0);
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    private GradientDrawable rounded(int radiusPx, int fill, int strokeColor, int strokePx) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setCornerRadius(radiusPx);
        g.setColor(fill);
        if (strokePx > 0) g.setStroke(strokePx, strokeColor);
        return g;
    }

    // ------------------------------------------------------------------ UI

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        int hp = dp(18);
        header.setPadding(hp, dp(10), hp, dp(6));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("Icon Peel");
        title.setTextColor(TEXT);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleRow.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        applyBtn = new TextView(this);
        applyBtn.setText("Force apply");
        applyBtn.setTextColor(TEXT);
        applyBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        applyBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        applyBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        applyBtn.setBackground(rounded(dp(10), SURFACE, STROKE, dp(1)));
        applyBtn.setOnClickListener(v -> forceApply());
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.setMarginEnd(dp(8));
        applyBtn.setLayoutParams(alp);
        titleRow.addView(applyBtn);

        exportBtn = new TextView(this);
        exportBtn.setText("Export");
        exportBtn.setTextColor(ACCENT);
        exportBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        exportBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        exportBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        exportBtn.setBackground(rounded(dp(10), SURFACE, STROKE, dp(1)));
        exportBtn.setEnabled(false);
        exportBtn.setAlpha(0.4f);
        exportBtn.setOnClickListener(v -> exportAll());
        titleRow.addView(exportBtn);
        header.addView(titleRow);

        stats = new TextView(this);
        stats.setTextColor(MUTED);
        stats.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(3);
        stats.setLayoutParams(slp);
        header.addView(stats);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progress.setProgressTintList(ColorStateList.valueOf(ACCENT));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(STROKE));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3));
        plp.topMargin = dp(8);
        progress.setLayoutParams(plp);
        header.addView(progress);

        // margin control
        LinearLayout marginRow = new LinearLayout(this);
        marginRow.setOrientation(LinearLayout.HORIZONTAL);
        marginRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = dp(6);
        marginRow.setLayoutParams(mlp);

        TextView marginLabel = new TextView(this);
        marginLabel.setText("Margin control");
        marginLabel.setTextColor(TEXT);
        marginLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        marginRow.addView(marginLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        marginValue = new TextView(this);
        marginValue.setTextColor(ACCENT);
        marginValue.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        marginValue.setTypeface(Typeface.MONOSPACE);
        marginRow.addView(marginValue);

        marginSwitch = new Switch(this);
        marginSwitch.setShowText(false);
        marginSwitch.setChecked(marginOn);
        marginSwitch.setOnCheckedChangeListener((b, on) -> {
            marginOn = on;
            prefs.edit().putBoolean(KEY_MARGIN_ON, marginOn).apply();
            updateMarginUi();
            applyMarginChange();
        });
        LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swlp.setMarginStart(dp(6));
        marginSwitch.setLayoutParams(swlp);
        marginRow.addView(marginSwitch);
        header.addView(marginRow);

        marginBar = new SeekBar(this);
        marginBar.setMax(30);
        marginBar.setProgress(marginPct);
        marginBar.setProgressTintList(ColorStateList.valueOf(ACCENT));
        marginBar.setThumbTintList(ColorStateList.valueOf(ACCENT));
        marginBar.setProgressBackgroundTintList(ColorStateList.valueOf(STROKE));
        marginBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int value, boolean fromUser) {
                if (!fromUser) return;
                marginPct = value;
                prefs.edit().putInt(KEY_MARGIN_PCT, marginPct).apply();
                updateMarginUi();
                applyMarginChange();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        header.addView(marginBar);

        // icon shape (cut-out)
        LinearLayout shapeRow = new LinearLayout(this);
        shapeRow.setOrientation(LinearLayout.HORIZONTAL);
        shapeRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srp.topMargin = dp(6);
        shapeRow.setLayoutParams(srp);

        TextView shapeLabel = new TextView(this);
        shapeLabel.setText("Icon shape");
        shapeLabel.setTextColor(TEXT);
        shapeLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        shapeRow.addView(shapeLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String[] shapeNames = {"Circle", "Square"};
        for (int i = 0; i < shapeNames.length; i++) {
            final int s = i;
            TextView chip = new TextView(this);
            chip.setText(shapeNames[i]);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(12), dp(5), dp(12), dp(5));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginStart(dp(6));
            chip.setLayoutParams(lp);
            chip.setOnClickListener(v -> {
                if (shape == s) return;
                shape = s;
                prefs.edit().putInt(KEY_SHAPE, shape).apply();
                refreshShapeUi();
                refreshMasks();
                schedulePublish(60);
            });
            shapeChips[i] = chip;
            shapeRow.addView(chip);
        }
        header.addView(shapeRow);

        // icon effect (background style)
        LinearLayout effectRow = new LinearLayout(this);
        effectRow.setOrientation(LinearLayout.HORIZONTAL);
        effectRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams erlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        erlp.topMargin = dp(6);
        effectRow.setLayoutParams(erlp);

        TextView effectLabel = new TextView(this);
        effectLabel.setText("Effect");
        effectLabel.setTextColor(TEXT);
        effectLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        effectRow.addView(effectLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String[] effectNames = {"Solid", "Translucent", "Clear"};
        for (int i = 0; i < effectNames.length; i++) {
            final int fx = i;
            TextView chip = new TextView(this);
            chip.setText(effectNames[i]);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(11), dp(5), dp(11), dp(5));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginStart(dp(6));
            chip.setLayoutParams(lp);
            chip.setOnClickListener(v -> {
                if (effect == fx) return;
                effect = fx;
                prefs.edit().putInt(IconStyle.KEY_EFFECT, effect).apply();
                refreshEffectUi();
                onStyleChanged();
            });
            effectChips[i] = chip;
            effectRow.addView(chip);
        }
        header.addView(effectRow);

        // icon color source
        LinearLayout colorRow = new LinearLayout(this);
        colorRow.setOrientation(LinearLayout.HORIZONTAL);
        colorRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams crlp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        crlp2.topMargin = dp(6);
        colorRow.setLayoutParams(crlp2);

        TextView colorLabel = new TextView(this);
        colorLabel.setText("Color");
        colorLabel.setTextColor(TEXT);
        colorLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        colorRow.addView(colorLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String[] colorNames = {"Auto", "Material", "Custom"};
        for (int i = 0; i < colorNames.length; i++) {
            final int cm = i;
            TextView chip = new TextView(this);
            chip.setText(colorNames[i]);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(11), dp(5), dp(11), dp(5));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginStart(dp(6));
            chip.setLayoutParams(lp);
            chip.setOnClickListener(v -> {
                if (colorMode == cm) return;
                colorMode = cm;
                prefs.edit().putInt(IconStyle.KEY_COLOR_MODE, colorMode).apply();
                refreshColorUi();
                syncCustomSliders();
                onStyleChanged();
            });
            colorChips[i] = chip;
            colorRow.addView(chip);
        }
        header.addView(colorRow);

        // custom color picker (hue + lightness)
        customPanel = new LinearLayout(this);
        customPanel.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams cpLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cpLp.topMargin = dp(2);
        customPanel.setLayoutParams(cpLp);

        LinearLayout hueRow = new LinearLayout(this);
        hueRow.setOrientation(LinearLayout.HORIZONTAL);
        hueRow.setGravity(Gravity.CENTER_VERTICAL);
        colorDot = new View(this);
        int dotSize = dp(18);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dotSize, dotSize);
        dlp.setMarginEnd(dp(8));
        colorDot.setLayoutParams(dlp);
        hueRow.addView(colorDot);

        hueBar = new SeekBar(this);
        hueBar.setMax(360);
        hueBar.setProgressTintList(ColorStateList.valueOf(ACCENT));
        hueBar.setThumbTintList(ColorStateList.valueOf(ACCENT));
        hueBar.setProgressBackgroundTintList(ColorStateList.valueOf(STROKE));
        hueRow.addView(hueBar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        customPanel.addView(hueRow);

        lightBar = new SeekBar(this);
        lightBar.setMax(100);
        lightBar.setProgressTintList(ColorStateList.valueOf(ACCENT));
        lightBar.setThumbTintList(ColorStateList.valueOf(ACCENT));
        lightBar.setProgressBackgroundTintList(ColorStateList.valueOf(STROKE));
        customPanel.addView(lightBar);

        SeekBar.OnSeekBarChangeListener colorListener = new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int value, boolean fromUser) {
                if (!fromUser) return;
                customHsv[0] = hueBar.getProgress() % 360;
                if (customHsv[1] < 0.15f) customHsv[1] = 0.78f;
                customHsv[2] = Math.max(0.22f, lightBar.getProgress() / 100f);
                customColor = Color.HSVToColor(0xFF, customHsv);
                prefs.edit().putInt(IconStyle.KEY_CUSTOM_COLOR, customColor).apply();
                updateColorDot();
                onStyleChanged();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        };
        hueBar.setOnSeekBarChangeListener(colorListener);
        lightBar.setOnSeekBarChangeListener(colorListener);
        header.addView(customPanel);

        // filters
        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams crlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        crlp.topMargin = dp(8);
        chipRow.setLayoutParams(crlp);
        String[] labels = {"All", "Mono", "FG", "Cut", "None"};
        for (int i = 0; i < labels.length; i++) {
            final int f = i;
            TextView chip = new TextView(this);
            chip.setText(labels[i]);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(12), dp(5), dp(12), dp(5));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.setMarginStart(dp(6));
            chip.setLayoutParams(lp);
            chip.setOnClickListener(v -> {
                filter = f;
                adapter.setFilter(f);
                refreshChips();
            });
            chips[i] = chip;
            chipRow.addView(chip);
        }
        header.addView(chipRow);
        root.addView(header);

        adapter = new IconAdapter(this, repo.entries);

        ListView list = new ListView(this);
        list.setAdapter(adapter);
        list.setDivider(new ColorDrawable(0xFF1A1B20));
        list.setDividerHeight(1);
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, dp(16));
        list.setVerticalScrollBarEnabled(false);
        list.setOnItemClickListener((parent, view, position, id) ->
                showDetail((IconEntry) adapter.getItem(position)));
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        updateMarginUi();
        refreshChips();
        refreshShapeUi();
        refreshEffectUi();
        refreshColorUi();
        syncCustomSliders();
    }

    private void refreshEffectUi() {
        for (int i = 0; i < effectChips.length; i++) {
            TextView c = effectChips[i];
            if (c == null) continue;
            boolean sel = i == effect;
            c.setTextColor(sel ? ACCENT : MUTED);
            c.setBackground(rounded(dp(14), sel ? 0x33E53935 : SURFACE, sel ? 0x99E53935 : STROKE, dp(1)));
        }
    }

    private void refreshColorUi() {
        for (int i = 0; i < colorChips.length; i++) {
            TextView c = colorChips[i];
            if (c == null) continue;
            boolean sel = i == colorMode;
            c.setTextColor(sel ? ACCENT : MUTED);
            c.setBackground(rounded(dp(14), sel ? 0x33E53935 : SURFACE, sel ? 0x99E53935 : STROKE, dp(1)));
        }
        if (customPanel != null) {
            customPanel.setVisibility(colorMode == IconStyle.CUSTOM ? View.VISIBLE : View.GONE);
        }
    }

    private void syncCustomSliders() {
        if (hueBar == null || lightBar == null) return;
        Color.colorToHSV(customColor, customHsv);
        hueBar.setProgress(Math.round(customHsv[0]));
        lightBar.setProgress(Math.round(hsvLight(customHsv[2])));
        updateColorDot();
    }

    private static float hsvLight(float v) {
        return Math.max(0.22f, Math.min(1f, v));
    }

    private void updateColorDot() {
        if (colorDot == null) return;
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(customColor);
        g.setStroke(dp(1), STROKE);
        colorDot.setBackground(g);
    }

    private void refreshShapeUi() {
        for (int i = 0; i < shapeChips.length; i++) {
            TextView c = shapeChips[i];
            if (c == null) continue;
            boolean sel = i == shape;
            c.setTextColor(sel ? ACCENT : MUTED);
            c.setBackground(rounded(dp(14), sel ? 0x33E53935 : SURFACE, sel ? 0x99E53935 : STROKE, dp(1)));
        }
    }

    private void refreshChips() {
        for (int i = 0; i < chips.length; i++) {
            TextView c = chips[i];
            if (c == null) continue;
            boolean sel = i == filter;
            c.setTextColor(sel ? ACCENT : MUTED);
            c.setBackground(rounded(dp(14), sel ? 0x33E53935 : SURFACE, sel ? 0x99E53935 : STROKE, dp(1)));
        }
    }

    private void updateMarginUi() {
        int fitPct = Math.round(100f * MaskUtils.usableFraction(marginPct, marginOn));
        if (marginOn) {
            marginBar.setVisibility(View.VISIBLE);
            marginBar.setProgress(marginPct);
            marginValue.setText(marginPct + "% · fits " + fitPct + "%");
        } else {
            marginBar.setVisibility(View.GONE);
            marginValue.setText("off · safe " + fitPct + "%");
        }
    }

    private void applyMarginChange() {
        ui.removeCallbacks(marginApplyRunnable);
        ui.postDelayed(marginApplyRunnable, 120);
        schedulePublish(420);
    }

    /** Syncs every mask with the current settings and forces all processes to reload icons. */
    private void forceApply() {
        final android.content.Context app = getApplicationContext();
        final List<IconEntry> snapshot = new ArrayList<>(repo.entries);
        Toast.makeText(this, "Applying icons\u2026", Toast.LENGTH_SHORT).show();
        repo.io.execute(() -> {
            try {
                if (repo.finished) {
                    MaskStore.publishEntries(app, snapshot);
                }
                MaskStore.syncAll(app);
                MaskStore.forceApply(app);
                ui.post(() -> Toast.makeText(this, "Icons applied", Toast.LENGTH_SHORT).show());
            } catch (Throwable t) {
                android.util.Log.w("IconPeel", "force apply", t);
                ui.post(() -> Toast.makeText(this, "Apply failed", Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void refreshHeader() {
        int total = repo.entries.size();
        int done = 0, mono = 0, fg = 0, cut = 0, none = 0;
        for (IconEntry e : repo.entries) {
            if (!e.done) continue;
            done++;
            IconExtractor.Method m = e.method;
            if (m == null) {
                none++;
                continue;
            }
            switch (m) {
                case MONOCHROME:
                    mono++;
                    break;
                case FOREGROUND:
                case SILHOUETTE:
                    fg++;
                    break;
                case CUT:
                case CUT_LOW:
                    cut++;
                    break;
                default:
                    none++;
                    break;
            }
        }
        if (repo.finished) {
            stats.setText(total + " apps · " + mono + " mono · " + fg + " fg · "
                    + cut + " cut · " + none + " none");
            progress.setVisibility(View.GONE);
            exportBtn.setEnabled(true);
            exportBtn.setAlpha(1f);
        } else {
            stats.setText("Extracting " + done + " / " + total + "  ·  " + mono + " mono · "
                    + fg + " fg · " + cut + " cut");
            progress.setVisibility(View.VISIBLE);
            progress.setProgress(total == 0 ? 0 : Math.round(1000f * done / total));
        }
    }

    private void refreshMasks() {
        adapter.setShape(shape);
        for (IconEntry e : repo.entries) {
            if (!e.done) continue;
            Bitmap old = e.mask;
            e.mask = MaskUtils.composeMask(e.subject, shape, marginPct, marginOn);
            if (old != null && old != e.mask) old.recycle();
        }
        adapter.refresh();
        refreshHeader();
    }

    // --------------------------------------------------------------- detail

    private void showDetail(final IconEntry e) {
        if (!e.done) return;
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);

        ScrollView scroll = new ScrollView(this);
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        v.setPadding(pad, pad, pad, dp(16));
        v.setBackground(rounded(dp(24), SURFACE, STROKE, dp(1)));

        TextView name = new TextView(this);
        name.setText(e.label);
        name.setTextColor(TEXT);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        v.addView(name);

        TextView pkg = new TextView(this);
        pkg.setText(e.packageName);
        pkg.setTextColor(MUTED);
        pkg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        pkg.setSingleLine(true);
        pkg.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = dp(2);
        pkg.setLayoutParams(plp);
        v.addView(pkg);

        LinearLayout tiles = new LinearLayout(this);
        tiles.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(16);
        tiles.setLayoutParams(tlp);
        int tile = dp(82);

        ImageView orig = new ImageView(this);
        orig.setScaleType(ImageView.ScaleType.FIT_CENTER);
        orig.setImageBitmap(e.original);
        tiles.addView(labeledTile("Original", orig, tile, 0, dp(4)));

        ImageView raw = new ImageView(this);
        raw.setScaleType(ImageView.ScaleType.FIT_CENTER);
        raw.setImageBitmap(e.subject);
        String rawCaption = e.layerLabel != null ? e.layerLabel : "Subject mask";
        tiles.addView(labeledTile(rawCaption, raw, tile, dp(10), dp(8)));

        final ThemedIconView themed = new ThemedIconView(this);
        themed.setShape(shape);
        final int[] dialogSpec = IconStyle.spec(this, e.packageName, e.accent);
        themed.setStyle(dialogSpec[0], dialogSpec[1], dialogSpec[2], dialogSpec[3]);
        final Bitmap dialogMask = MaskUtils.composeMask(e.subject, shape, marginPct, marginOn);
        themed.setMask(dialogMask);
        tiles.addView(labeledTile("Themed", themed, tile, dp(10), dp(4)));
        v.addView(tiles);

        // per-app effect exception
        LinearLayout fxRow = new LinearLayout(this);
        fxRow.setOrientation(LinearLayout.HORIZONTAL);
        fxRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams fxlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fxlp.topMargin = dp(14);
        fxRow.setLayoutParams(fxlp);

        TextView fxLabel = new TextView(this);
        fxLabel.setText("Override");
        fxLabel.setTextColor(MUTED);
        fxLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        fxRow.addView(fxLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final String[] fxNames = {"Default", "Solid", "Translucent", "Clear"};
        final TextView[] fxChips = new TextView[4];
        final Runnable refreshFxChips = new Runnable() {
            @Override
            public void run() {
                boolean has = IconStyle.hasOverride(MainActivity.this, e.packageName);
                int cur = has ? IconStyle.effectFor(MainActivity.this, e.packageName) + 1 : 0;
                for (int i = 0; i < fxChips.length; i++) {
                    TextView c = fxChips[i];
                    if (c == null) continue;
                    boolean sel = i == cur;
                    c.setTextColor(sel ? ACCENT : MUTED);
                    c.setBackground(rounded(dp(14), sel ? 0x33E53935 : SURFACE, sel ? 0x99E53935 : STROKE, dp(1)));
                }
            }
        };
        for (int i = 0; i < fxNames.length; i++) {
            final int idx = i;
            TextView chip = new TextView(this);
            chip.setText(fxNames[i]);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(8), dp(5), dp(8), dp(5));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginStart(dp(5));
            chip.setLayoutParams(lp);
            chip.setOnClickListener(x -> {
                if (idx == 0) prefs.edit().remove("fx_" + e.packageName).apply();
                else prefs.edit().putInt("fx_" + e.packageName, idx - 1).apply();
                refreshFxChips.run();
                int[] sp = IconStyle.spec(MainActivity.this, e.packageName, e.accent);
                themed.setStyle(sp[0], sp[1], sp[2], sp[3]);
                adapter.refresh();
                scheduleStylePublish();
            });
            fxChips[i] = chip;
            fxRow.addView(chip);
        }
        v.addView(fxRow);
        refreshFxChips.run();

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = dp(14);
        info.setLayoutParams(ilp);
        addInfo(info, "Method", e.method != null ? e.method.title : "—");
        if (e.method == IconExtractor.Method.CUT || e.method == IconExtractor.Method.CUT_LOW) {
            addInfo(info, "Confidence", Math.round(e.confidence * 100) + "%");
            addInfo(info, "Subject fill", Math.round(e.coverage * 100) + "% of opaque area");
        } else if (e.method == IconExtractor.Method.MONOCHROME
                || e.method == IconExtractor.Method.FOREGROUND
                || e.method == IconExtractor.Method.SILHOUETTE) {
            addInfo(info, "Fill", Math.round(e.coverage * 100) + "% of icon");
        }
        String shapeName = shape == MaskUtils.SHAPE_CIRCLE ? "Circle" : "Square";
        addInfo(info, "Icon shape", shapeName);
        int fitPct = Math.round(100f * MaskUtils.usableFraction(marginPct, marginOn));
        String marginTxt = marginOn
                ? "on · " + marginPct + "% per side · fits " + fitPct + "% of " + shapeName.toLowerCase(Locale.US)
                : "off · safe " + fitPct + "%";
        addInfo(info, "Margin control", marginTxt);
        if (e.subject != null) {
            addInfo(info, "Subject mask", e.subject.getWidth() + "×" + e.subject.getHeight() + " px");
        }
        v.addView(info);

        TextView close = new TextView(this);
        close.setText("Close");
        close.setTextColor(TEXT);
        close.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        close.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        close.setGravity(Gravity.CENTER);
        close.setPadding(dp(12), dp(10), dp(12), dp(10));
        close.setBackground(rounded(dp(14), 0xFF232429, STROKE, dp(1)));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(16);
        close.setLayoutParams(clp);
        close.setOnClickListener(x -> d.dismiss());
        v.addView(close);

        scroll.addView(v);
        d.setContentView(scroll);
        d.setOnDismissListener(x -> {
            themed.setMask(null);
            dialogMask.recycle();
        });
        d.show();
        Window dw = d.getWindow();
        if (dw != null) {
            dw.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            dw.setDimAmount(0.65f);
            dw.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            dw.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.92f),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private LinearLayout labeledTile(String caption, View view, int sizePx, int marginStartPx, int padPx) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMarginStart(marginStartPx);
        col.setLayoutParams(lp);

        FrameLayout holder = new FrameLayout(this);
        holder.setLayoutParams(new LinearLayout.LayoutParams(sizePx, sizePx));
        holder.setBackground(rounded(dp(16), 0xFF101114, STROKE, dp(1)));
        if (padPx > 0) holder.setPadding(padPx, padPx, padPx, padPx);
        holder.addView(view, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        col.addView(holder);

        TextView cap = new TextView(this);
        cap.setText(caption);
        cap.setTextColor(MUTED);
        cap.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        cap.setGravity(Gravity.CENTER);
        cap.setSingleLine(true);
        cap.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(5);
        cap.setLayoutParams(clp);
        col.addView(cap);
        return col;
    }

    private void addInfo(LinearLayout parent, String key, String value) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        row.setLayoutParams(lp);

        TextView k = new TextView(this);
        k.setText(key);
        k.setTextColor(MUTED);
        k.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        k.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f));

        TextView val = new TextView(this);
        val.setText(value);
        val.setTextColor(TEXT);
        val.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        val.setGravity(Gravity.END);
        val.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f));

        row.addView(k);
        row.addView(val);
        parent.addView(row);
    }

    // --------------------------------------------------------------- export

    private void exportAll() {
        if (!repo.finished) return;
        final int exportShape = shape;
        final int exportPct = marginPct;
        final boolean exportOn = marginOn;
        final List<IconEntry> snapshot = new ArrayList<>(repo.entries);
        final String shapeDesc = exportShape == MaskUtils.SHAPE_CIRCLE ? "circle" : "square";
        final String marginDesc = (exportOn ? ("margin control on · " + exportPct + "% per side")
                : "margin control off") + " · shape " + shapeDesc
                + " · usable " + Math.round(100f * MaskUtils.usableFraction(exportPct, exportOn))
                + "% of 72dp viewport";
        Toast.makeText(this, "Exporting masks…", Toast.LENGTH_SHORT).show();
        repo.io.execute(() -> {
            int count = 0;
            File base = getExternalFilesDir(null);
            if (base == null) base = getFilesDir();
            File dir = new File(base, "export");
            if (dir.exists()) {
                File[] old = dir.listFiles();
                if (old != null) for (File f : old) f.delete();
            }
            dir.mkdirs();
            StringBuilder report = new StringBuilder();
            report.append("# Icon Peel export — ").append(marginDesc).append('\n');
            report.append("# index  package/activity  method  confidence  coverage  file\n");
            int idx = 0;
            for (IconEntry e : snapshot) {
                idx++;
                if (!e.done || e.subject == null) continue;
                Bitmap mask = MaskUtils.composeMask(e.subject, exportShape, exportPct, exportOn);
                String safePkg = e.packageName.replaceAll("[^A-Za-z0-9._-]", "_");
                String file = String.format(Locale.US, "%03d_%s_%s.png", idx, safePkg,
                        e.method == null ? "none" : e.method.name().toLowerCase(Locale.US));
                try {
                    FileOutputStream out = new FileOutputStream(new File(dir, file));
                    mask.compress(Bitmap.CompressFormat.PNG, 100, out);
                    out.close();
                    count++;
                    report.append(String.format(Locale.US,
                            "%03d  %s/%s  %s  conf=%.2f  cov=%.2f  %s\n",
                            idx, e.packageName, e.activityName,
                            e.method == null ? "NONE" : e.method.name(),
                            e.confidence, e.coverage, file));
                } catch (Throwable ignored) {}
                mask.recycle();
            }
            try {
                FileOutputStream out = new FileOutputStream(new File(dir, "report.txt"));
                out.write(report.toString().getBytes(StandardCharsets.UTF_8));
                out.close();
            } catch (Throwable ignored) {}
            final int n = count;
            ui.post(() -> Toast.makeText(this,
                    "Exported " + n + " masks → " + dir.getAbsolutePath(), Toast.LENGTH_LONG).show());
        });
    }
}
