package com.liuxin.wt9011dcl.model;

public final class ImuSample {
    public double timestampSec;
    // Acceleration (g)
    public float accX, accY, accZ = 1.0f;
    // Angular velocity (deg/s)
    public float gyroX, gyroY, gyroZ;
    // Euler angles (deg)
    public float roll, pitch, yaw;
    // Magnetic field (uT)
    public float magX, magY, magZ;
    // Quaternion
    public float q0 = 1.0f, q1, q2, q3;
    public boolean hasQuaternion;
    // Environment & status
    public float temperatureC = 25.0f;
    public float batteryVolts;
    public float batteryPercent;
    public int reg72MagType = 6;
    public String firmwareVersion = "--";

    // CAN Bus Telemetry Extension Slots
    public boolean canActive;
    public int canLastEventType;
    public long canFrameCount;
    public float canSpeedKmh;
    public float canRpm;
    public float canSteeringDeg;

    public ImuSample copy() {
        ImuSample c = new ImuSample();
        c.timestampSec = timestampSec;
        c.accX = accX; c.accY = accY; c.accZ = accZ;
        c.gyroX = gyroX; c.gyroY = gyroY; c.gyroZ = gyroZ;
        c.roll = roll; c.pitch = pitch; c.yaw = yaw;
        c.magX = magX; c.magY = magY; c.magZ = magZ;
        c.q0 = q0; c.q1 = q1; c.q2 = q2; c.q3 = q3;
        c.hasQuaternion = hasQuaternion;
        c.temperatureC = temperatureC;
        c.batteryVolts = batteryVolts;
        c.batteryPercent = batteryPercent;
        c.reg72MagType = reg72MagType;
        c.firmwareVersion = firmwareVersion;
        c.canActive = canActive;
        c.canLastEventType = canLastEventType;
        c.canFrameCount = canFrameCount;
        c.canSpeedKmh = canSpeedKmh;
        c.canRpm = canRpm;
        c.canSteeringDeg = canSteeringDeg;
        return c;
    }
}
