package com.liuxin.wt9011dcl.model;

import android.content.Context;
import android.os.Environment;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Records 3-axis IMU telemetry into separate per-axis CSV files under Download/WT9011DCL_Logs.
 */
public final class AxisCsvRecorder {

    private static final String[] FILE_NAMES = {
        "acc_x.csv", "acc_y.csv", "acc_z.csv",
        "gyro_x.csv", "gyro_y.csv", "gyro_z.csv",
        "angle_roll.csv", "angle_pitch.csv", "angle_yaw.csv"
    };

    private static final String[] HEADERS = {
        "timestamp_sec,acc_x_g", "timestamp_sec,acc_y_g", "timestamp_sec,acc_z_g",
        "timestamp_sec,gyro_x_dps", "timestamp_sec,gyro_y_dps", "timestamp_sec,gyro_z_dps",
        "timestamp_sec,roll_deg", "timestamp_sec,pitch_deg", "timestamp_sec,yaw_deg"
    };

    private final Context context;
    private final Object lock = new Object();
    private final boolean[] enabledAxes = {
        false, false, false, // Ax, Ay, Az
        false, false, false, // Gx, Gy, Gz
        true, true, true     // Roll, Pitch, Yaw
    };
    private BufferedWriter[] writers;
    private volatile boolean recording = false;
    private volatile long recordedSamples = 0;
    private volatile String lastDirPath = "--";

    public AxisCsvRecorder(Context ctx) {
        this.context = ctx.getApplicationContext();
    }

    public boolean isRecording() { return recording; }
    public long getRecordedSamples() { return recordedSamples; }
    public String getLastDirPath() { return lastDirPath; }

    public boolean isAxisEnabled(int idx) {
        return idx >= 0 && idx < enabledAxes.length && enabledAxes[idx];
    }

    public void toggleAxis(int idx) {
        if (recording || idx < 0 || idx >= enabledAxes.length) return;
        enabledAxes[idx] = !enabledAxes[idx];
    }

    public int getEnabledAxisCount() {
        int c = 0;
        for (boolean b : enabledAxes) if (b) c++;
        return c;
    }

    public boolean start() {
        synchronized (lock) {
            if (recording) return true;
            if (getEnabledAxisCount() == 0) return false;
            String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            File base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            File dir = new File(new File(base, "WT9011DCL_Logs"), stamp);
            if (!dir.exists() && !dir.mkdirs()) {
                File ext = context.getExternalFilesDir(null);
                dir = new File(new File(ext != null ? ext : context.getFilesDir(), "WT9011DCL_Logs"), stamp);
                if (!dir.exists() && !dir.mkdirs()) {
                    return false;
                }
            }

            writers = new BufferedWriter[FILE_NAMES.length];
            try {
                for (int i = 0; i < FILE_NAMES.length; i++) {
                    if (!enabledAxes[i]) continue;
                    writers[i] = new BufferedWriter(new FileWriter(new File(dir, FILE_NAMES[i]), false), 4096);
                    writers[i].write(HEADERS[i]);
                    writers[i].newLine();
                }
                lastDirPath = dir.getAbsolutePath();
                recordedSamples = 0;
                recording = true;
                return true;
            } catch (IOException e) {
                closeWritersLocked();
                return false;
            }
        }
    }

    public void writeSample(ImuSample s) {
        if (!recording || s == null) return;
        synchronized (lock) {
            if (!recording || writers == null) return;
            float[] vals = {
                s.accX, s.accY, s.accZ,
                s.gyroX, s.gyroY, s.gyroZ,
                s.roll, s.pitch, s.yaw
            };
            try {
                for (int i = 0; i < vals.length; i++) {
                    if (writers[i] == null) continue;
                    writers[i].write(String.format(Locale.US, "%.4f,%.5f", s.timestampSec, vals[i]));
                    writers[i].newLine();
                }
                recordedSamples++;
                if (recordedSamples % 25 == 0) {
                    for (BufferedWriter w : writers) {
                        if (w != null) w.flush();
                    }
                }
            } catch (IOException ignored) {}
        }
    }

    public void stop() {
        synchronized (lock) {
            recording = false;
            closeWritersLocked();
        }
    }

    private void closeWritersLocked() {
        if (writers != null) {
            for (int i = 0; i < writers.length; i++) {
                if (writers[i] != null) {
                    try { writers[i].flush(); writers[i].close(); } catch (IOException ignored) {}
                    writers[i] = null;
                }
            }
            writers = null;
        }
    }
}
