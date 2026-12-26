package com.liuxin.wt9011dcl.model;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;

public final class TelemetryStore {
    public static final int MAX_HISTORY = 240;

    private final Object lock = new Object();
    private ImuSample latest = new ImuSample();
    private final LinkedList<ImuSample> history = new LinkedList<ImuSample>();
    private long totalPackets = 0;

    public void pushSample(ImuSample sample) {
        ImuSample snap = sample.copy();
        synchronized (lock) {
            latest = snap;
            history.addLast(snap);
            if (history.size() > MAX_HISTORY) {
                history.removeFirst();
            }
            totalPackets++;
        }
    }

    public void clearHistory() {
        synchronized (lock) {
            history.clear();
            totalPackets = 0;
        }
    }

    public ImuSample getLatest() {
        synchronized (lock) {
            return latest;
        }
    }

    public List<ImuSample> snapshotHistory() {
        synchronized (lock) {
            return new ArrayList<ImuSample>(history);
        }
    }

    public long getTotalPackets() {
        synchronized (lock) {
            return totalPackets;
        }
    }
}
