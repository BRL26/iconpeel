package dev.brl.iconpeel;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * A launcher-style tile showing the canonical mask inside the visible 72 dp
 * viewport, cut to the chosen launcher shape (circle or square) and drawn with
 * the current effect/colors (solid tile, translucent tile or clear subject).
 */
final class ThemedIconView extends View {
    static final int TILE = IconStyle.TILE;
    static final int TINT = IconStyle.LIGHT;

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint maskPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Path clip = new Path();
    private final Rect src = new Rect(
            MaskUtils.VIEWPORT_OFF, MaskUtils.VIEWPORT_OFF,
            MaskUtils.VIEWPORT_OFF + MaskUtils.VIEWPORT, MaskUtils.VIEWPORT_OFF + MaskUtils.VIEWPORT);
    private final RectF tile = new RectF();
    private Bitmap mask;
    private int shape = MaskUtils.SHAPE_CIRCLE;
    private int effect = IconStyle.SOLID;
    private int fg = IconStyle.LIGHT;
    private int bgTop = IconStyle.TILE;
    private int bgBottom = IconStyle.TILE;

    ThemedIconView(Context c) {
        super(c);
        bgPaint.setColor(TILE);
        maskPaint.setColorFilter(new PorterDuffColorFilter(TINT, PorterDuff.Mode.SRC_IN));
    }

    void setShape(int s) {
        if (shape != s) {
            shape = s;
            invalidate();
        }
    }

    void setStyle(int effect, int fg, int bgTop, int bgBottom) {
        if (this.effect == effect && this.fg == fg
                && this.bgTop == bgTop && this.bgBottom == bgBottom) return;
        this.effect = effect;
        this.fg = fg;
        this.bgTop = bgTop;
        this.bgBottom = bgBottom;
        maskPaint.setColorFilter(new PorterDuffColorFilter(fg, PorterDuff.Mode.SRC_IN));
        invalidate();
    }

    void setMask(Bitmap b) {
        mask = b;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float r = Math.min(w, h) / 2f;
        float cx = w / 2f, cy = h / 2f;
        clip.reset();
        tile.set(cx - r, cy - r, cx + r, cy + r);
        if (shape == MaskUtils.SHAPE_CIRCLE) {
            clip.addCircle(cx, cy, r, Path.Direction.CW);
        } else {
            clip.addRect(tile, Path.Direction.CW);
        }
        if (effect != IconStyle.CLEAR && (bgTop >>> 24) != 0) {
            if (bgTop == bgBottom) {
                bgPaint.setShader(null);
                bgPaint.setColor(bgTop);
            } else {
                bgPaint.setShader(new LinearGradient(0, tile.top, 0, tile.bottom,
                        bgTop, bgBottom, Shader.TileMode.CLAMP));
            }
            canvas.drawPath(clip, bgPaint);
        }
        if (mask == null || mask.isRecycled()) return;
        int save = canvas.save();
        canvas.clipPath(clip);
        canvas.drawBitmap(mask, src, tile, maskPaint);
        canvas.restoreToCount(save);
    }
}
