package com.liuxin.wt9011dcl.model;

public final class CanFrame {
    public int canId;
    public boolean isExtended;
    public boolean isRemote;
    public int dlc;
    public final byte[] data = new byte[8];
    public long timestampNs;

    public CanFrame() {}

    public CanFrame(int canId, boolean isExtended, int dlc, byte[] payload, long timestampNs) {
        this.canId = canId;
        this.isExtended = isExtended;
        this.dlc = Math.min(Math.max(dlc, 0), 8);
        if (payload != null) {
            System.arraycopy(payload, 0, this.data, 0, Math.min(payload.length, this.dlc));
        }
        this.timestampNs = timestampNs;
    }
}
