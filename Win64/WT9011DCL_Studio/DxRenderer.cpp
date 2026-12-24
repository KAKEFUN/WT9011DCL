#include "DxRenderer.h"

#include <d3dcompiler.h>
#include <algorithm>
#include <cmath>
#include <cwchar>

#pragma comment(lib, "d3d11.lib")
#pragma comment(lib, "dxgi.lib")
#pragma comment(lib, "d2d1.lib")
#pragma comment(lib, "dwrite.lib")
#pragma comment(lib, "d3dcompiler.lib")

using namespace DirectX;
using Microsoft::WRL::ComPtr;

namespace wit {

namespace {

struct Vertex3D {
    XMFLOAT3 pos;
    XMFLOAT3 normal;
    XMFLOAT4 color;
};

struct alignas(16) SceneCB {
    XMFLOAT4X4 worldViewProj;
    XMFLOAT4X4 world;
    XMFLOAT4 lightDir;
    XMFLOAT4 haloParams; // x=width, y=lightAngleRad, z=phase, w=alpha
};

const char* kShaderSource = R"(
cbuffer SceneCB : register(b0) {
    float4x4 gWorldViewProj;
    float4x4 gWorld;
    float4 gLightDir;
    float4 gHaloParams;
};

struct VSIn {
    float3 pos : POSITION;
    float3 norm : NORMAL;
    float4 col : COLOR;
};

struct PSIn {
    float4 pos : SV_POSITION;
    float3 norm : NORMAL;
    float4 col : COLOR;
};

PSIn VSSolid(VSIn v) {
    PSIn o;
    o.pos = mul(float4(v.pos, 1.0f), gWorldViewProj);
    o.norm = normalize(mul(v.norm, (float3x3)gWorld));
    o.col = v.col;
    return o;
}

float4 PSSolid(PSIn p) : SV_TARGET {
    float3 n = normalize(p.norm);
    float3 l = normalize(-gLightDir.xyz);
    float diff = saturate(dot(n, l));
    float rim = pow(1.0f - saturate(abs(n.z)), 2.0f) * 0.22f;
    float3 lit = p.col.rgb * (0.32f + 0.72f * diff) + float3(0.08f, 0.28f, 0.42f) * rim;
    return float4(saturate(lit), p.col.a);
}

PSIn VSLine(VSIn v) {
    PSIn o;
    o.pos = mul(float4(v.pos, 1.0f), gWorldViewProj);
    o.norm = v.norm;
    o.col = v.col;
    return o;
}

float4 PSLine(PSIn p) : SV_TARGET {
    return p.col;
}

struct HaloPSIn {
    float4 pos : SV_POSITION;
    float3 norm : NORMAL;
    float3 localPos : TEXCOORD0;
};

HaloPSIn VSHalo(VSIn v) {
    HaloPSIn o;
    float2 xy = v.pos.xy;
    float len = max(length(xy), 0.0001f);
    float3 ringCenter = float3(xy / len, 0.0f);
    float3 scaledPos = ringCenter + v.norm * (0.068f * gHaloParams.x);
    o.pos = mul(float4(scaledPos, 1.0f), gWorldViewProj);
    o.norm = normalize(mul(v.norm, (float3x3)gWorld));
    o.localPos = ringCenter;
    return o;
}

float4 PSHalo(HaloPSIn p) : SV_TARGET {
    float3 n = normalize(p.norm);
    float la = gHaloParams.y;
    float3 lightDir = normalize(float3(cos(la), sin(la), -0.65f));
    float diff = saturate(dot(n, lightDir));
    float3 halfV = normalize(lightDir + float3(0.0f, 0.0f, -1.0f));
    float spec = pow(saturate(dot(n, halfV)), 24.0f) * 0.65f;
    float fresnel = pow(1.0f - saturate(abs(n.z)), 1.35f);
    float ang = atan2(p.localPos.y, p.localPos.x);
    float sweep = 0.65f + 0.35f * cos(ang - gHaloParams.z);
    float3 rgb = gLightDir.rgb * (0.42f + 0.68f * diff + 0.55f * fresnel) * sweep + float3(spec, spec, spec);
    float alpha = gHaloParams.w * (0.35f + 0.65f * fresnel) * (0.72f + 0.28f * sweep);
    return float4(saturate(rgb), saturate(alpha));
}
)";

// Modern Dark Cyber-Telemetry Palette
constexpr D2D1_COLOR_F kBgTop        = { 0.039f, 0.055f, 0.090f, 1.0f }; // #0A0E17
constexpr D2D1_COLOR_F kCardBg       = { 0.071f, 0.098f, 0.153f, 0.90f }; // #121927
constexpr D2D1_COLOR_F kCardBorder   = { 0.165f, 0.235f, 0.353f, 0.75f };
constexpr D2D1_COLOR_F kTextPrimary  = { 0.925f, 0.953f, 0.988f, 1.0f };
constexpr D2D1_COLOR_F kTextMuted    = { 0.545f, 0.631f, 0.753f, 1.0f };
constexpr D2D1_COLOR_F kCyan         = { 0.000f, 0.847f, 1.000f, 1.0f }; // #00D8FF
constexpr D2D1_COLOR_F kEmerald      = { 0.102f, 0.882f, 0.588f, 1.0f }; // #1AE196
constexpr D2D1_COLOR_F kAmber        = { 1.000f, 0.714f, 0.176f, 1.0f }; // #FFB62D
constexpr D2D1_COLOR_F kMagenta      = { 0.980f, 0.286f, 0.620f, 1.0f }; // #FA499E
constexpr D2D1_COLOR_F kViolet       = { 0.584f, 0.431f, 1.000f, 1.0f }; // #956EFF
constexpr D2D1_COLOR_F kDanger       = { 0.976f, 0.329f, 0.329f, 1.0f };

void AppendBox(std::vector<Vertex3D>& verts,
               std::vector<uint16_t>& indices,
               XMFLOAT3 center,
               XMFLOAT3 halfSize,
               XMFLOAT4 colorTop,
               XMFLOAT4 colorSide) {
    struct Face {
        XMFLOAT3 n;
        XMFLOAT3 u;
        XMFLOAT3 v;
        XMFLOAT4 c;
    };
    const Face faces[6] = {
        { { 0,  1,  0}, { 1, 0, 0}, { 0, 0,-1}, colorTop  }, // +Y (top face)
        { { 0, -1,  0}, { 1, 0, 0}, { 0, 0, 1}, colorSide }, // -Y
        { { 1,  0,  0}, { 0, 1, 0}, { 0, 0, 1}, colorSide }, // +X
        { {-1,  0,  0}, { 0, 1, 0}, { 0, 0,-1}, colorSide }, // -X
        { { 0,  0,  1}, { 1, 0, 0}, { 0, 1, 0}, colorSide }, // +Z
        { { 0,  0, -1}, {-1, 0, 0}, { 0, 1, 0}, colorSide }, // -Z
    };

    for (int f = 0; f < 6; ++f) {
        uint16_t base = static_cast<uint16_t>(verts.size());
        auto makeCorner = [&](float su, float sv) {
            Vertex3D vx;
            vx.pos.x = center.x + faces[f].n.x * halfSize.x + faces[f].u.x * su * halfSize.x + faces[f].v.x * sv * halfSize.x;
            vx.pos.y = center.y + faces[f].n.y * halfSize.y + faces[f].u.y * su * halfSize.y + faces[f].v.y * sv * halfSize.y;
            vx.pos.z = center.z + faces[f].n.z * halfSize.z + faces[f].u.z * su * halfSize.z + faces[f].v.z * sv * halfSize.z;
            vx.normal = faces[f].n;
            vx.color = faces[f].c;
            return vx;
        };
        verts.push_back(makeCorner(-1, -1));
        verts.push_back(makeCorner( 1, -1));
        verts.push_back(makeCorner( 1,  1));
        verts.push_back(makeCorner(-1,  1));

        indices.push_back(base + 0);
        indices.push_back(base + 1);
        indices.push_back(base + 2);
        indices.push_back(base + 0);
        indices.push_back(base + 2);
        indices.push_back(base + 3);
    }
}

} // namespace

DxRenderer::~DxRenderer() {
    DiscardSizeDependentResources();
}

bool DxRenderer::Initialize(HWND hwnd, uint32_t width, uint32_t height) {
    hwnd_ = hwnd;
    width_ = (std::max)(width, 1u);
    height_ = (std::max)(height, 1u);

    if (!CreateDeviceResources()) return false;
    if (!Create3DPipeline()) return false;
    if (!CreateSizeDependentResources()) return false;
    return true;
}

bool DxRenderer::CreateDeviceResources() {
    UINT flags = D3D11_CREATE_DEVICE_BGRA_SUPPORT;
#ifdef _DEBUG
    flags |= D3D11_CREATE_DEVICE_DEBUG;
#endif
    const D3D_FEATURE_LEVEL levels[] = {
        D3D_FEATURE_LEVEL_11_1,
        D3D_FEATURE_LEVEL_11_0,
        D3D_FEATURE_LEVEL_10_1,
        D3D_FEATURE_LEVEL_10_0
    };
    D3D_FEATURE_LEVEL obtained{};

    HRESULT hr = D3D11CreateDevice(
        nullptr, D3D_DRIVER_TYPE_HARDWARE, nullptr, flags,
        levels, ARRAYSIZE(levels), D3D11_SDK_VERSION,
        &d3dDevice_, &obtained, &d3dContext_);

    if (FAILED(hr)) {
        // Retry without debug layer or on WARP if needed
        flags &= ~D3D11_CREATE_DEVICE_DEBUG;
        hr = D3D11CreateDevice(
            nullptr, D3D_DRIVER_TYPE_HARDWARE, nullptr, flags,
            levels, ARRAYSIZE(levels), D3D11_SDK_VERSION,
            &d3dDevice_, &obtained, &d3dContext_);
        if (FAILED(hr)) return false;
    }

    ComPtr<IDXGIDevice1> dxgiDevice;
    if (FAILED(d3dDevice_.As(&dxgiDevice))) return false;
    dxgiDevice->SetMaximumFrameLatency(1);

    ComPtr<IDXGIAdapter> adapter;
    if (FAILED(dxgiDevice->GetAdapter(&adapter))) return false;
    ComPtr<IDXGIFactory2> factory;
    if (FAILED(adapter->GetParent(IID_PPV_ARGS(&factory)))) return false;

    DXGI_SWAP_CHAIN_DESC1 scDesc{};
    scDesc.Width = width_;
    scDesc.Height = height_;
    scDesc.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
    scDesc.SampleDesc.Count = 1;
    scDesc.BufferUsage = DXGI_USAGE_RENDER_TARGET_OUTPUT;
    scDesc.BufferCount = 2;
    scDesc.SwapEffect = DXGI_SWAP_EFFECT_FLIP_DISCARD;
    scDesc.AlphaMode = DXGI_ALPHA_MODE_IGNORE;

    if (FAILED(factory->CreateSwapChainForHwnd(d3dDevice_.Get(), hwnd_, &scDesc, nullptr, nullptr, &swapChain_))) {
        return false;
    }

    // Direct2D 1.1 device & context
    D2D1_FACTORY_OPTIONS d2dOpts{};
    if (FAILED(D2D1CreateFactory(D2D1_FACTORY_TYPE_SINGLE_THREADED, __uuidof(ID2D1Factory1), &d2dOpts, &d2dFactory_))) {
        return false;
    }
    if (FAILED(d2dFactory_->CreateDevice(dxgiDevice.Get(), &d2dDevice_))) return false;
    if (FAILED(d2dDevice_->CreateDeviceContext(D2D1_DEVICE_CONTEXT_OPTIONS_NONE, &d2dContext_))) return false;

    d2dContext_->CreateSolidColorBrush(kTextPrimary, &scratchBrush_);

    D2D1_STROKE_STYLE_PROPERTIES strokeProps = D2D1::StrokeStyleProperties(
        D2D1_CAP_STYLE_FLAT, D2D1_CAP_STYLE_FLAT, D2D1_CAP_STYLE_FLAT,
        D2D1_LINE_JOIN_MITER, 10.0f, D2D1_DASH_STYLE_DASH, 0.0f);
    d2dFactory_->CreateStrokeStyle(strokeProps, nullptr, 0, &dashedStroke_);

    // DirectWrite fonts
    if (FAILED(DWriteCreateFactory(DWRITE_FACTORY_TYPE_SHARED, __uuidof(IDWriteFactory), &dwriteFactory_))) {
        return false;
    }
    dwriteFactory_->CreateTextFormat(L"Segoe UI", nullptr, DWRITE_FONT_WEIGHT_SEMI_BOLD, DWRITE_FONT_STYLE_NORMAL,
                                     DWRITE_FONT_STRETCH_NORMAL, 17.0f, L"en-us", &fontTitle_);
    dwriteFactory_->CreateTextFormat(L"Segoe UI", nullptr, DWRITE_FONT_WEIGHT_SEMI_BOLD, DWRITE_FONT_STYLE_NORMAL,
                                     DWRITE_FONT_STRETCH_NORMAL, 13.0f, L"en-us", &fontCardTitle_);
    dwriteFactory_->CreateTextFormat(L"Segoe UI", nullptr, DWRITE_FONT_WEIGHT_NORMAL, DWRITE_FONT_STYLE_NORMAL,
                                     DWRITE_FONT_STRETCH_NORMAL, 12.0f, L"en-us", &fontBody_);
    dwriteFactory_->CreateTextFormat(L"Consolas", nullptr, DWRITE_FONT_WEIGHT_NORMAL, DWRITE_FONT_STYLE_NORMAL,
                                     DWRITE_FONT_STRETCH_NORMAL, 12.0f, L"en-us", &fontMono_);
    dwriteFactory_->CreateTextFormat(L"Consolas", nullptr, DWRITE_FONT_WEIGHT_BOLD, DWRITE_FONT_STYLE_NORMAL,
                                     DWRITE_FONT_STRETCH_NORMAL, 16.0f, L"en-us", &fontMonoLarge_);
    UpdateFlightFont();

    return true;
}

void DxRenderer::UpdateFlightFont() {
    if (!dwriteFactory_) return;
    fontFlightBold_.Reset();
    dwriteFactory_->CreateTextFormat(L"Segoe UI", nullptr, DWRITE_FONT_WEIGHT_BOLD, DWRITE_FONT_STYLE_NORMAL,
                                     DWRITE_FONT_STRETCH_NORMAL, flightFontSize_, L"en-us", &fontFlightBold_);
}

bool DxRenderer::Create3DPipeline() {
    auto compile = [](const char* entry, const char* target, ComPtr<ID3DBlob>& blob) {
        ComPtr<ID3DBlob> err;
        HRESULT hr = D3DCompile(kShaderSource, strlen(kShaderSource), nullptr, nullptr, nullptr,
                                entry, target, D3DCOMPILE_OPTIMIZATION_LEVEL3, 0, &blob, &err);
        return SUCCEEDED(hr);
    };

    ComPtr<ID3DBlob> vsS, psS, vsL, psL, vsH, psH;
    if (!compile("VSSolid", "vs_5_0", vsS) || !compile("PSSolid", "ps_5_0", psS) ||
        !compile("VSLine", "vs_5_0", vsL) || !compile("PSLine", "ps_5_0", psL) ||
        !compile("VSHalo", "vs_5_0", vsH) || !compile("PSHalo", "ps_5_0", psH)) {
        return false;
    }

    if (FAILED(d3dDevice_->CreateVertexShader(vsS->GetBufferPointer(), vsS->GetBufferSize(), nullptr, &vsSolid_))) return false;
    if (FAILED(d3dDevice_->CreatePixelShader(psS->GetBufferPointer(), psS->GetBufferSize(), nullptr, &psSolid_))) return false;
    if (FAILED(d3dDevice_->CreateVertexShader(vsL->GetBufferPointer(), vsL->GetBufferSize(), nullptr, &vsLine_))) return false;
    if (FAILED(d3dDevice_->CreatePixelShader(psL->GetBufferPointer(), psL->GetBufferSize(), nullptr, &psLine_))) return false;
    if (FAILED(d3dDevice_->CreateVertexShader(vsH->GetBufferPointer(), vsH->GetBufferSize(), nullptr, &vsHalo_))) return false;
    if (FAILED(d3dDevice_->CreatePixelShader(psH->GetBufferPointer(), psH->GetBufferSize(), nullptr, &psHalo_))) return false;

    const D3D11_INPUT_ELEMENT_DESC layout[] = {
        { "POSITION", 0, DXGI_FORMAT_R32G32B32_FLOAT,    0,  0, D3D11_INPUT_PER_VERTEX_DATA, 0 },
        { "NORMAL",   0, DXGI_FORMAT_R32G32B32_FLOAT,    0, 12, D3D11_INPUT_PER_VERTEX_DATA, 0 },
        { "COLOR",    0, DXGI_FORMAT_R32G32B32A32_FLOAT, 0, 24, D3D11_INPUT_PER_VERTEX_DATA, 0 },
    };
    if (FAILED(d3dDevice_->CreateInputLayout(layout, ARRAYSIZE(layout), vsS->GetBufferPointer(), vsS->GetBufferSize(), &inputLayout_))) {
        return false;
    }

    D3D11_BUFFER_DESC cbDesc{};
    cbDesc.ByteWidth = sizeof(SceneCB);
    cbDesc.Usage = D3D11_USAGE_DEFAULT;
    cbDesc.BindFlags = D3D11_BIND_CONSTANT_BUFFER;
    if (FAILED(d3dDevice_->CreateBuffer(&cbDesc, nullptr, &constantBuffer_))) return false;

    // Build 3D WT9011DCL sensor model (32.5mm x 23.5mm x 11.6mm scaled to ~1.3 x 0.94 x 0.46)
    std::vector<Vertex3D> verts;
    std::vector<uint16_t> indices;
    // Main dark-graphite housing
    AppendBox(verts, indices, { 0, 0, 0 }, { 0.65f, 0.22f, 0.90f },
              { 0.14f, 0.18f, 0.25f, 1.0f }, { 0.10f, 0.13f, 0.18f, 1.0f });
    // WitMotion signature cyan-blue top plate
    AppendBox(verts, indices, { 0, 0.225f, 0 }, { 0.54f, 0.02f, 0.78f },
              { 0.04f, 0.56f, 0.92f, 1.0f }, { 0.03f, 0.42f, 0.72f, 1.0f });
    // Glowing status LED accent
    AppendBox(verts, indices, { 0.35f, 0.246f, -0.52f }, { 0.06f, 0.012f, 0.06f },
              { 0.10f, 0.95f, 0.65f, 1.0f }, { 0.10f, 0.95f, 0.65f, 1.0f });
    // USB Type-C port bezel on -Z edge
    AppendBox(verts, indices, { 0.0f, 0.0f, -0.905f }, { 0.22f, 0.075f, 0.03f },
              { 0.55f, 0.62f, 0.72f, 1.0f }, { 0.48f, 0.55f, 0.65f, 1.0f });

    boxIndexCount_ = static_cast<uint32_t>(indices.size());

    D3D11_BUFFER_DESC vbDesc{};
    vbDesc.ByteWidth = static_cast<UINT>(verts.size() * sizeof(Vertex3D));
    vbDesc.Usage = D3D11_USAGE_IMMUTABLE;
    vbDesc.BindFlags = D3D11_BIND_VERTEX_BUFFER;
    D3D11_SUBRESOURCE_DATA vbData{ verts.data(), 0, 0 };
    if (FAILED(d3dDevice_->CreateBuffer(&vbDesc, &vbData, &boxVB_))) return false;

    D3D11_BUFFER_DESC ibDesc{};
    ibDesc.ByteWidth = static_cast<UINT>(indices.size() * sizeof(uint16_t));
    ibDesc.Usage = D3D11_USAGE_IMMUTABLE;
    ibDesc.BindFlags = D3D11_BIND_INDEX_BUFFER;
    D3D11_SUBRESOURCE_DATA ibData{ indices.data(), 0, 0 };
    if (FAILED(d3dDevice_->CreateBuffer(&ibDesc, &ibData, &boxIB_))) return false;

    // Build 3D reference grid + RGB body axes + gimbal ring
    std::vector<Vertex3D> lines;
    auto addLine = [&](XMFLOAT3 a, XMFLOAT3 b, XMFLOAT4 c) {
        lines.push_back({ a, {0,1,0}, c });
        lines.push_back({ b, {0,1,0}, c });
    };

    // Floor grid (first 44 vertices)
    const XMFLOAT4 gridCol = { 0.16f, 0.24f, 0.36f, 0.55f };
    for (int i = -5; i <= 5; ++i) {
        float f = i * 0.4f;
        addLine({ f, -1.25f, -2.0f }, { f, -1.25f, 2.0f }, gridCol);
        addLine({ -2.0f, -1.25f, f }, { 2.0f, -1.25f, f }, gridCol);
    }

    // Body axes (vertices 44..49)
    addLine({ 0, 0, 0 }, { 1.35f, 0, 0 }, { 1.0f, 0.28f, 0.36f, 1.0f }); // +X Red
    addLine({ 0, 0, 0 }, { 0, 1.15f, 0 }, { 0.18f, 0.92f, 0.58f, 1.0f }); // +Z_sensor (Up) Green
    addLine({ 0, 0, 0 }, { 0, 0, 1.45f }, { 0.18f, 0.72f, 1.00f, 1.0f }); // +Y_sensor (Fwd) Blue

    // Outer reference ring (64 segments)
    constexpr int kSegs = 64;
    const XMFLOAT4 ringCol = { 0.0f, 0.85f, 1.0f, 0.40f };
    for (int i = 0; i < kSegs; ++i) {
        float a0 = (XM_2PI * i) / kSegs;
        float a1 = (XM_2PI * (i + 1)) / kSegs;
        addLine({ 1.55f * cosf(a0), 0.0f, 1.55f * sinf(a0) },
                { 1.55f * cosf(a1), 0.0f, 1.55f * sinf(a1) }, ringCol);
    }

    lineVertexCount_ = static_cast<uint32_t>(lines.size());
    D3D11_BUFFER_DESC lvbDesc{};
    lvbDesc.ByteWidth = static_cast<UINT>(lines.size() * sizeof(Vertex3D));
    lvbDesc.Usage = D3D11_USAGE_IMMUTABLE;
    lvbDesc.BindFlags = D3D11_BIND_VERTEX_BUFFER;
    D3D11_SUBRESOURCE_DATA lvbData{ lines.data(), 0, 0 };
    if (FAILED(d3dDevice_->CreateBuffer(&lvbDesc, &lvbData, &linesVB_))) return false;

    // Build 3D Cartesian chart box [-1..1]^3 (floor grid + back/side wall grids + ticks + axes)
    std::vector<Vertex3D> cbox;
    auto addCLine = [&](XMFLOAT3 a, XMFLOAT3 b, XMFLOAT4 c) {
        cbox.push_back({ a, {0,1,0}, c });
        cbox.push_back({ b, {0,1,0}, c });
    };
    const XMFLOAT4 cGrid = { 0.22f, 0.30f, 0.44f, 0.55f };
    const XMFLOAT4 cWall = { 0.14f, 0.20f, 0.30f, 0.40f };
    const XMFLOAT4 cAxis = { 0.72f, 0.80f, 0.92f, 0.95f };
    for (int i = 0; i <= 4; ++i) {
        float t = -1.0f + i * 0.5f;
        // XY floor (D3D y = -1)
        addCLine({ t, -1.0f, -1.0f }, { t, -1.0f,  1.0f }, (i == 0 || i == 4) ? cAxis : cGrid);
        addCLine({ -1.0f, -1.0f, t }, {  1.0f, -1.0f, t }, (i == 0 || i == 4) ? cAxis : cGrid);
        // Back wall (D3D z = +1)
        addCLine({ t, -1.0f, 1.0f }, { t,  1.0f, 1.0f }, cWall);
        addCLine({ -1.0f, t, 1.0f }, {  1.0f, t, 1.0f }, cWall);
        // Left wall (D3D x = -1)
        addCLine({ -1.0f, -1.0f, t }, { -1.0f,  1.0f, t }, cWall);
        addCLine({ -1.0f, t, -1.0f }, { -1.0f, t,  1.0f }, cWall);
    }
    // Emphasized primary axes & ticks
    addCLine({ -1.0f, -1.0f, -1.0f }, {  1.0f, -1.0f, -1.0f }, { 0.00f, 0.85f, 1.00f, 1.0f }); // X
    addCLine({  1.0f, -1.0f, -1.0f }, {  1.0f, -1.0f,  1.0f }, { 0.10f, 0.88f, 0.59f, 1.0f }); // Y
    addCLine({ -1.0f, -1.0f, -1.0f }, { -1.0f,  1.0f, -1.0f }, { 0.98f, 0.29f, 0.62f, 1.0f }); // Z
    for (int i = 0; i <= 4; ++i) {
        float t = -1.0f + i * 0.5f;
        addCLine({ t, -1.0f, -1.0f }, { t, -1.0f, -1.05f }, cAxis);
        addCLine({ 1.0f, -1.0f, t }, { 1.05f, -1.0f, t }, cAxis);
        addCLine({ -1.0f, t, -1.0f }, { -1.05f, t, -1.0f }, cAxis);
    }

    chartBoxVertexCount_ = static_cast<uint32_t>(cbox.size());
    D3D11_BUFFER_DESC cvbDesc{};
    cvbDesc.ByteWidth = static_cast<UINT>(cbox.size() * sizeof(Vertex3D));
    cvbDesc.Usage = D3D11_USAGE_IMMUTABLE;
    cvbDesc.BindFlags = D3D11_BIND_VERTEX_BUFFER;
    D3D11_SUBRESOURCE_DATA cvbData{ cbox.data(), 0, 0 };
    if (FAILED(d3dDevice_->CreateBuffer(&cvbDesc, &cvbData, &chartBoxVB_))) return false;

    // Dynamic vertex buffer for 3D chart trajectories + current vectors
    D3D11_BUFFER_DESC dvbDesc{};
    dvbDesc.ByteWidth = kMaxDynamicTraceVerts * sizeof(Vertex3D);
    dvbDesc.Usage = D3D11_USAGE_DYNAMIC;
    dvbDesc.BindFlags = D3D11_BIND_VERTEX_BUFFER;
    dvbDesc.CPUAccessFlags = D3D11_CPU_ACCESS_WRITE;
    if (FAILED(d3dDevice_->CreateBuffer(&dvbDesc, nullptr, &dynamicTraceVB_))) return false;

    D3D11_RASTERIZER_DESC rsDesc{};
    rsDesc.FillMode = D3D11_FILL_SOLID;
    rsDesc.CullMode = D3D11_CULL_BACK;
    rsDesc.DepthClipEnable = TRUE;
    d3dDevice_->CreateRasterizerState(&rsDesc, &rsSolid_);

    D3D11_DEPTH_STENCIL_DESC dsDesc{};
    dsDesc.DepthEnable = TRUE;
    dsDesc.DepthWriteMask = D3D11_DEPTH_WRITE_MASK_ALL;
    dsDesc.DepthFunc = D3D11_COMPARISON_LESS;
    d3dDevice_->CreateDepthStencilState(&dsDesc, &dsState_);

    // Build 3D Torus Halo mesh for FLIGHT outer rings
    {
        constexpr int kMaj = 64;
        constexpr int kMin = 20;
        constexpr float R = 1.0f;
        constexpr float rTube = 0.068f;
        std::vector<Vertex3D> hVerts;
        std::vector<uint16_t> hIdx;
        for (int i = 0; i <= kMaj; ++i) {
            float u = (XM_2PI * i) / kMaj;
            float cu = cosf(u), su = sinf(u);
            for (int j = 0; j <= kMin; ++j) {
                float v = (XM_2PI * j) / kMin;
                float cv = cosf(v), sv = sinf(v);
                float x = (R + rTube * cv) * cu;
                float y = (R + rTube * cv) * su;
                float z = rTube * sv;
                XMFLOAT3 n{ cv * cu, cv * su, sv };
                hVerts.push_back({ { x, y, z }, n, { 1, 1, 1, 1 } });
            }
        }
        for (int i = 0; i < kMaj; ++i) {
            for (int j = 0; j < kMin; ++j) {
                uint16_t a = static_cast<uint16_t>(i * (kMin + 1) + j);
                uint16_t b = static_cast<uint16_t>((i + 1) * (kMin + 1) + j);
                uint16_t c = static_cast<uint16_t>((i + 1) * (kMin + 1) + (j + 1));
                uint16_t d = static_cast<uint16_t>(i * (kMin + 1) + (j + 1));
                hIdx.push_back(a); hIdx.push_back(b); hIdx.push_back(c);
                hIdx.push_back(a); hIdx.push_back(c); hIdx.push_back(d);
            }
        }
        haloIndexCount_ = static_cast<uint32_t>(hIdx.size());

        D3D11_BUFFER_DESC hvb{};
        hvb.ByteWidth = static_cast<UINT>(hVerts.size() * sizeof(Vertex3D));
        hvb.Usage = D3D11_USAGE_IMMUTABLE;
        hvb.BindFlags = D3D11_BIND_VERTEX_BUFFER;
        D3D11_SUBRESOURCE_DATA hvd{ hVerts.data(), 0, 0 };
        if (FAILED(d3dDevice_->CreateBuffer(&hvb, &hvd, &haloVB_))) return false;

        D3D11_BUFFER_DESC hib{};
        hib.ByteWidth = static_cast<UINT>(hIdx.size() * sizeof(uint16_t));
        hib.Usage = D3D11_USAGE_IMMUTABLE;
        hib.BindFlags = D3D11_BIND_INDEX_BUFFER;
        D3D11_SUBRESOURCE_DATA hid{ hIdx.data(), 0, 0 };
        if (FAILED(d3dDevice_->CreateBuffer(&hib, &hid, &haloIB_))) return false;

        D3D11_BLEND_DESC bd{};
        bd.RenderTarget[0].BlendEnable = TRUE;
        bd.RenderTarget[0].SrcBlend = D3D11_BLEND_SRC_ALPHA;
        bd.RenderTarget[0].DestBlend = D3D11_BLEND_INV_SRC_ALPHA;
        bd.RenderTarget[0].BlendOp = D3D11_BLEND_OP_ADD;
        bd.RenderTarget[0].SrcBlendAlpha = D3D11_BLEND_ONE;
        bd.RenderTarget[0].DestBlendAlpha = D3D11_BLEND_ZERO;
        bd.RenderTarget[0].BlendOpAlpha = D3D11_BLEND_OP_ADD;
        bd.RenderTarget[0].RenderTargetWriteMask = D3D11_COLOR_WRITE_ENABLE_ALL;
        d3dDevice_->CreateBlendState(&bd, &bsAlpha_);
    }

    return true;
}

bool DxRenderer::CreateSizeDependentResources() {
    ComPtr<ID3D11Texture2D> backBuffer;
    if (FAILED(swapChain_->GetBuffer(0, IID_PPV_ARGS(&backBuffer)))) return false;
    if (FAILED(d3dDevice_->CreateRenderTargetView(backBuffer.Get(), nullptr, &rtv_))) return false;

    D3D11_TEXTURE2D_DESC depthDesc{};
    depthDesc.Width = width_;
    depthDesc.Height = height_;
    depthDesc.MipLevels = 1;
    depthDesc.ArraySize = 1;
    depthDesc.Format = DXGI_FORMAT_D24_UNORM_S8_UINT;
    depthDesc.SampleDesc.Count = 1;
    depthDesc.BindFlags = D3D11_BIND_DEPTH_STENCIL;
    if (FAILED(d3dDevice_->CreateTexture2D(&depthDesc, nullptr, &depthTex_))) return false;
    if (FAILED(d3dDevice_->CreateDepthStencilView(depthTex_.Get(), nullptr, &dsv_))) return false;

    ComPtr<IDXGISurface> dxgiSurface;
    if (FAILED(swapChain_->GetBuffer(0, IID_PPV_ARGS(&dxgiSurface)))) return false;

    D2D1_BITMAP_PROPERTIES1 bp = D2D1::BitmapProperties1(
        D2D1_BITMAP_OPTIONS_TARGET | D2D1_BITMAP_OPTIONS_CANNOT_DRAW,
        D2D1::PixelFormat(DXGI_FORMAT_B8G8R8A8_UNORM, D2D1_ALPHA_MODE_IGNORE));
    if (FAILED(d2dContext_->CreateBitmapFromDxgiSurface(dxgiSurface.Get(), &bp, &d2dTargetBitmap_))) return false;
    d2dContext_->SetTarget(d2dTargetBitmap_.Get());
    return true;
}

void DxRenderer::DiscardSizeDependentResources() {
    if (d2dContext_) d2dContext_->SetTarget(nullptr);
    d2dTargetBitmap_.Reset();
    dsv_.Reset();
    depthTex_.Reset();
    rtv_.Reset();
}

void DxRenderer::Resize(uint32_t width, uint32_t height) {
    if (width == 0 || height == 0 || !swapChain_) return;
    width_ = width;
    height_ = height;
    DiscardSizeDependentResources();
    swapChain_->ResizeBuffers(0, width_, height_, DXGI_FORMAT_UNKNOWN, 0);
    CreateSizeDependentResources();
}

ComPtr<ID2D1SolidColorBrush> DxRenderer::Brush(D2D1_COLOR_F c) {
    scratchBrush_->SetColor(c);
    return scratchBrush_;
}

void DxRenderer::Render(WitBleManager& ble) {
    if (!d3dContext_ || !d2dContext_) return;

    ImuSample latest{};
    std::vector<ImuSample> history;
    uint64_t totalPackets = 0;
    ble.Store().Snapshot(latest, history, totalPackets);

    if (paused_) {
        latest = frozenLatest_;
        history = frozenHistory_;
    } else {
        frozenLatest_ = latest;
        frozenHistory_ = history;
    }

    // Clear full render target & depth buffer
    const float clearColor[4] = { kBgTop.r, kBgTop.g, kBgTop.b, 1.0f };
    d3dContext_->ClearRenderTargetView(rtv_.Get(), clearColor);
    d3dContext_->ClearDepthStencilView(dsv_.Get(), D3D11_CLEAR_DEPTH | D3D11_CLEAR_STENCIL, 1.0f, 0);

    // Compute layout rects
    const float W = static_cast<float>(width_);
    const float H = static_cast<float>(height_);
    const float pad = 14.0f;
    const float headerH = 58.0f;
    const D2D1_RECT_F headerRect = { pad, pad, W - pad, pad + headerH };
    const float bodyTop = headerRect.bottom + pad;
    const float bodyH = H - bodyTop - pad;

    if (activeTab_ == 0) {
        const float leftW = std::clamp(W * 0.36f, 380.0f, 520.0f);
        const float h3D = bodyH * 0.47f;
        const D2D1_RECT_F card3D = { pad, bodyTop, pad + leftW, bodyTop + h3D };
        viewport3DRect_ = { card3D.left + 8.0f, card3D.top + 32.0f, card3D.right - 8.0f, card3D.bottom - 34.0f };

        // 1. Render 3D D3D11 IMU Attitude Scene
        Render3DScene(latest, viewport3DRect_);
    } else if (activeTab_ == 1) {
        // Tab 1: 3D Charts (Acceleration, Angular Velocity, Euler Angles)
        const float chartsH = bodyH * 0.74f;
        const float chartW = (W - 4.0f * pad) / 3.0f;
        const float ranges[3] = { 2.0f, 250.0f, 180.0f };
        const XMFLOAT4 cols[3] = {
            { 0.00f, 0.85f, 1.00f, 1.0f },
            { 1.00f, 0.71f, 0.18f, 1.0f },
            { 0.10f, 0.88f, 0.59f, 1.0f }
        };
        for (int i = 0; i < 3; ++i) {
            float cl = pad + i * (chartW + pad);
            chart3DRects_[i] = { cl, bodyTop, cl + chartW, bodyTop + chartsH };
            chart3DVpRects_[i] = { cl + 8.0f, bodyTop + 32.0f, cl + chartW - 8.0f, bodyTop + chartsH - 34.0f };
            XMMATRIX vpMat;
            Render3DChartBox(chart3DVpRects_[i], chartCams_[i], history, i, ranges[i], cols[i], vpMat);
            XMStoreFloat4x4(&chartVpMats_[i], vpMat);
        }
    }

    // 2. Render Direct2D 1.1 Glassmorphic Dashboard & Charts
    d2dContext_->BeginDraw();
    Render2DOverlay(ble, latest, history, totalPackets);
    d2dContext_->EndDraw();

    // 3. On FLIGHT tab, composite the 3D rendered halo over the outer rings
    if (activeTab_ == 2) {
        if (haloDir_ != 0) {
            haloPhase_ += static_cast<float>(haloDir_) * 0.045f;
        }
        Render3DHalo(flightHorizRect_, XMConvertToRadians(latest.pitch) * 0.25f, XMConvertToRadians(latest.roll) * 0.25f);
        Render3DHalo(flightCompRect_, 0.12f, XMConvertToRadians(latest.yaw) * 0.18f);
    }

    swapChain_->Present(1, 0);
}

void DxRenderer::Render3DHalo(const D2D1_RECT_F& vpRect, float tiltX, float tiltY) {
    if (!haloVB_ || !haloIB_ || !vsHalo_ || !psHalo_ || !bsAlpha_) return;

    float vpW = (std::max)(vpRect.right - vpRect.left, 10.0f);
    float vpH = (std::max)(vpRect.bottom - vpRect.top, 10.0f);

    D3D11_VIEWPORT vp{};
    vp.TopLeftX = vpRect.left;
    vp.TopLeftY = vpRect.top + 28.0f;
    vp.Width = vpW;
    vp.Height = (std::max)(vpH - 36.0f, 10.0f);
    vp.MinDepth = 0.0f;
    vp.MaxDepth = 1.0f;

    d3dContext_->ClearDepthStencilView(dsv_.Get(), D3D11_CLEAR_DEPTH, 1.0f, 0);
    d3dContext_->OMSetRenderTargets(1, rtv_.GetAddressOf(), dsv_.Get());
    d3dContext_->OMSetDepthStencilState(dsState_.Get(), 0);
    const float blendFactor[4] = { 0, 0, 0, 0 };
    d3dContext_->OMSetBlendState(bsAlpha_.Get(), blendFactor, 0xffffffff);
    d3dContext_->RSSetState(rsSolid_.Get());
    d3dContext_->RSSetViewports(1, &vp);
    d3dContext_->IASetInputLayout(inputLayout_.Get());

    XMMATRIX world = XMMatrixScaling(haloScale_, haloScale_, haloScale_) *
                     XMMatrixRotationX(tiltX) * XMMatrixRotationY(tiltY);
    XMMATRIX view = XMMatrixLookAtLH(XMVectorSet(0.0f, 0.0f, -2.95f, 1.0f),
                                     XMVectorSet(0.0f, 0.0f, 0.0f, 1.0f),
                                     XMVectorSet(0.0f, 1.0f, 0.0f, 0.0f));
    XMMATRIX proj = XMMatrixPerspectiveFovLH(XMConvertToRadians(42.0f), vp.Width / vp.Height, 0.1f, 20.0f);

    static constexpr XMFLOAT3 kHaloColors[] = {
        { 0.00f, 0.85f, 1.00f }, // Cyan
        { 0.10f, 0.90f, 0.58f }, // Emerald
        { 1.00f, 0.72f, 0.18f }, // Amber
        { 0.98f, 0.28f, 0.65f }, // Magenta
        { 0.98f, 0.22f, 0.24f }, // Crimson
        { 0.95f, 0.97f, 1.00f }, // White
    };
    XMFLOAT3 hc = kHaloColors[haloColorIdx_ % 6];

    SceneCB cb{};
    XMStoreFloat4x4(&cb.worldViewProj, XMMatrixTranspose(world * view * proj));
    XMStoreFloat4x4(&cb.world, XMMatrixTranspose(world));
    cb.lightDir = { hc.x, hc.y, hc.z, haloAlpha_ };
    cb.haloParams = { haloWidth_, XMConvertToRadians(haloLightAngle_), haloPhase_, haloAlpha_ };
    d3dContext_->UpdateSubresource(constantBuffer_.Get(), 0, nullptr, &cb, 0, 0);

    UINT stride = sizeof(Vertex3D);
    UINT offset = 0;
    d3dContext_->VSSetShader(vsHalo_.Get(), nullptr, 0);
    d3dContext_->PSSetShader(psHalo_.Get(), nullptr, 0);
    d3dContext_->VSSetConstantBuffers(0, 1, constantBuffer_.GetAddressOf());
    d3dContext_->PSSetConstantBuffers(0, 1, constantBuffer_.GetAddressOf());
    d3dContext_->IASetPrimitiveTopology(D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
    d3dContext_->IASetVertexBuffers(0, 1, haloVB_.GetAddressOf(), &stride, &offset);
    d3dContext_->IASetIndexBuffer(haloIB_.Get(), DXGI_FORMAT_R16_UINT, 0);
    d3dContext_->DrawIndexed(haloIndexCount_, 0, 0);

    d3dContext_->OMSetBlendState(nullptr, blendFactor, 0xffffffff);
    d3dContext_->OMSetRenderTargets(1, rtv_.GetAddressOf(), nullptr);
}

void DxRenderer::Render3DScene(const ImuSample& latest, const D2D1_RECT_F& vpRect) {
    float vpW = (std::max)(vpRect.right - vpRect.left, 10.0f);
    float vpH = (std::max)(vpRect.bottom - vpRect.top, 10.0f);

    D3D11_VIEWPORT vp{};
    vp.TopLeftX = vpRect.left;
    vp.TopLeftY = vpRect.top;
    vp.Width = vpW;
    vp.Height = vpH;
    vp.MinDepth = 0.0f;
    vp.MaxDepth = 1.0f;

    d3dContext_->OMSetRenderTargets(1, rtv_.GetAddressOf(), dsv_.Get());
    d3dContext_->OMSetDepthStencilState(dsState_.Get(), 0);
    d3dContext_->RSSetState(rsSolid_.Get());
    d3dContext_->RSSetViewports(1, &vp);
    d3dContext_->IASetInputLayout(inputLayout_.Get());

    // Camera orbit
    float ex = camDist_ * cosf(camPitch_) * sinf(camYaw_);
    float ey = camDist_ * sinf(camPitch_);
    float ez = camDist_ * cosf(camPitch_) * cosf(camYaw_);
    XMMATRIX view = XMMatrixLookAtLH(XMVectorSet(ex, ey, ez, 1.0f),
                                     XMVectorSet(0.0f, -0.1f, 0.0f, 1.0f),
                                     XMVectorSet(0.0f, 1.0f, 0.0f, 0.0f));
    XMMATRIX proj = XMMatrixPerspectiveFovLH(XMConvertToRadians(42.0f), vpW / vpH, 0.1f, 100.0f);
    XMMATRIX vpMat = view * proj;

    // Sensor orientation matrix (converting sensor Z-up ENU to D3D Y-up)
    XMMATRIX rotSensor;
    if (latest.hasQuaternion) {
        // Sensor quat (q0=w, q1=x, q2=y, q3=z) -> D3D (x, z, y, w)
        XMVECTOR q = XMVectorSet(latest.q1, latest.q3, latest.q2, latest.q0);
        q = XMQuaternionNormalize(q);
        rotSensor = XMMatrixRotationQuaternion(q);
    } else {
        float r = XMConvertToRadians(latest.roll);
        float p = XMConvertToRadians(latest.pitch);
        float y = XMConvertToRadians(latest.yaw);
        rotSensor = XMMatrixRotationRollPitchYaw(p, -y, r);
    }

    UINT stride = sizeof(Vertex3D);
    UINT offset = 0;

    // Draw world grid & outer reference ring (identity world)
    {
        SceneCB cb{};
        XMStoreFloat4x4(&cb.worldViewProj, XMMatrixTranspose(vpMat));
        XMStoreFloat4x4(&cb.world, XMMatrixIdentity());
        cb.lightDir = { -0.4f, -0.8f, 0.4f, 0.0f };
        d3dContext_->UpdateSubresource(constantBuffer_.Get(), 0, nullptr, &cb, 0, 0);

        d3dContext_->VSSetShader(vsLine_.Get(), nullptr, 0);
        d3dContext_->PSSetShader(psLine_.Get(), nullptr, 0);
        d3dContext_->VSSetConstantBuffers(0, 1, constantBuffer_.GetAddressOf());
        d3dContext_->IASetPrimitiveTopology(D3D11_PRIMITIVE_TOPOLOGY_LINELIST);
        d3dContext_->IASetVertexBuffers(0, 1, linesVB_.GetAddressOf(), &stride, &offset);

        // Floor grid (0..44) + outer ring (50..end)
        d3dContext_->Draw(44, 0);
        if (lineVertexCount_ > 50) {
            d3dContext_->Draw(lineVertexCount_ - 50, 50);
        }
    }

    // Draw rotated sensor body & local RGB axes
    {
        SceneCB cb{};
        XMStoreFloat4x4(&cb.worldViewProj, XMMatrixTranspose(rotSensor * vpMat));
        XMStoreFloat4x4(&cb.world, XMMatrixTranspose(rotSensor));
        cb.lightDir = { -0.4f, -0.85f, 0.35f, 0.0f };
        d3dContext_->UpdateSubresource(constantBuffer_.Get(), 0, nullptr, &cb, 0, 0);

        // Local axes (vertices 44..49)
        d3dContext_->VSSetShader(vsLine_.Get(), nullptr, 0);
        d3dContext_->PSSetShader(psLine_.Get(), nullptr, 0);
        d3dContext_->IASetPrimitiveTopology(D3D11_PRIMITIVE_TOPOLOGY_LINELIST);
        d3dContext_->IASetVertexBuffers(0, 1, linesVB_.GetAddressOf(), &stride, &offset);
        d3dContext_->Draw(6, 44);

        // Sensor 3D mesh
        d3dContext_->VSSetShader(vsSolid_.Get(), nullptr, 0);
        d3dContext_->PSSetShader(psSolid_.Get(), nullptr, 0);
        d3dContext_->IASetPrimitiveTopology(D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
        d3dContext_->IASetVertexBuffers(0, 1, boxVB_.GetAddressOf(), &stride, &offset);
        d3dContext_->IASetIndexBuffer(boxIB_.Get(), DXGI_FORMAT_R16_UINT, 0);
        d3dContext_->DrawIndexed(boxIndexCount_, 0, 0);
    }

    // Unbind DSV before Direct2D
    d3dContext_->OMSetRenderTargets(1, rtv_.GetAddressOf(), nullptr);
}

void DxRenderer::Render3DChartBox(const D2D1_RECT_F& vpRect,
                                  const Chart3DCamera& cam,
                                  const std::vector<ImuSample>& history,
                                  int mode,
                                  float rangeVal,
                                  XMFLOAT4 traceColor,
                                  XMMATRIX& outVpMat) {
    float vpW = (std::max)(vpRect.right - vpRect.left, 10.0f);
    float vpH = (std::max)(vpRect.bottom - vpRect.top, 10.0f);

    D3D11_VIEWPORT vp{};
    vp.TopLeftX = vpRect.left;
    vp.TopLeftY = vpRect.top;
    vp.Width = vpW;
    vp.Height = vpH;
    vp.MinDepth = 0.0f;
    vp.MaxDepth = 1.0f;

    d3dContext_->OMSetRenderTargets(1, rtv_.GetAddressOf(), dsv_.Get());
    d3dContext_->OMSetDepthStencilState(dsState_.Get(), 0);
    d3dContext_->RSSetState(rsSolid_.Get());
    d3dContext_->RSSetViewports(1, &vp);
    d3dContext_->IASetInputLayout(inputLayout_.Get());

    float ex = cam.dist * cosf(cam.pitch) * sinf(cam.yaw);
    float ey = cam.dist * sinf(cam.pitch);
    float ez = cam.dist * cosf(cam.pitch) * cosf(cam.yaw);
    XMMATRIX view = XMMatrixLookAtLH(XMVectorSet(ex, ey, ez, 1.0f),
                                     XMVectorSet(0.0f, -0.05f, 0.0f, 1.0f),
                                     XMVectorSet(0.0f, 1.0f, 0.0f, 0.0f));
    XMMATRIX proj = XMMatrixPerspectiveFovLH(XMConvertToRadians(40.0f), vpW / vpH, 0.1f, 100.0f);
    outVpMat = view * proj;

    SceneCB cb{};
    XMStoreFloat4x4(&cb.worldViewProj, XMMatrixTranspose(outVpMat));
    XMStoreFloat4x4(&cb.world, XMMatrixIdentity());
    cb.lightDir = { -0.4f, -0.8f, 0.4f, 0.0f };
    d3dContext_->UpdateSubresource(constantBuffer_.Get(), 0, nullptr, &cb, 0, 0);

    UINT stride = sizeof(Vertex3D);
    UINT offset = 0;

    d3dContext_->VSSetShader(vsLine_.Get(), nullptr, 0);
    d3dContext_->PSSetShader(psLine_.Get(), nullptr, 0);
    d3dContext_->VSSetConstantBuffers(0, 1, constantBuffer_.GetAddressOf());
    d3dContext_->IASetPrimitiveTopology(D3D11_PRIMITIVE_TOPOLOGY_LINELIST);
    d3dContext_->IASetVertexBuffers(0, 1, chartBoxVB_.GetAddressOf(), &stride, &offset);
    d3dContext_->Draw(chartBoxVertexCount_, 0);

    if (history.empty()) {
        d3dContext_->OMSetRenderTargets(1, rtv_.GetAddressOf(), nullptr);
        return;
    }

    auto toBox = [&](const ImuSample& s) -> XMFLOAT3 {
        float vx = 0, vy = 0, vz = 0;
        if (mode == 0) { vx = s.accX; vy = s.accY; vz = s.accZ; }
        else if (mode == 1) { vx = s.gyroX; vy = s.gyroY; vz = s.gyroZ; }
        else { vx = s.roll; vy = s.pitch; vz = s.yaw; }
        // Map [-rangeVal, +rangeVal] -> [-1, +1]; sensor Z maps to D3D Y
        return {
            std::clamp(vx / rangeVal, -1.0f, 1.0f),
            std::clamp(vz / rangeVal, -1.0f, 1.0f),
            std::clamp(vy / rangeVal, -1.0f, 1.0f)
        };
    };

    std::vector<Vertex3D> dyn;
    dyn.reserve(kMaxDynamicTraceVerts);

    // 1) Trajectory segments (LINELIST)
    for (size_t i = 1; i < history.size() && dyn.size() + 8 < kMaxDynamicTraceVerts; ++i) {
        float age = static_cast<float>(i) / static_cast<float>(history.size());
        XMFLOAT4 col = {
            traceColor.x * (0.25f + 0.75f * age),
            traceColor.y * (0.25f + 0.75f * age),
            traceColor.z * (0.25f + 0.75f * age),
            0.25f + 0.75f * age
        };
        dyn.push_back({ toBox(history[i - 1]), {0,1,0}, col });
        dyn.push_back({ toBox(history[i]),     {0,1,0}, col });
    }

    // 2) Vector from origin (0,0,0) to latest sample + drop line to XY floor (y=-1)
    XMFLOAT3 head = toBox(history.back());
    dyn.push_back({ {0,0,0}, {0,1,0}, { 1.0f, 1.0f, 1.0f, 0.95f } });
    dyn.push_back({ head,    {0,1,0}, { 1.0f, 1.0f, 1.0f, 0.95f } });
    dyn.push_back({ head,    {0,1,0}, { traceColor.x, traceColor.y, traceColor.z, 0.55f } });
    dyn.push_back({ {head.x, -1.0f, head.z}, {0,1,0}, { traceColor.x, traceColor.y, traceColor.z, 0.55f } });

    D3D11_MAPPED_SUBRESOURCE mapped{};
    if (SUCCEEDED(d3dContext_->Map(dynamicTraceVB_.Get(), 0, D3D11_MAP_WRITE_DISCARD, 0, &mapped))) {
        memcpy(mapped.pData, dyn.data(), dyn.size() * sizeof(Vertex3D));
        d3dContext_->Unmap(dynamicTraceVB_.Get(), 0);
        d3dContext_->IASetVertexBuffers(0, 1, dynamicTraceVB_.GetAddressOf(), &stride, &offset);
        d3dContext_->Draw(static_cast<UINT>(dyn.size()), 0);
    }

    d3dContext_->OMSetRenderTargets(1, rtv_.GetAddressOf(), nullptr);
}

void DxRenderer::Render2DOverlay(WitBleManager& ble,
                                 const ImuSample& latest,
                                 const std::vector<ImuSample>& history,
                                 uint64_t) {
    buttons_.clear();
    deviceHits_.clear();

    const float W = static_cast<float>(width_);
    const float H = static_cast<float>(height_);
    const float pad = 14.0f;
    const float headerH = 58.0f;

    const D2D1_RECT_F headerRect = { pad, pad, W - pad, pad + headerH };
    DrawHeaderBar(headerRect, ble, latest);

    const float bodyTop = headerRect.bottom + pad;
    const float bodyH = H - bodyTop - pad;

    if (activeTab_ == 1) {
        const float chartsH = bodyH * 0.74f;
        const float bottomTop = bodyTop + chartsH + pad;
        const float bottomH = bodyH - chartsH - pad;

        const wchar_t* titles[3] = {
            L"3D ACCELERATION  (AccX / AccY / AccZ)",
            L"3D ANGULAR VELOCITY  (GyroX / GyroY / GyroZ)",
            L"3D EULER ANGLES  (Roll / Pitch / Yaw)"
        };
        const wchar_t* xl[3] = { L"AccX", L"GyroX", L"Roll" };
        const wchar_t* yl[3] = { L"AccY", L"GyroY", L"Pitch" };
        const wchar_t* zl[3] = { L"AccZ", L"GyroZ", L"Yaw" };
        const wchar_t* units[3] = { L"g", L"°/s", L"°" };
        const float ranges[3] = { 2.0f, 250.0f, 180.0f };
        const D2D1_COLOR_F cols[3] = { kCyan, kAmber, kEmerald };

        for (int i = 0; i < 3; ++i) {
            Draw3DChartOverlay(chart3DRects_[i], chart3DVpRects_[i], titles[i],
                               xl[i], yl[i], zl[i], units[i], ranges[i],
                               XMLoadFloat4x4(&chartVpMats_[i]), latest, i, cols[i]);
        }

        // Bottom strip: BLE Devices & Sensor Controls only (Artificial Horizon & Compass moved to FLIGHT tab)
        DrawControlPanel({ pad, bottomTop, W - pad, bottomTop + bottomH }, ble);
        return;
    }

    if (activeTab_ == 2) {
        // Tab 2: FLIGHT — Military Artificial Horizon + Heading Compass (YAW) + Flight Customization Controls
        const float instrH = bodyH * 0.76f;
        const float halfW = (W - 3.0f * pad) * 0.5f;
        flightHorizRect_ = { pad, bodyTop, pad + halfW, bodyTop + instrH };
        flightCompRect_  = { pad + halfW + pad, bodyTop, W - pad, bodyTop + instrH };
        DrawArtificialHorizon(flightHorizRect_, latest);
        DrawCompassRose(flightCompRect_, latest);

        const float bottomTop = bodyTop + instrH + pad;
        DrawFlightControls({ pad, bottomTop, W - pad, bodyTop + bodyH }, ble);
        return;
    }

    const float leftW = std::clamp(W * 0.36f, 380.0f, 520.0f);

    const float h3D = bodyH * 0.47f;
    const float hGauges = bodyH * 0.25f;
    const float hCtrl = bodyH - h3D - hGauges - 2.0f * pad;

    // 3D Attitude Card frame (drawn around the 3D viewport)
    const D2D1_RECT_F card3D = { pad, bodyTop, pad + leftW, bodyTop + h3D };
    // Draw border & header only so 3D pixels remain visible
    d2dContext_->DrawRoundedRectangle(D2D1::RoundedRect(card3D, 10, 10), Brush(kCardBorder).Get(), 1.2f);
    d2dContext_->FillRectangle({ card3D.left + 1, card3D.top + 1, card3D.right - 1, card3D.top + 30.0f },
                               Brush({ 0.055f, 0.078f, 0.125f, 0.88f }).Get());
    d2dContext_->DrawText(L"3D ATTITUDE & QUATERNION VISUALIZER  (Drag to Orbit / Scroll Zoom)", 61,
                          fontCardTitle_.Get(),
                          { card3D.left + 12, card3D.top + 7, card3D.right - 12, card3D.top + 28 },
                          Brush(kCyan).Get());

    // Bottom readout strip inside 3D card
    wchar_t eulerBuf[160];
    swprintf_s(eulerBuf, L"ROLL %+6.2f°   PITCH %+6.2f°   YAW %+6.2f°   |   Q=[%.2f, %.2f, %.2f, %.2f]",
               latest.roll, latest.pitch, latest.yaw, latest.q0, latest.q1, latest.q2, latest.q3);
    d2dContext_->FillRectangle({ card3D.left + 1, card3D.bottom - 30.0f, card3D.right - 1, card3D.bottom - 1 },
                               Brush({ 0.055f, 0.078f, 0.125f, 0.88f }).Get());
    d2dContext_->DrawText(eulerBuf, static_cast<UINT32>(wcslen(eulerBuf)), fontMono_.Get(),
                          { card3D.left + 12, card3D.bottom - 24, card3D.right - 12, card3D.bottom - 4 },
                          Brush(kTextPrimary).Get());

    // Left Middle: Artificial Horizon + Mag Radar
    const float gaugeTop = card3D.bottom + pad;
    const float halfLeft = (leftW - pad) * 0.5f;
    DrawArtificialHorizon({ pad, gaugeTop, pad + halfLeft, gaugeTop + hGauges }, latest);
    DrawMagRadar({ pad + halfLeft + pad, gaugeTop, pad + leftW, gaugeTop + hGauges }, latest);

    // Left Bottom: Control Dock & Discovered BLE Devices
    const float ctrlTop = gaugeTop + hGauges + pad;
    DrawControlPanel({ pad, ctrlTop, pad + leftW, ctrlTop + hCtrl }, ble);

    // Right Column: 3 Real-Time Waveform Charts
    const float rightLeft = pad + leftW + pad;
    const float rightW = W - rightLeft - pad;
    const float chartH = (bodyH - 2.0f * pad) / 3.0f;

    DrawWaveformChart({ rightLeft, bodyTop, rightLeft + rightW, bodyTop + chartH },
                      L"ACCELERATION (X / Y / Z)", L"g", history, 0, 2.5f);
    DrawWaveformChart({ rightLeft, bodyTop + chartH + pad, rightLeft + rightW, bodyTop + 2.0f * chartH + pad },
                      L"ANGULAR VELOCITY (X / Y / Z)", L"°/s", history, 1, 250.0f);
    DrawWaveformChart({ rightLeft, bodyTop + 2.0f * (chartH + pad), rightLeft + rightW, bodyTop + bodyH },
                      L"EULER ANGLES (ROLL / PITCH / YAW)", L"°", history, 2, 180.0f);
}

void DxRenderer::DrawGlassCard(const D2D1_RECT_F& r, const wchar_t* title, D2D1_COLOR_F accent) {
    D2D1_ROUNDED_RECT rr = D2D1::RoundedRect(r, 10.0f, 10.0f);
    d2dContext_->FillRoundedRectangle(rr, Brush(kCardBg).Get());
    d2dContext_->DrawRoundedRectangle(rr, Brush(kCardBorder).Get(), 1.1f);
    if (title) {
        d2dContext_->DrawText(title, static_cast<UINT32>(wcslen(title)), fontCardTitle_.Get(),
                              { r.left + 12.0f, r.top + 8.0f, r.right - 12.0f, r.top + 28.0f },
                              Brush(accent).Get());
    }
}

void DxRenderer::DrawHeaderBar(const D2D1_RECT_F& r, WitBleManager& ble, const ImuSample& latest) {
    D2D1_ROUNDED_RECT rr = D2D1::RoundedRect(r, 10.0f, 10.0f);
    d2dContext_->FillRoundedRectangle(rr, Brush(kCardBg).Get());
    d2dContext_->DrawRoundedRectangle(rr, Brush(kCardBorder).Get(), 1.1f);

    const wchar_t* brand = L"LIUXIN KAKEUN AI Tech.";
    d2dContext_->DrawText(brand, static_cast<UINT32>(wcslen(brand)), fontTitle_.Get(),
                          { r.left + 16.0f, r.top + 8.0f, r.left + 320.0f, r.top + 32.0f },
                          Brush(kCyan).Get());

    std::wstring status = L"WT9011DCL-BT5.0  |  " + ble.GetStatusText();
    d2dContext_->DrawText(status.c_str(), static_cast<UINT32>(status.size()), fontBody_.Get(),
                          { r.left + 16.0f, r.top + 33.0f, r.left + 360.0f, r.top + 52.0f },
                          Brush(kTextMuted).Get());

    // Tab Switcher Pills
    auto drawTab = [&](const std::wstring& id, const std::wstring& lbl, D2D1_RECT_F tr, bool active) {
        UiButton b{ id, lbl, tr, kCyan, active, false };
        b.hovered = (mouseX_ >= tr.left && mouseX_ <= tr.right && mouseY_ >= tr.top && mouseY_ <= tr.bottom);
        buttons_.push_back(b);
        D2D1_COLOR_F fill = active ? D2D1_COLOR_F{ 0.0f, 0.85f, 1.0f, 0.24f }
                                   : (b.hovered ? D2D1_COLOR_F{ 0.16f, 0.22f, 0.34f, 0.85f }
                                                : D2D1_COLOR_F{ 0.08f, 0.12f, 0.19f, 0.85f });
        d2dContext_->FillRoundedRectangle(D2D1::RoundedRect(tr, 7, 7), Brush(fill).Get());
        d2dContext_->DrawRoundedRectangle(D2D1::RoundedRect(tr, 7, 7),
                                          Brush(active || b.hovered ? kCyan : kCardBorder).Get(), 1.2f);
        d2dContext_->DrawText(lbl.c_str(), static_cast<UINT32>(lbl.size()), fontCardTitle_.Get(),
                              { tr.left + 12.0f, tr.top + 7.0f, tr.right - 8.0f, tr.bottom - 4.0f },
                              Brush(active ? kCyan : kTextPrimary).Get());
    };
    drawTab(L"tab_dash",   L"DASHBOARD", { r.left + 335.0f, r.top + 13.0f, r.left + 442.0f, r.top + 44.0f }, activeTab_ == 0);
    drawTab(L"tab_3d",     L"3D CHARTS", { r.left + 448.0f, r.top + 13.0f, r.left + 550.0f, r.top + 44.0f }, activeTab_ == 1);
    drawTab(L"tab_flight", L"FLIGHT",    { r.left + 556.0f, r.top + 13.0f, r.left + 638.0f, r.top + 44.0f }, activeTab_ == 2);

    // Status pill
    ConnectionState st = ble.GetState();
    D2D1_COLOR_F stCol = kAmber;
    const wchar_t* stLabel = L"SCANNING";
    if (st == ConnectionState::Connected) { stCol = kEmerald; stLabel = L"BLE CONNECTED"; }
    else if (st == ConnectionState::Connecting) { stCol = kCyan; stLabel = L"CONNECTING"; }
    else if (st == ConnectionState::DemoMode) { stCol = kViolet; stLabel = L"DEMO SIM"; }
    else if (st == ConnectionState::Error) { stCol = kDanger; stLabel = L"NO ADAPTER"; }

    D2D1_RECT_F pill = { r.right - 560.0f, r.top + 14.0f, r.right - 430.0f, r.top + 44.0f };
    d2dContext_->FillRoundedRectangle(D2D1::RoundedRect(pill, 14, 14),
                                      Brush({ stCol.r, stCol.g, stCol.b, 0.18f }).Get());
    d2dContext_->DrawRoundedRectangle(D2D1::RoundedRect(pill, 14, 14), Brush(stCol).Get(), 1.2f);
    d2dContext_->DrawText(stLabel, static_cast<UINT32>(wcslen(stLabel)), fontCardTitle_.Get(),
                          { pill.left + 12.0f, pill.top + 6.0f, pill.right - 8.0f, pill.bottom - 4.0f },
                          Brush(stCol).Get());

    // Right metrics: Rate, Temp, Battery, FW
    BleDeviceInfo dev = ble.GetActiveDevice();
    wchar_t metrics[220];
    swprintf_s(metrics, L"%s  (%d dBm)   |   %.1f Hz   |   %.1f °C   |   BAT %.0f%% (%.2fV)   |   FW %s",
               dev.name.empty() ? L"No Sensor" : dev.name.c_str(),
               dev.rssi,
               ble.GetPacketRateHz(),
               latest.temperatureC,
               latest.batteryPercent,
               latest.batteryVolts,
               latest.firmwareVersion.c_str());

    d2dContext_->DrawText(metrics, static_cast<UINT32>(wcslen(metrics)), fontMono_.Get(),
                          { r.right - 416.0f, r.top + 20.0f, r.right - 14.0f, r.top + 44.0f },
                          Brush(kTextPrimary).Get());
}

void DxRenderer::DrawWaveformChart(const D2D1_RECT_F& r,
                                   const wchar_t* title,
                                   const wchar_t* unit,
                                   const std::vector<ImuSample>& history,
                                   int mode,
                                   float fixedRange) {
    D2D1_COLOR_F accent = (mode == 0) ? kCyan : (mode == 1 ? kAmber : kEmerald);
    DrawGlassCard(r, title, accent);

    const D2D1_RECT_F plot = { r.left + 52.0f, r.top + 34.0f, r.right - 16.0f, r.bottom - 14.0f };
    float pw = (std::max)(plot.right - plot.left, 10.0f);
    float ph = (std::max)(plot.bottom - plot.top, 10.0f);

    // Dynamic range expansion if signal exceeds fixedRange
    float maxAbs = fixedRange;
    auto getVals = [mode](const ImuSample& s, float& v0, float& v1, float& v2) {
        if (mode == 0) { v0 = s.accX; v1 = s.accY; v2 = s.accZ; }
        else if (mode == 1) { v0 = s.gyroX; v1 = s.gyroY; v2 = s.gyroZ; }
        else { v0 = s.roll; v1 = s.pitch; v2 = s.yaw; }
    };
    for (const auto& s : history) {
        float a, b, c;
        getVals(s, a, b, c);
        maxAbs = (std::max)(maxAbs, (std::max)(fabsf(a), (std::max)(fabsf(b), fabsf(c))) * 1.1f);
    }

    // Horizontal gridlines & Y labels
    for (int g = -2; g <= 2; ++g) {
        float norm = 0.5f - g * 0.25f;
        float y = plot.top + norm * ph;
        d2dContext_->DrawLine({ plot.left, y }, { plot.right, y },
                              Brush(g == 0 ? D2D1_COLOR_F{ 0.30f, 0.40f, 0.55f, 0.6f }
                                           : D2D1_COLOR_F{ 0.16f, 0.22f, 0.32f, 0.5f }).Get(),
                              g == 0 ? 1.1f : 0.8f, g == 0 ? nullptr : dashedStroke_.Get());
        wchar_t lbl[24];
        swprintf_s(lbl, L"%+.0f", g * 0.5f * maxAbs);
        d2dContext_->DrawText(lbl, static_cast<UINT32>(wcslen(lbl)), fontMono_.Get(),
                              { r.left + 6.0f, y - 8.0f, plot.left - 6.0f, y + 8.0f },
                              Brush(kTextMuted).Get());
    }

    // Live channel legend at top-right of card
    if (!history.empty()) {
        float v0, v1, v2;
        getVals(history.back(), v0, v1, v2);
        const wchar_t* n0 = (mode == 2) ? L"R" : L"X";
        const wchar_t* n1 = (mode == 2) ? L"P" : L"Y";
        const wchar_t* n2 = (mode == 2) ? L"Y" : L"Z";

        wchar_t leg[96];
        swprintf_s(leg, L"%s:%+7.2f%s   %s:%+7.2f%s   %s:%+7.2f%s", n0, v0, unit, n1, v1, unit, n2, v2, unit);
        d2dContext_->DrawText(leg, static_cast<UINT32>(wcslen(leg)), fontMono_.Get(),
                              { r.right - 340.0f, r.top + 8.0f, r.right - 14.0f, r.top + 26.0f },
                              Brush(kTextPrimary).Get());
    }

    if (history.size() < 2) return;

    const D2D1_COLOR_F chCols[3] = { kCyan, kEmerald, kMagenta };
    d2dContext_->PushAxisAlignedClip(plot, D2D1_ANTIALIAS_MODE_PER_PRIMITIVE);

    for (int ch = 0; ch < 3; ++ch) {
        ComPtr<ID2D1PathGeometry> path;
        d2dFactory_->CreatePathGeometry(&path);
        ComPtr<ID2D1GeometrySink> sink;
        path->Open(&sink);

        const size_t n = history.size();
        for (size_t i = 0; i < n; ++i) {
            float v[3];
            getVals(history[i], v[0], v[1], v[2]);
            float x = plot.left + (static_cast<float>(i) / (TelemetryStore::kMaxHistory - 1)) * pw;
            float y = plot.top + (0.5f - (v[ch] / (2.0f * maxAbs))) * ph;
            if (i == 0) sink->BeginFigure({ x, y }, D2D1_FIGURE_BEGIN_HOLLOW);
            else sink->AddLine({ x, y });
        }
        sink->EndFigure(D2D1_FIGURE_END_OPEN);
        sink->Close();

        d2dContext_->DrawGeometry(path.Get(), Brush(chCols[ch]).Get(), 1.7f);
    }

    d2dContext_->PopAxisAlignedClip();
}

void DxRenderer::DrawArtificialHorizon(const D2D1_RECT_F& r, const ImuSample& s) {
    DrawGlassCard(r, L"ATTITUDE DIRECTOR INDICATOR  (AUTO-SCALE)", kEmerald);

    float cx = (r.left + r.right) * 0.5f;
    float cy = (r.top + 28.0f + r.bottom) * 0.5f;
    float outerR = (std::min)(r.right - r.left, r.bottom - r.top - 36.0f) * 0.45f;
    if (outerR < 24.0f) return;

    float innerR = outerR * 0.78f;

    // Outer angular degree scale ring (fixed military bezel: -180..+180 deg)
    d2dContext_->FillEllipse(D2D1::Ellipse({ cx, cy }, outerR, outerR), Brush({ 0.06f, 0.08f, 0.11f, 0.95f }).Get());
    d2dContext_->DrawEllipse(D2D1::Ellipse({ cx, cy }, outerR, outerR), Brush(kCardBorder).Get(), 1.8f);

    auto getFlightColor = [&]() -> D2D1_COLOR_F {
        static constexpr D2D1_COLOR_F kPalette[] = {
            { 1.000f, 0.714f, 0.176f, 1.0f }, // Amber
            { 0.000f, 0.847f, 1.000f, 1.0f }, // Cyan
            { 0.102f, 0.882f, 0.588f, 1.0f }, // Emerald
            { 0.960f, 0.980f, 1.000f, 1.0f }, // White
            { 0.960f, 0.980f, 0.140f, 1.0f }, // Yellow
            { 0.980f, 0.250f, 0.250f, 1.0f }, // Red
        };
        return kPalette[flightFontColorIdx_ % 6];
    };
    IDWriteTextFormat* fFont = (activeTab_ == 2 && fontFlightBold_) ? fontFlightBold_.Get() : fontMono_.Get();
    D2D1_COLOR_F fCol = (activeTab_ == 2) ? getFlightColor() : kTextPrimary;

    for (int deg = -180; deg < 180; deg += 5) {
        float a = (deg - 90.0f) * 3.14159265f / 180.0f;
        bool major30 = (deg % 30 == 0);
        bool major15 = (deg % 15 == 0);
        float r0 = innerR + 2.0f;
        float r1 = innerR + (major30 ? 11.0f : (major15 ? 8.0f : 4.5f));
        d2dContext_->DrawLine({ cx + r0 * cosf(a), cy + r0 * sinf(a) },
                              { cx + r1 * cosf(a), cy + r1 * sinf(a) },
                              Brush(major30 ? kTextPrimary : kTextMuted).Get(),
                              major30 ? 1.5f : 0.9f);
        if (major30 && outerR > 80.0f) {
            float rt = innerR + (outerR - innerR) * 0.66f;
            wchar_t dBuf[8];
            swprintf_s(dBuf, L"%d", deg);
            d2dContext_->DrawText(dBuf, static_cast<UINT32>(wcslen(dBuf)), fFont,
                                  { cx + rt * cosf(a) - 22.0f, cy + rt * sinf(a) - 10.0f,
                                    cx + rt * cosf(a) + 22.0f, cy + rt * sinf(a) + 11.0f },
                                  Brush(deg == 0 ? kAmber : fCol).Get());
        }
    }

    // Inner attitude sphere clipped to innerR
    D2D1_ELLIPSE circle = D2D1::Ellipse({ cx, cy }, innerR, innerR);
    ComPtr<ID2D1EllipseGeometry> clipGeo;
    d2dFactory_->CreateEllipseGeometry(circle, &clipGeo);

    ComPtr<ID2D1Layer> layer;
    d2dContext_->CreateLayer(&layer);
    d2dContext_->PushLayer(D2D1::LayerParameters(D2D1::InfiniteRect(), clipGeo.Get()), layer.Get());

    D2D1::Matrix3x2F rot = D2D1::Matrix3x2F::Rotation(-s.roll, { cx, cy });
    D2D1::Matrix3x2F prev;
    d2dContext_->GetTransform(&prev);
    d2dContext_->SetTransform(rot * prev);

    // Auto-scaling pitch range based on current pitch magnitude
    float absP = fabsf(s.pitch);
    float pitchSpan = (absP < 18.0f) ? 25.0f : ((absP < 42.0f) ? 50.0f : 85.0f);
    int stepDeg = (absP < 18.0f) ? 5 : ((absP < 42.0f) ? 10 : 15);
    float pxPerDeg = innerR / pitchSpan;
    float pitchOffset = std::clamp(s.pitch, -85.0f, 85.0f) * pxPerDeg;

    // Military ADI Sky Blue & Ground Earth
    d2dContext_->FillRectangle({ cx - innerR * 2.4f, cy - innerR * 3.0f + pitchOffset, cx + innerR * 2.4f, cy + pitchOffset },
                               Brush({ 0.14f, 0.46f, 0.84f, 0.94f }).Get());
    d2dContext_->FillRectangle({ cx - innerR * 2.4f, cy + pitchOffset, cx + innerR * 2.4f, cy + innerR * 3.0f + pitchOffset },
                               Brush({ 0.44f, 0.29f, 0.12f, 0.94f }).Get());
    d2dContext_->DrawLine({ cx - innerR * 1.8f, cy + pitchOffset }, { cx + innerR * 1.8f, cy + pitchOffset },
                          Brush(kTextPrimary).Get(), 1.8f);

    // Auto-scaled Military Pitch Ladder with dive/climb end-hooks
    int maxLadder = static_cast<int>(pitchSpan) + stepDeg;
    for (int deg = -maxLadder; deg <= maxLadder; deg += stepDeg / 2) {
        if (deg == 0) continue;
        float py = cy + pitchOffset - deg * pxPerDeg;
        bool major = (deg % stepDeg == 0);
        float halfW = major ? innerR * 0.30f : innerR * 0.14f;
        float gapW = innerR * 0.08f;

        if (deg > 0) {
            d2dContext_->DrawLine({ cx - halfW, py }, { cx - gapW, py }, Brush(kTextPrimary).Get(), major ? 1.6f : 1.0f);
            d2dContext_->DrawLine({ cx + gapW, py }, { cx + halfW, py }, Brush(kTextPrimary).Get(), major ? 1.6f : 1.0f);
            if (major) {
                d2dContext_->DrawLine({ cx - halfW, py }, { cx - halfW, py + 5.0f }, Brush(kTextPrimary).Get(), 1.4f);
                d2dContext_->DrawLine({ cx + halfW, py }, { cx + halfW, py + 5.0f }, Brush(kTextPrimary).Get(), 1.4f);
            }
        } else {
            d2dContext_->DrawLine({ cx - halfW, py }, { cx - gapW, py }, Brush(kTextPrimary).Get(), major ? 1.5f : 1.0f, dashedStroke_.Get());
            d2dContext_->DrawLine({ cx + gapW, py }, { cx + halfW, py }, Brush(kTextPrimary).Get(), major ? 1.5f : 1.0f, dashedStroke_.Get());
            if (major) {
                d2dContext_->DrawLine({ cx - halfW, py }, { cx - halfW, py - 5.0f }, Brush(kTextPrimary).Get(), 1.4f);
                d2dContext_->DrawLine({ cx + halfW, py }, { cx + halfW, py - 5.0f }, Brush(kTextPrimary).Get(), 1.4f);
            }
        }

        if (major && innerR > 55.0f) {
            wchar_t pBuf[8];
            swprintf_s(pBuf, L"%d", abs(deg));
            d2dContext_->DrawText(pBuf, static_cast<UINT32>(wcslen(pBuf)), fFont,
                                  { cx - halfW - 32.0f, py - 9.0f, cx - halfW - 2.0f, py + 10.0f },
                                  Brush(fCol).Get());
            d2dContext_->DrawText(pBuf, static_cast<UINT32>(wcslen(pBuf)), fFont,
                                  { cx + halfW + 4.0f, py - 9.0f, cx + halfW + 34.0f, py + 10.0f },
                                  Brush(fCol).Get());
        }
    }

    // Rotating sky-pointer triangle at top of inner sphere
    d2dContext_->DrawLine({ cx - 6.0f, cy - innerR + 12.0f }, { cx + 6.0f, cy - innerR + 12.0f }, Brush(kAmber).Get(), 2.0f);
    d2dContext_->DrawLine({ cx - 6.0f, cy - innerR + 12.0f }, { cx, cy - innerR + 3.0f }, Brush(kAmber).Get(), 2.0f);
    d2dContext_->DrawLine({ cx + 6.0f, cy - innerR + 12.0f }, { cx, cy - innerR + 3.0f }, Brush(kAmber).Get(), 2.0f);

    d2dContext_->SetTransform(prev);
    d2dContext_->PopLayer();

    // Fixed military boresight / waterline symbol (-v-)
    const D2D1_COLOR_F kMilYellow = { 0.96f, 0.98f, 0.14f, 1.0f };
    d2dContext_->DrawLine({ cx - 26.0f, cy }, { cx - 9.0f, cy }, Brush(kMilYellow).Get(), 2.8f);
    d2dContext_->DrawLine({ cx - 9.0f, cy },  { cx, cy + 8.0f }, Brush(kMilYellow).Get(), 2.8f);
    d2dContext_->DrawLine({ cx, cy + 8.0f },  { cx + 9.0f, cy }, Brush(kMilYellow).Get(), 2.8f);
    d2dContext_->DrawLine({ cx + 9.0f, cy },  { cx + 26.0f, cy }, Brush(kMilYellow).Get(), 2.8f);
    d2dContext_->FillEllipse(D2D1::Ellipse({ cx, cy }, 2.5f, 2.5f), Brush(kMilYellow).Get());
    d2dContext_->DrawEllipse(circle, Brush(kCardBorder).Get(), 1.6f);

    // Numerical Pitch / Roll / Scale HUD boxes at bottom corners
    if (outerR > 75.0f) {
        wchar_t hudL[32], hudR[32];
        swprintf_s(hudL, L"PITCH %+6.1f°", s.pitch);
        swprintf_s(hudR, L"ROLL  %+6.1f°", s.roll);
        d2dContext_->DrawText(hudL, static_cast<UINT32>(wcslen(hudL)), fFont,
                              { r.left + 12.0f, r.bottom - 28.0f, r.left + 185.0f, r.bottom - 4.0f },
                              Brush(fCol).Get());
        d2dContext_->DrawText(hudR, static_cast<UINT32>(wcslen(hudR)), fFont,
                              { r.right - 180.0f, r.bottom - 28.0f, r.right - 10.0f, r.bottom - 4.0f },
                              Brush(fCol).Get());
    }
}

void DxRenderer::DrawCompassRose(const D2D1_RECT_F& r, const ImuSample& s) {
    DrawGlassCard(r, L"HEADING COMPASS (YAW)", kCyan);

    static constexpr D2D1_COLOR_F kPalette[] = {
        { 1.000f, 0.714f, 0.176f, 1.0f },
        { 0.000f, 0.847f, 1.000f, 1.0f },
        { 0.102f, 0.882f, 0.588f, 1.0f },
        { 0.960f, 0.980f, 1.000f, 1.0f },
        { 0.960f, 0.980f, 0.140f, 1.0f },
        { 0.980f, 0.250f, 0.250f, 1.0f },
    };
    IDWriteTextFormat* fFont = (activeTab_ == 2 && fontFlightBold_) ? fontFlightBold_.Get() : fontMono_.Get();
    D2D1_COLOR_F fCol = (activeTab_ == 2) ? kPalette[flightFontColorIdx_ % 6] : kTextPrimary;

    float cx = (r.left + r.right) * 0.5f;
    float cy = (r.top + 36.0f + r.bottom) * 0.5f;
    float rad = (std::min)(r.right - r.left, r.bottom - r.top - 52.0f) * 0.44f;
    if (rad < 24.0f) return;

    d2dContext_->FillEllipse(D2D1::Ellipse({ cx, cy }, rad, rad), Brush({ 0.08f, 0.09f, 0.11f, 0.96f }).Get());
    d2dContext_->DrawEllipse(D2D1::Ellipse({ cx, cy }, rad, rad), Brush(kCardBorder).Get(), 2.0f);
    d2dContext_->DrawEllipse(D2D1::Ellipse({ cx, cy }, rad * 0.88f, rad * 0.88f), Brush({ 0.30f, 0.36f, 0.44f, 0.65f }).Get(), 1.0f);

    // Rotating compass dial (-yaw)
    D2D1::Matrix3x2F rot = D2D1::Matrix3x2F::Rotation(-s.yaw, { cx, cy });
    D2D1::Matrix3x2F prev;
    d2dContext_->GetTransform(&prev);
    d2dContext_->SetTransform(rot * prev);

    for (int deg = -180; deg < 180; deg += 5) {
        float a = (deg - 90.0f) * 3.14159265f / 180.0f;
        bool maj30 = (deg % 30 == 0);
        bool maj15 = (deg % 15 == 0);
        float rOuter = rad * 0.88f;
        float rInner = rOuter - (maj30 ? 12.0f : (maj15 ? 8.0f : 4.5f));
        d2dContext_->DrawLine({ cx + rInner * cosf(a), cy + rInner * sinf(a) },
                              { cx + rOuter * cosf(a), cy + rOuter * sinf(a) },
                              Brush(kTextPrimary).Get(), maj30 ? 1.7f : (maj15 ? 1.2f : 0.8f));

        // Numerical degree readings every 30 degrees
        if (maj30) {
            float rn = rad * 0.71f;
            wchar_t dBuf[8];
            swprintf_s(dBuf, L"%d", deg);
            d2dContext_->DrawText(dBuf, static_cast<UINT32>(wcslen(dBuf)), fFont,
                                  { cx + rn * cosf(a) - 22.0f, cy + rn * sinf(a) - 10.0f,
                                    cx + rn * cosf(a) + 22.0f, cy + rn * sinf(a) + 11.0f },
                                  Brush(fCol).Get());
        }

        if (deg % 90 == 0) {
            const wchar_t* card = (deg == 0) ? L"N" : (deg == 90 ? L"E" : (deg == -90 ? L"W" : L"S"));
            float rt = rad * 0.54f;
            d2dContext_->DrawText(card, 1, fFont,
                                  { cx + rt * cosf(a) - 10.0f, cy + rt * sinf(a) - 10.0f,
                                    cx + rt * cosf(a) + 12.0f, cy + rt * sinf(a) + 11.0f },
                                  Brush(kAmber).Get());
        }
    }

    // Center cyan military aircraft silhouette
    const D2D1_COLOR_F kCraft = { 0.34f, 0.65f, 0.78f, 0.95f };
    float sc = rad * 0.015f;
    d2dContext_->DrawLine({ cx, cy - 28 * sc }, { cx, cy + 20 * sc }, Brush(kCraft).Get(), 4.5f);
    d2dContext_->DrawLine({ cx, cy - 6 * sc },  { cx - 22 * sc, cy + 6 * sc }, Brush(kCraft).Get(), 5.0f);
    d2dContext_->DrawLine({ cx, cy - 6 * sc },  { cx + 22 * sc, cy + 6 * sc }, Brush(kCraft).Get(), 5.0f);
    d2dContext_->DrawLine({ cx, cy + 16 * sc }, { cx - 10 * sc, cy + 23 * sc }, Brush(kCraft).Get(), 3.2f);
    d2dContext_->DrawLine({ cx, cy + 16 * sc }, { cx + 10 * sc, cy + 23 * sc }, Brush(kCraft).Get(), 3.2f);

    d2dContext_->SetTransform(prev);

    // Prominent Red Arrow Indicator at top lubber index
    const D2D1_COLOR_F kRedArrow = { 0.96f, 0.18f, 0.20f, 1.0f };
    ComPtr<ID2D1PathGeometry> arrowGeo;
    d2dFactory_->CreatePathGeometry(&arrowGeo);
    ComPtr<ID2D1GeometrySink> sink;
    arrowGeo->Open(&sink);
    float tipY = cy - rad * 0.78f;
    float baseY = cy - rad * 0.98f;
    sink->BeginFigure({ cx, tipY }, D2D1_FIGURE_BEGIN_FILLED);
    sink->AddLine({ cx - 8.5f, baseY });
    sink->AddLine({ cx + 8.5f, baseY });
    sink->EndFigure(D2D1_FIGURE_END_CLOSED);
    sink->Close();
    d2dContext_->FillGeometry(arrowGeo.Get(), Brush(kRedArrow).Get());
    d2dContext_->DrawLine({ cx, tipY }, { cx, cy - rad * 0.25f }, Brush(kRedArrow).Get(), 1.6f, dashedStroke_.Get());

    // Digital YAW / HDG Numerical Readout Box at top-right of card
    float hdg360 = fmodf(s.yaw + 360.0f, 360.0f);
    wchar_t yawBuf[48];
    swprintf_s(yawBuf, L"YAW %+7.2f°  (HDG %05.1f°)", s.yaw, hdg360);
    D2D1_RECT_F box = { r.right - 290.0f, r.top + 5.0f, r.right - 12.0f, r.top + 30.0f };
    d2dContext_->FillRoundedRectangle(D2D1::RoundedRect(box, 5, 5), Brush({ 0.12f, 0.04f, 0.05f, 0.85f }).Get());
    d2dContext_->DrawRoundedRectangle(D2D1::RoundedRect(box, 5, 5), Brush(kRedArrow).Get(), 1.1f);
    d2dContext_->DrawText(yawBuf, static_cast<UINT32>(wcslen(yawBuf)), fFont,
                          { box.left + 8.0f, box.top + 3.0f, box.right - 6.0f, box.bottom },
                          Brush(fCol).Get());
}

void DxRenderer::Draw3DChartOverlay(const D2D1_RECT_F& r,
                                    const D2D1_RECT_F& vpRect,
                                    const wchar_t* title,
                                    const wchar_t* xLabel,
                                    const wchar_t* yLabel,
                                    const wchar_t* zLabel,
                                    const wchar_t* unit,
                                    float rangeVal,
                                    const XMMATRIX& vpMat,
                                    const ImuSample& latest,
                                    int mode,
                                    D2D1_COLOR_F accent) {
    d2dContext_->DrawRoundedRectangle(D2D1::RoundedRect(r, 10, 10), Brush(kCardBorder).Get(), 1.2f);
    d2dContext_->FillRectangle({ r.left + 1, r.top + 1, r.right - 1, r.top + 30.0f },
                               Brush({ 0.055f, 0.078f, 0.125f, 0.90f }).Get());
    d2dContext_->DrawText(title, static_cast<UINT32>(wcslen(title)), fontCardTitle_.Get(),
                          { r.left + 12.0f, r.top + 7.0f, r.right - 12.0f, r.top + 28.0f },
                          Brush(accent).Get());

    float vpW = (std::max)(vpRect.right - vpRect.left, 10.0f);
    float vpH = (std::max)(vpRect.bottom - vpRect.top, 10.0f);
    auto project = [&](XMFLOAT3 p, float& sx, float& sy) {
        XMVECTOR v = XMVector3TransformCoord(XMLoadFloat3(&p), vpMat);
        XMFLOAT3 ndc;
        XMStoreFloat3(&ndc, v);
        sx = vpRect.left + (ndc.x * 0.5f + 0.5f) * vpW;
        sy = vpRect.top + (-ndc.y * 0.5f + 0.5f) * vpH;
    };

    // Axis titles
    float sx, sy;
    project({ 0.0f, -1.0f, -1.24f }, sx, sy);
    d2dContext_->DrawText(xLabel, static_cast<UINT32>(wcslen(xLabel)), fontCardTitle_.Get(),
                          { sx - 24, sy - 9, sx + 28, sy + 9 }, Brush(kCyan).Get());
    project({ 1.26f, -1.0f, 0.0f }, sx, sy);
    d2dContext_->DrawText(yLabel, static_cast<UINT32>(wcslen(yLabel)), fontCardTitle_.Get(),
                          { sx - 24, sy - 9, sx + 28, sy + 9 }, Brush(kEmerald).Get());
    project({ -1.22f, 0.0f, -1.05f }, sx, sy);
    d2dContext_->DrawText(zLabel, static_cast<UINT32>(wcslen(zLabel)), fontCardTitle_.Get(),
                          { sx - 24, sy - 9, sx + 28, sy + 9 }, Brush(kMagenta).Get());

    // Endpoint tick labels (-range, 0, +range)
    const int ticks[3] = { -1, 0, 1 };
    for (int t : ticks) {
        wchar_t tbuf[16];
        swprintf_s(tbuf, L"%+.0f", t * rangeVal);
        project({ static_cast<float>(t), -1.0f, -1.10f }, sx, sy);
        d2dContext_->DrawText(tbuf, static_cast<UINT32>(wcslen(tbuf)), fontMono_.Get(),
                              { sx - 18, sy - 7, sx + 22, sy + 8 }, Brush(kTextMuted).Get());
        project({ -1.14f, static_cast<float>(t), -1.0f }, sx, sy);
        d2dContext_->DrawText(tbuf, static_cast<UINT32>(wcslen(tbuf)), fontMono_.Get(),
                              { sx - 24, sy - 7, sx + 18, sy + 8 }, Brush(kTextMuted).Get());
    }

    // Bottom readout strip
    float vx = 0, vy = 0, vz = 0;
    if (mode == 0) { vx = latest.accX; vy = latest.accY; vz = latest.accZ; }
    else if (mode == 1) { vx = latest.gyroX; vy = latest.gyroY; vz = latest.gyroZ; }
    else { vx = latest.roll; vy = latest.pitch; vz = latest.yaw; }

    wchar_t bot[128];
    swprintf_s(bot, L"%s: %+7.2f%s   %s: %+7.2f%s   %s: %+7.2f%s",
               xLabel, vx, unit, yLabel, vy, unit, zLabel, vz, unit);
    d2dContext_->FillRectangle({ r.left + 1, r.bottom - 30.0f, r.right - 1, r.bottom - 1 },
                               Brush({ 0.055f, 0.078f, 0.125f, 0.90f }).Get());
    d2dContext_->DrawText(bot, static_cast<UINT32>(wcslen(bot)), fontMono_.Get(),
                          { r.left + 10.0f, r.bottom - 24.0f, r.right - 10.0f, r.bottom - 4.0f },
                          Brush(kTextPrimary).Get());
}

void DxRenderer::DrawMagRadar(const D2D1_RECT_F& r, const ImuSample& s) {
    DrawGlassCard(r, L"MAGNETOMETER VECTOR (µT)", kViolet);

    float cx = (r.left + r.right) * 0.5f;
    float cy = (r.top + 26.0f + r.bottom) * 0.5f;
    float rad = (std::min)(r.right - r.left, r.bottom - r.top - 32.0f) * 0.42f;
    if (rad < 16.0f) return;

    // Concentric radar rings & crosshairs
    d2dContext_->DrawEllipse(D2D1::Ellipse({ cx, cy }, rad, rad), Brush(kCardBorder).Get(), 1.1f);
    d2dContext_->DrawEllipse(D2D1::Ellipse({ cx, cy }, rad * 0.5f, rad * 0.5f),
                             Brush({ 0.16f, 0.24f, 0.35f, 0.5f }).Get(), 1.0f, dashedStroke_.Get());
    d2dContext_->DrawLine({ cx - rad, cy }, { cx + rad, cy }, Brush({ 0.16f, 0.24f, 0.35f, 0.5f }).Get(), 0.9f);
    d2dContext_->DrawLine({ cx, cy - rad }, { cx, cy + rad }, Brush({ 0.16f, 0.24f, 0.35f, 0.5f }).Get(), 0.9f);

    float magXY = sqrtf(s.magX * s.magX + s.magY * s.magY);
    float scale = (magXY > 60.0f) ? (rad / magXY) : (rad / 60.0f);
    float vx = cx + s.magX * scale;
    float vy = cy - s.magY * scale;

    d2dContext_->DrawLine({ cx, cy }, { vx, vy }, Brush(kCyan).Get(), 2.2f);
    d2dContext_->FillEllipse(D2D1::Ellipse({ vx, vy }, 4.5f, 4.5f), Brush(kEmerald).Get());

    wchar_t magBuf[64];
    swprintf_s(magBuf, L"%.1f, %.1f, %.1f", s.magX, s.magY, s.magZ);
    d2dContext_->DrawText(magBuf, static_cast<UINT32>(wcslen(magBuf)), fontMono_.Get(),
                          { r.left + 10.0f, r.bottom - 20.0f, r.right - 10.0f, r.bottom - 4.0f },
                          Brush(kTextMuted).Get());
}

void DxRenderer::DrawControlPanel(const D2D1_RECT_F& r, WitBleManager& ble) {
    DrawGlassCard(r, L"BLE DEVICES & SENSOR CONTROLS", kAmber);

    const float pad = 10.0f;
    float x0 = r.left + pad;
    float y0 = r.top + 32.0f;
    float w = r.right - r.left - 2.0f * pad;
    float btnH = 26.0f;
    float gap = 6.0f;

    auto addBtn = [&](const std::wstring& id, const std::wstring& label, D2D1_RECT_F br, D2D1_COLOR_F acc, bool active) {
        UiButton b{ id, label, br, acc, active, false };
        b.hovered = (mouseX_ >= br.left && mouseX_ <= br.right && mouseY_ >= br.top && mouseY_ <= br.bottom);
        buttons_.push_back(b);

        D2D1_COLOR_F fill = active
            ? D2D1_COLOR_F{ acc.r, acc.g, acc.b, 0.28f }
            : (b.hovered ? D2D1_COLOR_F{ 0.16f, 0.22f, 0.34f, 0.9f }
                         : D2D1_COLOR_F{ 0.10f, 0.14f, 0.22f, 0.85f });
        d2dContext_->FillRoundedRectangle(D2D1::RoundedRect(br, 6, 6), Brush(fill).Get());
        d2dContext_->DrawRoundedRectangle(D2D1::RoundedRect(br, 6, 6),
                                          Brush(active || b.hovered ? acc : kCardBorder).Get(), 1.1f);
        d2dContext_->DrawText(label.c_str(), static_cast<UINT32>(label.size()), fontBody_.Get(),
                              { br.left + 8.0f, br.top + 5.0f, br.right - 6.0f, br.bottom - 3.0f },
                              Brush(kTextPrimary).Get());
    };

    float bw4 = (w - 3.0f * gap) / 4.0f;
    addBtn(L"rescan", L"Rescan BLE", { x0, y0, x0 + bw4, y0 + btnH }, kCyan, false);
    addBtn(L"demo", L"Demo Mode", { x0 + (bw4 + gap), y0, x0 + 2 * bw4 + gap, y0 + btnH }, kViolet, ble.IsDemoMode());
    addBtn(L"pause", paused_ ? L"Resume" : L"Pause", { x0 + 2 * (bw4 + gap), y0, x0 + 3 * bw4 + 2 * gap, y0 + btnH }, kAmber, paused_);
    addBtn(L"resetcam", L"Reset 3D", { x0 + 3 * (bw4 + gap), y0, x0 + w, y0 + btnH }, kEmerald, false);

    y0 += btnH + gap;
    float bw3 = (w - 2.0f * gap) / 3.0f;
    addBtn(L"acccal", L"Accel Cal", { x0, y0, x0 + bw3, y0 + btnH }, kCyan, false);
    addBtn(L"magcal", magCalActive_ ? L"End Mag Cal" : L"Start Mag Cal",
           { x0 + bw3 + gap, y0, x0 + 2 * bw3 + gap, y0 + btnH }, kEmerald, magCalActive_);
    addBtn(L"algo", sixAxisMode_ ? L"6-Axis Mode" : L"9-Axis Mode",
           { x0 + 2 * (bw3 + gap), y0, x0 + w, y0 + btnH }, kMagenta, sixAxisMode_);

    y0 += btnH + gap;
    addBtn(L"r10",  L"10 Hz",  { x0, y0, x0 + bw4, y0 + btnH }, kCyan, activeRateCode_ == 0x06);
    addBtn(L"r50",  L"50 Hz",  { x0 + (bw4 + gap), y0, x0 + 2 * bw4 + gap, y0 + btnH }, kCyan, activeRateCode_ == 0x08);
    addBtn(L"r100", L"100 Hz", { x0 + 2 * (bw4 + gap), y0, x0 + 3 * bw4 + 2 * gap, y0 + btnH }, kCyan, activeRateCode_ == 0x09);
    addBtn(L"r200", L"200 Hz", { x0 + 3 * (bw4 + gap), y0, x0 + w, y0 + btnH }, kCyan, activeRateCode_ == 0x0B);

    // Discovered devices list below buttons
    y0 += btnH + 8.0f;
    auto devs = ble.GetDiscoveredDevices();
    BleDeviceInfo active = ble.GetActiveDevice();
    if (devs.empty()) {
        const wchar_t* hint = ble.IsDemoMode()
            ? L"Demo active — click 'Rescan BLE' anytime to connect a physical WT9011DCL."
            : L"Auto-scanning for WT* / HC* BLE 5.0 sensors (or click 'Demo Mode')...";
        d2dContext_->DrawText(hint, static_cast<UINT32>(wcslen(hint)), fontBody_.Get(),
                              { x0, y0, r.right - pad, r.bottom - 6.0f }, Brush(kTextMuted).Get());
    } else {
        for (size_t i = 0; i < devs.size() && (y0 + 20.0f) < r.bottom - 4.0f; ++i) {
            D2D1_RECT_F dr = { x0, y0, r.right - pad, y0 + 20.0f };
            bool isSel = (devs[i].address == active.address);
            if (isSel) {
                d2dContext_->FillRoundedRectangle(D2D1::RoundedRect(dr, 4, 4),
                                                  Brush({ 0.0f, 0.85f, 1.0f, 0.16f }).Get());
            }
            wchar_t line[128];
            swprintf_s(line, L"%s  [%s]   %d dBm", devs[i].name.c_str(), devs[i].macString.c_str(), devs[i].rssi);
            d2dContext_->DrawText(line, static_cast<UINT32>(wcslen(line)), fontMono_.Get(),
                                  { dr.left + 6.0f, dr.top + 2.0f, dr.right - 6.0f, dr.bottom },
                                  Brush(isSel ? kCyan : kTextPrimary).Get());
            deviceHits_.push_back({ devs[i].address, devs[i].name, devs[i].rssi, dr });
            y0 += 22.0f;
        }
    }
}

void DxRenderer::OnMouseMove(float x, float y) {
    mouseX_ = x;
    mouseY_ = y;
    if (dragging3D_) {
        float dx = x - lastDragX_;
        float dy = y - lastDragY_;
        lastDragX_ = x;
        lastDragY_ = y;
        if (activeDragTarget_ == 0) {
            camYaw_ += dx * 0.008f;
            camPitch_ = std::clamp(camPitch_ + dy * 0.008f, -1.35f, 1.35f);
        } else if (activeDragTarget_ >= 1 && activeDragTarget_ <= 3) {
            auto& c = chartCams_[activeDragTarget_ - 1];
            c.yaw += dx * 0.008f;
            c.pitch = std::clamp(c.pitch + dy * 0.008f, -1.35f, 1.35f);
        }
    }
}

void DxRenderer::OnMouseDown(float x, float y, WitBleManager& ble) {
    mouseX_ = x;
    mouseY_ = y;

    if (activeTab_ == 0 &&
        x >= viewport3DRect_.left && x <= viewport3DRect_.right &&
        y >= viewport3DRect_.top && y <= viewport3DRect_.bottom) {
        dragging3D_ = true;
        activeDragTarget_ = 0;
        lastDragX_ = x;
        lastDragY_ = y;
        return;
    }

    if (activeTab_ == 1) {
        for (int i = 0; i < 3; ++i) {
            const auto& vp = chart3DVpRects_[i];
            if (x >= vp.left && x <= vp.right && y >= vp.top && y <= vp.bottom) {
                dragging3D_ = true;
                activeDragTarget_ = i + 1;
                lastDragX_ = x;
                lastDragY_ = y;
                return;
            }
        }
    }

    for (const auto& b : buttons_) {
        if (x >= b.rect.left && x <= b.rect.right && y >= b.rect.top && y <= b.rect.bottom) {
            if (b.id == L"tab_dash") activeTab_ = 0;
            else if (b.id == L"tab_3d") activeTab_ = 1;
            else if (b.id == L"tab_flight") activeTab_ = 2;
            else if (b.id == L"rescan") ble.Rescan();
            else if (b.id == L"demo") ble.SetDemoMode(!ble.IsDemoMode());
            else if (b.id == L"pause") paused_ = !paused_;
            else if (b.id == L"resetcam") {
                camYaw_ = 0.65f; camPitch_ = 0.42f; camDist_ = 4.2f;
                for (auto& c : chartCams_) { c = Chart3DCamera{}; }
            }
            else if (b.id == L"acccal") ble.SendAccelCalibration();
            else if (b.id == L"magcal") {
                magCalActive_ = !magCalActive_;
                if (magCalActive_) ble.SendStartMagCalibration();
                else ble.SendEndMagCalibration();
            }
            else if (b.id == L"algo") {
                sixAxisMode_ = !sixAxisMode_;
                ble.SendSetAlgorithm(sixAxisMode_);
            }
            else if (b.id == L"r10")  { activeRateCode_ = 0x06; ble.SendSetReturnRate(0x06); }
            else if (b.id == L"r50")  { activeRateCode_ = 0x08; ble.SendSetReturnRate(0x08); }
            else if (b.id == L"r100") { activeRateCode_ = 0x09; ble.SendSetReturnRate(0x09); }
            else if (b.id == L"r200") { activeRateCode_ = 0x0B; ble.SendSetReturnRate(0x0B); }
            else if (b.id == L"zeroyaw") { ble.SendZeroYaw(); }
            else if (b.id == L"font_dec") { flightFontSize_ = std::clamp(flightFontSize_ - 1.0f, 10.0f, 22.0f); UpdateFlightFont(); }
            else if (b.id == L"font_inc") { flightFontSize_ = std::clamp(flightFontSize_ + 1.0f, 10.0f, 22.0f); UpdateFlightFont(); }
            else if (b.id == L"font_col") { flightFontColorIdx_ = (flightFontColorIdx_ + 1) % 6; }
            else if (b.id == L"halo_dec") { haloScale_ = std::clamp(haloScale_ - 0.05f, 0.70f, 1.40f); }
            else if (b.id == L"halo_inc") { haloScale_ = std::clamp(haloScale_ + 0.05f, 0.70f, 1.40f); }
            else if (b.id == L"halo_wdec") { haloWidth_ = std::clamp(haloWidth_ - 0.15f, 0.35f, 2.20f); }
            else if (b.id == L"halo_winc") { haloWidth_ = std::clamp(haloWidth_ + 0.15f, 0.35f, 2.20f); }
            else if (b.id == L"halo_ldec") { haloLightAngle_ = fmodf(haloLightAngle_ - 30.0f + 360.0f, 360.0f); }
            else if (b.id == L"halo_linc") { haloLightAngle_ = fmodf(haloLightAngle_ + 30.0f, 360.0f); }
            else if (b.id == L"halo_dir")  { haloDir_ = (haloDir_ == 1) ? -1 : ((haloDir_ == -1) ? 0 : 1); }
            else if (b.id == L"halo_col") { haloColorIdx_ = (haloColorIdx_ + 1) % 6; }
            else if (b.id == L"halo_adec") { haloAlpha_ = std::clamp(haloAlpha_ - 0.08f, 0.08f, 1.00f); }
            else if (b.id == L"halo_ainc") { haloAlpha_ = std::clamp(haloAlpha_ + 0.08f, 0.08f, 1.00f); }
            return;
        }
    }

    for (const auto& d : deviceHits_) {
        if (x >= d.rect.left && x <= d.rect.right && y >= d.rect.top && y <= d.rect.bottom) {
            ble.ConnectToDevice(d.address, d.name, d.rssi);
            return;
        }
    }
}

void DxRenderer::DrawFlightControls(const D2D1_RECT_F& r, WitBleManager& ble) {
    DrawGlassCard(r, L"LIUXIN KAKEUN AI Tech.  |  FLIGHT FONT & 3D HALO PARAMETERS", kAmber);

    const float pad = 12.0f;
    float x0 = r.left + pad;
    float y0 = r.top + 30.0f;
    float w = r.right - r.left - 2.0f * pad;
    float btnH = 26.0f;
    float gap = 7.0f;

    auto addBtn = [&](const std::wstring& id, const std::wstring& label, D2D1_RECT_F br, D2D1_COLOR_F acc, bool active) {
        UiButton b{ id, label, br, acc, active, false };
        b.hovered = (mouseX_ >= br.left && mouseX_ <= br.right && mouseY_ >= br.top && mouseY_ <= br.bottom);
        buttons_.push_back(b);

        D2D1_COLOR_F fill = active
            ? D2D1_COLOR_F{ acc.r, acc.g, acc.b, 0.26f }
            : (b.hovered ? D2D1_COLOR_F{ 0.16f, 0.22f, 0.34f, 0.9f }
                         : D2D1_COLOR_F{ 0.10f, 0.14f, 0.22f, 0.85f });
        d2dContext_->FillRoundedRectangle(D2D1::RoundedRect(br, 6, 6), Brush(fill).Get());
        d2dContext_->DrawRoundedRectangle(D2D1::RoundedRect(br, 6, 6),
                                          Brush(active || b.hovered ? acc : kCardBorder).Get(), 1.1f);
        d2dContext_->DrawText(label.c_str(), static_cast<UINT32>(label.size()),
                              fontFlightBold_ ? fontFlightBold_.Get() : fontBody_.Get(),
                              { br.left + 8.0f, br.top + 3.0f, br.right - 6.0f, br.bottom - 2.0f },
                              Brush(kTextPrimary).Get());
    };

    static constexpr const wchar_t* kFontColorNames[] = { L"Amber", L"Cyan", L"Emerald", L"White", L"Yellow", L"Red" };
    static constexpr const wchar_t* kHaloColorNames[] = { L"Cyan", L"Emerald", L"Amber", L"Magenta", L"Crimson", L"White" };
    const wchar_t* dirName = (haloDir_ == 1) ? L"Dir: CW" : ((haloDir_ == -1) ? L"Dir: CCW" : L"Dir: Static");

    wchar_t fSizeBuf[32], fColBuf[32], hSizeBuf[32], hWBuf[32], hLBuf[32], hColBuf[32], hAlphaBuf[32];
    swprintf_s(fSizeBuf, L"Font: %.0fpt +", flightFontSize_);
    swprintf_s(fColBuf,  L"Font: %s", kFontColorNames[flightFontColorIdx_ % 6]);
    swprintf_s(hSizeBuf, L"Size: %.2fx +", haloScale_);
    swprintf_s(hWBuf,    L"Width: %.2fx +", haloWidth_);
    swprintf_s(hLBuf,    L"Light: %.0f° +", haloLightAngle_);
    swprintf_s(hColBuf,  L"Halo: %s", kHaloColorNames[haloColorIdx_ % 6]);
    swprintf_s(hAlphaBuf,L"Alpha: %.0f%% +", haloAlpha_ * 100.0f);

    // Row 1: Sensor/Sim + Bold Font (8 buttons)
    float bw8 = (w - 7.0f * gap) / 8.0f;
    addBtn(L"rescan",   L"Rescan BLE", { x0 + 0 * (bw8 + gap), y0, x0 + 0 * (bw8 + gap) + bw8, y0 + btnH }, kCyan, false);
    addBtn(L"demo",     L"Demo Mode",  { x0 + 1 * (bw8 + gap), y0, x0 + 1 * (bw8 + gap) + bw8, y0 + btnH }, kViolet, ble.IsDemoMode());
    addBtn(L"pause",    paused_ ? L"Resume" : L"Pause", { x0 + 2 * (bw8 + gap), y0, x0 + 2 * (bw8 + gap) + bw8, y0 + btnH }, kAmber, paused_);
    addBtn(L"acccal",   L"Accel Cal",  { x0 + 3 * (bw8 + gap), y0, x0 + 3 * (bw8 + gap) + bw8, y0 + btnH }, kEmerald, false);
    addBtn(L"zeroyaw",  L"Zero Yaw",   { x0 + 4 * (bw8 + gap), y0, x0 + 4 * (bw8 + gap) + bw8, y0 + btnH }, kMagenta, false);
    addBtn(L"font_dec", L"Font -",     { x0 + 5 * (bw8 + gap), y0, x0 + 5 * (bw8 + gap) + bw8, y0 + btnH }, kCyan, false);
    addBtn(L"font_inc", fSizeBuf,      { x0 + 6 * (bw8 + gap), y0, x0 + 6 * (bw8 + gap) + bw8, y0 + btnH }, kCyan, false);
    addBtn(L"font_col", fColBuf,       { x0 + 7 * (bw8 + gap), y0, x0 + w, y0 + btnH }, kAmber, true);

    // Row 2: 3D Halo Width, Lighting Angle, Direction, Color, Size, Alpha (10 buttons)
    y0 += btnH + gap;
    float bw10 = (w - 9.0f * gap) / 10.0f;
    addBtn(L"halo_wdec", L"Width -",   { x0 + 0 * (bw10 + gap), y0, x0 + 0 * (bw10 + gap) + bw10, y0 + btnH }, kCyan, false);
    addBtn(L"halo_winc", hWBuf,        { x0 + 1 * (bw10 + gap), y0, x0 + 1 * (bw10 + gap) + bw10, y0 + btnH }, kCyan, false);
    addBtn(L"halo_ldec", L"Light -",   { x0 + 2 * (bw10 + gap), y0, x0 + 2 * (bw10 + gap) + bw10, y0 + btnH }, kAmber, false);
    addBtn(L"halo_linc", hLBuf,        { x0 + 3 * (bw10 + gap), y0, x0 + 3 * (bw10 + gap) + bw10, y0 + btnH }, kAmber, false);
    addBtn(L"halo_dir",  dirName,      { x0 + 4 * (bw10 + gap), y0, x0 + 4 * (bw10 + gap) + bw10, y0 + btnH }, kEmerald, haloDir_ != 0);
    addBtn(L"halo_col",  hColBuf,      { x0 + 5 * (bw10 + gap), y0, x0 + 5 * (bw10 + gap) + bw10, y0 + btnH }, kViolet, true);
    addBtn(L"halo_dec",  L"Size -",    { x0 + 6 * (bw10 + gap), y0, x0 + 6 * (bw10 + gap) + bw10, y0 + btnH }, kCyan, false);
    addBtn(L"halo_inc",  hSizeBuf,     { x0 + 7 * (bw10 + gap), y0, x0 + 7 * (bw10 + gap) + bw10, y0 + btnH }, kCyan, false);
    addBtn(L"halo_adec", L"Alpha -",   { x0 + 8 * (bw10 + gap), y0, x0 + 8 * (bw10 + gap) + bw10, y0 + btnH }, kMagenta, false);
    addBtn(L"halo_ainc", hAlphaBuf,    { x0 + 9 * (bw10 + gap), y0, x0 + w, y0 + btnH }, kMagenta, false);
}

void DxRenderer::OnMouseUp() {
    dragging3D_ = false;
    activeDragTarget_ = -1;
}

void DxRenderer::OnMouseWheel(float delta) {
    if (activeTab_ == 1) {
        for (int i = 0; i < 3; ++i) {
            const auto& vp = chart3DVpRects_[i];
            if (mouseX_ >= vp.left && mouseX_ <= vp.right && mouseY_ >= vp.top && mouseY_ <= vp.bottom) {
                chartCams_[i].dist = std::clamp(chartCams_[i].dist - delta * 0.25f, 2.0f, 8.0f);
                return;
            }
        }
    }
    camDist_ = std::clamp(camDist_ - delta * 0.25f, 2.2f, 9.0f);
}

} // namespace wit
