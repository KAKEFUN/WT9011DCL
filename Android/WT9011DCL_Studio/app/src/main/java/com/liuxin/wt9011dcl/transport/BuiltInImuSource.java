package com.liuxin.wt9011dcl.transport;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;

import com.liuxin.wt9011dcl.model.ImuSample;

import java.util.Locale;

/**
 * Probes and streams the head unit's built-in IMU sensors (Accelerometer / Gyroscope / Rotation Vector / Mag).
 */
public final class BuiltInImuSource implements SensorEventListener {

    public interface SampleCallback {
        void onBuiltInSample(ImuSample sample);
    }

    private final SensorManager sm;
    private final Sensor sAccel;
    private final Sensor sGyro;
    private final Sensor sRotVec;
    private final Sensor sMag;

    private volatile boolean active = false;
    private SampleCallback callback;
    private final ImuSample working = new ImuSample();
    private final Object lock = new Object();
    private long lastGyroNs = 0;
    private long startNs = System.nanoTime();
    private final float[] rotMat = new float[9];
    private final float[] orient = new float[3];

    private BuiltInImuSource(SensorManager sm, Sensor acc, Sensor gyro, Sensor rot, Sensor mag) {
        this.sm = sm;
        this.sAccel = acc;
        this.sGyro = gyro;
        this.sRotVec = rot;
        this.sMag = mag;
    }

    /**
     * Probes built-in sensors. Returns a BuiltInImuSource instance only if at least one IMU sensor exists.
     */
    public static BuiltInImuSource probeAndCreate(Context ctx) {
        SensorManager sm = (SensorManager) ctx.getApplicationContext().getSystemService(Context.SENSOR_SERVICE);
        if (sm == null) return null;
        Sensor acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        Sensor gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
        Sensor rot = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        Sensor mag = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD);
        if (acc == null && gyro == null && rot == null) {
            return null;
        }
        return new BuiltInImuSource(sm, acc, gyro, rot, mag);
    }

    public boolean hasAccel() { return sAccel != null; }
    public boolean hasGyro() { return sGyro != null; }
    public boolean hasRotVec() { return sRotVec != null; }
    public boolean hasMag() { return sMag != null; }
    public boolean isActive() { return active; }

    public String getProbeSummary() {
        return String.format(Locale.US, "ACC:%s GYRO:%s ROT:%s MAG:%s",
                sAccel != null ? "Y" : "N",
                sGyro != null ? "Y" : "N",
                sRotVec != null ? "Y" : "N",
                sMag != null ? "Y" : "N");
    }

    public String getDetailLine(int idx) {
        Sensor s = idx == 0 ? sAccel : (idx == 1 ? sGyro : (idx == 2 ? sRotVec : sMag));
        String tag = idx == 0 ? "Accelerometer" : (idx == 1 ? "Gyroscope" : (idx == 2 ? "RotationVector" : "Magnetometer"));
        if (s == null) return tag + ": [NOT DETECTED]";
        return String.format(Locale.US, "%s: %s (%s) | Max=%.1f | %.2fmA",
                tag, s.getName(), s.getVendor(), s.getMaximumRange(), s.getPower());
    }

    public void start(SampleCallback cb) {
        this.callback = cb;
        if (active) return;
        startNs = System.nanoTime();
        lastGyroNs = 0;
        int rate = SensorManager.SENSOR_DELAY_GAME;
        if (sAccel != null) sm.registerListener(this, sAccel, rate);
        if (sGyro != null) sm.registerListener(this, sGyro, rate);
        if (sRotVec != null) sm.registerListener(this, sRotVec, rate);
        if (sMag != null) sm.registerListener(this, sMag, rate);
        active = true;
    }

    public void stop() {
        if (!active) return;
        active = false;
        sm.unregisterListener(this);
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (!active || event == null || event.sensor == null) return;
        int type = event.sensor.getType();
        ImuSample snap = null;
        synchronized (lock) {
            working.timestampSec = (System.nanoTime() - startNs) / 1e9;
            if (type == Sensor.TYPE_ACCELEROMETER) {
                working.accX = event.values[0] / 9.80665f;
                working.accY = event.values[1] / 9.80665f;
                working.accZ = event.values[2] / 9.80665f;
                if (sRotVec == null) {
                    // Fallback tilt estimation from accelerometer when RotationVector is absent
                    working.roll = (float) Math.toDegrees(Math.atan2(working.accY, working.accZ));
                    working.pitch = (float) Math.toDegrees(Math.atan2(-working.accX,
                            Math.sqrt(working.accY * working.accY + working.accZ * working.accZ)));
                    snap = working.copy();
                }
            } else if (type == Sensor.TYPE_GYROSCOPE) {
                float rad2deg = 180.0f / (float) Math.PI;
                working.gyroX = event.values[0] * rad2deg;
                working.gyroY = event.values[1] * rad2deg;
                working.gyroZ = event.values[2] * rad2deg;
                if (sRotVec == null) {
                    if (lastGyroNs != 0) {
                        float dt = (event.timestamp - lastGyroNs) / 1e9f;
                        if (dt > 0f && dt < 0.2f) {
                            float y = working.yaw + working.gyroZ * dt;
                            while (y > 180f) y -= 360f;
                            while (y < -180f) y += 360f;
                            working.yaw = y;
                        }
                    }
                    lastGyroNs = event.timestamp;
                }
                if (sAccel == null && sRotVec == null) snap = working.copy();
            } else if (type == Sensor.TYPE_ROTATION_VECTOR) {
                SensorManager.getRotationMatrixFromVector(rotMat, event.values);
                SensorManager.getOrientation(rotMat, orient);
                working.yaw = (float) Math.toDegrees(orient[0]);
                working.pitch = (float) Math.toDegrees(orient[1]);
                working.roll = (float) Math.toDegrees(orient[2]);
                snap = working.copy();
            } else if (type == Sensor.TYPE_MAGNETIC_FIELD) {
                working.magX = event.values[0];
                working.magY = event.values[1];
                working.magZ = event.values[2];
            }
        }
        if (snap != null && callback != null) {
            callback.onBuiltInSample(snap);
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}
}
