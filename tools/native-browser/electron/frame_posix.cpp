// Linux/macOS software compositor transport. Same little-endian wire format as host/frame.h.
#include <node_api.h>
#include <errno.h>
#include <stdint.h>
#include <string.h>
#include <limits.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

namespace {
constexpr int kMaxWidth = 1920, kMaxHeight = 1080;
constexpr size_t kBytes = 64 + kMaxWidth * kMaxHeight * 4;
uint32_t* frame = nullptr;

napi_value Error(napi_env env, const char* message) {
  napi_throw_error(env, nullptr, message);
  return nullptr;
}

napi_value Open(napi_env env, napi_callback_info info) {
  napi_value arg;
  size_t count = 1, length = 0;
  if (frame || napi_get_cb_info(env, info, &count, &arg, nullptr, nullptr) != napi_ok ||
      count != 1 || napi_get_value_string_utf8(env, arg, nullptr, 0, &length) != napi_ok ||
      !length || length >= PATH_MAX) return Error(env, "Invalid frame mapping path");
  char path[PATH_MAX];
  if (napi_get_value_string_utf8(env, arg, path, sizeof(path), &length) != napi_ok)
    return Error(env, "Cannot read frame path");
  int fd = open(path, O_RDWR | O_CLOEXEC | O_NOFOLLOW);
  if (fd < 0) return Error(env, "Cannot open frame file");
  struct stat st{};
  void* page = MAP_FAILED;
  if (!fstat(fd, &st) && S_ISREG(st.st_mode) && st.st_uid == geteuid() && st.st_size == kBytes) {
    page = mmap(nullptr, kBytes, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
  }
  close(fd);
  if (page == MAP_FAILED) return Error(env, "Cannot map browser frame");
  frame = static_cast<uint32_t*>(page);
  int flags = fcntl(STDIN_FILENO, F_GETFL);
  if (*frame != 0 || flags == -1 || fcntl(STDIN_FILENO, F_SETFL, flags | O_NONBLOCK) == -1)
    return Error(env, "Cannot initialize browser IPC");
  return nullptr;
}

napi_value Read(napi_env env, napi_callback_info) {
  char data[16384];
  ssize_t n = read(STDIN_FILENO, data, sizeof(data));
  napi_value result;
  if (n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK || errno == EINTR))
    napi_create_string_latin1(env, "", 0, &result);
  else if (n <= 0) napi_get_null(env, &result);
  else napi_create_string_latin1(env, data, n, &result);
  return result;
}

napi_value Publish(napi_env env, napi_callback_info info) {
  napi_value args[3];
  size_t count = 3, bytes = 0;
  void* pixels = nullptr;
  int32_t w, h;
  if (!frame || napi_get_cb_info(env, info, &count, args, nullptr, nullptr) != napi_ok ||
      count != 3 || napi_get_value_int32(env, args[0], &w) != napi_ok ||
      napi_get_value_int32(env, args[1], &h) != napi_ok ||
      w < 1 || w > kMaxWidth || h < 1 || h > kMaxHeight ||
      napi_get_buffer_info(env, args[2], &pixels, &bytes) != napi_ok || !pixels ||
      bytes != static_cast<size_t>(w * h * 4)) return Error(env, "Invalid browser bitmap");
  __atomic_add_fetch(frame, 1, __ATOMIC_SEQ_CST);
  frame[1] = w;
  frame[2] = h;
  memcpy(frame + 16, pixels, bytes);
  __atomic_add_fetch(frame, 1, __ATOMIC_SEQ_CST);
  return nullptr;
}
}  // namespace

NAPI_MODULE_INIT() {
  napi_add_env_cleanup_hook(env, [](void*) { if (frame) munmap(frame, kBytes); }, nullptr);
  const napi_property_descriptor methods[] = {
      {"readCommands", nullptr, Read, nullptr, nullptr, nullptr, napi_default, nullptr},
      {"open", nullptr, Open, nullptr, nullptr, nullptr, napi_default, nullptr},
      {"publish", nullptr, Publish, nullptr, nullptr, nullptr, napi_default, nullptr}};
  if (napi_define_properties(env, exports, 3, methods) != napi_ok) return nullptr;
  return exports;
}
