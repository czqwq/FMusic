#pragma once
#include <d3d11_1.h>
#include <dxgi1_2.h>
#include <wrl/client.h>
#include <string>

namespace dx {
using Microsoft::WRL::ComPtr;

struct Device {
  ComPtr<ID3D11Device1> device;
  ComPtr<ID3D11DeviceContext> context;

  // Hybrid laptops can run Electron and Java on different adapters. A handle
  // must be opened on its owning adapter, never blindly on adapter zero.
  template <typename Open>
  bool Find(Open open) {
    ComPtr<IDXGIFactory1> factory;
    if (FAILED(CreateDXGIFactory1(IID_PPV_ARGS(&factory)))) return false;
    for (UINT i = 0;; ++i) {
      ComPtr<IDXGIAdapter1> adapter;
      if (FAILED(factory->EnumAdapters1(i, &adapter))) return false;
      DXGI_ADAPTER_DESC1 desc{};
      if (FAILED(adapter->GetDesc1(&desc)) || (desc.Flags & DXGI_ADAPTER_FLAG_SOFTWARE)) continue;
      ComPtr<ID3D11Device> base;
      ComPtr<ID3D11DeviceContext> ctx;
      if (FAILED(D3D11CreateDevice(adapter.Get(), D3D_DRIVER_TYPE_UNKNOWN, nullptr,
          D3D11_CREATE_DEVICE_BGRA_SUPPORT, nullptr, 0, D3D11_SDK_VERSION, &base, nullptr, &ctx)))
        continue;
      ComPtr<ID3D11Device1> candidate;
      if (SUCCEEDED(base.As(&candidate)) && open(candidate.Get())) {
        device = candidate;
        context = ctx;
        return true;
      }
    }
  }
};

inline bool Valid(const D3D11_TEXTURE2D_DESC& d) {
  return d.Width && d.Height && d.Width <= 1920 && d.Height <= 1080 &&
      d.MipLevels == 1 && d.ArraySize == 1 && d.SampleDesc.Count == 1 &&
      (d.Format == DXGI_FORMAT_B8G8R8A8_UNORM || d.Format == DXGI_FORMAT_R8G8B8A8_UNORM);
}

inline std::wstring Name(const std::wstring& token) {
  return L"Local\\FancyBrowser-" + token;
}
}  // namespace dx
