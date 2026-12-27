package com.liuxin.wt9011dcl.transport;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import com.liuxin.wt9011dcl.model.AxisCsvRecorder;
import com.liuxin.wt9011dcl.model.CanFrame;
import com.liuxin.wt9011dcl.model.ImuSample;
import com.liuxin.wt9011dcl.model.TelemetryStore;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@SuppressLint("MissingPermission")
public final class WitBle5Transport {

    public enum State {
        IDLE, SCANNING, CONNECTING, CONNECTED, DEMO_MODE, ERROR
    }

    private static final UUID UUID_SVC_BLE5  = UUID.fromString("0000ffe5-0000-1000-8000-00805f9a34fb");
    private static final UUID UUID_WR_BLE5   = UUID.fromString("0000ffe9-0000-1000-8000-00805f9a34fb");
    private static final UUID UUID_RD_BLE5   = UUID.fromString("0000ffe4-0000-1000-8000-00805f9a34fb");

    private static final UUID UUID_SVC_DUAL  = UUID.fromString("49535343-fe7d-4ae5-8fa9-9fafd205e455");
    private static final UUID UUID_WR_DUAL   = UUID.fromString("49535343-8841-43f4-a8d4-ecbe34729bb3");
    private static final UUID UUID_RD_DUAL   = UUID.fromString("49535343-1e4d-4bd9-ba61-23c647249616");
    private static final UUID UUID_CCCD      = UUID.fromString("00002902-0000-1000-8000-00805f9a34fb");

    private final Context context;
    private final TelemetryStore store = new TelemetryStore();
    private final ImuSample working = new ImuSample();
    private final Object sampleLock = new Object();
    private final ByteArrayOutputStream rxBuf = new ByteArrayOutputStream();

    private volatile State state = State.IDLE;
    private volatile boolean running = false;
    private volatile boolean demoMode = false;
    private volatile boolean flip180 = true; // Compensate inverted Z-axis / face-up +180deg roll
    private volatile String statusText = "Initializing BLE 5.0...";
    private volatile String activeDeviceName = "No Sensor";
    private volatile String activeMac = "--";
    private volatile int activeRssi = -127;
    private volatile float packetRateHz = 0.0f;
    private volatile long rxByteCount = 0;
    private volatile long parsedPacketCount = 0;
    private volatile boolean cccdReady = false;
    private volatile String diagText = "BLE: idle";
    private volatile String lastCanHex = "--";
    private volatile String lastBleHex = "--";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<BluetoothDevice> discoveredDevices = new ArrayList<BluetoothDevice>();
    private int connectGeneration = 0;

    private BluetoothAdapter btAdapter;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic writeChar;
    private long connectTimeMs = 0;
    private long startTimeNs = System.nanoTime();
    private long rateWinStartMs = System.currentTimeMillis();
    private int rateWinCount = 0;

    private Object leScannerCallback;
    private Object legacyLeCallback;
    private Thread workerThread;

    // Optional CAN Bus adapter
    private ICanBusAdapter canAdapter;
    private final AxisCsvRecorder recorder;
    private BuiltInImuSource builtInImu;
    private volatile boolean useBuiltInImu = false;

    public WitBle5Transport(Context ctx) {
        this.context = ctx.getApplicationContext();
        this.recorder = new AxisCsvRecorder(this.context);
        this.builtInImu = BuiltInImuSource.probeAndCreate(this.context);
    }

    public TelemetryStore getStore() { return store; }
    public State getState() { return state; }
    public String getStatusText() { return statusText; }
    public String getActiveDeviceName() { return activeDeviceName; }
    public String getActiveMac() { return activeMac; }
    public int getActiveRssi() { return activeRssi; }
    public float getPacketRateHz() { return packetRateHz; }
    public boolean isDemoMode() { return demoMode; }
    public long getRxByteCount() { return rxByteCount; }
    public String getDiagText() { return diagText; }
    public String getLastCanHex() { return lastCanHex; }
    public boolean isRecording() { return recorder.isRecording(); }
    public long getRecordedSamples() { return recorder.getRecordedSamples(); }
    public String getLastRecordPath() { return recorder.getLastDirPath(); }
    public boolean isAxisEnabled(int idx) { return recorder.isAxisEnabled(idx); }
    public void toggleAxis(int idx) { recorder.toggleAxis(idx); }
    public int getEnabledAxisCount() { return recorder.getEnabledAxisCount(); }
    public boolean isFlip180() { return flip180; }
    public void toggleFlip180() {
        flip180 = !flip180;
        diagText = "MOUNT: Flip180 " + (flip180 ? "ON" : "OFF");
    }

    public boolean hasBuiltInImu() { return builtInImu != null; }
    public BuiltInImuSource getBuiltInImu() { return builtInImu; }
    public boolean isUseBuiltInImu() { return useBuiltInImu; }

    public boolean probeBuiltInImu() {
        if (builtInImu != null && builtInImu.isActive()) builtInImu.stop();
        builtInImu = BuiltInImuSource.probeAndCreate(context);
        if (builtInImu != null) {
            diagText = "BUILTIN: " + builtInImu.getProbeSummary();
            return true;
        } else {
            useBuiltInImu = false;
            diagText = "BUILTIN: No internal IMU sensors found";
            return false;
        }
    }

    public void setUseBuiltInImu(boolean enable) {
        if (enable) {
            if (builtInImu == null && !probeBuiltInImu()) return;
            demoMode = false;
            useBuiltInImu = true;
            connectGeneration++;
            stopBleScan();
            disconnectGatt();
            store.clearHistory();
            packetRateHz = 0.0f;
            activeDeviceName = "BUILT-IN IMU";
            activeMac = "INTERNAL";
            activeRssi = 0;
            state = State.CONNECTED;
            statusText = "Built-in IMU Active (" + builtInImu.getProbeSummary() + ")";
            diagText = "BUILTIN: streaming " + builtInImu.getProbeSummary();
            builtInImu.start(new BuiltInImuSource.SampleCallback() {
                @Override
                public void onBuiltInSample(ImuSample sample) {
                    if (!useBuiltInImu) return;
                    pushNormalizedSample(sample);
                }
            });
        } else {
            useBuiltInImu = false;
            if (builtInImu != null) builtInImu.stop();
            rescan();
        }
    }

    public void toggleRecording() {
        if (recorder.isRecording()) {
            long n = recorder.getRecordedSamples();
            recorder.stop();
            diagText = "REC saved " + n + " samples -> " + recorder.getLastDirPath();
        } else {
            if (recorder.getEnabledAxisCount() == 0) {
                diagText = "REC: select at least 1 axis first!";
                return;
            }
            boolean ok = recorder.start();
            diagText = ok ? ("REC (" + recorder.getEnabledAxisCount() + " axes) -> " + recorder.getLastDirPath()) : "REC failed (storage permission?)";
        }
    }

    public void attachCanAdapter(ICanBusAdapter adapter) {
        this.canAdapter = adapter;
        if (adapter != null) {
            adapter.setListener(new ICanBusAdapter.FrameListener() {
                @Override
                public void onCanFrame(CanFrame frame) {
                    synchronized (sampleLock) {
                        working.canActive = true;
                        working.canFrameCount++;
                    }
                }

                @Override
                public void onRawCanEvent(int eventType, byte[] data, int len) {
                    synchronized (sampleLock) {
                        working.canActive = true;
                        working.canLastEventType = eventType;
                        working.canFrameCount++;
                    }
                    if (data != null && len > 0) {
                        StringBuilder sb = new StringBuilder();
                        int n = Math.min(len, 8);
                        for (int i = 0; i < n; i++) {
                            sb.append(String.format(Locale.US, "%02X ", data[i] & 0xFF));
                        }
                        lastCanHex = sb.toString().trim();
                    }
                }
            });
            adapter.open();
        }
    }

    public void start() {
        if (running) return;
        running = true;
        startTimeNs = System.nanoTime();
        startBleScan();
        workerThread = new Thread(new Runnable() {
            @Override
            public void run() {
                workerLoop();
            }
        }, "WitBleWorker");
        workerThread.start();
    }

    public void stop() {
        running = false;
        recorder.stop();
        if (builtInImu != null) builtInImu.stop();
        stopBleScan();
        disconnectGatt();
        if (canAdapter != null) canAdapter.close();
        if (workerThread != null) {
            try { workerThread.join(500); } catch (InterruptedException ignored) {}
        }
    }

    public void releaseBluetooth() {
        demoMode = false;
        connectGeneration++;
        stopBleScan();
        disconnectGatt();
        state = State.IDLE;
        activeDeviceName = "Released";
        activeMac = "--";
        activeRssi = -127;
        packetRateHz = 0.0f;
        cccdReady = false;
        statusText = "Bluetooth Released";
        diagText = "BLE: released (tap Rescan to reconnect)";
    }

    public void rescan() {
        demoMode = false;
        useBuiltInImu = false;
        if (builtInImu != null) builtInImu.stop();
        connectGeneration++;
        disconnectGatt();
        store.clearHistory();
        packetRateHz = 0.0f;
        rxByteCount = 0;
        parsedPacketCount = 0;
        cccdReady = false;
        lastBleHex = "--";
        synchronized (discoveredDevices) { discoveredDevices.clear(); }
        stopBleScan();
        startBleScan();
    }

    public void setDemoMode(boolean enable) {
        demoMode = enable;
        if (enable) {
            stopBleScan();
            disconnectGatt();
            state = State.DEMO_MODE;
            statusText = "Simulated WT9011DCL-BT5.0 Telemetry";
            activeDeviceName = "WT9011DCL-SIM";
            activeMac = "DE:M0:90:11:DC:L5";
            activeRssi = -42;
            store.clearHistory();
        } else {
            rescan();
        }
    }

    private void startBleScan() {
        if (demoMode) return;
        if (Build.VERSION.SDK_INT < 18 || !context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) {
            state = State.ERROR;
            statusText = "BLE requires Android 4.3+ — Use Demo Mode or CAN";
            return;
        }
        try {
            BluetoothManager bm = (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
            btAdapter = (bm != null) ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();
            if (btAdapter == null || !btAdapter.isEnabled()) {
                state = State.ERROR;
                statusText = "Bluetooth disabled — Enable BT or use Demo Mode";
                return;
            }
            state = State.SCANNING;
            statusText = "Scanning for WT9011DCL / HC BLE 5.0...";
            if (Build.VERSION.SDK_INT >= 21) {
                BluetoothLeScanner scanner = btAdapter.getBluetoothLeScanner();
                if (scanner != null) {
                    ScanCallback cb = new ScanCallback() {
                        @Override
                        public void onScanResult(int callbackType, ScanResult result) {
                            if (result != null && result.getDevice() != null) {
                                handleDiscoveredDevice(result.getDevice(), result.getRssi());
                            }
                        }
                    };
                    leScannerCallback = cb;
                    scanner.startScan(cb);
                }
            } else {
                BluetoothAdapter.LeScanCallback cb = new BluetoothAdapter.LeScanCallback() {
                    @Override
                    public void onLeScan(BluetoothDevice device, int rssi, byte[] scanRecord) {
                        handleDiscoveredDevice(device, rssi);
                    }
                };
                legacyLeCallback = cb;
                btAdapter.startLeScan(cb);
            }
        } catch (Throwable t) {
            state = State.ERROR;
            statusText = "BLE Scan error: " + t.getMessage();
        }
    }

    private void stopBleScan() {
        try {
            if (btAdapter == null) return;
            if (Build.VERSION.SDK_INT >= 21 && leScannerCallback != null) {
                BluetoothLeScanner scanner = btAdapter.getBluetoothLeScanner();
                if (scanner != null) scanner.stopScan((ScanCallback) leScannerCallback);
                leScannerCallback = null;
            } else if (legacyLeCallback != null) {
                btAdapter.stopLeScan((BluetoothAdapter.LeScanCallback) legacyLeCallback);
                legacyLeCallback = null;
            }
        } catch (Throwable ignored) {}
    }

    private synchronized void handleDiscoveredDevice(final BluetoothDevice device, final int rssi) {
        if (demoMode || state != State.SCANNING) return;
        final String name = device.getName();
        if (name == null) return;
        if (!name.contains("WT") && !name.contains("HC")) return;

        synchronized (discoveredDevices) {
            boolean known = false;
            for (BluetoothDevice d : discoveredDevices) {
                if (d.getAddress() != null && d.getAddress().equals(device.getAddress())) {
                    known = true;
                    break;
                }
            }
            if (!known) discoveredDevices.add(device);
        }

        stopBleScan();
        state = State.CONNECTING;
        activeDeviceName = name;
        activeMac = device.getAddress();
        activeRssi = rssi;
        statusText = "Connecting to " + name + "...";
        diagText = "BLE: found " + name + " (" + rssi + "dBm), connecting in 400ms";
        final int gen = ++connectGeneration;

        final BluetoothGattCallback gattCb = new BluetoothGattCallback() {
            @Override
            public void onConnectionStateChange(final BluetoothGatt g, int status, int newState) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    statusText = "Discovering GATT services...";
                    diagText = "BLE: GATT connected (st=" + status + "), discovering services";
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (gatt == g) g.discoverServices();
                        }
                    });
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    diagText = "BLE: disconnected (st=" + status + "), rescanning";
                    state = State.SCANNING;
                    statusText = "Disconnected (st=" + status + ") — Rescanning...";
                    disconnectGatt();
                    mainHandler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (running && !demoMode) startBleScan();
                        }
                    }, 500);
                }
            }

            @Override
            public void onServicesDiscovered(BluetoothGatt g, int status) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    diagText = "BLE: discoverServices failed st=" + status;
                    return;
                }
                cccdReady = false;
                StringBuilder svcList = new StringBuilder();
                for (BluetoothGattService s : g.getServices()) {
                    if (svcList.length() > 0) svcList.append(",");
                    String u = s.getUuid().toString();
                    svcList.append(u.length() >= 8 ? u.substring(4, 8) : u);
                }

                BluetoothGattService svc = g.getService(UUID_SVC_BLE5);
                UUID wrUuid = UUID_WR_BLE5;
                UUID rdUuid = UUID_RD_BLE5;
                if (svc == null) {
                    svc = g.getService(UUID_SVC_DUAL);
                    wrUuid = UUID_WR_DUAL;
                    rdUuid = UUID_RD_DUAL;
                }

                BluetoothGattCharacteristic notifyChar = null;
                if (svc != null) {
                    writeChar = svc.getCharacteristic(wrUuid);
                    notifyChar = svc.getCharacteristic(rdUuid);
                }

                // Fallback for non-standard BLE modules: pick first NOTIFY/INDICATE and WRITE characteristic
                if (notifyChar == null) {
                    for (BluetoothGattService s : g.getServices()) {
                        for (BluetoothGattCharacteristic c : s.getCharacteristics()) {
                            int props = c.getProperties();
                            String cu = c.getUuid().toString().toLowerCase(Locale.US);
                            if (cu.startsWith("00002a")) continue;
                            if (notifyChar == null && (props & (BluetoothGattCharacteristic.PROPERTY_NOTIFY
                                    | BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0) {
                                notifyChar = c;
                            }
                            if (writeChar == null && (props & (BluetoothGattCharacteristic.PROPERTY_WRITE
                                    | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0) {
                                writeChar = c;
                            }
                        }
                        if (notifyChar != null) break;
                    }
                }

                if (writeChar != null) {
                    int wProps = writeChar.getProperties();
                    if ((wProps & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
                        writeChar.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
                    } else {
                        writeChar.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
                    }
                }

                if (notifyChar == null) {
                    diagText = "BLE: no notify char! svcs=[" + svcList + "]";
                    statusText = "No notify UUID (" + svcList + ")";
                    return;
                }

                boolean notifOk = g.setCharacteristicNotification(notifyChar, true);
                BluetoothGattDescriptor desc = notifyChar.getDescriptor(UUID_CCCD);
                if (desc == null && notifyChar.getDescriptors() != null && !notifyChar.getDescriptors().isEmpty()) {
                    desc = notifyChar.getDescriptors().get(0);
                }
                boolean descOk = false;
                if (desc != null) {
                    int props = notifyChar.getProperties();
                    desc.setValue((props & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
                            ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                            : BluetoothGattDescriptor.ENABLE_INDICATION_VALUE);
                    descOk = g.writeDescriptor(desc);
                    if (!descOk) cccdReady = true;
                } else {
                    cccdReady = true;
                }
                connectTimeMs = System.currentTimeMillis();
                state = State.CONNECTED;
                statusText = "Connected — Waiting WT9011DCL data";
                String nu = notifyChar.getUuid().toString();
                String nShort = nu.length() >= 8 ? nu.substring(4, 8) : nu;
                diagText = "BLE: svcs=[" + svcList + "] notify=" + nShort + " set=" + notifOk + " cccd=" + descOk;
            }

            @Override
            public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
                cccdReady = true;
                diagText = "BLE: CCCD st=" + status + " RX=" + rxByteCount + "B PKT=" + parsedPacketCount;
            }

            @Override
            public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
                byte[] val = c.getValue();
                if (val != null && val.length > 0) {
                    rxByteCount += val.length;
                    StringBuilder hx = new StringBuilder();
                    int n = Math.min(val.length, 6);
                    for (int i = 0; i < n; i++) {
                        hx.append(String.format(Locale.US, "%02X ", val[i] & 0xFF));
                    }
                    lastBleHex = hx.toString().trim();
                    processIncomingBytes(val);
                    statusText = "Connected — Streaming BLE (" + String.format(Locale.US, "%.0fHz", packetRateHz) + ")";
                    diagText = "BLE: RX=" + rxByteCount + "B PKT=" + parsedPacketCount + " [" + lastBleHex + "]";
                }
            }
        };

        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!running || demoMode || gen != connectGeneration) return;
                try {
                    if (Build.VERSION.SDK_INT >= 23) {
                        gatt = device.connectGatt(context, false, gattCb, BluetoothDevice.TRANSPORT_LE);
                    } else {
                        gatt = device.connectGatt(context, false, gattCb);
                    }
                } catch (Throwable t) {
                    diagText = "BLE: connectGatt err " + t.getMessage();
                    state = State.ERROR;
                }
            }
        }, 400);
    }

    private synchronized void disconnectGatt() {
        if (gatt != null) {
            try { gatt.disconnect(); gatt.close(); } catch (Throwable ignored) {}
            gatt = null;
        }
        writeChar = null;
        synchronized (rxBuf) { rxBuf.reset(); }
    }

    private void processIncomingBytes(byte[] bytes) {
        synchronized (rxBuf) {
            rxBuf.write(bytes, 0, bytes.length);
            byte[] buf = rxBuf.toByteArray();
            if (buf.length > 4096) {
                byte[] tail = new byte[64];
                System.arraycopy(buf, buf.length - 64, tail, 0, 64);
                buf = tail;
            }
            int off = 0;
            while (buf.length - off >= 11) {
                if ((buf[off] & 0xFF) != 0x55) {
                    off++;
                    continue;
                }
                int type = buf[off + 1] & 0xFF;
                if ((type == 0x61 || type == 0x71) && (buf.length - off >= 20)) {
                    if (type == 0x61) parsePacket61(buf, off);
                    else parsePacket71(buf, off);
                    off += 20;
                } else if (type >= 0x50 && type <= 0x5A) {
                    int sum = 0;
                    for (int i = 0; i < 10; i++) sum += (buf[off + i] & 0xFF);
                    if ((sum & 0xFF) == (buf[off + 10] & 0xFF)) {
                        parsePacket11(buf, off, type);
                        off += 11;
                    } else {
                        off++;
                    }
                } else if (type == 0x61 || type == 0x71) {
                    // Wait for remaining bytes of 20-byte frame
                    break;
                } else {
                    off++;
                }
            }
            rxBuf.reset();
            if (off < buf.length) {
                rxBuf.write(buf, off, buf.length - off);
            }
        }
    }

    private void commitWorkingSample() {
        if (useBuiltInImu) return;
        ImuSample snap;
        synchronized (sampleLock) {
            working.timestampSec = (System.nanoTime() - startTimeNs) / 1e9;
            snap = working.copy();
        }
        pushNormalizedSample(snap);
    }

    private void pushNormalizedSample(ImuSample snap) {
        long nowMs = System.currentTimeMillis();
        rateWinCount++;
        parsedPacketCount++;
        if (nowMs - rateWinStartMs >= 500) {
            packetRateHz = rateWinCount * 1000.0f / (nowMs - rateWinStartMs);
            rateWinCount = 0;
            rateWinStartMs = nowMs;
        }
        if (flip180 && !demoMode) {
            float r = snap.roll + 180.0f;
            while (r > 180.0f) r -= 360.0f;
            while (r < -180.0f) r += 360.0f;
            snap.roll = r;
            snap.pitch = -snap.pitch;
            snap.accY = -snap.accY;
            snap.accZ = -snap.accZ;
            snap.gyroY = -snap.gyroY;
            snap.gyroZ = -snap.gyroZ;
        }
        store.pushSample(snap);
        recorder.writeSample(snap);
    }

    private void parsePacket11(byte[] p, int o, int type) {
        synchronized (sampleLock) {
            if (type == 0x51) {
                working.accX = readInt16LE(p, o + 2) / 32768.0f * 16.0f;
                working.accY = readInt16LE(p, o + 4) / 32768.0f * 16.0f;
                working.accZ = readInt16LE(p, o + 6) / 32768.0f * 16.0f;
                working.temperatureC = readInt16LE(p, o + 8) / 100.0f;
            } else if (type == 0x52) {
                working.gyroX = readInt16LE(p, o + 2) / 32768.0f * 2000.0f;
                working.gyroY = readInt16LE(p, o + 4) / 32768.0f * 2000.0f;
                working.gyroZ = readInt16LE(p, o + 6) / 32768.0f * 2000.0f;
            } else if (type == 0x53) {
                working.roll  = readInt16LE(p, o + 2) / 32768.0f * 180.0f;
                working.pitch = readInt16LE(p, o + 4) / 32768.0f * 180.0f;
                working.yaw   = readInt16LE(p, o + 6) / 32768.0f * 180.0f;
            } else if (type == 0x54) {
                working.magX = readInt16LE(p, o + 2);
                working.magY = readInt16LE(p, o + 4);
                working.magZ = readInt16LE(p, o + 6);
            } else if (type == 0x59) {
                working.q0 = readInt16LE(p, o + 2) / 32768.0f;
                working.q1 = readInt16LE(p, o + 4) / 32768.0f;
                working.q2 = readInt16LE(p, o + 6) / 32768.0f;
                working.q3 = readInt16LE(p, o + 8) / 32768.0f;
                working.hasQuaternion = true;
            }
        }
        if (type == 0x53 || type == 0x51) {
            commitWorkingSample();
        }
    }

    private static short readInt16LE(byte[] b, int o) {
        return (short) ((b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8));
    }

    private void parsePacket61(byte[] p, int o) {
        synchronized (sampleLock) {
            working.accX  = readInt16LE(p, o + 2)  / 32768.0f * 16.0f;
            working.accY  = readInt16LE(p, o + 4)  / 32768.0f * 16.0f;
            working.accZ  = readInt16LE(p, o + 6)  / 32768.0f * 16.0f;
            working.gyroX = readInt16LE(p, o + 8)  / 32768.0f * 2000.0f;
            working.gyroY = readInt16LE(p, o + 10) / 32768.0f * 2000.0f;
            working.gyroZ = readInt16LE(p, o + 12) / 32768.0f * 2000.0f;
            working.roll  = readInt16LE(p, o + 14) / 32768.0f * 180.0f;
            working.pitch = readInt16LE(p, o + 16) / 32768.0f * 180.0f;
            working.yaw   = readInt16LE(p, o + 18) / 32768.0f * 180.0f;
        }
        commitWorkingSample();
    }

    private void parsePacket71(byte[] p, int o) {
        int startReg = (p[o + 2] & 0xFF) | ((p[o + 3] & 0xFF) << 8);
        synchronized (sampleLock) {
            switch (startReg) {
                case 0x3A:
                    working.magX = magToUt(working.reg72MagType, readInt16LE(p, o + 4));
                    working.magY = magToUt(working.reg72MagType, readInt16LE(p, o + 6));
                    working.magZ = magToUt(working.reg72MagType, readInt16LE(p, o + 8));
                    break;
                case 0x51:
                    working.q0 = readInt16LE(p, o + 4) / 32768.0f;
                    working.q1 = readInt16LE(p, o + 6) / 32768.0f;
                    working.q2 = readInt16LE(p, o + 8) / 32768.0f;
                    working.q3 = readInt16LE(p, o + 10) / 32768.0f;
                    working.hasQuaternion = true;
                    break;
                case 0x40:
                    working.temperatureC = readInt16LE(p, o + 4) / 100.0f;
                    break;
                case 0x64:
                    working.batteryVolts = readInt16LE(p, o + 4) / 100.0f;
                    working.batteryPercent = batteryPercent(working.batteryVolts);
                    break;
                case 0x72:
                    int mt = readInt16LE(p, o + 4);
                    if (mt >= 2 && mt <= 7) working.reg72MagType = mt;
                    break;
                case 0x2E:
                    int v1L = p[o + 4] & 0xFF, v1H = p[o + 5] & 0xFF;
                    int v2L = p[o + 6] & 0xFF, v2H = p[o + 7] & 0xFF;
                    if ((v2H & 0x80) != 0) {
                        int pro = (((v2H & 0x7F) << 8 | v2L) << 2) | (v1H >> 6);
                        working.firmwareVersion = pro + "." + (v1H & 0x3F) + "." + v1L;
                    } else {
                        working.firmwareVersion = String.valueOf(readInt16LE(p, o + 4) & 0xFFFF);
                    }
                    break;
            }
        }
    }

    private void workerLoop() {
        double simT = 0.0;
        int tick = 0;
        while (running) {
            if (demoMode) {
                stepDemo(simT);
                simT += 1.0 / 60.0;
                try { Thread.sleep(16); } catch (InterruptedException ignored) {}
                continue;
            }
            if (state == State.CONNECTED && cccdReady && System.currentTimeMillis() - connectTimeMs >= 1200) {
                if (rxByteCount == 0 && tick == 0) {
                    // Nudge WT9011DCL to output 50Hz if paused
                    writeCmd(new byte[]{(byte)0xFF, (byte)0xAA, 0x03, 0x08, 0x00});
                    sleepQuiet(80);
                }
                if ("--".equals(working.firmwareVersion)) {
                    writeCmd(new byte[]{(byte)0xFF, (byte)0xAA, 0x27, 0x2E, 0x00});
                    sleepQuiet(80);
                }
                if (tick == 0) {
                    writeCmd(new byte[]{(byte)0xFF, (byte)0xAA, 0x27, 0x72, 0x00});
                    sleepQuiet(80);
                }
                writeCmd(new byte[]{(byte)0xFF, (byte)0xAA, 0x27, 0x3A, 0x00});
                sleepQuiet(60);
                writeCmd(new byte[]{(byte)0xFF, (byte)0xAA, 0x27, 0x51, 0x00});
                sleepQuiet(60);
                if (tick < 3 || tick % 25 == 0) {
                    writeCmd(new byte[]{(byte)0xFF, (byte)0xAA, 0x27, 0x40, 0x00});
                    sleepQuiet(60);
                    writeCmd(new byte[]{(byte)0xFF, (byte)0xAA, 0x27, 0x64, 0x00});
                }
                tick++;
                sleepQuiet(150);
            } else {
                sleepQuiet(200);
            }
        }
    }

    private boolean writeCmd(byte[] data) {
        if (gatt == null || writeChar == null || state != State.CONNECTED) return false;
        try {
            writeChar.setValue(data);
            return gatt.writeCharacteristic(writeChar);
        } catch (Throwable t) {
            return false;
        }
    }

    public void sendUnlockedCmd(final byte reg, final byte low, final byte high, final boolean save) {
        if (demoMode || state != State.CONNECTED) return;
        new Thread(new Runnable() {
            @Override
            public void run() {
                writeCmd(new byte[]{(byte)0xFF, (byte)0xAA, 0x69, (byte)0x88, (byte)0xB5});
                sleepQuiet(60);
                writeCmd(new byte[]{(byte)0xFF, (byte)0xAA, reg, low, high});
                if (save) {
                    sleepQuiet(60);
                    writeCmd(new byte[]{(byte)0xFF, (byte)0xAA, 0x00, 0x00, 0x00});
                }
            }
        }).start();
    }

    public void sendAccelCal() { sendUnlockedCmd((byte)0x01, (byte)0x01, (byte)0x00, true); }
    public void sendStartMagCal() { sendUnlockedCmd((byte)0x01, (byte)0x07, (byte)0x00, false); }
    public void sendEndMagCal() { sendUnlockedCmd((byte)0x01, (byte)0x00, (byte)0x00, true); }
    public void sendZeroYaw() { sendUnlockedCmd((byte)0x01, (byte)0x04, (byte)0x00, false); }
    public void sendReturnRate(byte rate) { sendUnlockedCmd((byte)0x03, rate, (byte)0x00, true); }
    public void sendAlgorithm(boolean sixAxis) { sendUnlockedCmd((byte)0x24, (byte)(sixAxis ? 1 : 0), (byte)0x00, true); }

    public void sendOneClickCal() {
        if (demoMode) {
            diagText = "CAL: Demo mode (connect real WT9011DCL)";
            return;
        }
        if (state != State.CONNECTED) {
            diagText = "CAL: Not connected";
            return;
        }
        statusText = "Calibrating Accel + Zero Yaw...";
        diagText = "CAL: unlocking -> Accel Cal -> Zero Yaw -> Save";
        new Thread(new Runnable() {
            @Override
            public void run() {
                writeCmd(new byte[]{(byte)0xFF, (byte)0xAA, 0x69, (byte)0x88, (byte)0xB5});
                sleepQuiet(80);
                writeCmd(new byte[]{(byte)0xFF, (byte)0xAA, 0x01, 0x01, 0x00}); // Accel Cal
                sleepQuiet(150);
                writeCmd(new byte[]{(byte)0xFF, (byte)0xAA, 0x01, 0x04, 0x00}); // Zero Yaw
                sleepQuiet(100);
                writeCmd(new byte[]{(byte)0xFF, (byte)0xAA, 0x00, 0x00, 0x00}); // Save
                diagText = "CAL: One-Click Cal done (Accel + Yaw saved)";
                statusText = "Connected — Calibrated";
            }
        }).start();
    }

    private void stepDemo(double t) {
        float roll  = 24.0f * (float)Math.sin(t * 1.15) + 6.0f * (float)Math.cos(t * 2.7);
        float pitch = 16.0f * (float)Math.cos(t * 0.85) + 4.0f * (float)Math.sin(t * 2.1);
        float yaw   = (float)((t * 28.0) % 360.0) - 180.0f;

        float d2r = (float)(Math.PI / 180.0);
        float r = roll * d2r * 0.5f, p = pitch * d2r * 0.5f, y = yaw * d2r * 0.5f;
        float cy = (float)Math.cos(y), sy = (float)Math.sin(y);
        float cp = (float)Math.cos(p), sp = (float)Math.sin(p);
        float cr = (float)Math.cos(r), sr = (float)Math.sin(r);

        ImuSample s = new ImuSample();
        s.timestampSec = t;
        s.q0 = cr * cp * cy + sr * sp * sy;
        s.q1 = sr * cp * cy - cr * sp * sy;
        s.q2 = cr * sp * cy + sr * cp * sy;
        s.q3 = cr * cp * sy - sr * sp * cy;
        s.hasQuaternion = true;
        s.roll = roll; s.pitch = pitch; s.yaw = yaw;
        s.accX = -(float)Math.sin(pitch * d2r) + 0.08f * (float)Math.sin(t * 7.3);
        s.accY = (float)(Math.cos(pitch * d2r) * Math.sin(roll * d2r)) + 0.06f * (float)Math.cos(t * 5.9);
        s.accZ = (float)(Math.cos(pitch * d2r) * Math.cos(roll * d2r)) + 0.05f * (float)Math.sin(t * 9.1);
        s.gyroX = 28.0f * (float)Math.cos(t * 1.15);
        s.gyroY = -14.0f * (float)Math.sin(t * 0.85);
        s.gyroZ = 28.0f + 5.0f * (float)Math.sin(t * 1.9);
        s.magX = 32.0f * (float)Math.cos(yaw * d2r);
        s.magY = -32.0f * (float)Math.sin(yaw * d2r);
        s.magZ = -28.0f;
        s.temperatureC = 31.4f;
        s.batteryVolts = 3.92f;
        s.batteryPercent = batteryPercent(s.batteryVolts);
        s.firmwareVersion = "10080.1.3";
        synchronized (sampleLock) {
            s.canActive = working.canActive;
            s.canFrameCount = working.canFrameCount;
            s.canLastEventType = working.canLastEventType;
        }
        packetRateHz = 60.0f;
        store.pushSample(s);
    }

    private static float magToUt(int reg72, short raw) {
        switch (reg72) {
            case 2: return raw * 0.15f;
            case 3: return raw * 0.013f;
            case 4: return raw * 0.058f;
            case 5: return raw * 0.098f;
            case 6: return raw / 150.0f;
            case 7: return raw * 0.020f;
            default: return raw / 150.0f;
        }
    }

    private static float batteryPercent(float v) {
        final float[][] c = {
            {3.40f,0},{3.50f,5},{3.68f,10},{3.70f,15},{3.73f,20},{3.77f,30},
            {3.79f,40},{3.82f,50},{3.87f,60},{3.93f,75},{3.96f,90},{3.99f,100}
        };
        if (v <= c[0][0]) return 0;
        if (v >= c[c.length - 1][0]) return 100;
        for (int i = 0; i < c.length - 1; i++) {
            if (v <= c[i + 1][0]) {
                float t = (v - c[i][0]) / (c[i + 1][0] - c[i][0]);
                return c[i][1] + t * (c[i + 1][1] - c[i][1]);
            }
        }
        return 100;
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }
}
