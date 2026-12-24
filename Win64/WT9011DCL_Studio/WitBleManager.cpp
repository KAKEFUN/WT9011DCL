#include "WitBleManager.h"

#include <algorithm>
#include <cmath>
#include <cwchar>
#include <iomanip>
#include <sstream>

#include <winrt/Windows.Foundation.Collections.h>
#include <winrt/Windows.Storage.Streams.h>

using namespace winrt;
using namespace Windows::Devices::Bluetooth;
using namespace Windows::Devices::Bluetooth::Advertisement;
using namespace Windows::Devices::Bluetooth::GenericAttributeProfile;
using namespace Windows::Storage::Streams;

namespace wit {

namespace {

// Primary BLE 5.0 UUIDs (WT9011DCL / BWT901BLE5.0)
constexpr guid kServiceUuidBle5{ 0x0000ffe5, 0x0000, 0x1000, { 0x80, 0x00, 0x00, 0x80, 0x5f, 0x9a, 0x34, 0xfb } };
constexpr guid kWriteUuidBle5{   0x0000ffe9, 0x0000, 0x1000, { 0x80, 0x00, 0x00, 0x80, 0x5f, 0x9a, 0x34, 0xfb } };
constexpr guid kNotifyUuidBle5{  0x0000ffe4, 0x0000, 0x1000, { 0x80, 0x00, 0x00, 0x80, 0x5f, 0x9a, 0x34, 0xfb } };

// Dual-mode BLE/SPP fallback UUIDs (ISSC transparent UART)
constexpr guid kServiceUuidDual{ 0x49535343, 0xfe7d, 0x4ae5, { 0x8f, 0xa9, 0x9f, 0xaf, 0xd2, 0x05, 0xe4, 0x55 } };
constexpr guid kWriteUuidDual{   0x49535343, 0x8841, 0x43f4, { 0xa8, 0xd4, 0xec, 0xbe, 0x34, 0x72, 0x9b, 0xb3 } };
constexpr guid kNotifyUuidDual{  0x49535343, 0x1e4d, 0x4bd9, { 0xba, 0x61, 0x23, 0xc6, 0x47, 0x24, 0x96, 0x16 } };

inline int16_t ReadInt16LE(const uint8_t* p) {
    return static_cast<int16_t>(static_cast<uint16_t>(p[0]) | (static_cast<uint16_t>(p[1]) << 8));
}

} // namespace

WitBleManager::WitBleManager() {
    startTime_ = std::chrono::steady_clock::now();
    rateWindowStart_ = startTime_;
}

WitBleManager::~WitBleManager() {
    Stop();
}

void WitBleManager::Start() {
    if (running_.exchange(true)) return;
    StartBleWatcher();
    workerThread_ = std::thread(&WitBleManager::WorkerThreadProc, this);
}

void WitBleManager::Stop() {
    if (!running_.exchange(false)) return;
    wakeCv_.notify_all();
    StopBleWatcher();
    if (workerThread_.joinable()) {
        workerThread_.join();
    }
    DisconnectGatt();
}

void WitBleManager::Rescan() {
    demoMode_.store(false);
    DisconnectGatt();
    pendingConnectAddr_.store(0);
    {
        std::lock_guard<std::mutex> lock(devicesMutex_);
        discoveredDevices_.clear();
        activeDevice_ = {};
    }
    store_.ClearHistory();
    packetRateHz_.store(0.0f);
    StopBleWatcher();
    StartBleWatcher();
    wakeCv_.notify_all();
}

void WitBleManager::SetDemoMode(bool enabled) {
    demoMode_.store(enabled);
    if (enabled) {
        DisconnectGatt();
        state_.store(ConnectionState::DemoMode);
        {
            std::lock_guard<std::mutex> lock(statusMutex_);
            statusText_ = L"Simulated WT9011DCL-BT5.0 Telemetry";
        }
        {
            std::lock_guard<std::mutex> lock(devicesMutex_);
            activeDevice_.name = L"WT9011DCL-SIM";
            activeDevice_.macString = L"DE:M0:90:11:DC:L5";
            activeDevice_.rssi = -42;
        }
        store_.ClearHistory();
    } else {
        Rescan();
    }
    wakeCv_.notify_all();
}

void WitBleManager::ConnectToDevice(uint64_t address, const std::wstring& name, int16_t rssi) {
    demoMode_.store(false);
    {
        std::lock_guard<std::mutex> lock(devicesMutex_);
        activeDevice_.address = address;
        activeDevice_.name = name;
        activeDevice_.macString = FormatMac(address);
        activeDevice_.rssi = rssi;
    }
    pendingConnectAddr_.store(address);
    wakeCv_.notify_all();
}

std::wstring WitBleManager::GetStatusText() const {
    std::lock_guard<std::mutex> lock(statusMutex_);
    return statusText_;
}

BleDeviceInfo WitBleManager::GetActiveDevice() const {
    std::lock_guard<std::mutex> lock(devicesMutex_);
    return activeDevice_;
}

std::vector<BleDeviceInfo> WitBleManager::GetDiscoveredDevices() const {
    std::lock_guard<std::mutex> lock(devicesMutex_);
    return discoveredDevices_;
}

void WitBleManager::StartBleWatcher() {
    if (demoMode_.load()) return;

    try {
        watcher_ = BluetoothLEAdvertisementWatcher();
        watcher_.ScanningMode(BluetoothLEScanningMode::Active);
        watcherToken_ = watcher_.Received({ this, &WitBleManager::OnAdvertisementReceived });
        watcher_.Start();
        state_.store(ConnectionState::Scanning);
        std::lock_guard<std::mutex> lock(statusMutex_);
        statusText_ = L"Scanning for WT9011DCL / HC BLE 5.0 sensors...";
    } catch (winrt::hresult_error const& ex) {
        state_.store(ConnectionState::Error);
        std::lock_guard<std::mutex> lock(statusMutex_);
        statusText_ = L"BLE Scan unavailable (" + std::wstring(ex.message()) + L") — Use Demo Mode";
    } catch (...) {
        state_.store(ConnectionState::Error);
        std::lock_guard<std::mutex> lock(statusMutex_);
        statusText_ = L"Bluetooth adapter unavailable — Use Demo Mode";
    }
}

void WitBleManager::StopBleWatcher() {
    try {
        if (watcher_) {
            watcher_.Received(watcherToken_);
            if (watcher_.Status() == BluetoothLEAdvertisementWatcherStatus::Started) {
                watcher_.Stop();
            }
            watcher_ = nullptr;
        }
    } catch (...) {
    }
}

void WitBleManager::OnAdvertisementReceived(
    BluetoothLEAdvertisementWatcher const&,
    BluetoothLEAdvertisementReceivedEventArgs const& args) {
    if (demoMode_.load() || !running_.load()) return;

    std::wstring name = std::wstring(args.Advertisement().LocalName());
    bool matchesService = false;
    for (auto const& u : args.Advertisement().ServiceUuids()) {
        if (u == kServiceUuidBle5 || u == kServiceUuidDual) {
            matchesService = true;
            break;
        }
    }

    if (!IsWitDeviceName(name) && !matchesService) {
        return;
    }
    if (name.empty()) {
        name = L"WT9011DCL-" + FormatMac(args.BluetoothAddress()).substr(12);
    }

    uint64_t addr = args.BluetoothAddress();
    int16_t rssi = args.RawSignalStrengthInDBm();

    bool shouldAutoConnect = false;
    {
        std::lock_guard<std::mutex> lock(devicesMutex_);
        auto it = std::find_if(discoveredDevices_.begin(), discoveredDevices_.end(),
                               [addr](const BleDeviceInfo& d) { return d.address == addr; });
        if (it == discoveredDevices_.end()) {
            BleDeviceInfo info;
            info.address = addr;
            info.macString = FormatMac(addr);
            info.name = name;
            info.rssi = rssi;
            discoveredDevices_.push_back(info);
        } else {
            it->rssi = rssi;
            if (!name.empty()) it->name = name;
        }

        if (activeDevice_.address == addr) {
            activeDevice_.rssi = rssi;
        }

        if (state_.load() == ConnectionState::Scanning && pendingConnectAddr_.load() == 0) {
            activeDevice_.address = addr;
            activeDevice_.name = name;
            activeDevice_.macString = FormatMac(addr);
            activeDevice_.rssi = rssi;
            shouldAutoConnect = true;
        }
    }

    if (shouldAutoConnect) {
        pendingConnectAddr_.store(addr);
        wakeCv_.notify_all();
    }
}

void WitBleManager::WorkerThreadProc() {
    winrt::init_apartment(winrt::apartment_type::multi_threaded);

    uint32_t pollTick = 0;
    double simTime = 0.0;

    while (running_.load()) {
        if (demoMode_.load()) {
            StepDemoSimulation(simTime);
            simTime += 1.0 / 60.0;
            std::unique_lock<std::mutex> lk(wakeMutex_);
            wakeCv_.wait_for(lk, std::chrono::milliseconds(16), [this]() {
                return !running_.load() || !demoMode_.load();
            });
            continue;
        }

        uint64_t targetAddr = pendingConnectAddr_.exchange(0);
        if (targetAddr != 0) {
            DisconnectGatt();
            StopBleWatcher();
            if (!ConnectGattAsync(targetAddr)) {
                // Retry scan after brief pause
                std::this_thread::sleep_for(std::chrono::milliseconds(800));
                if (running_.load() && !demoMode_.load()) {
                    StartBleWatcher();
                }
            }
            pollTick = 0;
            continue;
        }

        if (state_.load() == ConnectionState::Connected) {
            // Wait at least 1000 ms after connect before polling registers (SDK best practice)
            auto sinceConnect = std::chrono::duration_cast<std::chrono::milliseconds>(
                std::chrono::steady_clock::now() - connectTimestamp_).count();

            if (sinceConnect >= 1200) {
                ImuSample cur;
                {
                    std::lock_guard<std::mutex> lock(sampleMutex_);
                    cur = workingSample_;
                }

                // Read Mag Type (0x72) & Version (0x2E) once until populated
                if (cur.firmwareVersion == L"--") {
                    uint8_t cmdVer[5] = { 0xFF, 0xAA, 0x27, 0x2E, 0x00 };
                    WriteCommand(cmdVer, 5);
                    std::this_thread::sleep_for(std::chrono::milliseconds(80));
                }

                if (pollTick == 0) {
                    uint8_t cmdMagType[5] = { 0xFF, 0xAA, 0x27, 0x72, 0x00 };
                    WriteCommand(cmdMagType, 5);
                    std::this_thread::sleep_for(std::chrono::milliseconds(80));
                }

                // Poll Magnetic Field (0x3A) and Quaternions (0x51)
                uint8_t cmdMag[5] = { 0xFF, 0xAA, 0x27, 0x3A, 0x00 };
                WriteCommand(cmdMag, 5);
                std::this_thread::sleep_for(std::chrono::milliseconds(60));

                uint8_t cmdQuat[5] = { 0xFF, 0xAA, 0x27, 0x51, 0x00 };
                WriteCommand(cmdQuat, 5);
                std::this_thread::sleep_for(std::chrono::milliseconds(60));

                // Poll Temperature (0x40) and Battery (0x64) periodically
                if (pollTick < 3 || (pollTick % 25 == 0)) {
                    uint8_t cmdTemp[5] = { 0xFF, 0xAA, 0x27, 0x40, 0x00 };
                    WriteCommand(cmdTemp, 5);
                    std::this_thread::sleep_for(std::chrono::milliseconds(60));

                    uint8_t cmdBatt[5] = { 0xFF, 0xAA, 0x27, 0x64, 0x00 };
                    WriteCommand(cmdBatt, 5);
                }
                pollTick++;
            }

            std::unique_lock<std::mutex> lk(wakeMutex_);
            wakeCv_.wait_for(lk, std::chrono::milliseconds(150), [this]() {
                return !running_.load() || demoMode_.load() || pendingConnectAddr_.load() != 0;
            });
        } else {
            std::unique_lock<std::mutex> lk(wakeMutex_);
            wakeCv_.wait_for(lk, std::chrono::milliseconds(200), [this]() {
                return !running_.load() || demoMode_.load() || pendingConnectAddr_.load() != 0;
            });
        }
    }

    winrt::uninit_apartment();
}

bool WitBleManager::ConnectGattAsync(uint64_t address) {
    state_.store(ConnectionState::Connecting);
    {
        std::lock_guard<std::mutex> lock(statusMutex_);
        statusText_ = L"Connecting to " + FormatMac(address) + L"...";
    }

    try {
        auto device = BluetoothLEDevice::FromBluetoothAddressAsync(address).get();
        if (!device) {
            state_.store(ConnectionState::Scanning);
            return false;
        }

        auto servicesResult = device.GetGattServicesAsync(BluetoothCacheMode::Uncached).get();
        if (servicesResult.Status() != GattCommunicationStatus::Success) {
            state_.store(ConnectionState::Scanning);
            return false;
        }

        GattDeviceService targetService{ nullptr };
        bool isDual = false;
        for (auto const& svc : servicesResult.Services()) {
            if (svc.Uuid() == kServiceUuidBle5) {
                targetService = svc;
                isDual = false;
                break;
            }
            if (svc.Uuid() == kServiceUuidDual) {
                targetService = svc;
                isDual = true;
            }
        }

        if (!targetService) {
            std::lock_guard<std::mutex> lock(statusMutex_);
            statusText_ = L"WitMotion GATT service not found on device";
            state_.store(ConnectionState::Scanning);
            return false;
        }

        auto charsResult = targetService.GetCharacteristicsAsync(BluetoothCacheMode::Uncached).get();
        if (charsResult.Status() != GattCommunicationStatus::Success) {
            state_.store(ConnectionState::Scanning);
            return false;
        }

        guid writeUuid = isDual ? kWriteUuidDual : kWriteUuidBle5;
        guid notifyUuid = isDual ? kNotifyUuidDual : kNotifyUuidBle5;

        GattCharacteristic wChar{ nullptr };
        GattCharacteristic nChar{ nullptr };

        for (auto const& ch : charsResult.Characteristics()) {
            if (ch.Uuid() == writeUuid) wChar = ch;
            if (ch.Uuid() == notifyUuid) nChar = ch;
        }

        if (!nChar) {
            state_.store(ConnectionState::Scanning);
            return false;
        }

        auto status = nChar.WriteClientCharacteristicConfigurationDescriptorAsync(
            GattClientCharacteristicConfigurationDescriptorValue::Notify).get();
        if (status != GattCommunicationStatus::Success) {
            state_.store(ConnectionState::Scanning);
            return false;
        }

        {
            std::lock_guard<std::mutex> lock(gattMutex_);
            bleDevice_ = device;
            gattService_ = targetService;
            writeChar_ = wChar;
            notifyChar_ = nChar;
            notifyToken_ = notifyChar_.ValueChanged({ this, &WitBleManager::OnCharacteristicValueChanged });
        }

        connectTimestamp_ = std::chrono::steady_clock::now();
        rateWindowStart_ = connectTimestamp_;
        rateWindowPackets_ = 0;
        state_.store(ConnectionState::Connected);
        {
            std::lock_guard<std::mutex> lock(statusMutex_);
            statusText_ = L"Connected — Streaming BLE 5.0 Telemetry";
        }
        return true;
    } catch (...) {
        state_.store(ConnectionState::Scanning);
        std::lock_guard<std::mutex> lock(statusMutex_);
        statusText_ = L"GATT connection failed — Retrying scan...";
        return false;
    }
}

void WitBleManager::DisconnectGatt() {
    std::lock_guard<std::mutex> lock(gattMutex_);
    try {
        if (notifyChar_) {
            notifyChar_.ValueChanged(notifyToken_);
            notifyChar_ = nullptr;
        }
        writeChar_ = nullptr;
        if (gattService_) {
            gattService_.Close();
            gattService_ = nullptr;
        }
        if (bleDevice_) {
            bleDevice_.Close();
            bleDevice_ = nullptr;
        }
    } catch (...) {
    }
    rxBuffer_.clear();
}

void WitBleManager::OnCharacteristicValueChanged(
    GattCharacteristic const&,
    GattValueChangedEventArgs const& args) {
    auto buf = args.CharacteristicValue();
    uint32_t len = buf.Length();
    if (len == 0) return;

    DataReader reader = DataReader::FromBuffer(buf);
    std::vector<uint8_t> bytes(len);
    reader.ReadBytes(bytes);
    ProcessIncomingBytes(bytes.data(), bytes.size());
}

void WitBleManager::ProcessIncomingBytes(const uint8_t* data, size_t len) {
    rxBuffer_.insert(rxBuffer_.end(), data, data + len);

    // Sync to 0x55 followed by 0x61 or 0x71
    while (rxBuffer_.size() >= 20) {
        if (rxBuffer_[0] != 0x55 || (rxBuffer_[1] != 0x61 && rxBuffer_[1] != 0x71)) {
            rxBuffer_.erase(rxBuffer_.begin());
            continue;
        }

        uint8_t pkt[20];
        std::copy_n(rxBuffer_.begin(), 20, pkt);
        rxBuffer_.erase(rxBuffer_.begin(), rxBuffer_.begin() + 20);

        if (pkt[1] == 0x61) {
            ParsePacket61(pkt);
        } else if (pkt[1] == 0x71) {
            ParsePacket71(pkt);
        }
    }
}

void WitBleManager::ParsePacket61(const uint8_t* pkt) {
    auto now = std::chrono::steady_clock::now();
    double elapsed = std::chrono::duration<double>(now - startTime_).count();

    rateWindowPackets_++;
    double winSec = std::chrono::duration<double>(now - rateWindowStart_).count();
    if (winSec >= 0.5) {
        packetRateHz_.store(static_cast<float>(rateWindowPackets_ / winSec));
        rateWindowPackets_ = 0;
        rateWindowStart_ = now;
    }

    ImuSample snapshot;
    {
        std::lock_guard<std::mutex> lock(sampleMutex_);
        workingSample_.timestampSec = elapsed;
        workingSample_.accX  = static_cast<float>(ReadInt16LE(pkt + 2))  / 32768.0f * 16.0f;
        workingSample_.accY  = static_cast<float>(ReadInt16LE(pkt + 4))  / 32768.0f * 16.0f;
        workingSample_.accZ  = static_cast<float>(ReadInt16LE(pkt + 6))  / 32768.0f * 16.0f;
        workingSample_.gyroX = static_cast<float>(ReadInt16LE(pkt + 8))  / 32768.0f * 2000.0f;
        workingSample_.gyroY = static_cast<float>(ReadInt16LE(pkt + 10)) / 32768.0f * 2000.0f;
        workingSample_.gyroZ = static_cast<float>(ReadInt16LE(pkt + 12)) / 32768.0f * 2000.0f;
        workingSample_.roll  = static_cast<float>(ReadInt16LE(pkt + 14)) / 32768.0f * 180.0f;
        workingSample_.pitch = static_cast<float>(ReadInt16LE(pkt + 16)) / 32768.0f * 180.0f;
        workingSample_.yaw   = static_cast<float>(ReadInt16LE(pkt + 18)) / 32768.0f * 180.0f;
        snapshot = workingSample_;
    }

    store_.PushSample(snapshot);
}

void WitBleManager::ParsePacket71(const uint8_t* pkt) {
    uint16_t startReg = static_cast<uint16_t>(pkt[2]) | (static_cast<uint16_t>(pkt[3]) << 8);
    int16_t regs[8];
    for (int i = 0; i < 8; ++i) {
        regs[i] = ReadInt16LE(pkt + 4 + i * 2);
    }

    std::lock_guard<std::mutex> lock(sampleMutex_);
    switch (startReg) {
    case 0x3A: // HX, HY, HZ
        workingSample_.magX = MagToMicroTesla(workingSample_.reg72MagType, regs[0]);
        workingSample_.magY = MagToMicroTesla(workingSample_.reg72MagType, regs[1]);
        workingSample_.magZ = MagToMicroTesla(workingSample_.reg72MagType, regs[2]);
        break;
    case 0x51: // Q0, Q1, Q2, Q3
        workingSample_.q0 = static_cast<float>(regs[0]) / 32768.0f;
        workingSample_.q1 = static_cast<float>(regs[1]) / 32768.0f;
        workingSample_.q2 = static_cast<float>(regs[2]) / 32768.0f;
        workingSample_.q3 = static_cast<float>(regs[3]) / 32768.0f;
        workingSample_.hasQuaternion = true;
        break;
    case 0x40: // Temperature
        workingSample_.temperatureC = static_cast<float>(regs[0]) / 100.0f;
        break;
    case 0x64: // Battery Voltage (centivolts)
        workingSample_.batteryVolts = static_cast<float>(regs[0]) / 100.0f;
        workingSample_.batteryPercent = BatteryVoltsToPercent(workingSample_.batteryVolts);
        break;
    case 0x72: // Magnetometer IC type
        if (regs[0] >= 2 && regs[0] <= 7) {
            workingSample_.reg72MagType = regs[0];
        }
        break;
    case 0x2E: { // Version Number (Protocol v260320 §2.10)
        uint8_t v1L = pkt[4];
        uint8_t v1H = pkt[5];
        uint8_t v2L = pkt[6];
        uint8_t v2H = pkt[7];
        if ((v2H & 0x80) != 0) {
            uint32_t pro = ((((static_cast<uint32_t>(v2H & 0x7F) << 8) | v2L) << 2) | (v1H >> 6));
            uint32_t hw = (v1H & 0x3F);
            uint32_t sw = v1L;
            std::wostringstream oss;
            oss << pro << L"." << hw << L"." << sw;
            workingSample_.firmwareVersion = oss.str();
        } else {
            uint16_t rawVer = static_cast<uint16_t>(regs[0]);
            workingSample_.firmwareVersion = std::to_wstring(rawVer);
        }
        break;
    }
    default:
        break;
    }
}

bool WitBleManager::WriteCommand(const uint8_t* bytes, size_t len) {
    GattCharacteristic ch{ nullptr };
    {
        std::lock_guard<std::mutex> lock(gattMutex_);
        ch = writeChar_;
    }
    if (!ch || state_.load() != ConnectionState::Connected) return false;

    try {
        DataWriter writer;
        writer.WriteBytes(winrt::array_view<const uint8_t>(bytes, bytes + len));
        auto status = ch.WriteValueAsync(writer.DetachBuffer(), GattWriteOption::WriteWithoutResponse).get();
        return status == GattCommunicationStatus::Success;
    } catch (...) {
        return false;
    }
}

void WitBleManager::SendUnlockedCommand(uint8_t reg, uint8_t low, uint8_t high, bool save) {
    if (demoMode_.load() || state_.load() != ConnectionState::Connected) return;
    std::thread([this, reg, low, high, save]() {
        uint8_t unlock[5] = { 0xFF, 0xAA, 0x69, 0x88, 0xB5 };
        WriteCommand(unlock, 5);
        std::this_thread::sleep_for(std::chrono::milliseconds(60));

        uint8_t cmd[5] = { 0xFF, 0xAA, reg, low, high };
        WriteCommand(cmd, 5);

        if (save) {
            std::this_thread::sleep_for(std::chrono::milliseconds(60));
            uint8_t saveCmd[5] = { 0xFF, 0xAA, 0x00, 0x00, 0x00 };
            WriteCommand(saveCmd, 5);
        }
    }).detach();
}

void WitBleManager::SendAccelCalibration() {
    SendUnlockedCommand(0x01, 0x01, 0x00, true);
}

void WitBleManager::SendStartMagCalibration() {
    magCalibrating_.store(true);
    SendUnlockedCommand(0x01, 0x07, 0x00, false);
}

void WitBleManager::SendEndMagCalibration() {
    magCalibrating_.store(false);
    SendUnlockedCommand(0x01, 0x00, 0x00, true);
}

void WitBleManager::SendSetReturnRate(uint8_t rateCode) {
    SendUnlockedCommand(0x03, rateCode, 0x00, true);
}

void WitBleManager::SendSetAlgorithm(bool sixAxis) {
    SendUnlockedCommand(0x24, sixAxis ? 0x01 : 0x00, 0x00, true);
}

void WitBleManager::SendZeroYaw() {
    SendUnlockedCommand(0x01, 0x04, 0x00, false);
}

void WitBleManager::StepDemoSimulation(double t) {
    // Realistic multi-axis IMU motion synthesis
    float roll  = 24.0f * std::sinf(static_cast<float>(t * 1.15)) + 6.0f * std::cosf(static_cast<float>(t * 2.7));
    float pitch = 16.0f * std::cosf(static_cast<float>(t * 0.85)) + 4.0f * std::sinf(static_cast<float>(t * 2.1));
    float yaw   = std::fmod(static_cast<float>(t * 28.0), 360.0f) - 180.0f;

    constexpr float kDeg2Rad = 3.14159265f / 180.0f;
    float r = roll * kDeg2Rad;
    float p = pitch * kDeg2Rad;
    float y = yaw * kDeg2Rad;

    // ZYX Euler -> Quaternion
    float cy = std::cosf(y * 0.5f), sy = std::sinf(y * 0.5f);
    float cp = std::cosf(p * 0.5f), sp = std::sinf(p * 0.5f);
    float cr = std::cosf(r * 0.5f), sr = std::sinf(r * 0.5f);

    ImuSample s;
    s.timestampSec = t;
    s.q0 = cr * cp * cy + sr * sp * sy;
    s.q1 = sr * cp * cy - cr * sp * sy;
    s.q2 = cr * sp * cy + sr * cp * sy;
    s.q3 = cr * cp * sy - sr * sp * cy;
    s.hasQuaternion = true;

    s.roll = roll;
    s.pitch = pitch;
    s.yaw = yaw;

    // Gravity projection + dynamic vibration
    s.accX = -std::sinf(p) + 0.08f * std::sinf(static_cast<float>(t * 7.3));
    s.accY =  std::cosf(p) * std::sinf(r) + 0.06f * std::cosf(static_cast<float>(t * 5.9));
    s.accZ =  std::cosf(p) * std::cosf(r) + 0.05f * std::sinf(static_cast<float>(t * 9.1));

    // Analytical-ish angular rates
    s.gyroX = 28.0f * std::cosf(static_cast<float>(t * 1.15));
    s.gyroY = -14.0f * std::sinf(static_cast<float>(t * 0.85));
    s.gyroZ = 28.0f + 5.0f * std::sinf(static_cast<float>(t * 1.9));

    // Geomagnetic vector (~45 uT)
    s.magX = 32.0f * std::cosf(y);
    s.magY = -32.0f * std::sinf(y);
    s.magZ = -28.0f + 2.0f * std::sinf(p);

    s.temperatureC = 31.4f + 0.3f * std::sinf(static_cast<float>(t * 0.2));
    s.batteryVolts = 3.92f;
    s.batteryPercent = BatteryVoltsToPercent(s.batteryVolts);
    s.firmwareVersion = L"10080.1.3";

    packetRateHz_.store(60.0f);
    store_.PushSample(s);
}

float WitBleManager::MagToMicroTesla(int16_t reg72, int16_t raw) {
    double v = static_cast<double>(raw);
    switch (reg72) {
    case 2: return static_cast<float>(v * 0.15);
    case 3: return static_cast<float>(v * 13.0 / 1000.0);
    case 4: return static_cast<float>(v * 0.058);
    case 5: return static_cast<float>(v * 0.098);
    case 6: return static_cast<float>(v / 150.0);
    case 7: return static_cast<float>(v * 20.0 / 1000.0);
    default: return static_cast<float>(v / 150.0);
    }
}

float WitBleManager::BatteryVoltsToPercent(float volts) {
    // Matches WT9011DCL Datasheet §6.2.4 & wit-sdk.aar single-cell curve
    struct Pt { float v; float pct; };
    static constexpr Pt kCurve[] = {
        {3.40f, 0.0f},  {3.50f, 5.0f},  {3.68f, 10.0f}, {3.70f, 15.0f},
        {3.73f, 20.0f}, {3.77f, 30.0f}, {3.79f, 40.0f}, {3.82f, 50.0f},
        {3.87f, 60.0f}, {3.93f, 75.0f}, {3.96f, 90.0f}, {3.99f, 100.0f}
    };
    constexpr size_t n = sizeof(kCurve) / sizeof(kCurve[0]);
    if (volts <= kCurve[0].v) return 0.0f;
    if (volts >= kCurve[n - 1].v) return 100.0f;
    for (size_t i = 0; i + 1 < n; ++i) {
        if (volts <= kCurve[i + 1].v) {
            float t = (volts - kCurve[i].v) / (kCurve[i + 1].v - kCurve[i].v);
            return kCurve[i].pct + t * (kCurve[i + 1].pct - kCurve[i].pct);
        }
    }
    return 100.0f;
}

std::wstring WitBleManager::FormatMac(uint64_t addr) {
    wchar_t buf[24];
    swprintf_s(buf, L"%02X:%02X:%02X:%02X:%02X:%02X",
               static_cast<unsigned>((addr >> 40) & 0xFF),
               static_cast<unsigned>((addr >> 32) & 0xFF),
               static_cast<unsigned>((addr >> 24) & 0xFF),
               static_cast<unsigned>((addr >> 16) & 0xFF),
               static_cast<unsigned>((addr >> 8) & 0xFF),
               static_cast<unsigned>(addr & 0xFF));
    return std::wstring(buf);
}

bool WitBleManager::IsWitDeviceName(const std::wstring& name) {
    return name.find(L"WT") != std::wstring::npos ||
           name.find(L"HC") != std::wstring::npos;
}

} // namespace wit
