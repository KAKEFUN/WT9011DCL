#pragma once
#include "SensorTypes.h"

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include <winrt/Windows.Devices.Bluetooth.h>
#include <winrt/Windows.Devices.Bluetooth.Advertisement.h>
#include <winrt/Windows.Devices.Bluetooth.GenericAttributeProfile.h>
#include <winrt/Windows.Foundation.h>

namespace wit {

class WitBleManager {
public:
    WitBleManager();
    ~WitBleManager();

    WitBleManager(const WitBleManager&) = delete;
    WitBleManager& operator=(const WitBleManager&) = delete;

    void Start();
    void Stop();

    void Rescan();
    void SetDemoMode(bool enabled);
    bool IsDemoMode() const { return demoMode_.load(); }

    void ConnectToDevice(uint64_t address, const std::wstring& name, int16_t rssi);

    // WT9011DCL-BT5.0 Commands
    void SendAccelCalibration();
    void SendStartMagCalibration();
    void SendEndMagCalibration();
    void SendSetReturnRate(uint8_t rateCode);
    void SendSetAlgorithm(bool sixAxis);
    void SendZeroYaw();

    ConnectionState GetState() const { return state_.load(); }
    std::wstring GetStatusText() const;
    BleDeviceInfo GetActiveDevice() const;
    std::vector<BleDeviceInfo> GetDiscoveredDevices() const;
    float GetPacketRateHz() const { return packetRateHz_.load(); }

    const TelemetryStore& Store() const { return store_; }
    TelemetryStore& Store() { return store_; }

private:
    void StartBleWatcher();
    void StopBleWatcher();
    void OnAdvertisementReceived(
        winrt::Windows::Devices::Bluetooth::Advertisement::BluetoothLEAdvertisementWatcher const& sender,
        winrt::Windows::Devices::Bluetooth::Advertisement::BluetoothLEAdvertisementReceivedEventArgs const& args);

    void WorkerThreadProc();
    bool ConnectGattAsync(uint64_t address);
    void DisconnectGatt();
    void OnCharacteristicValueChanged(
        winrt::Windows::Devices::Bluetooth::GenericAttributeProfile::GattCharacteristic const& sender,
        winrt::Windows::Devices::Bluetooth::GenericAttributeProfile::GattValueChangedEventArgs const& args);

    void ProcessIncomingBytes(const uint8_t* data, size_t len);
    void ParsePacket61(const uint8_t* pkt);
    void ParsePacket71(const uint8_t* pkt);

    bool WriteCommand(const uint8_t* bytes, size_t len);
    void SendUnlockedCommand(uint8_t reg, uint8_t low, uint8_t high, bool save = true);

    void StepDemoSimulation(double elapsedSec);

    static float MagToMicroTesla(int16_t reg72, int16_t raw);
    static float BatteryVoltsToPercent(float volts);
    static std::wstring FormatMac(uint64_t addr);
    static bool IsWitDeviceName(const std::wstring& name);

    TelemetryStore store_;
    ImuSample workingSample_{};
    std::mutex sampleMutex_;

    std::atomic<ConnectionState> state_{ ConnectionState::Idle };
    std::atomic<bool> running_{ false };
    std::atomic<bool> demoMode_{ false };
    std::atomic<bool> magCalibrating_{ false };
    std::atomic<float> packetRateHz_{ 0.0f };

    mutable std::mutex statusMutex_;
    std::wstring statusText_ = L"Initializing Bluetooth LE...";
    BleDeviceInfo activeDevice_{};
    std::vector<BleDeviceInfo> discoveredDevices_;
    mutable std::mutex devicesMutex_;

    // BLE WinRT objects
    winrt::Windows::Devices::Bluetooth::Advertisement::BluetoothLEAdvertisementWatcher watcher_{ nullptr };
    winrt::event_token watcherToken_{};

    winrt::Windows::Devices::Bluetooth::BluetoothLEDevice bleDevice_{ nullptr };
    winrt::Windows::Devices::Bluetooth::GenericAttributeProfile::GattDeviceService gattService_{ nullptr };
    winrt::Windows::Devices::Bluetooth::GenericAttributeProfile::GattCharacteristic writeChar_{ nullptr };
    winrt::Windows::Devices::Bluetooth::GenericAttributeProfile::GattCharacteristic notifyChar_{ nullptr };
    winrt::event_token notifyToken_{};
    std::mutex gattMutex_;

    std::vector<uint8_t> rxBuffer_;
    std::chrono::steady_clock::time_point connectTimestamp_{};
    std::chrono::steady_clock::time_point startTime_{};
    std::chrono::steady_clock::time_point rateWindowStart_{};
    uint32_t rateWindowPackets_ = 0;

    std::atomic<uint64_t> pendingConnectAddr_{ 0 };
    std::thread workerThread_;
    std::mutex wakeMutex_;
    std::condition_variable wakeCv_;
};

} // namespace wit
