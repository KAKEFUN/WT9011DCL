#pragma once
#include "SensorTypes.h"
#include "WitBleManager.h"

#include <d2d1_1.h>
#include <d3d11.h>
#include <dwrite.h>
#include <dxgi1_2.h>
#include <DirectXMath.h>
#include <wrl/client.h>

#include <string>
#include <vector>

namespace wit {

struct UiButton {
    std::wstring id;
    std::wstring label;
    D2D1_RECT_F rect{};
    D2D1_COLOR_F accent{};
    bool active = false;
    bool hovered = false;
};

struct DeviceHitItem {
    uint64_t address = 0;
    std::wstring name;
    int16_t rssi = -127;
    D2D1_RECT_F rect{};
};

struct Chart3DCamera {
    float yaw = 0.68f;
    float pitch = 0.42f;
    float dist = 3.55f;
};

class DxRenderer {
public:
    DxRenderer() = default;
    ~DxRenderer();

    bool Initialize(HWND hwnd, uint32_t width, uint32_t height);
    void Resize(uint32_t width, uint32_t height);
    void Render(WitBleManager& ble);

    // Input handling
    void OnMouseMove(float x, float y);
    void OnMouseDown(float x, float y, WitBleManager& ble);
    void OnMouseUp();
    void OnMouseWheel(float delta);

private:
    bool CreateDeviceResources();
    bool CreateSizeDependentResources();
    void DiscardSizeDependentResources();
    bool Create3DPipeline();

    void Render3DScene(const ImuSample& latest, const D2D1_RECT_F& viewportRect);
    void Render3DHalo(const D2D1_RECT_F& vpRect, float tiltX, float tiltY);
    void Render3DChartBox(const D2D1_RECT_F& vpRect,
                          const Chart3DCamera& cam,
                          const std::vector<ImuSample>& history,
                          int mode,
                          float rangeVal,
                          DirectX::XMFLOAT4 traceColor,
                          DirectX::XMMATRIX& outVpMat);
    void Draw3DChartOverlay(const D2D1_RECT_F& r,
                            const D2D1_RECT_F& vpRect,
                            const wchar_t* title,
                            const wchar_t* xLabel,
                            const wchar_t* yLabel,
                            const wchar_t* zLabel,
                            const wchar_t* unit,
                            float rangeVal,
                            const DirectX::XMMATRIX& vpMat,
                            const ImuSample& latest,
                            int mode,
                            D2D1_COLOR_F accent);
    void DrawCompassRose(const D2D1_RECT_F& r, const ImuSample& s);
    void Render2DOverlay(WitBleManager& ble,
                         const ImuSample& latest,
                         const std::vector<ImuSample>& history,
                         uint64_t totalPackets);

    void DrawGlassCard(const D2D1_RECT_F& r, const wchar_t* title, D2D1_COLOR_F accent);
    void DrawWaveformChart(const D2D1_RECT_F& r,
                           const wchar_t* title,
                           const wchar_t* unit,
                           const std::vector<ImuSample>& history,
                           int mode, // 0=Acc, 1=Gyro, 2=Angle
                           float fixedRange);
    void DrawArtificialHorizon(const D2D1_RECT_F& r, const ImuSample& s);
    void DrawMagRadar(const D2D1_RECT_F& r, const ImuSample& s);
    void DrawHeaderBar(const D2D1_RECT_F& r, WitBleManager& ble, const ImuSample& latest);
    void DrawControlPanel(const D2D1_RECT_F& r, WitBleManager& ble);
    void DrawFlightControls(const D2D1_RECT_F& r, WitBleManager& ble);
    void UpdateFlightFont();

    Microsoft::WRL::ComPtr<ID2D1SolidColorBrush> Brush(D2D1_COLOR_F c);

    HWND hwnd_ = nullptr;
    uint32_t width_ = 1280;
    uint32_t height_ = 800;

    // D3D11 core
    Microsoft::WRL::ComPtr<ID3D11Device> d3dDevice_;
    Microsoft::WRL::ComPtr<ID3D11DeviceContext> d3dContext_;
    Microsoft::WRL::ComPtr<IDXGISwapChain1> swapChain_;
    Microsoft::WRL::ComPtr<ID3D11RenderTargetView> rtv_;
    Microsoft::WRL::ComPtr<ID3D11Texture2D> depthTex_;
    Microsoft::WRL::ComPtr<ID3D11DepthStencilView> dsv_;

    // D3D11 3D pipeline
    Microsoft::WRL::ComPtr<ID3D11VertexShader> vsSolid_;
    Microsoft::WRL::ComPtr<ID3D11PixelShader> psSolid_;
    Microsoft::WRL::ComPtr<ID3D11VertexShader> vsLine_;
    Microsoft::WRL::ComPtr<ID3D11PixelShader> psLine_;
    Microsoft::WRL::ComPtr<ID3D11VertexShader> vsHalo_;
    Microsoft::WRL::ComPtr<ID3D11PixelShader> psHalo_;
    Microsoft::WRL::ComPtr<ID3D11InputLayout> inputLayout_;
    Microsoft::WRL::ComPtr<ID3D11Buffer> constantBuffer_;
    Microsoft::WRL::ComPtr<ID3D11Buffer> boxVB_;
    Microsoft::WRL::ComPtr<ID3D11Buffer> boxIB_;
    Microsoft::WRL::ComPtr<ID3D11Buffer> linesVB_;
    Microsoft::WRL::ComPtr<ID3D11Buffer> chartBoxVB_;
    Microsoft::WRL::ComPtr<ID3D11Buffer> dynamicTraceVB_;
    Microsoft::WRL::ComPtr<ID3D11Buffer> haloVB_;
    Microsoft::WRL::ComPtr<ID3D11Buffer> haloIB_;
    Microsoft::WRL::ComPtr<ID3D11RasterizerState> rsSolid_;
    Microsoft::WRL::ComPtr<ID3D11DepthStencilState> dsState_;
    Microsoft::WRL::ComPtr<ID3D11BlendState> bsAlpha_;
    uint32_t boxIndexCount_ = 0;
    uint32_t lineVertexCount_ = 0;
    uint32_t chartBoxVertexCount_ = 0;
    uint32_t haloIndexCount_ = 0;
    static constexpr uint32_t kMaxDynamicTraceVerts = 2048;

    // Direct2D / DirectWrite
    Microsoft::WRL::ComPtr<ID2D1Factory1> d2dFactory_;
    Microsoft::WRL::ComPtr<ID2D1Device> d2dDevice_;
    Microsoft::WRL::ComPtr<ID2D1DeviceContext> d2dContext_;
    Microsoft::WRL::ComPtr<ID2D1Bitmap1> d2dTargetBitmap_;
    Microsoft::WRL::ComPtr<ID2D1SolidColorBrush> scratchBrush_;
    Microsoft::WRL::ComPtr<ID2D1StrokeStyle> dashedStroke_;

    Microsoft::WRL::ComPtr<IDWriteFactory> dwriteFactory_;
    Microsoft::WRL::ComPtr<IDWriteTextFormat> fontTitle_;
    Microsoft::WRL::ComPtr<IDWriteTextFormat> fontCardTitle_;
    Microsoft::WRL::ComPtr<IDWriteTextFormat> fontBody_;
    Microsoft::WRL::ComPtr<IDWriteTextFormat> fontMono_;
    Microsoft::WRL::ComPtr<IDWriteTextFormat> fontMonoLarge_;
    Microsoft::WRL::ComPtr<IDWriteTextFormat> fontFlightBold_;

    // FLIGHT tab customizable bold font & 3D halo settings
    float flightFontSize_ = 13.0f;
    int flightFontColorIdx_ = 0;
    float haloScale_ = 1.00f;
    float haloWidth_ = 1.00f;
    float haloLightAngle_ = 45.0f;
    int haloDir_ = 1; // 1 = CW, -1 = CCW, 0 = Static
    float haloPhase_ = 0.0f;
    int haloColorIdx_ = 0;
    float haloAlpha_ = 0.72f;
    D2D1_RECT_F flightHorizRect_{};
    D2D1_RECT_F flightCompRect_{};

    // Interactive state
    int activeTab_ = 0; // 0 = Dashboard, 1 = 3D Charts
    std::vector<UiButton> buttons_;
    std::vector<DeviceHitItem> deviceHits_;
    D2D1_RECT_F viewport3DRect_{};
    D2D1_RECT_F chart3DRects_[3]{};
    D2D1_RECT_F chart3DVpRects_[3]{};
    Chart3DCamera chartCams_[3]{};
    DirectX::XMFLOAT4X4 chartVpMats_[3]{};
    int activeDragTarget_ = -1; // -1 = none, 0 = main 3D, 1..3 = 3D charts 0..2
    float mouseX_ = 0.0f;
    float mouseY_ = 0.0f;
    bool dragging3D_ = false;
    float lastDragX_ = 0.0f;
    float lastDragY_ = 0.0f;
    float camYaw_ = 0.65f;
    float camPitch_ = 0.42f;
    float camDist_ = 4.2f;

    bool paused_ = false;
    std::vector<ImuSample> frozenHistory_;
    ImuSample frozenLatest_{};
    uint8_t activeRateCode_ = 0x06; // 10Hz default
    bool sixAxisMode_ = false;
    bool magCalActive_ = false;
};

} // namespace wit
