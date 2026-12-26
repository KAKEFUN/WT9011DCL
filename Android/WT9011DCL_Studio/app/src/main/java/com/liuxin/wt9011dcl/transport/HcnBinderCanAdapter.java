package com.liuxin.wt9011dcl.transport;

import android.content.Context;

import com.liuxin.wt9011dcl.model.CanFrame;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * Adapter for HCN MT8127 Android 5.1 head-unit bootclasspath CAN service:
 * com.hcn.auto.CanbusManager / ICanbusManager / IClientCanCallback.onCanbusEvent(int, byte[], int)
 */
public final class HcnBinderCanAdapter implements ICanBusAdapter {

    private final Context appContext;
    private volatile FrameListener listener;
    private Object canbusManager;
    private Object callbackProxy;
    private volatile boolean opened = false;

    public HcnBinderCanAdapter(Context context) {
        this.appContext = context.getApplicationContext();
    }

    @Override
    public String getName() {
        return "HCN Binder (canbusservice)";
    }

    @Override
    public boolean isAvailable() {
        try {
            Class.forName("com.hcn.auto.CanbusManager");
            Class.forName("com.hcn.auto.IClientCanCallback");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public synchronized boolean open() {
        if (opened) return true;
        try {
            Class<?> mgrCls = Class.forName("com.hcn.auto.CanbusManager");
            canbusManager = mgrCls.getMethod("getInstance").invoke(null);
            if (canbusManager == null) return false;

            canbusManager.getClass().getMethod("init", Context.class).invoke(canbusManager, appContext);

            Class<?> cbCls = Class.forName("com.hcn.auto.IClientCanCallback");
            callbackProxy = Proxy.newProxyInstance(
                    cbCls.getClassLoader(),
                    new Class<?>[]{ cbCls },
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            if ("onCanbusEvent".equals(method.getName()) && args != null && args.length >= 3) {
                                int eventType = ((Integer) args[0]).intValue();
                                byte[] data = (byte[]) args[1];
                                int len = ((Integer) args[2]).intValue();
                                FrameListener l = listener;
                                if (l != null) {
                                    l.onRawCanEvent(eventType, data, len);
                                    if (data != null && len > 0) {
                                        l.onCanFrame(new CanFrame(eventType, false, Math.min(len, 8), data, System.nanoTime()));
                                    }
                                }
                            }
                            return null;
                        }
                    });

            canbusManager.getClass().getMethod("setcallback", cbCls).invoke(canbusManager, callbackProxy);
            opened = true;
            return true;
        } catch (Throwable t) {
            opened = false;
            return false;
        }
    }

    @Override
    public synchronized void close() {
        if (!opened || canbusManager == null) return;
        try {
            Class<?> cbCls = Class.forName("com.hcn.auto.IClientCanCallback");
            canbusManager.getClass().getMethod("setcallback", cbCls).invoke(canbusManager, new Object[]{ null });
            canbusManager.getClass().getMethod("unInit").invoke(canbusManager);
        } catch (Throwable ignored) {
        }
        opened = false;
    }

    @Override
    public boolean sendFrame(CanFrame frame) {
        if (!opened || canbusManager == null || frame == null) return false;
        try {
            canbusManager.getClass().getMethod("sendCmd", byte[].class, int.class)
                    .invoke(canbusManager, frame.data, frame.dlc);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public void setListener(FrameListener listener) {
        this.listener = listener;
    }
}
