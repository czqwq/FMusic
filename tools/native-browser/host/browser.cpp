// Windows sandboxed CEF host. All browser calls and writes run on CEF's UI thread.
#include <windows.h>

#include <algorithm>
#include <cstdint>
#include <sstream>
#include <string>
#include <vector>

#include "include/cef_app.h"
#include "include/cef_command_line.h"
#include "include/cef_parser.h"
#include "include/cef_sandbox_win.h"
#include "include/cef_version_info.h"

#include "frame.h"

namespace {

constexpr size_t kMaxLine = 32768;

void Send(const std::string& message) {
  const std::string line = "FM " + message + "\n";
  DWORD written = 0;
  WriteFile(GetStdHandle(STD_OUTPUT_HANDLE), line.data(), static_cast<DWORD>(line.size()),
            &written, nullptr);
}

void SendText(const std::string& name, const std::string& text) {
  if (text.size() > kMaxLine / 2) {
    SendText("ERROR", "Page metadata is too long");
    return;
  }
  Send(name + " " + CefBase64Encode(text.data(), text.size()).ToString());
}

bool Allowed(const CefString& url) {
  if (url == "about:blank") return true;
  CefURLParts parts;
  if (!CefParseURL(url, parts) || parts.host.length == 0 || parts.username.length ||
      parts.password.length) return false;
  CefString scheme(&parts.scheme);
  return scheme == "http" || scheme == "https";
}

class Browser final : public CefClient,
                      public CefTask,
                      public CefRenderHandler,
                      public CefLifeSpanHandler,
                      public CefRequestHandler,
                      public CefDisplayHandler,
                      public CefLoadHandler,
                      public CefContextMenuHandler,
                      public CefDownloadHandler,
                      public CefPermissionHandler,
                      public CefDialogHandler,
                      public CefJSDialogHandler {
 public:
  explicit Browser(Frame* frame) : frame_(frame) {}

  CefRefPtr<CefRenderHandler> GetRenderHandler() override { return this; }
  CefRefPtr<CefLifeSpanHandler> GetLifeSpanHandler() override { return this; }
  CefRefPtr<CefRequestHandler> GetRequestHandler() override { return this; }
  CefRefPtr<CefDisplayHandler> GetDisplayHandler() override { return this; }
  CefRefPtr<CefLoadHandler> GetLoadHandler() override { return this; }
  CefRefPtr<CefContextMenuHandler> GetContextMenuHandler() override { return this; }
  CefRefPtr<CefDownloadHandler> GetDownloadHandler() override { return this; }
  CefRefPtr<CefPermissionHandler> GetPermissionHandler() override { return this; }
  CefRefPtr<CefDialogHandler> GetDialogHandler() override { return this; }
  CefRefPtr<CefJSDialogHandler> GetJSDialogHandler() override { return this; }

  void OnAfterCreated(CefRefPtr<CefBrowser> browser) override {
    browser_ = browser;
    Send("READY");
    CefPostTask(TID_UI, this);
  }

  void OnBeforeClose(CefRefPtr<CefBrowser>) override {
    browser_ = nullptr;
    CefQuitMessageLoop();
  }

  void GetViewRect(CefRefPtr<CefBrowser>, CefRect& rect) override {
    rect = CefRect(0, 0, width_, height_);
  }

  void OnPopupSize(CefRefPtr<CefBrowser>, const CefRect& bounds) override {
    popup_ = bounds;
    overlay_.clear();
  }

  void OnPopupShow(CefRefPtr<CefBrowser> browser, bool show) override {
    if (!show) {
      overlay_.clear();
      popup_ = {};
      browser->GetHost()->Invalidate(PET_VIEW);
    }
  }

  void OnPaint(CefRefPtr<CefBrowser>, PaintElementType type, const RectList&,
               const void* buffer, int width, int height) override {
    if (width <= 0 || height <= 0 || width > kMaxWidth || height > kMaxHeight) return;
    if (type == PET_POPUP) {
      if (width != popup_.width || height != popup_.height) return;
      const auto* src = static_cast<const uint32_t*>(buffer);
      overlay_.assign(src, src + width * height);
      if (!paintWidth_ || !paintHeight_) return;
    }
    // One writer. A reader accepts the pixels only between equal even sequence numbers.
    InterlockedIncrement(&frame_->sequence);
    if (type == PET_VIEW) {
      paintWidth_ = width;
      paintHeight_ = height;
      frame_->width = paintWidth_;
      frame_->height = paintHeight_;
      memcpy(frame_->pixels, buffer, width * height * 4);
    }
    if (!overlay_.empty()) {
      // Do not trust writable shared memory for destination offsets or bounds.
      const int x = std::clamp(popup_.x, 0, std::max(0, paintWidth_ - popup_.width));
      const int y = std::clamp(popup_.y, 0, std::max(0, paintHeight_ - popup_.height));
      const int cols = std::min(paintWidth_ - x, popup_.width);
      const int rows = std::min(paintHeight_ - y, popup_.height);
      for (int i = 0; i < rows; ++i) {
        memcpy(frame_->pixels + (y + i) * paintWidth_ + x,
               overlay_.data() + i * popup_.width, cols * 4);
      }
    }
    InterlockedIncrement(&frame_->sequence);
  }

  void OnAddressChange(CefRefPtr<CefBrowser>, CefRefPtr<CefFrame> frame,
                       const CefString& url) override {
    if (frame->IsMain()) SendText("URL", url.ToString());
  }
  void OnTitleChange(CefRefPtr<CefBrowser>, const CefString& title) override {
    SendText("TITLE", title.ToString());
  }
  void OnFullscreenModeChange(CefRefPtr<CefBrowser>, bool fullscreen) override {
    Send(fullscreen ? "FULLSCREEN 1" : "FULLSCREEN 0");
  }
  void OnLoadingStateChange(CefRefPtr<CefBrowser>, bool loading, bool, bool) override {
    Send(loading ? "LOADING 1" : "LOADING 0");
  }
  void OnLoadError(CefRefPtr<CefBrowser>, CefRefPtr<CefFrame> frame,
                   ErrorCode code, const CefString& text, const CefString&) override {
    if (frame->IsMain() && code != ERR_ABORTED) SendText("ERROR", text.ToString());
  }
  void OnRenderProcessTerminated(CefRefPtr<CefBrowser>, TerminationStatus,
                                 int code, const CefString&) override {
    SendText("ERROR", "Renderer stopped (" + std::to_string(code) + "), reload the page");
  }
  bool OnBeforeBrowse(CefRefPtr<CefBrowser>, CefRefPtr<CefFrame> frame,
                      CefRefPtr<CefRequest> request, bool, bool) override {
    if (Allowed(request->GetURL())) return false;
    if (frame->IsMain()) SendText("ERROR", "Only HTTP and HTTPS pages are supported");
    return true;
  }
  bool OnBeforePopup(CefRefPtr<CefBrowser> browser, CefRefPtr<CefFrame>, int,
                     const CefString& target, const CefString&, CefLifeSpanHandler::WindowOpenDisposition,
                     bool gesture, const CefPopupFeatures&, CefWindowInfo&,
                     CefRefPtr<CefClient>&, CefBrowserSettings&,
                     CefRefPtr<CefDictionaryValue>&, bool*) override {
    if (gesture && Allowed(target)) browser->GetMainFrame()->LoadURL(target);
    return true;
  }
  void OnBeforeContextMenu(CefRefPtr<CefBrowser>, CefRefPtr<CefFrame>,
                           CefRefPtr<CefContextMenuParams>, CefRefPtr<CefMenuModel> model) override {
    model->Clear();
  }
  bool CanDownload(CefRefPtr<CefBrowser>, const CefString&, const CefString&) override {
    return false;
  }
  bool OnRequestMediaAccessPermission(CefRefPtr<CefBrowser>, CefRefPtr<CefFrame>,
                                      const CefString&, uint32_t,
                                      CefRefPtr<CefMediaAccessCallback> callback) override {
    callback->Cancel();
    return true;
  }
  bool OnShowPermissionPrompt(CefRefPtr<CefBrowser>, uint64_t, const CefString&, uint32_t,
                              CefRefPtr<CefPermissionPromptCallback> callback) override {
    callback->Continue(CEF_PERMISSION_RESULT_DENY);
    return true;
  }
  bool OnFileDialog(CefRefPtr<CefBrowser>, FileDialogMode, const CefString&, const CefString&,
                    const std::vector<CefString>&, const std::vector<CefString>&,
                    const std::vector<CefString>&, CefRefPtr<CefFileDialogCallback> cb) override {
    cb->Cancel();
    return true;
  }
  bool OnJSDialog(CefRefPtr<CefBrowser>, const CefString&, JSDialogType, const CefString&,
                  const CefString&, CefRefPtr<CefJSDialogCallback>, bool& suppress) override {
    suppress = true;
    return false;
  }
  bool OnBeforeUnloadDialog(CefRefPtr<CefBrowser>, const CefString&, bool,
                            CefRefPtr<CefJSDialogCallback> cb) override {
    cb->Continue(true, CefString());
    return true;
  }

  // Peek first so idle stdin never stalls Chromium. A broken pipe means the parent exited.
  void Execute() override {
    if (!browser_) return;
    HANDLE input = GetStdHandle(STD_INPUT_HANDLE);
    DWORD available = 0;
    if (!PeekNamedPipe(input, nullptr, 0, nullptr, &available, nullptr)) return Close();
    if (available) {
      char bytes[8192];
      DWORD count = 0;
      if (!ReadFile(input, bytes, std::min(available, DWORD{sizeof(bytes)}), &count, nullptr)
          || !count) return Close();
      pending_.append(bytes, count);
      size_t start = 0;
      for (;;) {
        const auto end = pending_.find('\n', start);
        if (end == std::string::npos) break;
        if (end - start > kMaxLine || !Dispatch(pending_.substr(start, end - start))) return Close();
        start = end + 1;
      }
      pending_.erase(0, start);
      if (pending_.size() > kMaxLine) return Close();
    }
    CefPostDelayedTask(TID_UI, this, 8);
  }

 private:
  void Close() {
    if (browser_) browser_->GetHost()->CloseBrowser(true);
  }
  bool Dispatch(const std::string& line) {
    if (!browser_) return false;
    auto host = browser_->GetHost();
    std::istringstream input(line);
    std::string op;
    input >> op;
    int a, b;
    if (op == "CLOSE") return false;
    if (op == "BACK") browser_->GoBack();
    else if (op == "FORWARD") browser_->GoForward();
    else if (op == "RELOAD") browser_->Reload();
    else if (op == "STOP") browser_->StopLoad();
    else if (op == "EXITFULL") host->ExitFullscreen(false);
    else if (op == "VISIBLE" && input >> a) host->WasHidden(a == 0);
    else if (op == "MUTE" && input >> a) host->SetAudioMuted(a != 0);
    else if (op == "FOCUS" && input >> a) host->SetFocus(a != 0);
    else if (op == "NAV") {
      std::string encoded;
      input >> encoded;
      auto bytes = CefBase64Decode(encoded);
      if (!bytes) return true;
      std::string url(bytes->GetSize(), '\0');
      bytes->GetData(url.data(), url.size(), 0);
      if (Allowed(url)) browser_->GetMainFrame()->LoadURL(url);
      else SendText("ERROR", "Only HTTP and HTTPS pages are supported");
    } else if (op == "SIZE" && input >> a >> b && a > 0 && b > 0 &&
               a <= kMaxWidth && b <= kMaxHeight && (a != width_ || b != height_)) {
      width_ = a;
      height_ = b;
      host->WasResized();
    } else if (op == "MOVE" || op == "BUTTON" || op == "WHEEL") {
      CefMouseEvent mouse;
      if (!(input >> mouse.x >> mouse.y)) return true;
      if (op == "MOVE" && input >> mouse.modifiers >> a) host->SendMouseMoveEvent(mouse, a != 0);
      if (op == "WHEEL" && input >> a >> mouse.modifiers) host->SendMouseWheelEvent(mouse, 0, a);
      int clicks;
      if (op == "BUTTON" && input >> a >> b >> clicks >> mouse.modifiers && a >= 0 && a <= 2) {
        const auto button = a == 0 ? MBT_LEFT : a == 1 ? MBT_RIGHT : MBT_MIDDLE;
        host->SendMouseClickEvent(mouse, button, b != 0, std::clamp(clicks, 1, 3));
      }
    } else if (op == "KEY" || op == "CHAR") {
      CefKeyEvent key;
      if (op == "CHAR" && input >> a >> key.modifiers && a >= 0 && a <= 65535) {
        key.type = KEYEVENT_CHAR;
        key.windows_key_code = a;
        key.character = key.unmodified_character = static_cast<char16_t>(a);
        host->SendKeyEvent(key);
      } else if (op == "KEY" && input >> a >> b >> key.modifiers && a > 0 && a <= 255) {
        key.type = b ? KEYEVENT_RAWKEYDOWN : KEYEVENT_KEYUP;
        key.windows_key_code = a;
        const UINT scan = MapVirtualKeyW(a, MAPVK_VK_TO_VSC_EX);
        key.native_key_code = 1 | ((scan & 255) << 16) | ((scan & 0xFF00) ? 1 << 24 : 0)
                              | (b ? 0 : 0xC0000000u);
        host->SendKeyEvent(key);
      }
    }
    return true;
  }

  Frame* const frame_;
  CefRefPtr<CefBrowser> browser_;
  int width_ = 1024, height_ = 640;
  int paintWidth_ = 0, paintHeight_ = 0;
  CefRect popup_;
  std::vector<uint32_t> overlay_;
  std::string pending_;
  IMPLEMENT_REFCOUNTING(Browser);
};

class App final : public CefApp, public CefBrowserProcessHandler {
 public:
  explicit App(Frame* frame) : frame_(frame) {}
  CefRefPtr<CefBrowserProcessHandler> GetBrowserProcessHandler() override { return this; }
  void OnContextInitialized() override {
    CefWindowInfo window;
    window.SetAsWindowless(nullptr);
    window.runtime_style = CEF_RUNTIME_STYLE_ALLOY;
    CefBrowserSettings settings;
    settings.windowless_frame_rate = 30;
    if (!CefBrowserHost::CreateBrowser(window, new Browser(frame_), "about:blank",
                                       settings, nullptr, nullptr)) {
      SendText("ERROR", "Browser creation failed");
      CefQuitMessageLoop();
    }
  }
 private:
  Frame* const frame_;
  IMPLEMENT_REFCOUNTING(App);
};
}  // namespace

CEF_BOOTSTRAP_EXPORT int RunWinMain(HINSTANCE instance, LPWSTR, int, void* sandbox,
                                    cef_version_info_t*) {
  if (!sandbox) return 20;
  CefMainArgs args(instance);
  const int child = CefExecuteProcess(args, nullptr, sandbox);
  if (child >= 0) return child;
  auto command = CefCommandLine::CreateCommandLine();
  command->InitFromString(GetCommandLineW());
  SharedView view;
  auto profile = command->GetSwitchValue("fm-profile");
  if (profile.empty() || !view.Open(command->GetSwitchValue("fm-map").ToWString())) return 21;
  command = nullptr;

  CefSettings settings;
  settings.command_line_args_disabled = true;
  settings.windowless_rendering_enabled = true;
  settings.log_severity = LOGSEVERITY_DISABLE;
  CefString(&settings.root_cache_path) = profile;
  CefString(&settings.cache_path) = profile;
  if (!CefInitialize(args, settings, new App(view.frame), sandbox)) return CefGetExitCode();
  CefRunMessageLoop();
  CefShutdown();
  return 0;
}
