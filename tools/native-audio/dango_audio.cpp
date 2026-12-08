// SPDX-License-Identifier: GPL-3.0-or-later
// Fancy Music native output: the device callback never attaches to or calls the JVM.
#if defined(_WIN32)
#include <windows.h>
#include <mmdeviceapi.h>
#include <audioclient.h>
#include <functiondiscoverykeys_devpkey.h>
#include <avrt.h>
#include <wrl/client.h>
#endif
#include <jni.h>
#include "RtAudio.h"
#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <codecvt>
#include <cstring>
#include <future>
#include <memory>
#include <locale>
#include <mutex>
#include <stdexcept>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

using Clock = std::chrono::steady_clock;
static_assert(std::atomic<uint64_t>::is_always_lock_free, "Callback counters must be lock-free");
static_assert(std::atomic<float>::is_always_lock_free, "Callback gain must be lock-free");
static thread_local std::string lastError, listResult;
static std::mutex asioMutex;
static std::atomic<bool> asioActive{false};
#if defined(_WIN32)
using Microsoft::WRL::ComPtr;
static void requireHr(HRESULT result, const char* operation) {
    if (FAILED(result)) throw std::runtime_error(std::string(operation) + " (HRESULT " + std::to_string(uint32_t(result)) + ")");
}
static std::string wideUtf8(const wchar_t* value, int length = -1) {
    if (!value) return {};
    int size = WideCharToMultiByte(CP_UTF8, 0, value, length, nullptr, 0, nullptr, nullptr);
    if (!size) return {};
    std::string result(size, '\0');
    WideCharToMultiByte(CP_UTF8, 0, value, length, result.data(), size, nullptr, nullptr);
    if (length == -1) result.pop_back();
    return result;
}
static std::string deviceName(IMMDevice* device) {
    ComPtr<IPropertyStore> properties;
    requireHr(device->OpenPropertyStore(STGM_READ, &properties), "Read audio device properties");
    PROPVARIANT value;
    PropVariantInit(&value);
    auto hr = properties->GetValue(PKEY_Device_FriendlyName, &value);
    std::string name = SUCCEEDED(hr) && value.vt == VT_LPWSTR ? wideUtf8(value.pwszVal) : "";
    PropVariantClear(&value);
    requireHr(hr, "Read audio device name");
    return name;
}
static ComPtr<IMMDeviceEnumerator> deviceEnumerator() {
    ComPtr<IMMDeviceEnumerator> result;
    requireHr(CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL, IID_PPV_ARGS(&result)), "Create audio enumerator");
    return result;
}
static std::string wasapiDevices() {
    auto enumerator = deviceEnumerator();
    ComPtr<IMMDeviceCollection> devices;
    requireHr(enumerator->EnumAudioEndpoints(eRender, DEVICE_STATE_ACTIVE, &devices), "Enumerate WASAPI devices");
    UINT count = 0;
    requireHr(devices->GetCount(&count), "Count WASAPI devices");
    std::string result;
    for (UINT i = 0; i < count; ++i) {
        ComPtr<IMMDevice> device;
        requireHr(devices->Item(i, &device), "Read WASAPI device");
        result += deviceName(device.Get()) + "\n";
    }
    return result;
}
// Listing ASIO must not instantiate a third-party driver just to display Settings.
static std::string registeredAsioDevices() {
    HKEY key;
    if (RegOpenKeyExA(HKEY_LOCAL_MACHINE, "SOFTWARE\\ASIO", 0, KEY_READ, &key) != ERROR_SUCCESS) return {};
    std::string result;
    for (DWORD i = 0;; ++i) {
        char name[256]; DWORD length = sizeof(name);
        auto error = RegEnumKeyExA(key, i, name, &length, nullptr, nullptr, nullptr, nullptr);
        if (error == ERROR_NO_MORE_ITEMS) break;
        if (error != ERROR_SUCCESS) continue;
        char description[256]; DWORD bytes = sizeof(description);
        if (RegGetValueA(key, name, "Description", RRF_RT_REG_SZ, nullptr, description, &bytes) == ERROR_SUCCESS)
            result += std::string(description) + "\n";
        else result += std::string(name, length) + "\n";
    }
    RegCloseKey(key);
    return result;
}
#endif
static RtAudio::Api api(int mode) {
#if defined(_WIN32)
    if (mode == 3) return RtAudio::WINDOWS_DS;
    if (mode == 4) return RtAudio::WINDOWS_WASAPI;
    if (mode == 5) return RtAudio::WINDOWS_ASIO;
#elif defined(__APPLE__)
    if (mode == 6) return RtAudio::MACOSX_CORE;
#elif defined(__linux__)
    if (mode == 6) return RtAudio::LINUX_ALSA;
#endif
    throw std::invalid_argument("Unsupported native audio mode");
}
static std::string deviceList(RtAudio& audio) {
    std::string result;
    for (auto id : audio.getDeviceIds()) {
        auto info = audio.getDeviceInfo(id);
        if (info.outputChannels) {
            auto name = info.name;
            std::replace(name.begin(), name.end(), '\n', ' ');
            result += name + "\n";
        }
    }
    return result;
}

struct Stream {
    unsigned rate, channels, capacity, prefill, callbackFrames = 0;
    std::vector<int16_t> ring;
    alignas(64) std::atomic<uint64_t> read{0};
    alignas(64) std::atomic<uint64_t> written{0};
    std::atomic<uint64_t> consumed{0}, underruns{0}, callbacks{0}, deviceXruns{0}, starts{0};
    std::atomic<bool> running{false}, closing{false}, failed{false}, draining{false};
    std::atomic<bool> callbackActive{false}, priming{true};
    std::atomic<float> gain{1.f};
    std::thread owner;
    std::promise<void> ready;
    std::mutex wakeMutex;
    std::mutex producerMutex;
    std::mutex controlMutex;
    std::condition_variable wake;
    std::atomic<long> latency{0};
    bool reportsDeviceXruns = true;
    Stream(unsigned sampleRate, unsigned channelCount, unsigned bufferMs)
        : rate(sampleRate), channels(channelCount), capacity(sampleRate * bufferMs / 1000),
          prefill(std::min(capacity / 2, sampleRate / 10)), ring(size_t(capacity) * channelCount) {}
    ~Stream() { close(); }
    void close() {
        closing.store(true, std::memory_order_release);
        wake.notify_all();
        if (owner.joinable()) owner.join();
    }
    static int callback(void* output, void*, unsigned count, double, RtAudioStreamStatus status, void* data) noexcept {
        auto& self = *static_cast<Stream*>(data);
        self.callbackActive.store(true, std::memory_order_seq_cst);
        auto* samples = static_cast<int16_t*>(output);
        std::memset(samples, 0, size_t(count) * self.channels * sizeof(int16_t));
        self.callbacks.fetch_add(1, std::memory_order_relaxed);
        if (status) self.deviceXruns.fetch_add(1, std::memory_order_relaxed);
        if (self.running.load(std::memory_order_seq_cst) && !self.closing.load(std::memory_order_relaxed)) {
            auto rd = self.read.load(std::memory_order_relaxed);
            auto wr = self.written.load(std::memory_order_acquire);
            auto available = wr - rd;
            bool priming = self.priming.load(std::memory_order_relaxed);
            if (!priming || available >= self.prefill || (available && self.draining.load(std::memory_order_relaxed))) {
                if (priming) self.starts.fetch_add(1, std::memory_order_relaxed);
                self.priming.store(false, std::memory_order_relaxed);
                auto frames = unsigned(std::min<uint64_t>(available, count));
                float volume = self.gain.load(std::memory_order_relaxed);
                auto first = std::min<uint64_t>(frames, self.capacity - rd % self.capacity);
                auto copy = [volume](int16_t* dst, const int16_t* src, size_t count) {
                    if (volume == 1.f) std::memcpy(dst, src, count * sizeof(int16_t));
                    else if (volume != 0.f) for (size_t i = 0; i < count; ++i) dst[i] = int16_t(src[i] * volume);
                };
                copy(samples, self.ring.data() + rd % self.capacity * self.channels, size_t(first) * self.channels);
                copy(samples + first * self.channels, self.ring.data(), size_t(frames - first) * self.channels);
                self.read.store(rd + frames, std::memory_order_release);
                self.consumed.fetch_add(frames, std::memory_order_relaxed);
                if (frames < count && !self.draining.load(std::memory_order_relaxed)) {
                    self.underruns.fetch_add(1, std::memory_order_relaxed);
                    self.priming.store(true, std::memory_order_relaxed);
                }
            }
        }
        self.callbackActive.store(false, std::memory_order_seq_cst);
        return 0;
    }
    void pause() {
        running.store(false, std::memory_order_seq_cst);
        while (callbackActive.load(std::memory_order_seq_cst)) std::this_thread::yield();
    }
#if defined(_WIN32)
    void wasapiOpen(const std::string& name) {
        reportsDeviceXruns = false; // IAudioRenderClient provides no equivalent output-xrun counter.
        auto enumerator = deviceEnumerator();
        ComPtr<IMMDevice> device;
        if (name.empty()) requireHr(enumerator->GetDefaultAudioEndpoint(eRender, eConsole, &device), "Find default WASAPI device");
        else {
            ComPtr<IMMDeviceCollection> devices;
            requireHr(enumerator->EnumAudioEndpoints(eRender, DEVICE_STATE_ACTIVE, &devices), "Find WASAPI device");
            UINT count = 0; devices->GetCount(&count);
            for (UINT i = 0; i < count; ++i) {
                ComPtr<IMMDevice> candidate;
                if (SUCCEEDED(devices->Item(i, &candidate)) && deviceName(candidate.Get()) == name) { device = candidate; break; }
            }
            if (!device) throw std::runtime_error("Selected WASAPI device is unavailable");
        }
        ComPtr<IAudioClient> client;
        requireHr(device->Activate(__uuidof(IAudioClient), CLSCTX_ALL, nullptr, &client), "Activate WASAPI device");
        WAVEFORMATEX format{};
        format.wFormatTag = WAVE_FORMAT_PCM; format.nChannels = WORD(channels); format.nSamplesPerSec = rate;
        format.wBitsPerSample = 16; format.nBlockAlign = WORD(channels * 2); format.nAvgBytesPerSec = rate * format.nBlockAlign;
        // Windows converts to the endpoint mix format, without per-block Media Foundation allocations here.
        requireHr(client->Initialize(AUDCLNT_SHAREMODE_SHARED,
            AUDCLNT_STREAMFLAGS_EVENTCALLBACK | AUDCLNT_STREAMFLAGS_AUTOCONVERTPCM | AUDCLNT_STREAMFLAGS_SRC_DEFAULT_QUALITY,
            0, 0, &format, nullptr), "Initialize WASAPI stream");
        UINT bufferFrames = 0;
        requireHr(client->GetBufferSize(&bufferFrames), "Get WASAPI buffer size");
        callbackFrames = bufferFrames;
        REFERENCE_TIME delay = 0;
        requireHr(client->GetStreamLatency(&delay), "Get WASAPI latency");
        latency.store(std::max<long>(bufferFrames, long(delay * rate / 10000000)));
        ComPtr<IAudioRenderClient> render;
        requireHr(client->GetService(IID_PPV_ARGS(&render)), "Get WASAPI render service");
        HANDLE event = CreateEventW(nullptr, FALSE, FALSE, nullptr);
        if (!event) throw std::runtime_error("Cannot create WASAPI event");
        struct EventGuard { HANDLE event; ~EventGuard() { CloseHandle(event); } } guard{event};
        requireHr(client->SetEventHandle(event), "Set WASAPI event");
        DWORD taskIndex = 0;
        HANDLE priority = AvSetMmThreadCharacteristicsW(L"Audio", &taskIndex);
        struct PriorityGuard { HANDLE handle; ~PriorityGuard() { if (handle) AvRevertMmThreadCharacteristics(handle); } } priorityGuard{priority};
        requireHr(client->Start(), "Start WASAPI stream");
        ready.set_value();
        auto lastEvent = Clock::now();
        while (!closing.load(std::memory_order_acquire)) {
            auto wait = WaitForSingleObject(event, 100);
            if (wait == WAIT_TIMEOUT) {
                // Some disconnected drivers stop signalling instead of returning an HRESULT.
                if (Clock::now() - lastEvent > std::chrono::seconds(2)) { failed.store(true); break; }
                continue;
            }
            if (wait != WAIT_OBJECT_0) { failed.store(true); break; }
            lastEvent = Clock::now();
            UINT padding = 0;
            if (FAILED(client->GetCurrentPadding(&padding))) { failed.store(true); break; }
            UINT frames = bufferFrames - std::min(padding, bufferFrames);
            if (!frames) continue;
            BYTE* output = nullptr;
            if (FAILED(render->GetBuffer(frames, &output))) { failed.store(true); break; }
            callback(output, nullptr, frames, 0, 0, this);
            if (FAILED(render->ReleaseBuffer(frames, 0))) { failed.store(true); break; }
        }
        client->Stop();
    }
#endif
    void open(int mode, std::string device) {
        auto result = ready.get_future();
        owner = std::thread([this, mode, device] {
            bool initialized = false, asioClaimed = false;
            try {
#if defined(_WIN32)
                auto hr = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
                initialized = SUCCEEDED(hr);
                if (FAILED(hr)) throw std::runtime_error("Audio COM initialization failed");
                if (mode == 4) {
                    wasapiOpen(device);
                    CoUninitialize();
                    return;
                }
                if (mode == 5) {
                    std::lock_guard<std::mutex> guard(asioMutex);
                    if (asioActive.exchange(true)) throw std::runtime_error("An ASIO stream is already open");
                    asioClaimed = true;
                }
#endif
                RtAudio audio(api(mode));
                audio.setErrorCallback([this](RtAudioErrorType type, const std::string&) {
                    // This callback can run on a device thread: no allocation, locks, JNI or logging.
                    if (type != RTAUDIO_WARNING) failed.store(true, std::memory_order_release);
                });
                auto ids = audio.getDeviceIds();
                unsigned selected = audio.getDefaultOutputDevice();
                bool found = device.empty();
                for (auto id : ids) {
                    auto info = audio.getDeviceInfo(id);
                    if (info.name == device && info.outputChannels >= channels) { selected = id; found = true; break; }
                }
                if (!found) throw std::runtime_error("Selected native audio device is unavailable");
                RtAudio::StreamParameters params;
                params.deviceId = selected; params.nChannels = channels;
                RtAudio::StreamOptions options;
                options.flags = RTAUDIO_SCHEDULE_REALTIME;
                options.priority = 1;
                options.numberOfBuffers = mode == 3 ? 4 : 2;
                options.streamName = "Fancy Music";
                callbackFrames = mode == 3 ? 1024 : 256;
                auto err = audio.openStream(&params, nullptr, RTAUDIO_SINT16, rate, &callbackFrames, callback, this, &options);
                if (err != RTAUDIO_NO_ERROR) throw std::runtime_error("Cannot open native audio stream: " + audio.getErrorText());
                // DirectSound does not expose latency via RtAudio; use its configured native ring bound.
                latency.store(mode == 3 ? callbackFrames * options.numberOfBuffers : audio.getStreamLatency());
                if (audio.startStream() != RTAUDIO_NO_ERROR) throw std::runtime_error("Cannot start native audio stream: " + audio.getErrorText());
                ready.set_value();
                {
                    std::unique_lock<std::mutex> guard(wakeMutex);
                    wake.wait(guard, [this] { return closing.load(); });
                }
                audio.abortStream();
                audio.closeStream();
            } catch (...) {
                failed.store(true, std::memory_order_release);
                try { ready.set_exception(std::current_exception()); } catch (...) {}
            }
            if (asioClaimed) { std::lock_guard<std::mutex> guard(asioMutex); asioActive.store(false); }
#if defined(_WIN32)
            if (initialized) CoUninitialize();
#endif
        });
        result.get();
    }
};

static std::mutex handlesMutex;
static std::unordered_map<uint64_t, std::shared_ptr<Stream>> handles;
static std::atomic<uint64_t> nextHandle{1};
static std::shared_ptr<Stream> get(uint64_t handle) {
    std::lock_guard<std::mutex> lock(handlesMutex);
    auto it = handles.find(handle);
    if (it == handles.end()) throw std::runtime_error("Native audio output is closed");
    return it->second;
}
#if defined(_WIN32)
#define DA extern "C" __declspec(dllexport)
#else
#define DA extern "C" __attribute__((visibility("default")))
#endif
DA const char* da_error() { return lastError.c_str(); }
DA const char* da_devices(int mode) {
    try {
#if defined(_WIN32)
        if (mode == 5) { listResult = registeredAsioDevices(); return listResult.c_str(); }
#endif
        listResult = std::async(std::launch::async, [mode] {
#if defined(_WIN32)
            auto hr = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
            if (FAILED(hr)) throw std::runtime_error("Audio COM initialization failed");
            std::string result;
            try { if (mode == 4) result = wasapiDevices(); else { RtAudio audio(api(mode)); result = deviceList(audio); } }
            catch (...) { CoUninitialize(); throw; }
            CoUninitialize();
            return result;
#else
            RtAudio audio(api(mode));
            return deviceList(audio);
#endif
        }).get();
        return listResult.c_str();
    } catch (const std::exception& e) { lastError = e.what(); return nullptr; }
}
DA uint64_t da_open(int mode, const char* device, int rate, int channels, int bufferMs) {
    try {
        if (rate < 8000 || rate > 384000 || channels < 1 || channels > 2 || bufferMs < 50 || bufferMs > 5000)
            throw std::invalid_argument("Invalid native PCM format/buffer");
        auto stream = std::make_shared<Stream>(rate, channels, bufferMs);
        stream->open(mode, device ? device : "");
        auto handle = nextHandle.fetch_add(1);
        std::lock_guard<std::mutex> lock(handlesMutex);
        handles.emplace(handle, stream);
        return handle;
    } catch (const std::exception& e) { lastError = e.what(); return 0; }
}
DA int da_write(uint64_t handle, const void* pcm, int bytes) {
    try {
        auto s = get(handle);
        std::lock_guard<std::mutex> producer(s->producerMutex);
        if (s->failed.load() || s->closing.load()) throw std::runtime_error("Native audio device disconnected");
        if (!pcm || bytes < 0 || bytes % (s->channels * 2)) throw std::invalid_argument("Invalid PCM block");
        auto wr = s->written.load(std::memory_order_relaxed);
        auto rd = s->read.load(std::memory_order_acquire);
        auto frames = std::min<uint64_t>(bytes / (s->channels * 2), s->capacity - (wr - rd));
        auto first = std::min<uint64_t>(frames, s->capacity - wr % s->capacity);
        auto frameBytes = s->channels * 2;
        std::memcpy(s->ring.data() + wr % s->capacity * s->channels, pcm, size_t(first) * frameBytes);
        if (first < frames) std::memcpy(s->ring.data(), static_cast<const char*>(pcm) + first * frameBytes, size_t(frames - first) * frameBytes);
        s->written.store(wr + frames, std::memory_order_release);
        return int(frames * frameBytes);
    } catch (const std::exception& e) { lastError = e.what(); return -1; }
}
// Commands are control-plane only; they never run in or lock the audio callback.
DA int da_control(uint64_t handle, int command, float value) {
    try {
        auto s = get(handle);
        std::lock_guard<std::mutex> controls(s->controlMutex);
        switch (command) {
            case 1: s->running.store(true, std::memory_order_seq_cst); break;
            case 2: s->pause(); break;
            case 3: {
                std::lock_guard<std::mutex> producer(s->producerMutex);
                bool resume = s->running.load(); s->pause();
                s->read.store(0); s->written.store(0); s->consumed.store(0);
                s->priming.store(true); s->draining.store(false);
                s->running.store(resume); break;
            }
            case 4: s->gain.store(std::max(0.f, std::min(1.f, value))); break;
            case 5: s->draining.store(true); break;
            default: throw std::invalid_argument("Unknown audio command");
        }
        return 0;
    } catch (const std::exception& e) { lastError = e.what(); return -1; }
}
DA int da_stats(uint64_t handle, int64_t* values) {
    try {
        auto s = get(handle);
        std::lock_guard<std::mutex> producer(s->producerMutex);
        values[0] = int64_t(s->consumed.load() * 1000000 / s->rate);
        auto rd = s->read.load(std::memory_order_acquire);
        values[1] = int64_t(s->written.load(std::memory_order_acquire) - rd);
        values[2] = s->underruns.load(); values[3] = s->reportsDeviceXruns ? int64_t(s->deviceXruns.load()) : -1;
        values[4] = s->callbacks.load(); values[5] = s->latency.load();
        values[6] = s->callbackFrames; values[7] = s->failed.load() || s->closing.load();
        values[8] = s->starts.load();
        return 0;
    } catch (const std::exception& e) { lastError = e.what(); return -1; }
}
DA void da_close(uint64_t handle) {
    std::shared_ptr<Stream> s;
    { std::lock_guard<std::mutex> lock(handlesMutex); auto it = handles.find(handle);
      if (it == handles.end()) return; s = it->second; handles.erase(it); }
    s->close();
}

static void checkJni(JNIEnv* env, bool failed) {
    if (failed) env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), da_error());
}
static std::string utf8(JNIEnv* env, jstring value) {
    if (!value) return {};
    auto* chars = env->GetStringChars(value, nullptr);
    if (!chars) return {};
    auto size = env->GetStringLength(value);
    std::string result;
    try {
        std::wstring_convert<std::codecvt_utf8_utf16<char16_t>, char16_t> converter;
        result = converter.to_bytes(reinterpret_cast<const char16_t*>(chars), reinterpret_cast<const char16_t*>(chars) + size);
    } catch (...) {
        env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), "Invalid UTF-16 audio device name");
    }
    env->ReleaseStringChars(value, chars);
    return result;
}
static jstring javaString(JNIEnv* env, const char* value) {
    try {
        std::wstring_convert<std::codecvt_utf8_utf16<char16_t>, char16_t> converter;
        auto text = converter.from_bytes(value);
        return env->NewString(reinterpret_cast<const jchar*>(text.data()), jsize(text.size()));
    } catch (...) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "Invalid UTF-8 audio device name");
        return nullptr;
    }
}
#define JNI_NAME(name) Java_com_Lilith_FMusic_dango_audio_JniAudio_##name
extern "C" JNIEXPORT jint JNICALL JNI_NAME(version)(JNIEnv*, jclass) { return 1; }
extern "C" JNIEXPORT jstring JNICALL JNI_NAME(devices)(JNIEnv* env, jclass, jint mode) {
    auto result = da_devices(mode); checkJni(env, !result); return result ? javaString(env, result) : nullptr;
}
extern "C" JNIEXPORT jlong JNICALL JNI_NAME(open)(JNIEnv* env, jclass, jint mode, jstring device, jint rate, jint channels, jint buffer) {
    auto name = utf8(env, device);
    if (env->ExceptionCheck()) return 0;
    auto result = da_open(mode, name.c_str(), rate, channels, buffer); checkJni(env, !result); return result;
}
extern "C" JNIEXPORT jint JNICALL JNI_NAME(write)(JNIEnv* env, jclass, jlong handle, jobject buffer, jint bytes) {
    void* pcm = env->GetDirectBufferAddress(buffer);
    if (!pcm || bytes < 0 || env->GetDirectBufferCapacity(buffer) < bytes) {
        env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), "Invalid direct PCM buffer"); return 0;
    }
    int result = da_write(handle, pcm, bytes); checkJni(env, result < 0); return result;
}
extern "C" JNIEXPORT void JNICALL JNI_NAME(control)(JNIEnv* env, jclass, jlong handle, jint command, jfloat value) {
    checkJni(env, da_control(handle, command, value) < 0);
}
extern "C" JNIEXPORT void JNICALL JNI_NAME(stats)(JNIEnv* env, jclass, jlong handle, jlongArray output) {
    if (env->GetArrayLength(output) < 9) { env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), "Invalid status buffer"); return; }
    int64_t values[9]; int result = da_stats(handle, values); checkJni(env, result < 0);
    if (result == 0) env->SetLongArrayRegion(output, 0, 9, reinterpret_cast<jlong*>(values));
}
extern "C" JNIEXPORT void JNICALL JNI_NAME(close)(JNIEnv*, jclass, jlong handle) { da_close(handle); }
