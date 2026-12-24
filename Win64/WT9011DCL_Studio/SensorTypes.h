#pragma once
#include <array>
#include <atomic>
#include <cstdint>
#include <deque>
#include <mutex>
#include <string>
#include <vector>

namespace wit {

enum class ConnectionState {
    Idle,
    Scanning,
    Connecting,
    Connected,
    DemoMode,
    Error
};

struct BleDeviceInfo {
    uint64_t address = 0;
    std::wstring macString;
    std::wstring name;
    int16_t rssi = -127;
};

struct ImuSample {
    double timestampSec = 0.0;
    // Acceleration (g)
    float accX = 0.0f, accY = 0.0f, accZ = 1.0f;
    // Angular velocity (deg/s)
    float gyroX = 0.0f, gyroY = 0.0f, gyroZ = 0.0f;
    // Euler angles (deg)
    float roll = 0.0f, pitch = 0.0f, yaw = 0.0f;
    // Magnetic field (uT)
    float magX = 0.0f, magY = 0.0f, magZ = 0.0f;
    // Quaternion
    float q0 = 1.0f, q1 = 0.0f, q2 = 0.0f, q3 = 0.0f;
    bool hasQuaternion = false;
    // Environment & status
    float temperatureC = 25.0f;
    float batteryVolts = 0.0f;
    float batteryPercent = 0.0f;
    int16_t reg72MagType = 6; // Default WT9011DCL /150.0 uT divisor
    std::wstring firmwareVersion = L"--";
};

class TelemetryStore {
public:
    static constexpr size_t kMaxHistory = 360;

    void PushSample(const ImuSample& sample) {
        std::lock_guard<std::mutex> lock(mutex_);
        latest_ = sample;
        history_.push_back(sample);
        if (history_.size() > kMaxHistory) {
            history_.pop_front();
        }
        totalPackets_++;
    }

    void ClearHistory() {
        std::lock_guard<std::mutex> lock(mutex_);
        history_.clear();
        totalPackets_ = 0;
    }

    void Snapshot(ImuSample& outLatest, std::vector<ImuSample>& outHistory, uint64_t& outPackets) const {
        std::lock_guard<std::mutex> lock(mutex_);
        outLatest = latest_;
        outHistory.assign(history_.begin(), history_.end());
        outPackets = totalPackets_;
    }

    ImuSample Latest() const {
        std::lock_guard<std::mutex> lock(mutex_);
        return latest_;
    }

private:
    mutable std::mutex mutex_;
    ImuSample latest_{};
    std::deque<ImuSample> history_;
    uint64_t totalPackets_ = 0;
};

} // namespace wit
