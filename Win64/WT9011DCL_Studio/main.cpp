#include "DxRenderer.h"
#include "WitBleManager.h"

#include <windows.h>
#include <windowsx.h>
#include <dwmapi.h>
#include <memory>

#pragma comment(lib, "dwmapi.lib")
#pragma comment(lib, "windowsapp.lib")

namespace {

struct AppContext {
    std::unique_ptr<wit::WitBleManager> ble;
    std::unique_ptr<wit::DxRenderer> renderer;
};

LRESULT CALLBACK WndProc(HWND hwnd, UINT msg, WPARAM wParam, LPARAM lParam) {
    auto* ctx = reinterpret_cast<AppContext*>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));

    switch (msg) {
    case WM_SIZE:
        if (ctx && ctx->renderer && wParam != SIZE_MINIMIZED) {
            ctx->renderer->Resize(LOWORD(lParam), HIWORD(lParam));
        }
        return 0;

    case WM_MOUSEMOVE:
        if (ctx && ctx->renderer) {
            ctx->renderer->OnMouseMove(static_cast<float>(GET_X_LPARAM(lParam)),
                                       static_cast<float>(GET_Y_LPARAM(lParam)));
        }
        return 0;

    case WM_LBUTTONDOWN:
        if (ctx && ctx->renderer && ctx->ble) {
            SetCapture(hwnd);
            ctx->renderer->OnMouseDown(static_cast<float>(GET_X_LPARAM(lParam)),
                                       static_cast<float>(GET_Y_LPARAM(lParam)),
                                       *ctx->ble);
        }
        return 0;

    case WM_LBUTTONUP:
        if (ctx && ctx->renderer) {
            ReleaseCapture();
            ctx->renderer->OnMouseUp();
        }
        return 0;

    case WM_MOUSEWHEEL:
        if (ctx && ctx->renderer) {
            float delta = static_cast<float>(GET_WHEEL_DELTA_WPARAM(wParam)) / WHEEL_DELTA;
            ctx->renderer->OnMouseWheel(delta);
        }
        return 0;

    case WM_DESTROY:
        PostQuitMessage(0);
        return 0;
    }

    return DefWindowProcW(hwnd, msg, wParam, lParam);
}

} // namespace

int WINAPI wWinMain(HINSTANCE hInstance, HINSTANCE, PWSTR, int nCmdShow) {
    winrt::init_apartment(winrt::apartment_type::single_threaded);

    const wchar_t* kClassName = L"WT9011DCLStudioWindow";
    WNDCLASSEXW wc{};
    wc.cbSize = sizeof(wc);
    wc.style = CS_HREDRAW | CS_VREDRAW;
    wc.lpfnWndProc = WndProc;
    wc.hInstance = hInstance;
    wc.hCursor = LoadCursorW(nullptr, IDC_ARROW);
    wc.hbrBackground = CreateSolidBrush(RGB(10, 14, 23));
    wc.lpszClassName = kClassName;
    RegisterClassExW(&wc);

    RECT rc = { 0, 0, 1440, 880 };
    AdjustWindowRect(&rc, WS_OVERLAPPEDWINDOW, FALSE);

    HWND hwnd = CreateWindowExW(
        0, kClassName,
        L"LIUXIN KAKEUN AI Tech. — WT9011DCL-BT5.0 DirectX Studio",
        WS_OVERLAPPEDWINDOW,
        CW_USEDEFAULT, CW_USEDEFAULT,
        rc.right - rc.left, rc.bottom - rc.top,
        nullptr, nullptr, hInstance, nullptr);

    if (!hwnd) return 1;

    // Enable dark titlebar on Windows 10/11
    BOOL darkMode = TRUE;
    DwmSetWindowAttribute(hwnd, 20 /* DWMWA_USE_IMMERSIVE_DARK_MODE */, &darkMode, sizeof(darkMode));

    auto ctx = std::make_unique<AppContext>();
    ctx->ble = std::make_unique<wit::WitBleManager>();
    ctx->renderer = std::make_unique<wit::DxRenderer>();

    RECT client{};
    GetClientRect(hwnd, &client);
    if (!ctx->renderer->Initialize(hwnd, client.right - client.left, client.bottom - client.top)) {
        MessageBoxW(hwnd, L"Failed to initialize DirectX 11 / Direct2D 1.1 device.", L"Initialization Error", MB_ICONERROR);
        return 1;
    }

    SetWindowLongPtrW(hwnd, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(ctx.get()));
    ShowWindow(hwnd, nCmdShow);
    UpdateWindow(hwnd);

    // Start automatic BLE 5.0 scanning & auto-connect
    ctx->ble->Start();

    MSG msg{};
    while (msg.message != WM_QUIT) {
        while (PeekMessageW(&msg, nullptr, 0, 0, PM_REMOVE)) {
            if (msg.message == WM_QUIT) break;
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
        if (msg.message == WM_QUIT) break;

        ctx->renderer->Render(*ctx->ble);
    }

    ctx->ble->Stop();
    ctx.reset();
    winrt::uninit_apartment();
    return static_cast<int>(msg.wParam);
}
