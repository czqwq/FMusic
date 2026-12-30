#pragma once
#include "dx.h"

namespace dx {
// Electron owns the paint handle until texture.release(). Copy each paint
// into a different, named resource that the game opens only on size changes.
class Producer : public Device {
 public:
  void Reset() {
    if (handle) CloseHandle(handle);
    handle = nullptr;
    shared.Reset();
    mutex.Reset();
    done.Reset();
    context.Reset();
    device.Reset();
    token.clear();
  }

  bool Publish(HANDLE source, std::wstring& changed) {
    ComPtr<ID3D11Texture2D> texture;
    auto open = [&](ID3D11Device1* d) {
      return SUCCEEDED(d->OpenSharedResource1(source, IID_PPV_ARGS(&texture)));
    };
    if (device ? !open(device.Get()) : !Find(open)) return false;
    D3D11_TEXTURE2D_DESC d{};
    texture->GetDesc(&d);
    if (!Valid(d) || (d.MiscFlags & D3D11_RESOURCE_MISC_SHARED_KEYEDMUTEX)) return false;
    if (!shared || d.Width != width || d.Height != height || d.Format != format) {
      if (!Create(d)) return false;
      changed = token;
    }
    // Key 0 = free. Key 1 = complete frame. Replace an unread frame if the
    // game is slow. Never wait for a paused JVM or modify a frame being read.
    HRESULT lock = mutex->AcquireSync(0, 0);
    if (lock == WAIT_TIMEOUT) lock = mutex->AcquireSync(1, 0);
    if (lock == WAIT_TIMEOUT) {
      changed = L"retry";
      return true;
    }
    if (lock != S_OK) return false;
    context->CopyResource(shared.Get(), texture.Get());
    context->End(done.Get());
    context->Flush();
    if (FAILED(mutex->ReleaseSync(1))) return false;
    // Do not hand a pooled source back to Chromium before CopyResource completes.
    const ULONGLONG deadline = GetTickCount64() + 200;
    HRESULT result;
    while ((result = context->GetData(done.Get(), nullptr, 0, D3D11_ASYNC_GETDATA_DONOTFLUSH)) == S_FALSE) {
      if (GetTickCount64() > deadline) return false;
      Sleep(1);
    }
    return result == S_OK;
  }

 private:
  bool Create(D3D11_TEXTURE2D_DESC d) {
    if (handle) CloseHandle(handle);
    handle = nullptr;
    shared.Reset();
    mutex.Reset();
    GUID id{};
    wchar_t buffer[40]{};
    if (FAILED(CoCreateGuid(&id)) || !StringFromGUID2(id, buffer, 40)) return false;
    token = buffer;
    d.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
    d.MiscFlags = D3D11_RESOURCE_MISC_SHARED_KEYEDMUTEX | D3D11_RESOURCE_MISC_SHARED_NTHANDLE;
    d.Usage = D3D11_USAGE_DEFAULT;
    d.CPUAccessFlags = 0;
    ComPtr<IDXGIResource1> resource;
    D3D11_QUERY_DESC query{D3D11_QUERY_EVENT, 0};
    if ((!done && FAILED(device->CreateQuery(&query, &done))) ||
        FAILED(device->CreateTexture2D(&d, nullptr, &shared)) ||
        FAILED(shared.As(&mutex)) || FAILED(shared.As(&resource)) ||
        FAILED(resource->CreateSharedHandle(nullptr, DXGI_SHARED_RESOURCE_READ | DXGI_SHARED_RESOURCE_WRITE,
                                            Name(token).c_str(), &handle))) return false;
    width = d.Width;
    height = d.Height;
    format = d.Format;
    return true;
  }

  ComPtr<ID3D11Texture2D> shared;
  ComPtr<IDXGIKeyedMutex> mutex;
  ComPtr<ID3D11Query> done;
  HANDLE handle = nullptr;
  std::wstring token;
  UINT width = 0, height = 0;
  DXGI_FORMAT format = DXGI_FORMAT_UNKNOWN;
};
}  // namespace dx
