package com.liuxin.wt9011dcl.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

import com.liuxin.wt9011dcl.model.ImuSample;
import com.liuxin.wt9011dcl.model.TelemetryStore;
import com.liuxin.wt9011dcl.transport.WitBle5Transport;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class TelemetryOverlayView extends View {

    private static final class Btn {
        final String id, label;
        final RectF rect;
        final int accent;
        final boolean active;
        Btn(String id, String label, RectF r, int accent, boolean active) {
            this.id = id; this.label = label; this.rect = r; this.accent = accent; this.active = active;
        }
    }

    private static final int COL_BG      = Color.rgb(10, 14, 23);
    private static final int COL_CARD    = Color.argb(230, 18, 25, 39);
    private static final int COL_BORDER  = Color.argb(190, 42, 60, 90);
    private static final int COL_CYAN    = Color.rgb(0, 216, 255);
    private static final int COL_EMERALD = Color.rgb(26, 225, 150);
    private static final int COL_AMBER   = Color.rgb(255, 182, 45);
    private static final int COL_MAGENTA = Color.rgb(250, 73, 158);
    private static final int COL_VIOLET  = Color.rgb(149, 110, 255);
    private static final int COL_RED     = Color.rgb(245, 46, 51);
    private static final int COL_TEXT    = Color.rgb(236, 243, 252);
    private static final int COL_MUTED   = Color.rgb(139, 161, 192);

    private static final int[] FLIGHT_PALETTE = {
        COL_AMBER, COL_CYAN, COL_EMERALD, Color.WHITE, Color.rgb(245, 250, 36), COL_RED
    };
    private static final String[] FONT_COL_NAMES = {"Amber", "Cyan", "Emerald", "White", "Yellow", "Red"};
    private static final String[] HALO_COL_NAMES = {"Cyan", "Emerald", "Amber", "Magenta", "Crimson", "White"};

    private final WitBle5Transport transport;
    private final Gl3DRenderer gl3d;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<Btn> buttons = new ArrayList<Btn>();

    private float flightFontSp = 13f;
    private int flightFontColorIdx = 0;
    private boolean paused = false;
    private float lastTouchX, lastTouchY;
    private int dragTarget = -1;

    public TelemetryOverlayView(Context ctx, WitBle5Transport transport, Gl3DRenderer gl3d) {
        super(ctx);
        this.transport = transport;
        this.gl3d = gl3d;
        dashPaint.setStyle(Paint.Style.STROKE);
        dashPaint.setPathEffect(new DashPathEffect(new float[]{8f, 6f}, 0f));
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        buttons.clear();
        c.drawColor(COL_BG);

        final float W = getWidth();
        final float H = getHeight();
        final float pad = 10f;
        final float headerH = 54f;

        ImuSample latest = transport.getStore().getLatest();
        List<ImuSample> history = transport.getStore().snapshotHistory();

        drawHeaderBar(c, new RectF(pad, pad, W - pad, pad + headerH), latest);

        float bodyTop = pad + headerH + pad;
        float bodyH = H - bodyTop - pad;

        if (gl3d.activeTab == 0) {
            float leftW = Math.max(300f, Math.min(460f, W * 0.36f));
            float h3D = bodyH * 0.54f;
            RectF card3D = new RectF(pad, bodyTop, pad + leftW, bodyTop + h3D);
            gl3d.vpDash3D[0] = card3D.left + 6; gl3d.vpDash3D[1] = card3D.top + 28;
            gl3d.vpDash3D[2] = card3D.right - 6; gl3d.vpDash3D[3] = card3D.bottom - 28;
            draw3DFrame(c, card3D, "3D ATTITUDE VISUALIZER (Drag to Orbit)", COL_CYAN,
                    String.format(Locale.US, "R:%+.1f°  P:%+.1f°  Y:%+.1f°", latest.roll, latest.pitch, latest.yaw));

            drawControls(c, new RectF(pad, card3D.bottom + pad, pad + leftW, bodyTop + bodyH), false);

            float rightL = pad + leftW + pad;
            float chartH = (bodyH - 2 * pad) / 3f;
            drawWaveform(c, new RectF(rightL, bodyTop, W - pad, bodyTop + chartH), "ACCELERATION (X/Y/Z)", "g", history, 0, 2.5f);
            drawWaveform(c, new RectF(rightL, bodyTop + chartH + pad, W - pad, bodyTop + 2 * chartH + pad), "ANGULAR VELOCITY (X/Y/Z)", "°/s", history, 1, 250f);
            drawWaveform(c, new RectF(rightL, bodyTop + 2 * (chartH + pad), W - pad, bodyTop + bodyH), "EULER ANGLES (ROLL/PITCH/YAW)", "°", history, 2, 180f);
        } else if (gl3d.activeTab == 1) {
            float chartsH = bodyH * 0.72f;
            float cw = (W - 4 * pad) / 3f;
            String[] titles = {"3D ACCELERATION (g)", "3D ANGULAR VELOCITY (°/s)", "3D EULER ANGLES (°)"};
            int[] cols = {COL_CYAN, COL_AMBER, COL_EMERALD};
            for (int i = 0; i < 3; i++) {
                float l = pad + i * (cw + pad);
                RectF cr = new RectF(l, bodyTop, l + cw, bodyTop + chartsH);
                gl3d.vpCharts3D[i][0] = cr.left + 6; gl3d.vpCharts3D[i][1] = cr.top + 28;
                gl3d.vpCharts3D[i][2] = cr.right - 6; gl3d.vpCharts3D[i][3] = cr.bottom - 28;
                String bot = i == 0 ? String.format(Locale.US, "X:%+.2f Y:%+.2f Z:%+.2f", latest.accX, latest.accY, latest.accZ)
                        : (i == 1 ? String.format(Locale.US, "X:%+.1f Y:%+.1f Z:%+.1f", latest.gyroX, latest.gyroY, latest.gyroZ)
                        : String.format(Locale.US, "R:%+.1f P:%+.1f Y:%+.1f", latest.roll, latest.pitch, latest.yaw));
                draw3DFrame(c, cr, titles[i], cols[i], bot);
            }
            drawControls(c, new RectF(pad, bodyTop + chartsH + pad, W - pad, bodyTop + bodyH), true);
        } else {
            float instrH = bodyH * 0.72f;
            float hw = (W - 3 * pad) * 0.5f;
            RectF hr = new RectF(pad, bodyTop, pad + hw, bodyTop + instrH);
            RectF cr = new RectF(pad + hw + pad, bodyTop, W - pad, bodyTop + instrH);
            gl3d.vpFlightHoriz[0] = hr.left; gl3d.vpFlightHoriz[1] = hr.top + 24;
            gl3d.vpFlightHoriz[2] = hr.right; gl3d.vpFlightHoriz[3] = hr.bottom - 6;
            gl3d.vpFlightComp[0] = cr.left; gl3d.vpFlightComp[1] = cr.top + 24;
            gl3d.vpFlightComp[2] = cr.right; gl3d.vpFlightComp[3] = cr.bottom - 6;

            drawArtificialHorizon(c, hr, latest);
            drawCompassRose(c, cr, latest);
            drawFlightControls(c, new RectF(pad, bodyTop + instrH + pad, W - pad, bodyTop + bodyH));
        }

        postInvalidateDelayed(33);
    }

    private void drawHeaderBar(Canvas c, RectF r, ImuSample s) {
        drawCard(c, r, null, COL_CYAN);
        paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        paint.setColor(COL_CYAN);
        paint.setTextSize(16f);
        c.drawText("LIUXIN KAKEUN AI Tech.", r.left + 12, r.top + 22, paint);

        paint.setTypeface(Typeface.DEFAULT);
        paint.setColor(COL_MUTED);
        paint.setTextSize(11f);
        String sub = "WT9011DCL + CAN  |  " + transport.getStatusText()
                + (s.canActive ? ("  |  CAN Frames: " + s.canFrameCount) : "");
        c.drawText(sub, r.left + 12, r.top + 42, paint);

        // Tabs
        float tx = r.left + 320f;
        drawBtn(c, "tab_0", "DASHBOARD", new RectF(tx, r.top + 10, tx + 105, r.bottom - 10), COL_CYAN, gl3d.activeTab == 0);
        drawBtn(c, "tab_1", "3D CHARTS", new RectF(tx + 112, r.top + 10, tx + 217, r.bottom - 10), COL_CYAN, gl3d.activeTab == 1);
        drawBtn(c, "tab_2", "FLIGHT",    new RectF(tx + 224, r.top + 10, tx + 310, r.bottom - 10), COL_CYAN, gl3d.activeTab == 2);

        // Metrics on right
        paint.setTypeface(Typeface.MONOSPACE);
        paint.setColor(COL_TEXT);
        paint.setTextSize(12f);
        String met = String.format(Locale.US, "%s | %.0fHz | %.1f°C | %.0f%%",
                transport.getActiveDeviceName(), transport.getPacketRateHz(), s.temperatureC, s.batteryPercent);
        c.drawText(met, r.right - 290f, r.top + 32f, paint);
    }

    private void drawCard(Canvas c, RectF r, String title, int accent) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(COL_CARD);
        c.drawRoundRect(r, 10f, 10f, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.3f);
        paint.setColor(COL_BORDER);
        c.drawRoundRect(r, 10f, 10f, paint);
        paint.setStyle(Paint.Style.FILL);
        if (title != null) {
            paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            paint.setColor(accent);
            paint.setTextSize(12.5f);
            c.drawText(title, r.left + 12f, r.top + 20f, paint);
        }
    }

    private void draw3DFrame(Canvas c, RectF r, String title, int accent, String bottomText) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.3f);
        paint.setColor(COL_BORDER);
        c.drawRoundRect(r, 10f, 10f, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        paint.setColor(accent);
        paint.setTextSize(12f);
        c.drawText(title, r.left + 10f, r.top + 20f, paint);
        paint.setTypeface(Typeface.MONOSPACE);
        paint.setColor(COL_TEXT);
        paint.setTextSize(11.5f);
        c.drawText(bottomText, r.left + 10f, r.bottom - 8f, paint);
    }

    private void drawWaveform(Canvas c, RectF r, String title, String unit, List<ImuSample> hist, int mode, float fixedRng) {
        int acc = mode == 0 ? COL_CYAN : (mode == 1 ? COL_AMBER : COL_EMERALD);
        drawCard(c, r, title, acc);
        RectF plot = new RectF(r.left + 44, r.top + 28, r.right - 12, r.bottom - 10);
        float maxAbs = fixedRng;
        for (ImuSample s : hist) {
            float a = mode == 0 ? s.accX : (mode == 1 ? s.gyroX : s.roll);
            float b = mode == 0 ? s.accY : (mode == 1 ? s.gyroY : s.pitch);
            float d = mode == 0 ? s.accZ : (mode == 1 ? s.gyroZ : s.yaw);
            maxAbs = Math.max(maxAbs, Math.max(Math.abs(a), Math.max(Math.abs(b), Math.abs(d))) * 1.1f);
        }
        dashPaint.setColor(Color.argb(120, 45, 65, 95));
        dashPaint.setStrokeWidth(1f);
        c.drawLine(plot.left, plot.centerY(), plot.right, plot.centerY(), dashPaint);

        if (hist.size() < 2) return;
        int[] chCols = {COL_CYAN, COL_EMERALD, COL_MAGENTA};
        c.save();
        c.clipRect(plot);
        for (int ch = 0; ch < 3; ch++) {
            Path path = new Path();
            for (int i = 0; i < hist.size(); i++) {
                ImuSample s = hist.get(i);
                float val = ch == 0 ? (mode == 0 ? s.accX : (mode == 1 ? s.gyroX : s.roll))
                        : (ch == 1 ? (mode == 0 ? s.accY : (mode == 1 ? s.gyroY : s.pitch))
                        : (mode == 0 ? s.accZ : (mode == 1 ? s.gyroZ : s.yaw)));
                float x = plot.left + ((float)i / (TelemetryStore.MAX_HISTORY - 1)) * plot.width();
                float y = plot.top + (0.5f - val / (2f * maxAbs)) * plot.height();
                if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2f);
            paint.setColor(chCols[ch]);
            c.drawPath(path, paint);
        }
        c.restore();
        paint.setStyle(Paint.Style.FILL);
    }

    private void drawArtificialHorizon(Canvas c, RectF r, ImuSample s) {
        drawCard(c, r, "ATTITUDE DIRECTOR INDICATOR (AUTO-SCALE)", COL_EMERALD);
        float cx = r.centerX(), cy = (r.top + 26 + r.bottom) * 0.5f;
        float outerR = Math.min(r.width(), r.height() - 32) * 0.44f;
        if (outerR < 20) return;
        float innerR = outerR * 0.78f;

        int fCol = FLIGHT_PALETTE[flightFontColorIdx % 6];
        paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        paint.setTextSize(flightFontSp);

        // Outer angular degree scale
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.rgb(15, 20, 28));
        c.drawCircle(cx, cy, outerR, paint);
        for (int deg = -180; deg < 180; deg += 15) {
            double a = Math.toRadians(deg - 90);
            boolean maj = (deg % 30 == 0);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(maj ? 2f : 1f);
            paint.setColor(maj ? Color.WHITE : COL_MUTED);
            c.drawLine(cx + (innerR + 2) * (float)Math.cos(a), cy + (innerR + 2) * (float)Math.sin(a),
                       cx + (innerR + (maj ? 10 : 6)) * (float)Math.cos(a), cy + (innerR + (maj ? 10 : 6)) * (float)Math.sin(a), paint);
            if (maj) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(deg == 0 ? COL_AMBER : fCol);
                float rt = innerR + (outerR - innerR) * 0.65f;
                c.drawText(String.valueOf(deg), cx + rt * (float)Math.cos(a) - 10, cy + rt * (float)Math.sin(a) + 4, paint);
            }
        }

        // Clipped sky/ground + auto-scaling pitch ladder
        c.save();
        Path clip = new Path();
        clip.addCircle(cx, cy, innerR, Path.Direction.CW);
        c.clipPath(clip);
        c.rotate(-s.roll, cx, cy);

        float absP = Math.abs(s.pitch);
        float span = absP < 18f ? 25f : (absP < 42f ? 50f : 85f);
        int step = absP < 18f ? 5 : (absP < 42f ? 10 : 15);
        float pxPerDeg = innerR / span;
        float off = Math.max(-85f, Math.min(85f, s.pitch)) * pxPerDeg;

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.rgb(36, 118, 214));
        c.drawRect(cx - innerR * 2, cy - innerR * 3 + off, cx + innerR * 2, cy + off, paint);
        paint.setColor(Color.rgb(112, 74, 30));
        c.drawRect(cx - innerR * 2, cy + off, cx + innerR * 2, cy + innerR * 3 + off, paint);
        paint.setColor(Color.WHITE);
        paint.setStrokeWidth(2f);
        c.drawLine(cx - innerR * 2, cy + off, cx + innerR * 2, cy + off, paint);

        for (int d = -(int)span; d <= (int)span; d += step) {
            if (d == 0) continue;
            float py = cy + off - d * pxPerDeg;
            float hw = innerR * 0.28f;
            paint.setColor(Color.WHITE);
            paint.setStrokeWidth(1.6f);
            c.drawLine(cx - hw, py, cx - 10, py, paint);
            c.drawLine(cx + 10, py, cx + hw, py, paint);
            paint.setColor(fCol);
            c.drawText(String.valueOf(Math.abs(d)), cx - hw - 24, py + 4, paint);
            c.drawText(String.valueOf(Math.abs(d)), cx + hw + 6, py + 4, paint);
        }
        c.restore();

        // Fixed military boresight -v-
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3f);
        paint.setColor(Color.rgb(245, 250, 36));
        c.drawLine(cx - 22, cy, cx - 8, cy, paint);
        c.drawLine(cx - 8, cy, cx, cy + 7, paint);
        c.drawLine(cx, cy + 7, cx + 8, cy, paint);
        c.drawLine(cx + 8, cy, cx + 22, cy, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(fCol);
        c.drawText(String.format(Locale.US, "P %+.1f°", s.pitch), r.left + 12, r.bottom - 10, paint);
        c.drawText(String.format(Locale.US, "R %+.1f°", s.roll), r.right - 95, r.bottom - 10, paint);
    }

    private void drawCompassRose(Canvas c, RectF r, ImuSample s) {
        drawCard(c, r, "HEADING COMPASS (YAW)", COL_CYAN);
        float cx = r.centerX(), cy = (r.top + 32 + r.bottom) * 0.5f;
        float rad = Math.min(r.width(), r.height() - 44) * 0.43f;
        if (rad < 20) return;

        int fCol = FLIGHT_PALETTE[flightFontColorIdx % 6];
        paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        paint.setTextSize(flightFontSp);

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.rgb(20, 23, 28));
        c.drawCircle(cx, cy, rad, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(COL_BORDER);
        paint.setStrokeWidth(2f);
        c.drawCircle(cx, cy, rad, paint);

        c.save();
        c.rotate(-s.yaw, cx, cy);
        for (int deg = -180; deg < 180; deg += 15) {
            double a = Math.toRadians(deg - 90);
            boolean maj = (deg % 30 == 0);
            paint.setColor(Color.WHITE);
            paint.setStrokeWidth(maj ? 2f : 1f);
            c.drawLine(cx + rad * 0.78f * (float)Math.cos(a), cy + rad * 0.78f * (float)Math.sin(a),
                       cx + rad * 0.88f * (float)Math.cos(a), cy + rad * 0.88f * (float)Math.sin(a), paint);
            if (maj) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(fCol);
                c.drawText(String.valueOf(deg), cx + rad * 0.65f * (float)Math.cos(a) - 12, cy + rad * 0.65f * (float)Math.sin(a) + 4, paint);
                paint.setStyle(Paint.Style.STROKE);
            }
            if (deg % 90 == 0) {
                String card = deg == 0 ? "N" : (deg == 90 ? "E" : (deg == -90 ? "W" : "S"));
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(COL_AMBER);
                c.drawText(card, cx + rad * 0.48f * (float)Math.cos(a) - 5, cy + rad * 0.48f * (float)Math.sin(a) + 5, paint);
                paint.setStyle(Paint.Style.STROKE);
            }
        }
        // Center aircraft silhouette
        paint.setColor(Color.rgb(86, 166, 200));
        paint.setStrokeWidth(4.5f);
        float sc = rad * 0.014f;
        c.drawLine(cx, cy - 26 * sc, cx, cy + 18 * sc, paint);
        c.drawLine(cx, cy - 5 * sc, cx - 20 * sc, cy + 6 * sc, paint);
        c.drawLine(cx, cy - 5 * sc, cx + 20 * sc, cy + 6 * sc, paint);
        c.restore();

        // Red Arrow Indicator
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(COL_RED);
        Path arrow = new Path();
        arrow.moveTo(cx, cy - rad * 0.76f);
        arrow.lineTo(cx - 8, cy - rad * 0.98f);
        arrow.lineTo(cx + 8, cy - rad * 0.98f);
        arrow.close();
        c.drawPath(arrow, paint);

        // Digital Yaw Readout
        float hdg = (s.yaw + 360f) % 360f;
        paint.setColor(fCol);
        c.drawText(String.format(Locale.US, "YAW %+.1f° (HDG %05.1f°)", s.yaw, hdg), r.right - 220, r.top + 20, paint);
    }

    private void drawControls(Canvas c, RectF r, boolean wide) {
        drawCard(c, r, "BLE / CAN / DEMO CONTROLS", COL_AMBER);
        float x0 = r.left + 10, y0 = r.top + 28, w = r.width() - 20, bh = 30, gap = 6;
        if (wide) {
            float bw = (w - 5 * gap) / 6f;
            drawBtn(c, "rescan", "Rescan BLE", new RectF(x0, y0, x0 + bw, y0 + bh), COL_CYAN, false);
            drawBtn(c, "demo", "Demo Mode", new RectF(x0 + bw + gap, y0, x0 + 2 * bw + gap, y0 + bh), COL_VIOLET, transport.isDemoMode());
            drawBtn(c, "reset3d", "Reset 3D", new RectF(x0 + 2 * (bw + gap), y0, x0 + 3 * bw + 2 * gap, y0 + bh), COL_EMERALD, false);
            drawBtn(c, "acccal", "Accel Cal", new RectF(x0 + 3 * (bw + gap), y0, x0 + 4 * bw + 3 * gap, y0 + bh), COL_CYAN, false);
            drawBtn(c, "zeroyaw", "Zero Yaw", new RectF(x0 + 4 * (bw + gap), y0, x0 + 5 * bw + 4 * gap, y0 + bh), COL_MAGENTA, false);
            drawBtn(c, "r50", "50 Hz", new RectF(x0 + 5 * (bw + gap), y0, x0 + w, y0 + bh), COL_AMBER, false);
        } else {
            float bw = (w - 2 * gap) / 3f;
            drawBtn(c, "rescan", "Rescan BLE", new RectF(x0, y0, x0 + bw, y0 + bh), COL_CYAN, false);
            drawBtn(c, "demo", "Demo Mode", new RectF(x0 + bw + gap, y0, x0 + 2 * bw + gap, y0 + bh), COL_VIOLET, transport.isDemoMode());
            drawBtn(c, "reset3d", "Reset 3D", new RectF(x0 + 2 * (bw + gap), y0, x0 + w, y0 + bh), COL_EMERALD, false);
            y0 += bh + gap;
            drawBtn(c, "acccal", "Accel Cal", new RectF(x0, y0, x0 + bw, y0 + bh), COL_CYAN, false);
            drawBtn(c, "zeroyaw", "Zero Yaw", new RectF(x0 + bw + gap, y0, x0 + 2 * bw + gap, y0 + bh), COL_MAGENTA, false);
            drawBtn(c, "r50", "50 Hz", new RectF(x0 + 2 * (bw + gap), y0, x0 + w, y0 + bh), COL_AMBER, false);
        }
    }

    private void drawFlightControls(Canvas c, RectF r) {
        drawCard(c, r, "LIUXIN KAKEUN AI Tech. | BOLD FONT & 3D HALO CONTROLS", COL_AMBER);
        float x0 = r.left + 10, y0 = r.top + 26, w = r.width() - 20, bh = 28, gap = 6;
        float bw8 = (w - 7 * gap) / 8f;
        drawBtn(c, "rescan", "Rescan", new RectF(x0, y0, x0 + bw8, y0 + bh), COL_CYAN, false);
        drawBtn(c, "demo", "Demo", new RectF(x0 + bw8 + gap, y0, x0 + 2*bw8 + gap, y0 + bh), COL_VIOLET, transport.isDemoMode());
        drawBtn(c, "font_dec", "Font-", new RectF(x0 + 2*(bw8 + gap), y0, x0 + 3*bw8 + 2*gap, y0 + bh), COL_CYAN, false);
        drawBtn(c, "font_inc", String.format(Locale.US, "F:%.0f+", flightFontSp), new RectF(x0 + 3*(bw8 + gap), y0, x0 + 4*bw8 + 3*gap, y0 + bh), COL_CYAN, false);
        drawBtn(c, "font_col", FONT_COL_NAMES[flightFontColorIdx % 6], new RectF(x0 + 4*(bw8 + gap), y0, x0 + 5*bw8 + 4*gap, y0 + bh), COL_AMBER, true);
        drawBtn(c, "halo_w", String.format(Locale.US, "W:%.1fx", gl3d.haloWidth), new RectF(x0 + 5*(bw8 + gap), y0, x0 + 6*bw8 + 5*gap, y0 + bh), COL_CYAN, false);
        drawBtn(c, "halo_l", String.format(Locale.US, "L:%.0f°", gl3d.haloLightAngle), new RectF(x0 + 6*(bw8 + gap), y0, x0 + 7*bw8 + 6*gap, y0 + bh), COL_AMBER, false);
        String dir = gl3d.haloDir == 1 ? "CW" : (gl3d.haloDir == -1 ? "CCW" : "Stat");
        drawBtn(c, "halo_d", "Dir:" + dir, new RectF(x0 + 7*(bw8 + gap), y0, x0 + w, y0 + bh), COL_EMERALD, gl3d.haloDir != 0);

        y0 += bh + gap;
        float bw4 = (w - 3 * gap) / 4f;
        drawBtn(c, "halo_col", "Halo: " + HALO_COL_NAMES[gl3d.haloColorIdx % 6], new RectF(x0, y0, x0 + bw4, y0 + bh), COL_VIOLET, true);
        drawBtn(c, "halo_sz", String.format(Locale.US, "Size: %.2fx", gl3d.haloScale), new RectF(x0 + bw4 + gap, y0, x0 + 2*bw4 + gap, y0 + bh), COL_CYAN, false);
        drawBtn(c, "halo_al", String.format(Locale.US, "Alpha: %.0f%%", gl3d.haloAlpha * 100), new RectF(x0 + 2*(bw4 + gap), y0, x0 + 3*bw4 + 2*gap, y0 + bh), COL_MAGENTA, false);
        drawBtn(c, "zeroyaw", "Zero Yaw", new RectF(x0 + 3*(bw4 + gap), y0, x0 + w, y0 + bh), COL_EMERALD, false);
    }

    private void drawBtn(Canvas c, String id, String label, RectF r, int acc, boolean active) {
        buttons.add(new Btn(id, label, r, acc, active));
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(active ? Color.argb(70, Color.red(acc), Color.green(acc), Color.blue(acc))
                              : Color.argb(215, 25, 36, 56));
        c.drawRoundRect(r, 6f, 6f, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.2f);
        paint.setColor(active ? acc : COL_BORDER);
        c.drawRoundRect(r, 6f, 6f, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        paint.setColor(active ? acc : COL_TEXT);
        paint.setTextSize(11.5f);
        c.drawText(label, r.left + 8f, r.centerY() + 4f, paint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        if (e.getAction() == MotionEvent.ACTION_DOWN) {
            for (Btn b : buttons) {
                if (b.rect.contains(x, y)) {
                    handleBtn(b.id);
                    return true;
                }
            }
            lastTouchX = x; lastTouchY = y;
            dragTarget = gl3d.activeTab == 0 ? 0 : (gl3d.activeTab == 1 ? 1 : -1);
            return true;
        } else if (e.getAction() == MotionEvent.ACTION_MOVE && dragTarget >= 0) {
            float dx = x - lastTouchX, dy = y - lastTouchY;
            lastTouchX = x; lastTouchY = y;
            if (dragTarget == 0) {
                gl3d.camYaw += dx * 0.008f;
                gl3d.camPitch = Math.max(-1.3f, Math.min(1.3f, gl3d.camPitch + dy * 0.008f));
            } else {
                for (int i = 0; i < 3; i++) {
                    gl3d.chartYaw[i] += dx * 0.008f;
                    gl3d.chartPitch[i] = Math.max(-1.3f, Math.min(1.3f, gl3d.chartPitch[i] + dy * 0.008f));
                }
            }
            return true;
        }
        return super.onTouchEvent(e);
    }

    private void handleBtn(String id) {
        if ("tab_0".equals(id)) gl3d.activeTab = 0;
        else if ("tab_1".equals(id)) gl3d.activeTab = 1;
        else if ("tab_2".equals(id)) gl3d.activeTab = 2;
        else if ("rescan".equals(id)) transport.rescan();
        else if ("demo".equals(id)) transport.setDemoMode(!transport.isDemoMode());
        else if ("reset3d".equals(id)) {
            gl3d.camYaw = 0.65f; gl3d.camPitch = 0.42f;
            for (int i = 0; i < 3; i++) { gl3d.chartYaw[i] = 0.68f; gl3d.chartPitch[i] = 0.42f; }
        }
        else if ("acccal".equals(id)) transport.sendAccelCal();
        else if ("zeroyaw".equals(id)) transport.sendZeroYaw();
        else if ("r50".equals(id)) transport.sendReturnRate((byte)0x08);
        else if ("font_dec".equals(id)) flightFontSp = Math.max(10f, flightFontSp - 1f);
        else if ("font_inc".equals(id)) flightFontSp = Math.min(20f, flightFontSp + 1f);
        else if ("font_col".equals(id)) flightFontColorIdx = (flightFontColorIdx + 1) % 6;
        else if ("halo_w".equals(id)) { gl3d.haloWidth += 0.25f; if (gl3d.haloWidth > 2.25f) gl3d.haloWidth = 0.5f; }
        else if ("halo_l".equals(id)) gl3d.haloLightAngle = (gl3d.haloLightAngle + 45f) % 360f;
        else if ("halo_d".equals(id)) gl3d.haloDir = (gl3d.haloDir == 1) ? -1 : (gl3d.haloDir == -1 ? 0 : 1);
        else if ("halo_col".equals(id)) gl3d.haloColorIdx = (gl3d.haloColorIdx + 1) % 6;
        else if ("halo_sz".equals(id)) { gl3d.haloScale += 0.1f; if (gl3d.haloScale > 1.35f) gl3d.haloScale = 0.75f; }
        else if ("halo_al".equals(id)) { gl3d.haloAlpha += 0.15f; if (gl3d.haloAlpha > 1.0f) gl3d.haloAlpha = 0.25f; }
    }
}
