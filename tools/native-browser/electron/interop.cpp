// Loaded by the Minecraft JVM. Calls run on the game render thread with its
// GL context current. No LWJGL-specific native bindings or D3D shared handles
// supplied by webpage renderers are exposed to Java.
#include "dx.h"
#include <gl/GL.h>
#include <jni.h>

namespace {
using namespace dx;
template <typename T>
bool Load(T& dest, const char* name) {
  auto ptr = wglGetProcAddress(name);
  if (!ptr || reinterpret_cast<uintptr_t>(ptr) <= 3 || reinterpret_cast<intptr_t>(ptr) == -1) return false;
  dest = reinterpret_cast<T>(ptr);
  return true;
}

class Consumer : public Device {
 public:
  void Close() {
    if (glContext == wglGetCurrentContext()) {
      if (locked) Unlock();
      if (object) unregisterObject(interop, object);
      if (interop) closeDevice(interop);
    }
    glContext = nullptr;
    object = interop = nullptr;
    locked = ready = false;
    local.Reset();
    mutex.Reset();
    shared.Reset();
    context.Reset();
    device.Reset();
  }

  bool Open(const std::wstring& token, GLuint name) {
    Close();
    glContext = wglGetCurrentContext();
    if (!glContext || !Load(openDevice, "wglDXOpenDeviceNV") ||
        !Load(closeDevice, "wglDXCloseDeviceNV") ||
        !Load(registerObject, "wglDXRegisterObjectNV") ||
        !Load(unregisterObject, "wglDXUnregisterObjectNV") ||
        !Load(lockObjects, "wglDXLockObjectsNV") ||
        !Load(unlockObjects, "wglDXUnlockObjectsNV")) return false;
    const auto key = Name(token);
    if (!Find([&](ID3D11Device1* d) {
      return SUCCEEDED(d->OpenSharedResourceByName(key.c_str(), DXGI_SHARED_RESOURCE_READ |
          DXGI_SHARED_RESOURCE_WRITE, IID_PPV_ARGS(&shared)));
    })) return false;
    D3D11_TEXTURE2D_DESC desc{};
    shared->GetDesc(&desc);
    if (!Valid(desc) || FAILED(shared.As(&mutex))) return false;
    // Keep an unshared copy for GL. Holding the keyed mutex across Minecraft
    // draw calls would otherwise stall the producer when the game is paused.
    desc.MiscFlags = 0;
    desc.Usage = D3D11_USAGE_DEFAULT;
    desc.CPUAccessFlags = 0;
    desc.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
    if (FAILED(device->CreateTexture2D(&desc, nullptr, &local))) return false;
    interop = openDevice(device.Get());
    if (!interop) return false;
    object = registerObject(interop, local.Get(), name, GL_TEXTURE_2D, 0 /* WGL_ACCESS_READ_ONLY_NV */);
    return object != nullptr;
  }

  int Lock() {
    if (!object || locked || glContext != wglGetCurrentContext()) return -1;
    HRESULT hr = mutex->AcquireSync(1, 0);
    if (hr == S_OK) {
      context->CopyResource(local.Get(), shared.Get());
      context->Flush();
      if (FAILED(mutex->ReleaseSync(0))) return -1;
      ready = true;
    } else if (hr != WAIT_TIMEOUT || FAILED(device->GetDeviceRemovedReason())) return -1;
    if (!ready) return 0;
    locked = !!lockObjects(interop, 1, &object);
    return locked ? 1 : -1;
  }

  bool Unlock() {
    if (!locked || glContext != wglGetCurrentContext()) return false;
    locked = !unlockObjects(interop, 1, &object);
    return !locked;
  }

 private:
  HGLRC glContext = nullptr;
  HANDLE interop = nullptr, object = nullptr;
  bool locked = false, ready = false;
  ComPtr<ID3D11Texture2D> shared, local;
  ComPtr<IDXGIKeyedMutex> mutex;
  HANDLE (WINAPI* openDevice)(void*) = nullptr;
  BOOL (WINAPI* closeDevice)(HANDLE) = nullptr;
  HANDLE (WINAPI* registerObject)(HANDLE, void*, GLuint, GLenum, GLenum) = nullptr;
  BOOL (WINAPI* unregisterObject)(HANDLE, HANDLE) = nullptr;
  BOOL (WINAPI* lockObjects)(HANDLE, GLint, HANDLE*) = nullptr;
  BOOL (WINAPI* unlockObjects)(HANDLE, GLint, HANDLE*) = nullptr;
} consumer;
}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_Lilith_FMusic_fancy_browser_BrowserGpu_open(JNIEnv* env, jobject, jstring token, jint name) {
  if (!token || !name || env->GetStringLength(token) != 38) return JNI_FALSE;
  jchar text[38];
  env->GetStringRegion(token, 0, 38, text);
  if (consumer.Open(std::wstring(text, text + 38), name)) return JNI_TRUE;
  consumer.Close();
  return JNI_FALSE;
}
extern "C" JNIEXPORT jint JNICALL
Java_com_Lilith_FMusic_fancy_browser_BrowserGpu_lock(JNIEnv*, jobject) { return consumer.Lock(); }
extern "C" JNIEXPORT jboolean JNICALL
Java_com_Lilith_FMusic_fancy_browser_BrowserGpu_unlock(JNIEnv*, jobject) { return consumer.Unlock(); }
extern "C" JNIEXPORT void JNICALL
Java_com_Lilith_FMusic_fancy_browser_BrowserGpu_close(JNIEnv*, jobject) { consumer.Close(); }
extern "C" JNIEXPORT jint JNICALL
Java_com_Lilith_FMusic_fancy_browser_BrowserGpu_abi(JNIEnv*, jobject) { return 1; }
