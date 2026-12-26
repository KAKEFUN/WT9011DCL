package com.liuxin.wt9011dcl.transport;

import com.liuxin.wt9011dcl.model.CanFrame;

public interface ICanBusAdapter {
    interface FrameListener {
        void onCanFrame(CanFrame frame);
        void onRawCanEvent(int eventType, byte[] data, int len);
    }

    String getName();
    boolean isAvailable();
    boolean open();
    void close();
    boolean sendFrame(CanFrame frame);
    void setListener(FrameListener listener);
}
