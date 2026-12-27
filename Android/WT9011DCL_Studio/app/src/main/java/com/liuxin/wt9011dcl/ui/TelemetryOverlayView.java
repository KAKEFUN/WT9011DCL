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
import com.liuxin.wt9011dcl.transport.BuiltInImuSource;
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
    private static final String[] THEME_NAMES = {"深色", "浅色", "中灰", "沉浸"};

    private int colCard() {
        int m = gl3d.themeMode;
        if (m == 1) return Color.argb(242, 255, 255, 255);
        if (m == 2) return Color.argb(235, 74, 81, 93);
        if (m == 3) return Color.argb(105, 255, 255, 255);
        return COL_CARD;
    }

    private int colBorder() {
        int m = gl3d.themeMode;
        if (m == 1) return Color.argb(200, 195, 208, 226);
        if (m == 2) return Color.argb(210, 118, 128, 145);
        if (m == 3) return Color.argb(50, 185, 196, 212);
        return COL_BORDER;
    }

    private int colText() {
        int m = gl3d.themeMode;
        if (m == 1) return Color.rgb(24, 34, 52);
        if (m == 2) return Color.rgb(242, 245, 250);
        if (m == 3) return Color.argb(155, 75, 90, 115);
        return COL_TEXT;
    }

    private int colMuted() {
        int m = gl3d.themeMode;
        if (m == 1) return Color.rgb(96, 112, 136);
        if (m == 2) return Color.rgb(192, 202, 218);
        if (m == 3) return Color.argb(110, 120, 135, 155);
        return COL_MUTED;
    }

    private int colBtnBg() {
        int m = gl3d.themeMode;
        if (m == 1) return Color.argb(235, 232, 238, 248);
        if (m == 2) return Color.argb(225, 92, 100, 114);
        if (m == 3) return Color.argb(72, 228, 234, 244);
        return Color.argb(215, 25, 36, 56);
    }

    private int colAccentText(int acc) {
        int m = gl3d.themeMode;
        if (m == 3) return Color.argb(165, Color.red(acc) / 2, Color.green(acc) / 2, Color.blue(acc) / 2);
        if (m == 1) {
            if (acc == COL_CYAN) return Color.rgb(0, 135, 175);
            if (acc == COL_AMBER) return Color.rgb(195, 120, 10);
            if (acc == COL_EMERALD) return Color.rgb(12, 155, 98);
        }
        return acc;
    }

    private final WitBle5Transport transport;
    private final Gl3DRenderer gl3d;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<Btn> buttons = new ArrayList<Btn>();

    private static final float[] ZOOM_LEVELS = {1.0f, 2.0f, 4.0f, 8.0f, 12.0f, 0.5f};

    private float flightFontSp = 13f;
    private int flightFontColorIdx = 0;
    private int zoomIdx = 0;
    private boolean paused = false;
    private ImuSample frozenLatest = new ImuSample();
    private List<ImuSample> frozenHistory = new ArrayList<ImuSample>();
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

        final float W = getWidth();
        final float H = getHeight();
        if (W <= 0 || H <= 0) {
            postInvalidateDelayed(33);
            return;
        }
        final float s = Math.max(0.68f, Math.min(1.6f, Math.min(W / 1024f, H / 600f)));
        final float pad = 8f * s;
        final float headerH = 66f * s;

        ImuSample latest;
        List<ImuSample> history;
        if (paused) {
            latest = frozenLatest;
            history = frozenHistory;
        } else {
            latest = transport.getStore().getLatest();
            history = transport.getStore().snapshotHistory();
            frozenLatest = latest;
            frozenHistory = history;
        }

        drawHeaderBar(c, new RectF(pad, pad, W - pad, pad + headerH), latest, s);

        float bodyTop = pad + headerH + pad;
        float bodyH = H - bodyTop - pad;

        if (gl3d.activeTab == 0) {
            float leftW = Math.max(240f * s, Math.min(440f * s, W * 0.37f));
            float ctrlH = Math.max(112f * s, bodyH * 0.36f);
            float h3D = Math.max(100f * s, bodyH - ctrlH - pad);
            RectF card3D = new RectF(pad, bodyTop, pad + leftW, bodyTop + h3D);
            gl3d.vpDash3D[0] = card3D.left + 6; gl3d.vpDash3D[1] = card3D.top + 26 * s;
            gl3d.vpDash3D[2] = card3D.right - 6; gl3d.vpDash3D[3] = card3D.bottom - 24 * s;
            draw3DFrame(c, card3D, "3D ATTITUDE (Drag)", COL_CYAN,
                    String.format(Locale.US, "R:%+d° P:%+d° Y:%+d°",
                            Math.round(latest.roll), Math.round(latest.pitch), Math.round(latest.yaw)), s, false);

            drawControls(c, new RectF(pad, card3D.bottom + pad, pad + leftW, bodyTop + bodyH), false, s);

            float rightL = pad + leftW + pad;
            float chartH = (bodyH - 2 * pad) / 3f;
            drawWaveform(c, new RectF(rightL, bodyTop, W - pad, bodyTop + chartH), "ACCELERATION (X/Y/Z)", "g", history, latest, 0, 2.5f, s);
            drawWaveform(c, new RectF(rightL, bodyTop + chartH + pad, W - pad, bodyTop + 2 * chartH + pad), "ANGULAR VELOCITY (X/Y/Z)", "°/s", history, latest, 1, 250f, s);
            drawWaveform(c, new RectF(rightL, bodyTop + 2 * (chartH + pad), W - pad, bodyTop + bodyH), "EULER ANGLES (ROLL/PITCH/YAW)", "°", history, latest, 2, 180f, s);
        } else if (gl3d.activeTab == 1) {
            float ctrlH = Math.max(82f * s, bodyH * 0.24f);
            float chartsH = Math.max(120f * s, bodyH - ctrlH - pad);
            float cw = (W - 4 * pad) / 3f;
            String[] titles = {"3D ACCEL (g)", "3D GYRO (°/s)", "3D EULER (°)"};
            int[] cols = {COL_CYAN, COL_AMBER, COL_EMERALD};
            for (int i = 0; i < 3; i++) {
                float l = pad + i * (cw + pad);
                RectF cr = new RectF(l, bodyTop, l + cw, bodyTop + chartsH);
                gl3d.vpCharts3D[i][0] = cr.left + 6; gl3d.vpCharts3D[i][1] = cr.top + 26 * s;
                gl3d.vpCharts3D[i][2] = cr.right - 6; gl3d.vpCharts3D[i][3] = cr.bottom - 24 * s;
                String bot = i == 0 ? String.format(Locale.US, "X:%d Y:%d Z:%d (x100)", Math.round(latest.accX * 100), Math.round(latest.accY * 100), Math.round(latest.accZ * 100))
                        : (i == 1 ? String.format(Locale.US, "X:%+d Y:%+d Z:%+d", Math.round(latest.gyroX), Math.round(latest.gyroY), Math.round(latest.gyroZ))
                        : String.format(Locale.US, "R:%+d P:%+d Y:%+d", Math.round(latest.roll), Math.round(latest.pitch), Math.round(latest.yaw)));
                draw3DFrame(c, cr, titles[i], cols[i], bot, s, true);
            }
            drawControls(c, new RectF(pad, bodyTop + chartsH + pad, W - pad, bodyTop + bodyH), true, s);
        } else if (gl3d.activeTab == 2) {
            float ctrlH = Math.max(106f * s, bodyH * 0.28f);
            float instrH = Math.max(140f * s, bodyH - ctrlH - pad);
            float hw = (W - 3 * pad) * 0.5f;
            RectF hr = new RectF(pad, bodyTop, pad + hw, bodyTop + instrH);
            RectF cr = new RectF(pad + hw + pad, bodyTop, W - pad, bodyTop + instrH);
            gl3d.vpFlightHoriz[0] = hr.left; gl3d.vpFlightHoriz[1] = hr.top + 24 * s;
            gl3d.vpFlightHoriz[2] = hr.right; gl3d.vpFlightHoriz[3] = hr.bottom - 6;
            gl3d.vpFlightComp[0] = cr.left; gl3d.vpFlightComp[1] = cr.top + 24 * s;
            gl3d.vpFlightComp[2] = cr.right; gl3d.vpFlightComp[3] = cr.bottom - 6;

            drawArtificialHorizon(c, hr, latest, s);
            drawCompassRose(c, cr, latest, s);
            drawFlightControls(c, new RectF(pad, bodyTop + instrH + pad, W - pad, bodyTop + bodyH), s);
        } else if (gl3d.activeTab == 3) {
            drawRecordPage(c, new RectF(pad, bodyTop, W - pad, bodyTop + bodyH), latest, s);
        } else if (gl3d.activeTab == 4) {
            drawSettingsPage(c, new RectF(pad, bodyTop, W - pad, bodyTop + bodyH), latest, s);
        } else {
            drawBuiltInPage(c, new RectF(pad, bodyTop, W - pad, bodyTop + bodyH), latest, s);
        }

        postInvalidateDelayed(33);
    }

    private void drawHeaderBar(Canvas c, RectF r, ImuSample s, float sc) {
        drawCard(c, r, null, COL_CYAN, sc);
        paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        paint.setColor(colAccentText(COL_CYAN));
        paint.setTextSize(15.5f * sc);
        paint.setTextAlign(Paint.Align.LEFT);
        c.drawText("LIUXIN KAKEUN AI Tech.", r.left + 10 * sc, r.top + 24 * sc, paint);

        // 6 Tabs right-aligned in Row 1
        float tabGap = 4f * sc;
        float maxTabsW = r.width() * 0.68f;
        float tabW = Math.min(82f * sc, (maxTabsW - 5 * tabGap) / 6f);
        float tabsTotalW = tabW * 6f + tabGap * 5f;
        float tx = r.right - 10 * sc - tabsTotalW;
        float ty1 = r.top + 6f * sc;
        float ty2 = r.top + 34f * sc;
        String[] tabLabels = {"DASHBOARD", "3D CHARTS", "FLIGHT", "RECORD", "SETTINGS", "内置"};
        for (int i = 0; i < 6; i++) {
            float l = tx + i * (tabW + tabGap);
            int acc = i == 3 ? COL_RED : (i == 4 ? COL_VIOLET : (i == 5 ? COL_EMERALD : COL_CYAN));
            drawBtn(c, "tab_" + i, tabLabels[i], new RectF(l, ty1, l + tabW, ty2), acc, gl3d.activeTab == i, sc);
        }

        // Row 2: status left, metrics right
        paint.setTypeface(Typeface.DEFAULT);
        paint.setColor(colMuted());
        paint.setTextSize(11f * sc);
        String canPart = s.canActive ? (" | CAN:" + s.canFrameCount + " [" + transport.getLastCanHex() + "]") : "";
        String sub = "WT9011DCL | " + transport.getStatusText() + canPart;
        c.drawText(sub, r.left + 10 * sc, r.bottom - 10 * sc, paint);

        paint.setTypeface(Typeface.MONOSPACE);
        paint.setColor(colText());
        paint.setTextSize(11.5f * sc);
        paint.setTextAlign(Paint.Align.RIGHT);
        String met = String.format(Locale.US, "%s | %.0fHz | %.1f°C | %.0f%%",
                transport.getActiveDeviceName(), transport.getPacketRateHz(), s.temperatureC, s.batteryPercent);
        c.drawText(met, r.right - 10 * sc, r.bottom - 10 * sc, paint);
        paint.setTextAlign(Paint.Align.LEFT);
    }

    private void drawCard(Canvas c, RectF r, String title, int accent, float sc) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(colCard());
        c.drawRoundRect(r, 8f * sc, 8f * sc, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.3f);
        paint.setColor(colBorder());
        c.drawRoundRect(r, 8f * sc, 8f * sc, paint);
        paint.setStyle(Paint.Style.FILL);
        if (title != null) {
            paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            paint.setColor(colAccentText(accent));
            paint.setTextSize(12f * sc);
            c.drawText(title, r.left + 10f * sc, r.top + 18f * sc, paint);
        }
    }

    private void draw3DFrame(Canvas c, RectF r, String title, int accent, String bottomText, float sc, boolean redInt) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.3f);
        paint.setColor(colBorder());
        c.drawRoundRect(r, 8f * sc, 8f * sc, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        paint.setColor(colAccentText(accent));
        paint.setTextSize(11.5f * sc);
        c.drawText(title, r.left + 8f * sc, r.top + 18f * sc, paint);
        paint.setTypeface(Typeface.create(Typeface.MONOSPACE, redInt ? Typeface.BOLD : Typeface.NORMAL));
        paint.setColor(redInt ? COL_RED : colText());
        paint.setTextSize(11f * sc);
        c.drawText(bottomText, r.left + 8f * sc, r.bottom - 7f * sc, paint);
    }

    private void drawWaveform(Canvas c, RectF r, String title, String unit, List<ImuSample> hist, ImuSample latest, int mode, float fixedRng, float sc) {
        int acc = mode == 0 ? COL_CYAN : (mode == 1 ? COL_AMBER : COL_EMERALD);
        float z = ZOOM_LEVELS[zoomIdx];
        float maxAbs = fixedRng / z;
        String zTag = z < 1f ? "0.5x" : String.format(Locale.US, "%.0fx", z);
        drawCard(c, r, title, acc, sc);

        // Chart integer values highlighted in RED
        float vx = mode == 0 ? latest.accX : (mode == 1 ? latest.gyroX : latest.roll);
        float vy = mode == 0 ? latest.accY : (mode == 1 ? latest.gyroY : latest.pitch);
        float vz = mode == 0 ? latest.accZ : (mode == 1 ? latest.gyroZ : latest.yaw);
        String intValStr = mode == 0
                ? String.format(Locale.US, "[%d,%d,%d]g ±%.2g%s (%s)", Math.round(vx), Math.round(vy), Math.round(vz), maxAbs, unit, zTag)
                : String.format(Locale.US, "[%+d,%+d,%+d]%s ±%d (%s)", Math.round(vx), Math.round(vy), Math.round(vz), unit, Math.round(maxAbs), zTag);
        paint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        paint.setColor(COL_RED);
        paint.setTextSize(10.5f * sc);
        paint.setTextAlign(Paint.Align.RIGHT);
        c.drawText(intValStr, r.right - 10 * sc, r.top + 18 * sc, paint);
        paint.setTextAlign(Paint.Align.LEFT);

        RectF plot = new RectF(r.left + 36 * sc, r.top + 24 * sc, r.right - 10 * sc, r.bottom - 8 * sc);
        // Integer Y-axis scale ticks in RED
        paint.setTextSize(9.5f * sc);
        paint.setColor(COL_RED);
        c.drawText("+" + Math.round(maxAbs), r.left + 6 * sc, plot.top + 9 * sc, paint);
        c.drawText("0", r.left + 12 * sc, plot.centerY() + 3 * sc, paint);
        c.drawText("-" + Math.round(maxAbs), r.left + 6 * sc, plot.bottom - 2 * sc, paint);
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

    private void drawArtificialHorizon(Canvas c, RectF r, ImuSample s, float sc) {
        draw3DFrame(c, r, "ATTITUDE DIRECTOR INDICATOR (AUTO-SCALE)", COL_EMERALD, "", sc, false);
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

    private void drawCompassRose(Canvas c, RectF r, ImuSample s, float sc) {
        draw3DFrame(c, r, "HEADING COMPASS (YAW)", COL_CYAN, "", sc, false);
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
        float acSc = rad * 0.014f;
        c.drawLine(cx, cy - 26 * acSc, cx, cy + 18 * acSc, paint);
        c.drawLine(cx, cy - 5 * acSc, cx - 20 * acSc, cy + 6 * acSc, paint);
        c.drawLine(cx, cy - 5 * acSc, cx + 20 * acSc, cy + 6 * acSc, paint);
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
        paint.setTextAlign(Paint.Align.RIGHT);
        c.drawText(String.format(Locale.US, "YAW %+.1f° (HDG %05.1f°)", s.yaw, hdg), r.right - 10 * sc, r.top + 18 * sc, paint);
        paint.setTextAlign(Paint.Align.LEFT);
    }

    private void drawControls(Canvas c, RectF r, boolean wide, float sc) {
        drawCard(c, r, "VIEW & TRANSPORT CONTROLS", COL_AMBER, sc);
        float x0 = r.left + 8 * sc, y0 = r.top + 24 * sc, w = r.width() - 16 * sc, gap = 5 * sc;
        float diagH = 18f * sc;
        float availH = Math.max(24 * sc, r.bottom - y0 - diagH - 6 * sc);
        float z = ZOOM_LEVELS[zoomIdx];
        String zoomLbl = z < 1f ? "Zoom:0.5x" : String.format(Locale.US, "Zoom:%.0fx", z);
        String pauseLbl = paused ? "Resume" : "Pause";

        if (wide) {
            float bh = Math.min(34f * sc, availH);
            float bw = (w - 5 * gap) / 6f;
            drawBtn(c, "rescan", "Rescan BLE", new RectF(x0, y0, x0 + bw, y0 + bh), COL_CYAN, false, sc);
            drawBtn(c, "rel_bt", "Release BT", new RectF(x0 + bw + gap, y0, x0 + 2 * bw + gap, y0 + bh), COL_RED, false, sc);
            drawBtn(c, "pause", pauseLbl, new RectF(x0 + 2 * (bw + gap), y0, x0 + 3 * bw + 2 * gap, y0 + bh), COL_AMBER, paused, sc);
            drawBtn(c, "zoom", zoomLbl, new RectF(x0 + 3 * (bw + gap), y0, x0 + 4 * bw + 3 * gap, y0 + bh), COL_CYAN, z != 1f, sc);
            drawBtn(c, "demo", "Demo Mode", new RectF(x0 + 4 * (bw + gap), y0, x0 + 5 * bw + 4 * gap, y0 + bh), COL_VIOLET, transport.isDemoMode(), sc);
            drawBtn(c, "reset3d", "Reset 3D", new RectF(x0 + 5 * (bw + gap), y0, x0 + w, y0 + bh), COL_EMERALD, false, sc);
        } else {
            float bh = Math.min(32f * sc, (availH - gap) / 2f);
            float bw = (w - 2 * gap) / 3f;
            drawBtn(c, "rescan", "Rescan BLE", new RectF(x0, y0, x0 + bw, y0 + bh), COL_CYAN, false, sc);
            drawBtn(c, "rel_bt", "Release BT", new RectF(x0 + bw + gap, y0, x0 + 2 * bw + gap, y0 + bh), COL_RED, false, sc);
            drawBtn(c, "pause", pauseLbl, new RectF(x0 + 2 * (bw + gap), y0, x0 + w, y0 + bh), COL_AMBER, paused, sc);
            y0 += bh + gap;
            drawBtn(c, "zoom", zoomLbl, new RectF(x0, y0, x0 + bw, y0 + bh), COL_CYAN, z != 1f, sc);
            drawBtn(c, "demo", "Demo Mode", new RectF(x0 + bw + gap, y0, x0 + 2 * bw + gap, y0 + bh), COL_VIOLET, transport.isDemoMode(), sc);
            drawBtn(c, "reset3d", "Reset 3D", new RectF(x0 + 2 * (bw + gap), y0, x0 + w, y0 + bh), COL_EMERALD, false, sc);
        }
        paint.setTypeface(Typeface.MONOSPACE);
        paint.setColor(colMuted());
        paint.setTextSize(10f * sc);
        c.drawText(transport.getDiagText(), x0, r.bottom - 7f * sc, paint);
    }

    private void drawRecordPage(Canvas c, RectF r, ImuSample s, float sc) {
        drawCard(c, r, "PER-AXIS DATA RECORDING (STEP 1: SELECT AXES -> STEP 2: RECORD CSV)", COL_RED, sc);
        float pad = 10f * sc;
        float x0 = r.left + pad, y0 = r.top + 30 * sc, w = r.width() - 2 * pad;
        float botBarH = 44f * sc;
        float infoH = 26f * sc;
        float gridH = Math.max(120f * sc, r.bottom - y0 - botBarH - infoH - 2 * pad);

        String[] names = {"Acc X (g)", "Acc Y (g)", "Acc Z (g)", "Gyro X (°/s)", "Gyro Y (°/s)", "Gyro Z (°/s)", "Roll (°)", "Pitch (°)", "Yaw (°)"};
        String[] files = {"acc_x.csv", "acc_y.csv", "acc_z.csv", "gyro_x.csv", "gyro_y.csv", "gyro_z.csv", "angle_roll.csv", "angle_pitch.csv", "angle_yaw.csv"};
        float[] vals = {s.accX, s.accY, s.accZ, s.gyroX, s.gyroY, s.gyroZ, s.roll, s.pitch, s.yaw};
        int[] cols = {COL_CYAN, COL_CYAN, COL_CYAN, COL_AMBER, COL_AMBER, COL_AMBER, COL_EMERALD, COL_EMERALD, COL_EMERALD};

        float cw = (w - 2 * pad) / 3f;
        float ch = (gridH - 2 * pad) / 3f;
        for (int i = 0; i < 9; i++) {
            int row = i / 3, col = i % 3;
            RectF cr = new RectF(x0 + col * (cw + pad), y0 + row * (ch + pad), x0 + col * (cw + pad) + cw, y0 + row * (ch + pad) + ch);
            boolean en = transport.isAxisEnabled(i);
            String lbl = (en ? "[✓] " : "[  ] ") + names[i] + "  (" + Math.round(vals[i]) + ")";
            drawBtn(c, "axis_" + i, lbl, cr, cols[i], en, sc);
            paint.setTypeface(Typeface.MONOSPACE);
            paint.setColor(colMuted());
            paint.setTextSize(9.5f * sc);
            paint.setTextAlign(Paint.Align.CENTER);
            c.drawText(files[i], cr.centerX(), cr.bottom - 6f * sc, paint);
            paint.setTextAlign(Paint.Align.LEFT);
        }

        float by = y0 + gridH + pad;
        float bw = (w - 4 * pad) / 5f;
        drawBtn(c, "rec_all", "Select All", new RectF(x0, by, x0 + bw, by + botBarH), COL_CYAN, false, sc);
        drawBtn(c, "rec_none", "Clear All", new RectF(x0 + bw + pad, by, x0 + 2 * bw + pad, by + botBarH), COL_MUTED, false, sc);
        drawBtn(c, "rec_euler", "Euler Only", new RectF(x0 + 2 * (bw + pad), by, x0 + 3 * bw + 2 * pad, by + botBarH), COL_EMERALD, false, sc);
        drawBtn(c, "rec_accel", "Accel Only", new RectF(x0 + 3 * (bw + pad), by, x0 + 4 * bw + 3 * pad, by + botBarH), COL_AMBER, false, sc);
        String recLbl = transport.isRecording() ? ("STOP (" + transport.getRecordedSamples() + ")") : ("START REC (" + transport.getEnabledAxisCount() + ")");
        drawBtn(c, "rec", recLbl, new RectF(x0 + 4 * (bw + pad), by, x0 + w, by + botBarH), COL_RED, transport.isRecording(), sc);

        paint.setTypeface(Typeface.MONOSPACE);
        paint.setColor(colText());
        paint.setTextSize(10.5f * sc);
        c.drawText("Output: " + transport.getLastRecordPath() + "   |   " + transport.getDiagText(), x0, r.bottom - 8f * sc, paint);
    }

    private void drawSettingsPage(Canvas c, RectF r, ImuSample s, float sc) {
        drawCard(c, r, "SYSTEM SETTINGS | COLOR THEMES, ORIENTATION & CALIBRATION", COL_VIOLET, sc);
        float pad = 10f * sc;
        float x0 = r.left + pad, y0 = r.top + 32 * sc, w = r.width() - 2 * pad;
        float rowH = 42f * sc;

        // Section 1: 4 Color Themes
        paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        paint.setColor(colText());
        paint.setTextSize(12f * sc);
        c.drawText("1. 界面配色方案 (Color Theme)", x0, y0 + 12 * sc, paint);
        y0 += 20 * sc;
        float tw = (w - 3 * pad) / 4f;
        String[] tLabels = {"深色 (Dark)", "浅色 (Light)", "中灰 (MidGray)", "沉浸 (Immersive)"};
        for (int i = 0; i < 4; i++) {
            drawBtn(c, "theme_" + i, tLabels[i], new RectF(x0 + i * (tw + pad), y0, x0 + i * (tw + pad) + tw, y0 + rowH), COL_VIOLET, gl3d.themeMode == i, sc);
        }

        // Section 2: Orientation & Calibration
        y0 += rowH + 16 * sc;
        c.drawText("2. 安装朝向修正与校准 (Mounting & Calibration)", x0, y0 + 12 * sc, paint);
        y0 += 20 * sc;
        float cw = (w - 3 * pad) / 4f;
        drawBtn(c, "flip180", "Flip180 倒置翻正: " + (transport.isFlip180() ? "ON" : "OFF"), new RectF(x0, y0, x0 + cw, y0 + rowH), COL_AMBER, transport.isFlip180(), sc);
        drawBtn(c, "cal1", "1-Click Cal (一键校准)", new RectF(x0 + cw + pad, y0, x0 + 2 * cw + pad, y0 + rowH), COL_EMERALD, false, sc);
        drawBtn(c, "acccal", "Accel Cal (加速度校准)", new RectF(x0 + 2 * (cw + pad), y0, x0 + 3 * cw + 2 * pad, y0 + rowH), COL_CYAN, false, sc);
        drawBtn(c, "zeroyaw", "Zero Yaw (航向归零)", new RectF(x0 + 3 * (cw + pad), y0, x0 + w, y0 + rowH), COL_MAGENTA, false, sc);

        // Section 3: Transport & Diagnostics
        y0 += rowH + 16 * sc;
        c.drawText("3. 蓝牙与采样链路 (Bluetooth & Diagnostics)", x0, y0 + 12 * sc, paint);
        y0 += 20 * sc;
        drawBtn(c, "rescan", "Rescan BLE (重连)", new RectF(x0, y0, x0 + cw, y0 + rowH), COL_CYAN, false, sc);
        drawBtn(c, "rel_bt", "Release BT (释放蓝牙)", new RectF(x0 + cw + pad, y0, x0 + 2 * cw + pad, y0 + rowH), COL_RED, false, sc);
        drawBtn(c, "r50", "50 Hz 采样率", new RectF(x0 + 2 * (cw + pad), y0, x0 + 3 * cw + 2 * pad, y0 + rowH), COL_AMBER, false, sc);
        drawBtn(c, "demo", "Demo Mode (演示)", new RectF(x0 + 3 * (cw + pad), y0, x0 + w, y0 + rowH), COL_VIOLET, transport.isDemoMode(), sc);

        y0 += rowH + 22 * sc;
        paint.setTypeface(Typeface.MONOSPACE);
        paint.setColor(colMuted());
        paint.setTextSize(11f * sc);
        c.drawText("Device: " + transport.getActiveDeviceName() + "  (" + transport.getActiveMac() + ")  RSSI: " + transport.getActiveRssi() + " dBm", x0, y0, paint);
        c.drawText("Status: " + transport.getDiagText(), x0, y0 + 18 * sc, paint);
    }

    private void drawBuiltInPage(Canvas c, RectF r, ImuSample s, float sc) {
        drawCard(c, r, "内置系统卡 | 车机内置陀螺仪 / 传感器硬件探测与应用", COL_EMERALD, sc);
        float pad = 12f * sc;
        float x0 = r.left + pad, y0 = r.top + 34 * sc, w = r.width() - 2 * pad;
        BuiltInImuSource bi = transport.getBuiltInImu();
        boolean avail = (bi != null);
        boolean active = transport.isUseBuiltInImu();

        paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        paint.setColor(avail ? COL_EMERALD : COL_RED);
        paint.setTextSize(14f * sc);
        c.drawText(avail ? ("探测结果：已发现内置 IMU 硬件并生成对象 (" + bi.getProbeSummary() + ")")
                         : "探测结果：未探测到车机内置陀螺仪 / 加速度计硬件", x0, y0 + 12 * sc, paint);

        y0 += 28 * sc;
        paint.setTypeface(Typeface.MONOSPACE);
        paint.setColor(colText());
        paint.setTextSize(11.5f * sc);
        if (avail) {
            for (int i = 0; i < 4; i++) {
                c.drawText(bi.getDetailLine(i), x0, y0 + i * 20 * sc, paint);
            }
        } else {
            c.drawText("SensorManager 未返回 TYPE_ACCELEROMETER / TYPE_GYROSCOPE / TYPE_ROTATION_VECTOR。", x0, y0, paint);
        }

        y0 += 92 * sc;
        float btnH = 44f * sc;
        float bw = (w - pad) / 2f;
        drawBtn(c, "builtin_probe", "重新探测内置硬件 (Re-Probe)", new RectF(x0, y0, x0 + bw, y0 + btnH), COL_CYAN, false, sc);
        String togLbl = active ? "已启用内置源 (点击切回外接 BLE)" : (avail ? "启用内置陀螺仪 -> 应用到UI图表" : "无内置硬件不可启用");
        drawBtn(c, "builtin_toggle", togLbl, new RectF(x0 + bw + pad, y0, x0 + w, y0 + btnH),
                active ? COL_EMERALD : (avail ? COL_AMBER : COL_MUTED), active, sc);

        y0 += btnH + 24 * sc;
        paint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        paint.setColor(active ? COL_RED : colMuted());
        paint.setTextSize(12.5f * sc);
        c.drawText(String.format(Locale.US, "当前图表数据源: %s   |   Rate: %.0f Hz",
                active ? "车机内置 IMU" : (transport.isDemoMode() ? "演示模式" : "外接 WT9011DCL BLE"),
                transport.getPacketRateHz()), x0, y0, paint);
        c.drawText(String.format(Locale.US, "Acc(g): [%+.2f, %+.2f, %+.2f]   Gyro(°/s): [%+d, %+d, %+d]   Euler(°): [R:%+d, P:%+d, Y:%+d]",
                s.accX, s.accY, s.accZ,
                Math.round(s.gyroX), Math.round(s.gyroY), Math.round(s.gyroZ),
                Math.round(s.roll), Math.round(s.pitch), Math.round(s.yaw)), x0, y0 + 22 * sc, paint);
    }

    private void drawFlightControls(Canvas c, RectF r, float sc) {
        drawCard(c, r, "LIUXIN KAKEUN AI Tech. | BOLD FONT & 3D HALO CONTROLS", COL_AMBER, sc);
        float x0 = r.left + 8 * sc, y0 = r.top + 24 * sc, w = r.width() - 16 * sc, gap = 5 * sc;
        float bh = Math.min(28f * sc, Math.max(18f * sc, (r.bottom - y0 - 8 * sc - gap) / 2f));
        float bw8 = (w - 7 * gap) / 8f;
        drawBtn(c, "rescan", "Rescan", new RectF(x0, y0, x0 + bw8, y0 + bh), COL_CYAN, false, sc);
        drawBtn(c, "rel_bt", "Rel BT", new RectF(x0 + bw8 + gap, y0, x0 + 2*bw8 + gap, y0 + bh), COL_RED, false, sc);
        drawBtn(c, "pause", paused ? "Resume" : "Pause", new RectF(x0 + 2*(bw8 + gap), y0, x0 + 3*bw8 + 2*gap, y0 + bh), COL_AMBER, paused, sc);
        drawBtn(c, "cal1", "1-Click Cal", new RectF(x0 + 3*(bw8 + gap), y0, x0 + 4*bw8 + 3*gap, y0 + bh), COL_EMERALD, false, sc);
        drawBtn(c, "font_dec", "Font-", new RectF(x0 + 4*(bw8 + gap), y0, x0 + 5*bw8 + 4*gap, y0 + bh), COL_CYAN, false, sc);
        drawBtn(c, "font_inc", String.format(Locale.US, "F:%.0f+", flightFontSp), new RectF(x0 + 5*(bw8 + gap), y0, x0 + 6*bw8 + 5*gap, y0 + bh), COL_CYAN, false, sc);
        drawBtn(c, "font_col", FONT_COL_NAMES[flightFontColorIdx % 6], new RectF(x0 + 6*(bw8 + gap), y0, x0 + 7*bw8 + 6*gap, y0 + bh), COL_AMBER, true, sc);
        drawBtn(c, "rec", transport.isRecording() ? ("Rec:" + transport.getRecordedSamples()) : "Rec Axes", new RectF(x0 + 7*(bw8 + gap), y0, x0 + w, y0 + bh), COL_RED, transport.isRecording(), sc);

        y0 += bh + gap;
        float bw7 = (w - 6 * gap) / 7f;
        drawBtn(c, "flip180", "Flip180", new RectF(x0, y0, x0 + bw7, y0 + bh), COL_AMBER, transport.isFlip180(), sc);
        drawBtn(c, "halo_w", String.format(Locale.US, "W:%.1fx", gl3d.haloWidth), new RectF(x0 + bw7 + gap, y0, x0 + 2*bw7 + gap, y0 + bh), COL_CYAN, false, sc);
        drawBtn(c, "halo_l", String.format(Locale.US, "L:%.0f°", gl3d.haloLightAngle), new RectF(x0 + 2*(bw7 + gap), y0, x0 + 3*bw7 + 2*gap, y0 + bh), COL_AMBER, false, sc);
        String dir = gl3d.haloDir == 1 ? "CW" : (gl3d.haloDir == -1 ? "CCW" : "Stat");
        drawBtn(c, "halo_d", "Dir:" + dir, new RectF(x0 + 3*(bw7 + gap), y0, x0 + 4*bw7 + 3*gap, y0 + bh), COL_EMERALD, gl3d.haloDir != 0, sc);
        drawBtn(c, "halo_col", "Grid:" + HALO_COL_NAMES[gl3d.haloColorIdx % 6], new RectF(x0 + 4*(bw7 + gap), y0, x0 + 5*bw7 + 4*gap, y0 + bh), COL_VIOLET, true, sc);
        drawBtn(c, "halo_sz", String.format(Locale.US, "Sz:%.2fx", gl3d.haloScale), new RectF(x0 + 5*(bw7 + gap), y0, x0 + 6*bw7 + 5*gap, y0 + bh), COL_CYAN, false, sc);
        drawBtn(c, "halo_al", String.format(Locale.US, "Brt:%.0f%%", gl3d.haloAlpha * 100), new RectF(x0 + 6*(bw7 + gap), y0, x0 + w, y0 + bh), COL_MAGENTA, false, sc);
    }

    private void drawBtn(Canvas c, String id, String label, RectF r, int acc, boolean active, float sc) {
        buttons.add(new Btn(id, label, r, acc, active));
        paint.setStyle(Paint.Style.FILL);
        int activeAlpha = (gl3d.themeMode == 3) ? 40 : 70;
        paint.setColor(active ? Color.argb(activeAlpha, Color.red(acc), Color.green(acc), Color.blue(acc))
                              : colBtnBg());
        c.drawRoundRect(r, 6f * sc, 6f * sc, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.2f);
        paint.setColor(active ? colAccentText(acc) : colBorder());
        c.drawRoundRect(r, 6f * sc, 6f * sc, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        paint.setColor(active ? colAccentText(acc) : colText());
        float ts = 11.5f * sc;
        paint.setTextSize(ts);
        float tw = paint.measureText(label);
        float maxW = Math.max(8f, r.width() - 6f * sc);
        if (tw > maxW) {
            paint.setTextSize(ts * (maxW / tw));
        }
        paint.setTextAlign(Paint.Align.CENTER);
        c.drawText(label, r.centerX(), r.centerY() + paint.getTextSize() * 0.35f, paint);
        paint.setTextAlign(Paint.Align.LEFT);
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
        if ("theme_0".equals(id)) gl3d.themeMode = 0;
        else if ("theme_1".equals(id)) gl3d.themeMode = 1;
        else if ("theme_2".equals(id)) gl3d.themeMode = 2;
        else if ("theme_3".equals(id)) gl3d.themeMode = 3;
        else if ("tab_0".equals(id)) gl3d.activeTab = 0;
        else if ("tab_1".equals(id)) gl3d.activeTab = 1;
        else if ("tab_2".equals(id)) gl3d.activeTab = 2;
        else if ("tab_3".equals(id)) gl3d.activeTab = 3;
        else if ("tab_4".equals(id)) gl3d.activeTab = 4;
        else if ("tab_5".equals(id)) gl3d.activeTab = 5;
        else if ("builtin_probe".equals(id)) transport.probeBuiltInImu();
        else if ("builtin_toggle".equals(id)) transport.setUseBuiltInImu(!transport.isUseBuiltInImu());
        else if ("rec_all".equals(id)) { for (int i = 0; i < 9; i++) if (!transport.isAxisEnabled(i)) transport.toggleAxis(i); }
        else if ("rec_none".equals(id)) { for (int i = 0; i < 9; i++) if (transport.isAxisEnabled(i)) transport.toggleAxis(i); }
        else if ("rec_euler".equals(id)) { for (int i = 0; i < 9; i++) if (transport.isAxisEnabled(i) != (i >= 6)) transport.toggleAxis(i); }
        else if ("rec_accel".equals(id)) { for (int i = 0; i < 9; i++) if (transport.isAxisEnabled(i) != (i < 3)) transport.toggleAxis(i); }
        else if ("rescan".equals(id)) transport.rescan();
        else if ("rel_bt".equals(id)) transport.releaseBluetooth();
        else if ("pause".equals(id)) { paused = !paused; gl3d.paused = paused; }
        else if ("cal1".equals(id)) transport.sendOneClickCal();
        else if ("flip180".equals(id)) transport.toggleFlip180();
        else if ("zoom".equals(id)) { zoomIdx = (zoomIdx + 1) % ZOOM_LEVELS.length; gl3d.dataZoom = ZOOM_LEVELS[zoomIdx]; }
        else if ("rec".equals(id)) transport.toggleRecording();
        else if (id.startsWith("axis_")) {
            try { transport.toggleAxis(Integer.parseInt(id.substring(5))); } catch (NumberFormatException ignored) {}
        }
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
