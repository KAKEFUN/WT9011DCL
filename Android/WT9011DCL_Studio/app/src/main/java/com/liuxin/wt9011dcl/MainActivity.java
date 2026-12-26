package com.liuxin.wt9011dcl;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.opengl.GLSurfaceView;
import android.os.Build;
import android.os.Bundle;
import android.widget.FrameLayout;

import com.liuxin.wt9011dcl.transport.HcnBinderCanAdapter;
import com.liuxin.wt9011dcl.transport.UsbCanAdapter;
import com.liuxin.wt9011dcl.transport.WitBle5Transport;
import com.liuxin.wt9011dcl.ui.Gl3DRenderer;
import com.liuxin.wt9011dcl.ui.TelemetryOverlayView;

public class MainActivity extends Activity {

    private WitBle5Transport transport;
    private GLSurfaceView glView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (Build.VERSION.SDK_INT >= 23) {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                }, 100);
            }
        }

        transport = new WitBle5Transport(this);

        // Auto-attach CAN Bus adapter (HCN Binder on target Android 5.1 head unit, or USB-CAN)
        HcnBinderCanAdapter hcnCan = new HcnBinderCanAdapter(this);
        if (hcnCan.isAvailable()) {
            transport.attachCanAdapter(hcnCan);
        } else {
            UsbCanAdapter usbCan = new UsbCanAdapter(this);
            if (usbCan.isAvailable()) {
                transport.attachCanAdapter(usbCan);
            }
        }

        Gl3DRenderer renderer = new Gl3DRenderer(transport);
        TelemetryOverlayView overlay = new TelemetryOverlayView(this, transport, renderer);

        glView = new GLSurfaceView(this);
        glView.setEGLContextClientVersion(2);
        glView.setEGLConfigChooser(8, 8, 8, 8, 16, 0);
        glView.getHolder().setFormat(PixelFormat.TRANSLUCENT);
        glView.setZOrderMediaOverlay(true);
        glView.setRenderer(renderer);
        glView.setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);

        FrameLayout root = new FrameLayout(this);
        root.addView(overlay);
        root.addView(glView);
        setContentView(root);

        transport.start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (glView != null) glView.onResume();
    }

    @Override
    protected void onPause() {
        if (glView != null) glView.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (transport != null) transport.stop();
        super.onDestroy();
    }
}
