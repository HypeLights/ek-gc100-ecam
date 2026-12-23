package com.ecam.gc100;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

/**
 * Interactive Fujifilm-style 2D White-Balance Shift Pad (-6..+6 Amber/Blue x -6..+6 Green/Magenta)
 * driving the M-9MO ISP's 12-bit hardware GBAM registers (0x06:0x8D-0x91) in real time.
 */
public class WbShiftGridView extends View {

    public interface OnShiftListener {
        void onShiftChanged(int ab, int gm, boolean finalRelease);
    }

    private int shiftAB = 0; // + = Amber (right), - = Blue (left)
    private int shiftGM = 0; // + = Green (top),   - = Magenta (bottom)
    private OnShiftListener listener;

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hGradPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint vGradPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint axisPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotCorePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lblPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private int cachedW = 0, cachedH = 0;

    public WbShiftGridView(Context ctx) {
        super(ctx);
        bgPaint.setColor(Color.argb(235, 16, 20, 27));
        gridPaint.setColor(Color.argb(38, 255, 255, 255));
        gridPaint.setStrokeWidth(1f);
        axisPaint.setColor(Color.argb(110, 255, 255, 255));
        axisPaint.setStrokeWidth(1.5f);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setColor(Color.argb(72, 255, 255, 255));
        borderPaint.setStrokeWidth(1.5f);
        dotGlowPaint.setColor(Color.argb(95, 255, 109, 0));
        dotCorePaint.setColor(Color.parseColor("#FF6D00"));
        lblPaint.setTextSize(17f);
        lblPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        lblPaint.setTextAlign(Paint.Align.CENTER);
    }

    public void setListener(OnShiftListener l) {
        this.listener = l;
    }

    public void setShift(int ab, int gm) {
        this.shiftAB = Math.max(-6, Math.min(6, ab));
        this.shiftGM = Math.max(-6, Math.min(6, gm));
        invalidate();
    }

    public int getShiftAB() { return shiftAB; }
    public int getShiftGM() { return shiftGM; }

    public static String formatShift(int ab, int gm) {
        if (ab == 0 && gm == 0) return "0, 0";
        String s1 = ab == 0 ? "0" : (ab > 0 ? ("A+" + ab) : ("B+" + (-ab)));
        String s2 = gm == 0 ? "0" : (gm > 0 ? ("G+" + gm) : ("M+" + (-gm)));
        return s1 + " " + s2;
    }

    private void ensureShaders(int w, int h) {
        if (w == cachedW && h == cachedH) return;
        cachedW = w; cachedH = h;
        // Left = Cool Blue, Right = Warm Amber
        hGradPaint.setShader(new LinearGradient(0, 0, w, 0,
                Color.argb(72, 66, 165, 245),
                Color.argb(76, 255, 167, 38), Shader.TileMode.CLAMP));
        // Top = Green, Bottom = Magenta
        vGradPaint.setShader(new LinearGradient(0, 0, 0, h,
                Color.argb(66, 102, 187, 106),
                Color.argb(72, 236, 64, 122), Shader.TileMode.CLAMP));
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        ensureShaders(w, h);

        float pad = 16f;
        box.set(1, 1, w - 1, h - 1);
        c.drawRoundRect(box, 16f, 16f, bgPaint);
        c.drawRoundRect(box, 16f, 16f, hGradPaint);
        c.drawRoundRect(box, 16f, 16f, vGradPaint);
        c.drawRoundRect(box, 16f, 16f, borderPaint);

        float gx0 = pad, gx1 = w - pad;
        float gy0 = pad, gy1 = h - pad;
        float gw = gx1 - gx0, gh = gy1 - gy0;
        float cx = (gx0 + gx1) * 0.5f, cy = (gy0 + gy1) * 0.5f;

        // Subtle 6x6 Fujifilm grid lines
        for (int i = -4; i <= 4; i += 2) {
            if (i == 0) continue;
            float x = cx + (i / 6f) * (gw * 0.5f);
            float y = cy - (i / 6f) * (gh * 0.5f);
            c.drawLine(x, gy0, x, gy1, gridPaint);
            c.drawLine(gx0, y, gx1, y, gridPaint);
        }
        c.drawLine(cx, gy0, cx, gy1, axisPaint);
        c.drawLine(gx0, cy, gx1, cy, axisPaint);

        // Edge labels: G (top), M (bottom), B (left), A (right)
        lblPaint.setColor(Color.parseColor("#81C784"));
        c.drawText("G", cx, 15f, lblPaint);
        lblPaint.setColor(Color.parseColor("#F06292"));
        c.drawText("M", cx, h - 4f, lblPaint);
        lblPaint.setColor(Color.parseColor("#64B5F6"));
        c.drawText("B", 11f, cy + 6f, lblPaint);
        lblPaint.setColor(Color.parseColor("#FFB74D"));
        c.drawText("A", w - 11f, cy + 6f, lblPaint);

        // Active marker
        float px = cx + (shiftAB / 6f) * (gw * 0.5f);
        float py = cy - (shiftGM / 6f) * (gh * 0.5f);
        c.drawCircle(px, py, 16f, dotGlowPaint);
        c.drawCircle(px, py, 8f, dotCorePaint);
        borderPaint.setColor(Color.WHITE);
        c.drawCircle(px, py, 8f, borderPaint);
        borderPaint.setColor(Color.argb(72, 255, 255, 255));
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int act = e.getAction();
        if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE || act == MotionEvent.ACTION_UP) {
            getParent().requestDisallowInterceptTouchEvent(true);
            float pad = 16f;
            float gw = Math.max(1f, getWidth() - pad * 2f);
            float gh = Math.max(1f, getHeight() - pad * 2f);
            float nx = (e.getX() - pad) / gw * 2f - 1f;       // -1 (B) .. +1 (A)
            float ny = 1f - (e.getY() - pad) / gh * 2f;       // -1 (M) .. +1 (G)
            int newAB = Math.max(-6, Math.min(6, Math.round(nx * 6f)));
            int newGM = Math.max(-6, Math.min(6, Math.round(ny * 6f)));
            boolean changed = (newAB != shiftAB || newGM != shiftGM);
            shiftAB = newAB;
            shiftGM = newGM;
            if (changed) invalidate();
            if (listener != null && (changed || act == MotionEvent.ACTION_UP)) {
                listener.onShiftChanged(shiftAB, shiftGM, act == MotionEvent.ACTION_UP);
            }
            return true;
        }
        return super.onTouchEvent(e);
    }
}
