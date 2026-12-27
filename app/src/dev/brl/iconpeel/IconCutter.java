package dev.brl.iconpeel;

import android.graphics.Bitmap;

/**
 * Separates the foreground subject of an icon from its background without any
 * trained model:
 *
 *  1. opaque content is located; the transparent area connected to the image
 *     border is the "outside";
 *  2. the icon's boundary colours are clustered in OKLab (k-means) to learn a
 *     small background palette (supports solid colours and gradients);
 *  3. every content pixel is scored by its perceptual distance to that palette:
 *     near = background, far = subject, in between = ambiguous;
 *  4. background is flooded in from the boundary through background/ambiguous
 *     pixels, so soft shadows and anti-aliased fringes fall away;
 *  5. enclosed background-coloured pockets large enough to matter become holes,
 *     tiny specks are removed from the subject;
 *  6. a confidence score combines subject coverage, colour separation and
 *     boundary purity.
 *
 * One instance is reused on the extraction thread (scratch buffers are fixed
 * at 256x256; larger inputs are scaled down first).
 */
final class IconCutter {
    static final class Result {
        boolean ok;
        Bitmap mask;
        Bitmap fallback;
        float confidence;
        float coverage;
        float separation;
        float purity;
        int reason;
    }

    private static final int MAX_N = 256 * 256;
    private static final float[] LIN = new float[256];

    static {
        for (int i = 0; i < 256; i++) {
            float v = i / 255f;
            LIN[i] = v <= 0.04045f ? v / 12.92f : (float) Math.pow((v + 0.055f) / 1.055f, 2.4);
        }
    }

    private int W, H, N;
    private final int[] px = new int[MAX_N];
    private final boolean[] opaque = new boolean[MAX_N];
    private final boolean[] outside = new boolean[MAX_N];
    private final boolean[] bg = new boolean[MAX_N];
    private final boolean[] subj = new boolean[MAX_N];
    private final boolean[] seen = new boolean[MAX_N];
    private final byte[] state = new byte[MAX_N];
    private final float[] dist = new float[MAX_N];
    private final int[] boundary = new int[MAX_N];
    private final int[] stack = new int[MAX_N];
    private final int[] comp = new int[MAX_N];
    private final float[] sL = new float[MAX_N];
    private final float[] sA = new float[MAX_N];
    private final float[] sB = new float[MAX_N];
    private final float[] cenL = new float[5];
    private final float[] cenA = new float[5];
    private final float[] cenB = new float[5];
    private float cL, cA, cB;

    Result cut(Bitmap src) {
        Result res = new Result();
        if (src.getWidth() * src.getHeight() > MAX_N) {
            src = MaskUtils.scale(src, 256, 256);
        }
        W = src.getWidth();
        H = src.getHeight();
        N = W * H;
        src.getPixels(px, 0, W, 0, 0, W, H);
        res.fallback = MaskUtils.whiteMaskFromAlpha(src, false);

        int bx0 = W, by0 = H, bx1 = -1, by1 = -1, opaqueCount = 0;
        for (int y = 0; y < H; y++) {
            int row = y * W;
            for (int x = 0; x < W; x++) {
                int i = row + x;
                boolean op = (px[i] >>> 24) >= 128;
                opaque[i] = op;
                outside[i] = false;
                bg[i] = false;
                subj[i] = false;
                seen[i] = false;
                state[i] = 0;
                if (op) {
                    opaqueCount++;
                    if (x < bx0) bx0 = x;
                    if (x > bx1) bx1 = x;
                    if (y < by0) by0 = y;
                    if (y > by1) by1 = y;
                }
            }
        }
        if (opaqueCount < 48) {
            res.reason = 1;
            return res;
        }

        // 1. transparent area connected to the image border
        int sp = 0;
        for (int x = 0; x < W; x++) {
            sp = seedOutside(x, sp);
            sp = seedOutside((H - 1) * W + x, sp);
        }
        for (int y = 0; y < H; y++) {
            sp = seedOutside(y * W, sp);
            sp = seedOutside(y * W + W - 1, sp);
        }
        while (sp > 0) {
            int i = stack[--sp];
            int x = i % W, y = i / W;
            if (x > 0) sp = spreadOutside(i - 1, sp);
            if (x < W - 1) sp = spreadOutside(i + 1, sp);
            if (y > 0) sp = spreadOutside(i - W, sp);
            if (y < H - 1) sp = spreadOutside(i + W, sp);
        }

        // 2. content boundary: opaque pixels next to the outside or the image edge
        int nb = 0;
        for (int y = by0; y <= by1; y++) {
            int row = y * W;
            for (int x = bx0; x <= bx1; x++) {
                int i = row + x;
                if (!opaque[i]) continue;
                boolean edge = (x == 0 || y == 0 || x == W - 1 || y == H - 1);
                if (!edge) edge = outside[i - 1] || outside[i + 1] || outside[i - W] || outside[i + W];
                if (edge) boundary[nb++] = i;
            }
        }
        if (nb < 16) {
            res.reason = 2;
            return res;
        }

        // 3. colour samples from the boundary (fully opaque pixels first, skips AA fringe)
        int ns = 0;
        for (int b = 0; b < nb; b++) {
            int i = boundary[b];
            if ((px[i] >>> 24) >= 250) {
                toLab(px[i]);
                sL[ns] = cL; sA[ns] = cA; sB[ns] = cB; ns++;
            }
        }
        if (ns < 24) {
            ns = 0;
            for (int b = 0; b < nb; b++) {
                toLab(px[boundary[b]]);
                sL[ns] = cL; sA[ns] = cA; sB[ns] = cB; ns++;
            }
        }

        // 4. learn the background palette
        float mL = 0, mA = 0, mB = 0;
        for (int i = 0; i < ns; i++) {
            mL += sL[i]; mA += sA[i]; mB += sB[i];
        }
        mL /= ns; mA /= ns; mB /= ns;
        int k = 1;
        cenL[0] = mL; cenA[0] = mA; cenB[0] = mB;
        float noise = rms(ns, k);
        while (k < 5 && noise > 0.020f) {
            k++;
            kmeans(ns, k, mL, mA, mB);
            noise = rms(ns, k);
        }
        int[] cnt = new int[5];
        counts(ns, k, cnt);
        int nk = 0;
        for (int c = 0; c < k; c++) {
            if (cnt[c] >= Math.max(4, (int) (ns * 0.04f))) {
                cenL[nk] = cenL[c]; cenA[nk] = cenA[c]; cenB[nk] = cenB[c];
                cnt[nk] = cnt[c];
                nk++;
            }
        }
        if (nk == 0) {
            int best = 0;
            for (int c = 1; c < k; c++) if (cnt[c] > cnt[best]) best = c;
            cenL[0] = cenL[best]; cenA[0] = cenA[best]; cenB[0] = cenB[best];
            nk = 1;
        }
        k = nk;
        noise = rms(ns, k);

        float tBg = clamp(0.020f + 1.3f * noise, 0.028f, 0.070f);
        float tSub = clamp(0.050f + 1.3f * noise, 0.060f, 0.125f);

        // 5. score every content pixel
        for (int y = by0; y <= by1; y++) {
            int row = y * W;
            for (int x = bx0; x <= bx1; x++) {
                int i = row + x;
                if (!opaque[i]) continue;
                toLab(px[i]);
                float dmin = Float.MAX_VALUE;
                for (int c = 0; c < k; c++) {
                    float d = d2(cL, cA, cB, cenL[c], cenA[c], cenB[c]);
                    if (d < dmin) dmin = d;
                }
                float d = (float) Math.sqrt(dmin);
                dist[i] = d;
                state[i] = d < tBg ? (byte) 1 : (d > tSub ? (byte) 3 : (byte) 2);
            }
        }

        // 6. flood the background in from the boundary (background + ambiguous pixels)
        sp = 0;
        for (int b = 0; b < nb; b++) {
            int i = boundary[b];
            if (state[i] == 3 || bg[i]) continue;
            bg[i] = true;
            stack[sp++] = i;
        }
        while (sp > 0) {
            int i = stack[--sp];
            int x = i % W, y = i / W;
            if (x > 0) sp = spreadBg(i - 1, sp);
            if (x < W - 1) sp = spreadBg(i + 1, sp);
            if (y > 0) sp = spreadBg(i - W, sp);
            if (y < H - 1) sp = spreadBg(i + W, sp);
        }

        // 7. big enclosed background-coloured pockets become holes
        int holeMin = Math.max(16, Math.round(opaqueCount * 0.0015f));
        for (int y = by0; y <= by1; y++) {
            int row = y * W;
            for (int x = bx0; x <= bx1; x++) {
                int i = row + x;
                if (!opaque[i] || bg[i] || state[i] != 1 || seen[i]) continue;
                int cn = 0;
                sp = 0;
                seen[i] = true;
                stack[sp++] = i;
                while (sp > 0) {
                    int cur = stack[--sp];
                    comp[cn++] = cur;
                    int cx = cur % W, cy = cur / W;
                    if (cx > 0) sp = growHole(cur - 1, sp);
                    if (cx < W - 1) sp = growHole(cur + 1, sp);
                    if (cy > 0) sp = growHole(cur - W, sp);
                    if (cy < H - 1) sp = growHole(cur + W, sp);
                }
                if (cn >= holeMin) for (int c = 0; c < cn; c++) bg[comp[c]] = true;
            }
        }

        // 8. subject = content minus background; drop tiny specks (8-neighbour components)
        int minComp = Math.max(6, Math.round(opaqueCount * 0.00025f));
        int subjArea = 0;
        float sumDist = 0f;
        for (int y = by0; y <= by1; y++) {
            int row = y * W;
            for (int x = bx0; x <= bx1; x++) {
                int i = row + x;
                if (opaque[i] && !bg[i]) subj[i] = true;
            }
        }
        for (int i = 0; i < N; i++) seen[i] = false;
        for (int y = by0; y <= by1; y++) {
            int row = y * W;
            for (int x = bx0; x <= bx1; x++) {
                int i = row + x;
                if (!subj[i] || seen[i]) continue;
                int cn = 0;
                sp = 0;
                seen[i] = true;
                stack[sp++] = i;
                while (sp > 0) {
                    int cur = stack[--sp];
                    comp[cn++] = cur;
                    int cx = cur % W, cy = cur / W;
                    if (cx > 0) sp = growSubj(cur - 1, sp);
                    if (cx < W - 1) sp = growSubj(cur + 1, sp);
                    if (cy > 0) sp = growSubj(cur - W, sp);
                    if (cy < H - 1) sp = growSubj(cur + W, sp);
                    if (cx > 0 && cy > 0) sp = growSubj(cur - W - 1, sp);
                    if (cx < W - 1 && cy > 0) sp = growSubj(cur - W + 1, sp);
                    if (cx > 0 && cy < H - 1) sp = growSubj(cur + W - 1, sp);
                    if (cx < W - 1 && cy < H - 1) sp = growSubj(cur + W + 1, sp);
                }
                if (cn < minComp) {
                    for (int c = 0; c < cn; c++) subj[comp[c]] = false;
                } else {
                    subjArea += cn;
                    for (int c = 0; c < cn; c++) sumDist += dist[comp[c]];
                }
            }
        }
        if (subjArea == 0) {
            res.reason = 3;
            return res;
        }

        int subjBoundary = 0;
        for (int b = 0; b < nb; b++) if (subj[boundary[b]]) subjBoundary++;
        float purity = 1f - (float) subjBoundary / nb;

        int[] out = new int[N];
        for (int y = by0; y <= by1; y++) {
            int row = y * W;
            for (int x = bx0; x <= bx1; x++) {
                int i = row + x;
                if (subj[i]) out[i] = 0xFFFFFFFF;
            }
        }
        res.mask = Bitmap.createBitmap(out, W, H, Bitmap.Config.ARGB_8888);

        float cov = (float) subjArea / opaqueCount;
        float sep = sumDist / subjArea;
        float fCov;
        if (cov >= 0.02f && cov <= 0.70f) fCov = 1f;
        else if (cov < 0.02f) fCov = clamp((cov - 0.005f) / 0.015f, 0f, 1f);
        else fCov = clamp((0.88f - cov) / 0.18f, 0f, 1f);
        float fSep = clamp(sep / 0.09f, 0f, 1f);
        float fPur = clamp((purity - 0.55f) / 0.40f, 0f, 1f);
        float conf = 0.45f * fCov + 0.35f * fSep + 0.20f * fPur;
        res.ok = cov >= 0.006f && cov <= 0.88f && conf >= 0.42f;
        res.confidence = conf;
        res.coverage = cov;
        res.separation = sep;
        res.purity = purity;
        if (!res.ok && res.reason == 0) res.reason = 4;
        return res;
    }

    private int seedOutside(int i, int sp) {
        if (!opaque[i] && !outside[i]) {
            outside[i] = true;
            stack[sp++] = i;
        }
        return sp;
    }

    private int spreadOutside(int j, int sp) {
        if (!opaque[j] && !outside[j]) {
            outside[j] = true;
            stack[sp++] = j;
        }
        return sp;
    }

    private int spreadBg(int j, int sp) {
        if (opaque[j] && !bg[j] && (state[j] == 1 || state[j] == 2)) {
            bg[j] = true;
            stack[sp++] = j;
        }
        return sp;
    }

    private int growHole(int j, int sp) {
        if (opaque[j] && !bg[j] && state[j] == 1 && !seen[j]) {
            seen[j] = true;
            stack[sp++] = j;
        }
        return sp;
    }

    private int growSubj(int j, int sp) {
        if (subj[j] && !seen[j]) {
            seen[j] = true;
            stack[sp++] = j;
        }
        return sp;
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static float d2(float l1, float a1, float b1, float l2, float a2, float b2) {
        float dl = l1 - l2, da = a1 - a2, db = b1 - b2;
        return dl * dl + da * da + db * db;
    }

    private void toLab(int color) {
        float r = LIN[(color >> 16) & 0xFF];
        float g = LIN[(color >> 8) & 0xFF];
        float b = LIN[color & 0xFF];
        float l = 0.4122214708f * r + 0.5363325363f * g + 0.0514459929f * b;
        float m = 0.2119034982f * r + 0.6806995451f * g + 0.1073969566f * b;
        float s = 0.0883024619f * r + 0.2817188376f * g + 0.6299787005f * b;
        float l_ = (float) Math.cbrt(l);
        float m_ = (float) Math.cbrt(m);
        float s_ = (float) Math.cbrt(s);
        cL = 0.2104542553f * l_ + 0.7936177850f * m_ - 0.0040720468f * s_;
        cA = 1.9779984951f * l_ - 2.4285922050f * m_ + 0.4505937099f * s_;
        cB = 0.0259040371f * l_ + 0.7827717662f * m_ - 0.8086757660f * s_;
    }

    private float rms(int ns, int k) {
        double sum = 0;
        for (int i = 0; i < ns; i++) {
            float best = Float.MAX_VALUE;
            for (int c = 0; c < k; c++) {
                float d = d2(sL[i], sA[i], sB[i], cenL[c], cenA[c], cenB[c]);
                if (d < best) best = d;
            }
            sum += best;
        }
        return (float) Math.sqrt(sum / Math.max(1, ns));
    }

    private void counts(int ns, int k, int[] cnt) {
        for (int c = 0; c < 5; c++) cnt[c] = 0;
        for (int i = 0; i < ns; i++) {
            int best = 0;
            float bd = Float.MAX_VALUE;
            for (int c = 0; c < k; c++) {
                float d = d2(sL[i], sA[i], sB[i], cenL[c], cenA[c], cenB[c]);
                if (d < bd) {
                    bd = d;
                    best = c;
                }
            }
            cnt[best]++;
        }
    }

    private void kmeans(int ns, int k, float mL, float mA, float mB) {
        int far = 0;
        float farD = -1;
        for (int i = 0; i < ns; i++) {
            float d = d2(sL[i], sA[i], sB[i], mL, mA, mB);
            if (d > farD) {
                farD = d;
                far = i;
            }
        }
        cenL[0] = sL[far]; cenA[0] = sA[far]; cenB[0] = sB[far];
        for (int c = 1; c < k; c++) {
            int best = 0;
            float bestD = -1;
            for (int i = 0; i < ns; i++) {
                float dmin = Float.MAX_VALUE;
                for (int j = 0; j < c; j++) {
                    float d = d2(sL[i], sA[i], sB[i], cenL[j], cenA[j], cenB[j]);
                    if (d < dmin) dmin = d;
                }
                if (dmin > bestD) {
                    bestD = dmin;
                    best = i;
                }
            }
            cenL[c] = sL[best]; cenA[c] = sA[best]; cenB[c] = sB[best];
        }
        float[] sl = new float[5], sa = new float[5], sb = new float[5];
        int[] cn = new int[5];
        for (int it = 0; it < 12; it++) {
            for (int c = 0; c < k; c++) {
                sl[c] = 0; sa[c] = 0; sb[c] = 0; cn[c] = 0;
            }
            for (int i = 0; i < ns; i++) {
                int best = 0;
                float bd = Float.MAX_VALUE;
                for (int c = 0; c < k; c++) {
                    float d = d2(sL[i], sA[i], sB[i], cenL[c], cenA[c], cenB[c]);
                    if (d < bd) {
                        bd = d;
                        best = c;
                    }
                }
                sl[best] += sL[i]; sa[best] += sA[i]; sb[best] += sB[i]; cn[best]++;
            }
            boolean moved = false;
            for (int c = 0; c < k; c++) {
                if (cn[c] > 0) {
                    float nl = sl[c] / cn[c], na = sa[c] / cn[c], nb = sb[c] / cn[c];
                    if (Math.abs(nl - cenL[c]) + Math.abs(na - cenA[c]) + Math.abs(nb - cenB[c]) > 1e-4f) {
                        moved = true;
                    }
                    cenL[c] = nl; cenA[c] = na; cenB[c] = nb;
                } else {
                    int best = 0;
                    float bestD = -1;
                    for (int i = 0; i < ns; i++) {
                        float dmin = Float.MAX_VALUE;
                        for (int j = 0; j < k; j++) {
                            if (j == c) continue;
                            float d = d2(sL[i], sA[i], sB[i], cenL[j], cenA[j], cenB[j]);
                            if (d < dmin) dmin = d;
                        }
                        if (dmin > bestD) {
                            bestD = dmin;
                            best = i;
                        }
                    }
                    cenL[c] = sL[best]; cenA[c] = sA[best]; cenB[c] = sB[best];
                    moved = true;
                }
            }
            if (!moved) break;
        }
    }
}
