#pragma once

#include <windows.h>
#include <cstdint>
#include <string>

constexpr int kMaxWidth = 1920;
constexpr int kMaxHeight = 1080;

struct Frame {
  volatile LONG sequence;
  int32_t width, height;
  uint8_t reserved[52];
  uint32_t pixels[kMaxWidth * kMaxHeight];
};
static_assert(offsetof(Frame, pixels) == 64);

class SharedView {
 public:
  ~SharedView() {
    if (frame) UnmapViewOfFile(frame);
  }

  bool Open(const std::wstring& path) {
    HANDLE file = CreateFileW(path.c_str(), GENERIC_READ | GENERIC_WRITE,
                              FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                              nullptr, OPEN_EXISTING, FILE_FLAG_OPEN_REPARSE_POINT, nullptr);
    if (file == INVALID_HANDLE_VALUE) return false;
    LARGE_INTEGER size{};
    HANDLE mapping = nullptr;
    if (GetFileType(file) == FILE_TYPE_DISK && GetFileSizeEx(file, &size) &&
        size.QuadPart == sizeof(Frame)) {
      mapping = CreateFileMappingW(file, nullptr, PAGE_READWRITE, 0, 0, nullptr);
    }
    CloseHandle(file);
    if (!mapping) return false;
    frame = static_cast<Frame*>(MapViewOfFile(mapping, FILE_MAP_WRITE, 0, 0, sizeof(Frame)));
    CloseHandle(mapping);
    return frame && frame->sequence == 0;
  }

  Frame* frame = nullptr;
};
