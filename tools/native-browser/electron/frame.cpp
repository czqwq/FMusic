// Loaded by the Electron main process only. Never expose this module to a webpage.
#include <node_api.h>
#include "../host/frame.h"
#include "producer.h"

namespace {
SharedView view;
dx::Producer producer;

napi_value PublishTexture(napi_env env, napi_callback_info info) {
  napi_value arg, result;
  size_t count = 1, bytes = 0;
  void* data = nullptr;
  HANDLE handle = nullptr;
  std::wstring changed;
  if (napi_get_cb_info(env, info, &count, &arg, nullptr, nullptr) == napi_ok && count == 1 &&
      napi_get_buffer_info(env, arg, &data, &bytes) == napi_ok && bytes == sizeof(handle) && data) {
    memcpy(&handle, data, bytes);
  }
  if (handle && producer.Publish(handle, changed)) {
    napi_create_string_utf16(env, reinterpret_cast<const char16_t*>(changed.data()), changed.size(), &result);
  } else {
    producer.Reset();
    napi_get_null(env, &result);
  }
  return result;
}

napi_value ResetTexture(napi_env, napi_callback_info) {
  producer.Reset();
  return nullptr;
}

// On Windows Electron's process.stdin can be an already-ended stream even
// when the JVM supplied a live pipe. Poll the inherited handle without blocking.
napi_value ReadCommands(napi_env env, napi_callback_info) {
  HANDLE input = GetStdHandle(STD_INPUT_HANDLE);
  char data[16384];
  DWORD available = 0, count = 0;
  napi_value result;
  if (!PeekNamedPipe(input, nullptr, 0, nullptr, &available, nullptr) ||
      (available && !ReadFile(input, data, min(available, DWORD{sizeof(data)}), &count, nullptr))) {
    napi_get_null(env, &result);
  } else {
    napi_create_string_latin1(env, data, count, &result);
  }
  return result;
}

napi_value Open(napi_env env, napi_callback_info info) {
  napi_value arg;
  size_t count = 1, length = 0;
  if (view.frame || napi_get_cb_info(env, info, &count, &arg, nullptr, nullptr) != napi_ok ||
      count != 1 || napi_get_value_string_utf16(env, arg, nullptr, 0, &length) != napi_ok ||
      !length || length > 32767) {
    napi_throw_error(env, nullptr, "Invalid frame mapping path");
    return nullptr;
  }
  std::u16string path(length, 0);
  if (napi_get_value_string_utf16(env, arg, path.data(), length + 1, &length) != napi_ok ||
      !view.Open(std::wstring(path.begin(), path.end()))) {
    napi_throw_error(env, nullptr, "Cannot open frame mapping");
  }
  return nullptr;
}

napi_value Publish(napi_env env, napi_callback_info info) {
  napi_value args[3];
  size_t count = 3, bytes = 0;
  void* pixels = nullptr;
  int32_t w, h;
  auto* frame = view.frame;
  if (!frame || napi_get_cb_info(env, info, &count, args, nullptr, nullptr) != napi_ok ||
      count != 3 || napi_get_value_int32(env, args[0], &w) != napi_ok ||
      napi_get_value_int32(env, args[1], &h) != napi_ok ||
      w < 1 || w > kMaxWidth || h < 1 || h > kMaxHeight ||
      napi_get_buffer_info(env, args[2], &pixels, &bytes) != napi_ok || !pixels ||
      bytes != static_cast<size_t>(w * h * 4)) {
    napi_throw_error(env, nullptr, "Invalid browser bitmap");
    return nullptr;
  }
  InterlockedIncrement(&frame->sequence);
  frame->width = w;
  frame->height = h;
  memcpy(frame->pixels, pixels, bytes);
  InterlockedIncrement(&frame->sequence);
  return nullptr;
}
}  // namespace

NAPI_MODULE_INIT() {
  napi_add_env_cleanup_hook(env, [](void*) { producer.Reset(); }, nullptr);
  const napi_property_descriptor methods[] = {
      {"publishTexture", nullptr, PublishTexture, nullptr, nullptr, nullptr, napi_default, nullptr},
      {"resetTexture", nullptr, ResetTexture, nullptr, nullptr, nullptr, napi_default, nullptr},
      {"readCommands", nullptr, ReadCommands, nullptr, nullptr, nullptr, napi_default, nullptr},
      {"open", nullptr, Open, nullptr, nullptr, nullptr, napi_default, nullptr},
      {"publish", nullptr, Publish, nullptr, nullptr, nullptr, napi_default, nullptr}};
  if (napi_define_properties(env, exports, sizeof(methods) / sizeof(methods[0]), methods) != napi_ok) return nullptr;
  return exports;
}
