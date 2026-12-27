package com.liuxin.wt9011dcl.ui;

import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;

import com.liuxin.wt9011dcl.model.ImuSample;
import com.liuxin.wt9011dcl.transport.WitBle5Transport;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.List;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

public final class Gl3DRenderer implements GLSurfaceView.Renderer {

    private static final String VS_SOLID =
            "uniform mat4 uMVP;\n" +
            "uniform mat4 uWorld;\n" +
            "attribute vec3 aPos;\n" +
            "attribute vec3 aNorm;\n" +
            "attribute vec4 aCol;\n" +
            "varying vec3 vNorm;\n" +
            "varying vec4 vCol;\n" +
            "void main() {\n" +
            "  gl_Position = uMVP * vec4(aPos, 1.0);\n" +
            "  vNorm = normalize(mat3(uWorld) * aNorm);\n" +
            "  vCol = aCol;\n" +
            "}\n";

    private static final String PS_SOLID =
            "precision mediump float;\n" +
            "uniform vec4 uLightDir;\n" +
            "varying vec3 vNorm;\n" +
            "varying vec4 vCol;\n" +
            "void main() {\n" +
            "  vec3 n = normalize(vNorm);\n" +
            "  vec3 l = normalize(-uLightDir.xyz);\n" +
            "  float diff = clamp(dot(n, l), 0.0, 1.0);\n" +
            "  float rim = pow(1.0 - clamp(abs(n.z), 0.0, 1.0), 2.0) * 0.22;\n" +
            "  vec3 lit = vCol.rgb * (0.35 + 0.70 * diff) + vec3(0.08, 0.28, 0.42) * rim;\n" +
            "  gl_FragColor = vec4(clamp(lit, 0.0, 1.0), vCol.a);\n" +
            "}\n";

    private static final String VS_LINE =
            "uniform mat4 uMVP;\n" +
            "attribute vec3 aPos;\n" +
            "attribute vec4 aCol;\n" +
            "varying vec4 vCol;\n" +
            "void main() {\n" +
            "  gl_Position = uMVP * vec4(aPos, 1.0);\n" +
            "  vCol = aCol;\n" +
            "}\n";

    private static final String PS_LINE =
            "precision mediump float;\n" +
            "varying vec4 vCol;\n" +
            "void main() { gl_FragColor = vCol; }\n";

    private static final String VS_HALO =
            "uniform mat4 uMVP;\n" +
            "uniform mat4 uWorld;\n" +
            "uniform vec4 uHaloParams;\n" +
            "attribute vec3 aPos;\n" +
            "attribute vec3 aNorm;\n" +
            "varying vec3 vNorm;\n" +
            "varying vec3 vLocal;\n" +
            "void main() {\n" +
            "  float len = max(length(aPos.xy), 0.0001);\n" +
            "  vec3 ringCenter = vec3(aPos.xy / len, 0.0);\n" +
            "  vec3 scaled = ringCenter + aNorm * (0.068 * uHaloParams.x);\n" +
            "  gl_Position = uMVP * vec4(scaled, 1.0);\n" +
            "  vNorm = normalize(mat3(uWorld) * aNorm);\n" +
            "  vLocal = ringCenter;\n" +
            "}\n";

    private static final String PS_HALO =
            "precision mediump float;\n" +
            "uniform vec4 uLightDir;\n" +
            "uniform vec4 uHaloParams;\n" +
            "varying vec3 vNorm;\n" +
            "varying vec3 vLocal;\n" +
            "void main() {\n" +
            "  vec3 n = normalize(vNorm);\n" +
            "  float la = uHaloParams.y;\n" +
            "  vec3 lDir = normalize(vec3(cos(la), sin(la), -0.65));\n" +
            "  float diff = clamp(dot(n, lDir), 0.0, 1.0);\n" +
            "  vec3 halfV = normalize(lDir + vec3(0.0, 0.0, -1.0));\n" +
            "  float spec = pow(clamp(dot(n, halfV), 0.0, 1.0), 24.0) * 0.65;\n" +
            "  float fres = pow(1.0 - clamp(abs(n.z), 0.0, 1.0), 1.35);\n" +
            "  float ang = atan(vLocal.y, vLocal.x);\n" +
            "  float sweep = 0.65 + 0.35 * cos(ang - uHaloParams.z);\n" +
            "  vec3 rgb = uLightDir.rgb * (0.42 + 0.68 * diff + 0.55 * fres) * sweep + vec3(spec);\n" +
            "  float alpha = uHaloParams.w * (0.35 + 0.65 * fres) * (0.72 + 0.28 * sweep);\n" +
            "  gl_FragColor = vec4(clamp(rgb, 0.0, 1.0), clamp(alpha, 0.0, 1.0));\n" +
            "}\n";

    private final WitBle5Transport transport;
    private int viewW = 1280, viewH = 720;

    // Shared UI state synced with TelemetryOverlayView
    public volatile int activeTab = 0; // 0=Dashboard, 1=3D Charts, 2=Flight
    public volatile float camYaw = 0.65f, camPitch = 0.42f, camDist = 4.2f;
    public final float[] chartYaw = {0.68f, 0.68f, 0.68f};
    public final float[] chartPitch = {0.42f, 0.42f, 0.42f};
    public volatile float haloScale = 1.0f;
    public volatile float haloWidth = 1.0f;
    public volatile float haloLightAngle = 45.0f;
    public volatile int haloDir = 1;
    public volatile int haloColorIdx = 0;
    public volatile float haloAlpha = 0.72f;
    public volatile float dataZoom = 1.0f;
    public volatile boolean paused = false;
    public volatile int themeMode = 0; // 0=Dark, 1=Light, 2=MidGray, 3=Immersive
    private float haloPhase = 0.0f;
    private ImuSample frozenLatest = new ImuSample();
    private List<ImuSample> frozenHist = new java.util.ArrayList<ImuSample>();

    // Viewports (in screen pixels from top-left)
    public final float[] vpDash3D = new float[4];
    public final float[][] vpCharts3D = new float[3][4];
    public final float[] vpFlightHoriz = new float[4];
    public final float[] vpFlightComp = new float[4];

    private int progSolid, progLine, progHalo;
    private FloatBuffer boxVB, lineVB, chartBoxVB, haloVB, dynTraceVB;
    private ShortBuffer boxIB, haloIB;
    private int boxIndexCount, lineVertCount, chartBoxVertCount, haloIndexCount;

    private final float[] matWorld = new float[16];
    private final float[] matView = new float[16];
    private final float[] matProj = new float[16];
    private final float[] matVP = new float[16];
    private final float[] matMVP = new float[16];

    public Gl3DRenderer(WitBle5Transport transport) {
        this.transport = transport;
    }

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        GLES20.glClearColor(10f / 255f, 14f / 255f, 23f / 255f, 1f);
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
        progSolid = linkProgram(VS_SOLID, PS_SOLID);
        progLine  = linkProgram(VS_LINE,  PS_LINE);
        progHalo  = linkProgram(VS_HALO,  PS_HALO);
        buildGeometry();
    }

    @Override
    public void onSurfaceChanged(GL10 gl, int width, int height) {
        viewW = Math.max(width, 1);
        viewH = Math.max(height, 1);
    }

    @Override
    public void onDrawFrame(GL10 gl) {
        if (themeMode == 1) {
            GLES20.glClearColor(240f / 255f, 244f / 255f, 250f / 255f, 1f);
        } else if (themeMode == 2) {
            GLES20.glClearColor(58f / 255f, 64f / 255f, 74f / 255f, 1f);
        } else if (themeMode == 3) {
            GLES20.glClearColor(246f / 255f, 248f / 255f, 252f / 255f, 1f);
        } else {
            GLES20.glClearColor(10f / 255f, 14f / 255f, 23f / 255f, 1f);
        }
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
        GLES20.glViewport(0, 0, viewW, viewH);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);

        ImuSample latest;
        List<ImuSample> hist;
        if (paused) {
            latest = frozenLatest;
            hist = frozenHist;
        } else {
            latest = transport.getStore().getLatest();
            hist = transport.getStore().snapshotHistory();
            frozenLatest = latest;
            frozenHist = hist;
        }
        if (activeTab == 0) {
            drawMainImuScene(latest, vpDash3D);
        } else if (activeTab == 1) {
            float z = Math.max(0.25f, dataZoom);
            float[] ranges = {2.0f / z, 250.0f / z, 180.0f / z};
            float[][] cols = {{0.0f, 0.85f, 1.0f, 1f}, {1.0f, 0.71f, 0.18f, 1f}, {0.10f, 0.88f, 0.59f, 1f}};
            for (int i = 0; i < 3; i++) {
                draw3DChart(vpCharts3D[i], chartYaw[i], chartPitch[i], hist, i, ranges[i], cols[i]);
            }
        } else if (activeTab == 2) {
            if (haloDir != 0) haloPhase += haloDir * 0.045f;
            drawDynamicGrid(vpFlightHoriz, latest.pitch * 0.35f, latest.roll * 0.35f);
            drawDynamicGrid(vpFlightComp,  12.0f, latest.yaw * 0.25f);
        }
        // activeTab 3 (RECORD) and 4 (SETTINGS) are pure 2D pages
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
    }

    private void setViewportRect(float[] r) {
        int x = Math.max(0, (int)r[0]);
        int w = Math.max(10, (int)(r[2] - r[0]));
        int h = Math.max(10, (int)(r[3] - r[1]));
        int glY = Math.max(0, (int)(viewH - r[3]));
        GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
        GLES20.glScissor(x, glY, w, h);
        GLES20.glViewport(x, glY, w, h);
    }

    private void drawMainImuScene(ImuSample latest, float[] r) {
        if (r[2] <= r[0]) return;
        setViewportRect(r);
        float aspect = (r[2] - r[0]) / Math.max(r[3] - r[1], 1f);
        float ex = (float)(camDist * Math.cos(camPitch) * Math.sin(camYaw));
        float ey = (float)(camDist * Math.sin(camPitch));
        float ez = (float)(camDist * Math.cos(camPitch) * Math.cos(camYaw));
        Matrix.setLookAtM(matView, 0, ex, ey, ez, 0, -0.1f, 0, 0, 1, 0);
        Matrix.perspectiveM(matProj, 0, 42f, aspect, 0.1f, 100f);
        Matrix.multiplyMM(matVP, 0, matProj, 0, matView, 0);

        // Floor grid + ring
        Matrix.setIdentityM(matWorld, 0);
        drawLines(lineVB, 0, 44, matVP);
        if (lineVertCount > 50) drawLines(lineVB, 50, lineVertCount - 50, matVP);

        // Rotate sensor
        Matrix.setIdentityM(matWorld, 0);
        Matrix.rotateM(matWorld, 0, -latest.yaw, 0, 1, 0);
        Matrix.rotateM(matWorld, 0, latest.pitch, 1, 0, 0);
        Matrix.rotateM(matWorld, 0, latest.roll, 0, 0, 1);
        Matrix.multiplyMM(matMVP, 0, matVP, 0, matWorld, 0);

        drawLines(lineVB, 44, 6, matMVP);
        drawSolidMesh(boxVB, boxIB, boxIndexCount, matMVP, matWorld);
    }

    private void draw3DChart(float[] r, float yaw, float pitch, List<ImuSample> hist, int mode, float range, float[] col) {
        if (r[2] <= r[0]) return;
        setViewportRect(r);
        float aspect = (r[2] - r[0]) / Math.max(r[3] - r[1], 1f);
        float dist = 3.55f;
        float ex = (float)(dist * Math.cos(pitch) * Math.sin(yaw));
        float ey = (float)(dist * Math.sin(pitch));
        float ez = (float)(dist * Math.cos(pitch) * Math.cos(yaw));
        Matrix.setLookAtM(matView, 0, ex, ey, ez, 0, -0.05f, 0, 0, 1, 0);
        Matrix.perspectiveM(matProj, 0, 40f, aspect, 0.1f, 100f);
        Matrix.multiplyMM(matVP, 0, matProj, 0, matView, 0);

        drawLines(chartBoxVB, 0, chartBoxVertCount, matVP);

        if (hist.isEmpty()) return;
        int n = hist.size();
        int maxSegs = Math.min(n - 1, 220);
        int vertCount = (maxSegs * 2 + 4);
        float[] buf = new float[vertCount * 10];
        int ptr = 0;

        for (int i = n - maxSegs; i < n; i++) {
            float age = (float)i / n;
            float cr = col[0] * (0.25f + 0.75f * age);
            float cg = col[1] * (0.25f + 0.75f * age);
            float cb = col[2] * (0.25f + 0.75f * age);
            ptr = putBoxPt(buf, ptr, hist.get(i - 1), mode, range, cr, cg, cb, 0.25f + 0.75f * age);
            ptr = putBoxPt(buf, ptr, hist.get(i),     mode, range, cr, cg, cb, 0.25f + 0.75f * age);
        }
        ImuSample head = hist.get(n - 1);
        ptr = putRawPt(buf, ptr, 0, 0, 0, 1, 1, 1, 0.95f);
        ptr = putBoxPt(buf, ptr, head, mode, range, 1, 1, 1, 0.95f);
        ptr = putBoxPt(buf, ptr, head, mode, range, col[0], col[1], col[2], 0.55f);
        float hx = clamp((mode == 0 ? head.accX : (mode == 1 ? head.gyroX : head.roll)) / range);
        float hy = clamp((mode == 0 ? head.accY : (mode == 1 ? head.gyroY : head.pitch)) / range);
        ptr = putRawPt(buf, ptr, hx, -1f, hy, col[0], col[1], col[2], 0.55f);

        dynTraceVB.clear();
        dynTraceVB.put(buf, 0, ptr).position(0);
        drawLines(dynTraceVB, 0, ptr / 10, matVP);
    }

    private void drawDynamicGrid(float[] r, float tiltXDeg, float tiltYDeg) {
        if (r[2] <= r[0]) return;
        setViewportRect(r);
        float aspect = (r[2] - r[0]) / Math.max(r[3] - r[1], 1f);
        Matrix.setLookAtM(matView, 0, 0, 0, -3.1f, 0, 0, 0, 0, 1, 0);
        Matrix.perspectiveM(matProj, 0, 44f, aspect, 0.1f, 20f);
        Matrix.multiplyMM(matVP, 0, matProj, 0, matView, 0);

        Matrix.setIdentityM(matWorld, 0);
        Matrix.rotateM(matWorld, 0, tiltYDeg + (float)Math.sin(haloPhase * 0.65f) * 26f, 0, 1, 0);
        Matrix.rotateM(matWorld, 0, tiltXDeg + (float)Math.cos(haloPhase * 0.50f) * 22f, 1, 0, 0);
        Matrix.rotateM(matWorld, 0, (float)Math.sin(haloPhase * 0.35f) * 16f, 0, 0, 1);
        float dynScale = haloScale * (0.92f + 0.14f * (float)Math.sin(haloPhase * 0.90f));
        Matrix.scaleM(matWorld, 0, dynScale, dynScale, dynScale);
        Matrix.multiplyMM(matMVP, 0, matVP, 0, matWorld, 0);

        float[][] palette = {
            {0.00f, 0.85f, 1.00f}, {0.10f, 0.90f, 0.58f}, {1.00f, 0.72f, 0.18f},
            {0.98f, 0.28f, 0.65f}, {0.98f, 0.22f, 0.24f}, {0.95f, 0.97f, 1.00f}
        };
        float[] hc = palette[haloColorIdx % 6];
        float br = Math.max(0.15f, Math.min(1.0f, haloAlpha));

        final int N = 10;
        final float span = 1.35f;
        final int maxVerts = (N + 1) * N * 4;
        float[] buf = new float[maxVerts * 10];
        int ptr = 0;

        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i <= N; i++) {
                float u = -span + (2f * span * i) / N;
                for (int j = 0; j < N; j++) {
                    float v0 = -span + (2f * span * j) / N;
                    float v1 = -span + (2f * span * (j + 1)) / N;
                    float x0 = (pass == 0) ? u : v0;
                    float y0 = (pass == 0) ? v0 : u;
                    float x1 = (pass == 0) ? u : v1;
                    float y1 = (pass == 0) ? v1 : u;

                    float r0 = (float)Math.sqrt(x0 * x0 + y0 * y0);
                    float r1 = (float)Math.sqrt(x1 * x1 + y1 * y1);
                    float z0 = 0.22f * haloWidth * (float)Math.sin(r0 * 3.4f - haloPhase * 1.4f);
                    float z1 = 0.22f * haloWidth * (float)Math.sin(r1 * 3.4f - haloPhase * 1.4f);
                    float p0 = 1.0f + 0.12f * (float)Math.cos(x0 * 2.2f + haloPhase) * (float)Math.sin(y0 * 2.2f - haloPhase);
                    float p1 = 1.0f + 0.12f * (float)Math.cos(x1 * 2.2f + haloPhase) * (float)Math.sin(y1 * 2.2f - haloPhase);

                    float f0 = br * Math.max(0.25f, 1.0f - r0 * 0.30f);
                    float f1 = br * Math.max(0.25f, 1.0f - r1 * 0.30f);
                    ptr = putRawPt(buf, ptr, x0 * p0, y0 * p0, z0, hc[0] * f0, hc[1] * f0, hc[2] * f0, 1f);
                    ptr = putRawPt(buf, ptr, x1 * p1, y1 * p1, z1, hc[0] * f1, hc[1] * f1, hc[2] * f1, 1f);
                }
            }
        }

        if (dynTraceVB.capacity() < ptr) {
            dynTraceVB = ByteBuffer.allocateDirect(ptr * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        }
        dynTraceVB.clear();
        dynTraceVB.put(buf, 0, ptr).position(0);
        drawLines(dynTraceVB, 0, ptr / 10, matMVP);
    }

    private void drawLines(FloatBuffer vb, int startVert, int count, float[] mvp) {
        GLES20.glUseProgram(progLine);
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(progLine, "uMVP"), 1, false, mvp, 0);
        bindAttr(progLine, vb, false, true);
        GLES20.glDrawArrays(GLES20.GL_LINES, startVert, count);
    }

    private void drawSolidMesh(FloatBuffer vb, ShortBuffer ib, int idxCount, float[] mvp, float[] world) {
        GLES20.glUseProgram(progSolid);
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(progSolid, "uMVP"), 1, false, mvp, 0);
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(progSolid, "uWorld"), 1, false, world, 0);
        GLES20.glUniform4f(GLES20.glGetUniformLocation(progSolid, "uLightDir"), -0.4f, -0.85f, 0.35f, 0f);
        bindAttr(progSolid, vb, true, true);
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, idxCount, GLES20.GL_UNSIGNED_SHORT, ib);
    }

    private void bindAttr(int prog, FloatBuffer vb, boolean hasNorm, boolean hasCol) {
        int stride = 40;
        int aPos = GLES20.glGetAttribLocation(prog, "aPos");
        vb.position(0);
        GLES20.glEnableVertexAttribArray(aPos);
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, stride, vb);
        if (hasNorm) {
            int aNorm = GLES20.glGetAttribLocation(prog, "aNorm");
            vb.position(3);
            GLES20.glEnableVertexAttribArray(aNorm);
            GLES20.glVertexAttribPointer(aNorm, 3, GLES20.GL_FLOAT, false, stride, vb);
        }
        if (hasCol) {
            int aCol = GLES20.glGetAttribLocation(prog, "aCol");
            vb.position(6);
            GLES20.glEnableVertexAttribArray(aCol);
            GLES20.glVertexAttribPointer(aCol, 4, GLES20.GL_FLOAT, false, stride, vb);
        }
    }

    private static float clamp(float v) { return Math.max(-1f, Math.min(1f, v)); }

    private static int putBoxPt(float[] b, int p, ImuSample s, int m, float rng, float r, float g, float bl, float a) {
        float x = clamp((m == 0 ? s.accX : (m == 1 ? s.gyroX : s.roll)) / rng);
        float y = clamp((m == 0 ? s.accZ : (m == 1 ? s.gyroZ : s.yaw)) / rng);
        float z = clamp((m == 0 ? s.accY : (m == 1 ? s.gyroY : s.pitch)) / rng);
        return putRawPt(b, p, x, y, z, r, g, bl, a);
    }

    private static int putRawPt(float[] b, int p, float x, float y, float z, float r, float g, float bl, float a) {
        b[p++] = x; b[p++] = y; b[p++] = z;
        b[p++] = 0; b[p++] = 1; b[p++] = 0;
        b[p++] = r; b[p++] = g; b[p++] = bl; b[p++] = a;
        return p;
    }

    private void buildGeometry() {
        List<Float> bv = new ArrayList<Float>();
        List<Short> bi = new ArrayList<Short>();
        addBox(bv, bi, 0, 0, 0, 0.65f, 0.22f, 0.90f, 0.14f, 0.18f, 0.25f, 0.10f, 0.13f, 0.18f);
        addBox(bv, bi, 0, 0.225f, 0, 0.54f, 0.02f, 0.78f, 0.04f, 0.56f, 0.92f, 0.03f, 0.42f, 0.72f);
        addBox(bv, bi, 0.35f, 0.246f, -0.52f, 0.06f, 0.012f, 0.06f, 0.10f, 0.95f, 0.65f, 0.10f, 0.95f, 0.65f);
        boxVB = toFloatBuf(bv);
        boxIB = toShortBuf(bi);
        boxIndexCount = bi.size();

        List<Float> lv = new ArrayList<Float>();
        for (int i = -5; i <= 5; i++) {
            float f = i * 0.4f;
            addLine(lv, f, -1.25f, -2f, f, -1.25f, 2f, 0.16f, 0.24f, 0.36f, 0.55f);
            addLine(lv, -2f, -1.25f, f, 2f, -1.25f, f, 0.16f, 0.24f, 0.36f, 0.55f);
        }
        addLine(lv, 0, 0, 0, 1.35f, 0, 0, 1f, 0.28f, 0.36f, 1f);
        addLine(lv, 0, 0, 0, 0, 1.15f, 0, 0.18f, 0.92f, 0.58f, 1f);
        addLine(lv, 0, 0, 0, 0, 0, 1.45f, 0.18f, 0.72f, 1f, 1f);
        for (int i = 0; i < 64; i++) {
            double a0 = 2 * Math.PI * i / 64, a1 = 2 * Math.PI * (i + 1) / 64;
            addLine(lv, (float)(1.55 * Math.cos(a0)), 0, (float)(1.55 * Math.sin(a0)),
                    (float)(1.55 * Math.cos(a1)), 0, (float)(1.55 * Math.sin(a1)), 0, 0.85f, 1f, 0.4f);
        }
        lineVB = toFloatBuf(lv);
        lineVertCount = lv.size() / 10;

        List<Float> cv = new ArrayList<Float>();
        for (int i = 0; i <= 4; i++) {
            float t = -1f + i * 0.5f;
            addLine(cv, t, -1, -1, t, -1, 1, 0.22f, 0.30f, 0.44f, 0.55f);
            addLine(cv, -1, -1, t, 1, -1, t, 0.22f, 0.30f, 0.44f, 0.55f);
            addLine(cv, t, -1, 1, t, 1, 1, 0.14f, 0.20f, 0.30f, 0.4f);
            addLine(cv, -1, t, 1, 1, t, 1, 0.14f, 0.20f, 0.30f, 0.4f);
            addLine(cv, -1, -1, t, -1, 1, t, 0.14f, 0.20f, 0.30f, 0.4f);
            addLine(cv, -1, t, -1, -1, t, 1, 0.14f, 0.20f, 0.30f, 0.4f);
        }
        addLine(cv, -1, -1, -1, 1, -1, -1, 0, 0.85f, 1f, 1f);
        addLine(cv, 1, -1, -1, 1, -1, 1, 0.10f, 0.88f, 0.59f, 1f);
        addLine(cv, -1, -1, -1, -1, 1, -1, 0.98f, 0.29f, 0.62f, 1f);
        chartBoxVB = toFloatBuf(cv);
        chartBoxVertCount = cv.size() / 10;

        dynTraceVB = ByteBuffer.allocateDirect(512 * 10 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();

        // Torus Halo
        List<Float> hv = new ArrayList<Float>();
        List<Short> hi = new ArrayList<Short>();
        int maj = 48, min = 16;
        for (int i = 0; i <= maj; i++) {
            double u = 2 * Math.PI * i / maj;
            float cu = (float)Math.cos(u), su = (float)Math.sin(u);
            for (int j = 0; j <= min; j++) {
                double v = 2 * Math.PI * j / min;
                float cvv = (float)Math.cos(v), svv = (float)Math.sin(v);
                float x = (1f + 0.068f * cvv) * cu, y = (1f + 0.068f * cvv) * su, z = 0.068f * svv;
                hv.add(x); hv.add(y); hv.add(z);
                hv.add(cvv * cu); hv.add(cvv * su); hv.add(svv);
                hv.add(1f); hv.add(1f); hv.add(1f); hv.add(1f);
            }
        }
        for (int i = 0; i < maj; i++) {
            for (int j = 0; j < min; j++) {
                short a = (short)(i * (min + 1) + j), b = (short)((i + 1) * (min + 1) + j);
                short c = (short)((i + 1) * (min + 1) + j + 1), d = (short)(i * (min + 1) + j + 1);
                hi.add(a); hi.add(b); hi.add(c); hi.add(a); hi.add(c); hi.add(d);
            }
        }
        haloVB = toFloatBuf(hv);
        haloIB = toShortBuf(hi);
        haloIndexCount = hi.size();
    }

    private static void addLine(List<Float> v, float x0, float y0, float z0, float x1, float y1, float z1,
                                float r, float g, float b, float a) {
        putRaw(v, x0, y0, z0, 0, 1, 0, r, g, b, a);
        putRaw(v, x1, y1, z1, 0, 1, 0, r, g, b, a);
    }

    private static void addBox(List<Float> v, List<Short> idx, float cx, float cy, float cz,
                               float hx, float hy, float hz, float rt, float gt, float bt, float rs, float gs, float bs) {
        float[][] n = {{0,1,0},{0,-1,0},{1,0,0},{-1,0,0},{0,0,1},{0,0,-1}};
        float[][] u = {{1,0,0},{1,0,0},{0,1,0},{0,1,0},{1,0,0},{-1,0,0}};
        float[][] w = {{0,0,-1},{0,0,1},{0,0,1},{0,0,-1},{0,1,0},{0,1,0}};
        for (int f = 0; f < 6; f++) {
            short base = (short)(v.size() / 10);
            float r = f == 0 ? rt : rs, g = f == 0 ? gt : gs, b = f == 0 ? bt : bs;
            float[][] c = {{-1,-1},{1,-1},{1,1},{-1,1}};
            for (float[] k : c) {
                putRaw(v,
                       cx + n[f][0]*hx + u[f][0]*k[0]*hx + w[f][0]*k[1]*hx,
                       cy + n[f][1]*hy + u[f][1]*k[0]*hy + w[f][1]*k[1]*hy,
                       cz + n[f][2]*hz + u[f][2]*k[0]*hz + w[f][2]*k[1]*hz,
                       n[f][0], n[f][1], n[f][2], r, g, b, 1f);
            }
            idx.add(base); idx.add((short)(base+1)); idx.add((short)(base+2));
            idx.add(base); idx.add((short)(base+2)); idx.add((short)(base+3));
        }
    }

    private static void putRaw(List<Float> v, float x, float y, float z, float nx, float ny, float nz,
                               float r, float g, float b, float a) {
        v.add(x); v.add(y); v.add(z); v.add(nx); v.add(ny); v.add(nz);
        v.add(r); v.add(g); v.add(b); v.add(a);
    }

    private static FloatBuffer toFloatBuf(List<Float> list) {
        FloatBuffer fb = ByteBuffer.allocateDirect(list.size() * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        for (float f : list) fb.put(f);
        fb.position(0);
        return fb;
    }

    private static ShortBuffer toShortBuf(List<Short> list) {
        ShortBuffer sb = ByteBuffer.allocateDirect(list.size() * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
        for (short s : list) sb.put(s);
        sb.position(0);
        return sb;
    }

    private static int linkProgram(String vs, String ps) {
        int v = compileShader(GLES20.GL_VERTEX_SHADER, vs);
        int p = compileShader(GLES20.GL_FRAGMENT_SHADER, ps);
        int prog = GLES20.glCreateProgram();
        GLES20.glAttachShader(prog, v);
        GLES20.glAttachShader(prog, p);
        GLES20.glLinkProgram(prog);
        return prog;
    }

    private static int compileShader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        return s;
    }
}
