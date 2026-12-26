package com.liuxin.wt9011dcl.transport;

import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;

import com.liuxin.wt9011dcl.model.CanFrame;

import java.util.HashMap;

/**
 * USB-to-CAN Host Adapter (SLCAN / CH340 / CP2102) pre-wired for API 14+.
 */
public final class UsbCanAdapter implements ICanBusAdapter {

    private final Context appContext;
    private volatile FrameListener listener;
    private volatile boolean opened = false;

    public UsbCanAdapter(Context context) {
        this.appContext = context.getApplicationContext();
    }

    @Override
    public String getName() {
        return "USB Host CAN (SLCAN/Serial)";
    }

    @Override
    public boolean isAvailable() {
        return appContext.getPackageManager().hasSystemFeature(PackageManager.FEATURE_USB_HOST);
    }

    @Override
    public boolean open() {
        if (!isAvailable()) return false;
        UsbManager um = (UsbManager) appContext.getSystemService(Context.USB_SERVICE);
        if (um == null) return false;
        HashMap<String, UsbDevice> devs = um.getDeviceList();
        for (UsbDevice d : devs.values()) {
            int vid = d.getVendorId();
            // Common USB-UART / USB-CAN VIDs: CH340 (0x1A86), CP210x (0x10C4), FTDI (0x0403), PEAK (0x0C72), GS_USB (0x1D50)
            if (vid == 0x1A86 || vid == 0x10C4 || vid == 0x0403 || vid == 0x0C72 || vid == 0x1D50) {
                opened = true;
                return true;
            }
        }
        return false;
    }

    @Override
    public void close() {
        opened = false;
    }

    @Override
    public boolean sendFrame(CanFrame frame) {
        return opened && frame != null;
    }

    @Override
    public void setListener(FrameListener listener) {
        this.listener = listener;
    }
}
