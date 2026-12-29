# Fancy Music native callback audio

Windows, Linux and macOS (x86-64 / ARM64), Java 8-compatible JNI ABI. Pre-distributed libraries for all six targets are stored under
`src/main/resources/assets/fmusicdango/native/<platform>/`, following
MC-MMD-rust-1.7.10's pre-distributed native-resource approach. Normal mod builds include these
existing resources on every build host; they do not invoke CMake or native toolchains, rebuild
the libraries, or copy them from `build/native-audio`. End users and ordinary mod builders need
no native compiler or SDK.
Native license notices are also pre-distributed in `src/main/resources/META-INF/licenses`.
Libraries from other platforms use the same layout, with a platform directory and the
system's `.dll` / `.so` / `.dylib` filename as listed below.

Optional developer tasks live in `gradle/native-audio.gradle`; the main build only applies
that script. Use the repository's local wrapper with the machine's existing Gradle cache
and obtain build authorization before running compilation:

```powershell
# Compile only; the distributed DLL remains a separately maintained resource.
.\gradlew.bat --offline -g D:\gradle_cache buildNativeAudio -PnativeCmake=<cmake.exe>
# Explicitly compile and replace the pre-distributed DLL after native source changes.
.\gradlew.bat --offline -g D:\gradle_cache updateNativeAudio -PnativeCmake=<cmake.exe>
```

Windows requires MSVC (x64 or ARM64); Linux requires a C++17 compiler and ALSA development
headers; macOS requires Xcode command-line tools. All need a JDK with JNI headers. CMake is
resolved from PATH by default, or supplied with `-PnativeCmake=<cmake.exe>`; no machine-specific
toolchain path is embedded in the build. The checked-in DLL has SHA-256
`59253b94655140f0688a4a87637043e1e06b8ffbeff85bcff7d066bedfa5bc3e` (ABI 1, Windows x64).
See `prebuilt-manifest.json` for the source run, commit and all six file hashes.
The Java/OpenAL compatibility path remains available if loading the DLL fails; ASIO requires
the native library. Keep source changes and the distributed binary in sync when releasing.
`check_callback.py` exercises the pre-distributed resource DLL directly, so native callback
checks also work without any local CMake build output.

## Manual multi-platform workflow

Following `YSMU-Native/.github/workflows/native-build.yml`, Actions → **Native audio build** →
**Run workflow** builds all six targets. It only has `workflow_dispatch`: no push, PR, or tag
trigger. Every target uses its own hosted runner and a matching native Java 25 runtime.
The checked-in Gradle wrapper invokes `verifyNativeAudio`; normal mod builds still use
pre-distributed resources and have no native-build dependency.

| Platform | Runner | Artifact filename | Resource filename |
| --- | --- | --- | --- |
| `windows-x86_64` | `windows-2022` | `dango_audio-windows-x86_64.dll` | `dango_audio.dll` |
| `windows-aarch64` | `windows-11-arm` | `dango_audio-windows-aarch64.dll` | `dango_audio.dll` |
| `linux-x86_64` | `ubuntu-22.04` | `libdango_audio-linux-x86_64.so` | `libdango_audio.so` |
| `linux-aarch64` | `ubuntu-22.04-arm` | `libdango_audio-linux-aarch64.so` | `libdango_audio.so` |
| `macos-x86_64` | `macos-26-intel` | `libdango_audio-macos-x86_64.dylib` | `libdango_audio.dylib` |
| `macos-aarch64` | `macos-26` | `libdango_audio-macos-aarch64.dylib` | `libdango_audio.dylib` |

Each platform uploads one raw library (`upload-artifact@v7`, `archive: false`) for 90 days.
Its Actions summary includes SHA-256 and the destination. Use `gh api` with the artifact
ID to download each raw library. For example, PowerShell 7.4 or later preserves the bytes
when redirecting the command's output:

```powershell
gh api repos/czqwq/FMusic/actions/artifacts/18169350145/zip > dango_audio-windows-x86_64.dll
```

Verify the checksum and architecture, then rename the library to the resource filename and
place it in `src/main/resources/assets/fmusicdango/native/<platform>/`. The six checked-in
libraries come from source commit `f3f182642d60770609267dc75b5badfb211cf6dd`, where all six
platform build and JNI checks succeeded. The downloaded hashes and architectures were
verified before installation. [Run 52576348126](https://github.com/czqwq/FMusic/actions/runs/52576348126)
The file-level provenance is recorded in `prebuilt-manifest.json`.

CI loads each library and calls all seven native methods of
`com.Lilith.FMusic.fancy.audio.JniAudio`. It checks ABI 1 and device enumeration, then uses
an invalid sample rate and invalid handles to exercise the remaining entry points without
opening a stream. An empty device list or an unavailable audio service is allowed. A missing
JNI symbol or incorrect exception fails the build. These checks do not test physical playback.
The library filenames and resource domain are independent of the Java package name.

Windows exposes DirectSound, WASAPI and ASIO. Native-system mode (value 6) selects ALSA on
Linux and CoreAudio on macOS.
The loader selects by the current JVM's OS/architecture, including `arm64`/`aarch64` aliases.
Windows-only modes are disabled in the Linux/macOS selector. Missing or unloadable files
leave Java Sound and game audio available. Linux artifacts are built on Ubuntu 22.04 and
depend on the host ALSA library; older glibc hosts need separate compatibility validation.
The macOS deployment target is 11.0. Physical playback on these additional platforms remains
unverified until tested on their actual devices.

The device callback reads an SPSC ring in native memory. It never enters the JVM, allocates,
logs, waits for Java, or locks. Producer writes use a reusable direct ByteBuffer and a bounded
native copy; only a full ring applies backpressure. Native device/COM lifetime belongs to one
dedicated thread. ASIO's global driver state permits one ASIO stream at a time.

The existing 200–2000 ms audio-buffer setting controls reserve, independently of device callback
size (requested 256 frames for ASIO, 1024 for DirectSound; actual size is negotiated).
WASAPI uses the Windows shared event-driven render buffer directly and lets Windows convert
the source PCM format to the endpoint mix format. Its render loop allocates no buffers per block.
Startup/recovery prefill is at most 100 ms. Java pauses shorter than the queued reserve can be
absorbed; an indefinitely stopped decoder cannot be made continuous by JNI. The status API
separately reports ring underruns and device xruns (WASAPI has no equivalent xrun counter,
so its device-xrun value is -1, meaning unavailable). Pause is applied at the native callback
boundary; queued hardware audio can persist for the device latency. The position counter is
PCM consumed by the callback, before that hardware latency. The player subtracts the device
latency (a conservative configured-ring estimate for DirectSound) for lyric/progress timing.
Drain waits the final device period and then exposes the exact final frame count.
ASIO lists registered drivers without opening them; selecting one opens the driver's first
one/two output channels. The driver must support the track's sample rate and channel count.

Third-party sources are pinned and included for reproducible builds:

* RtAudio 6.0.1: <https://github.com/thestk/rtaudio/tree/6.0.1>, MIT-style license in
  `vendor/rtaudio/LICENSE`. Downloaded GitHub zip SHA-256:
  `520ebe7f260112aab5ed62686d7ebc3db379b45faf0b43d32a251f0a3ad0a755`.
  Local changes: omit the non-MSVC thiscall shim and require MSVC; connect the ASIO SDK 2.3.4
  global driver-manager pointer; own DirectSound enumeration GUIDs beyond the callback;
  compile its device enumeration with Unicode. RtAudio is used for DirectSound, ASIO, ALSA
  and CoreAudio.
* Steinberg ASIO SDK 2.3.4 (2025-10-15):
  <https://download.steinberg.net/sdk_downloads/ASIO-SDK_2.3.4_2025-10-15.zip>, SHA-256
  `d5ebf0c20dd2c5f43771fd0c1418f4b361bf52434ee670097cfa6b3a335e2eca`.
  The selected SDK files are copied unchanged. This project uses the GPLv3 option for
  the common interface/implementation; host helpers retain their embedded BSD-style notices.
  See `vendor/asio/LICENSE.txt` and each source header. Official license explanation:
  <https://www.steinberg.net/developers/asiosdk-open/>.

The bridge is GPL-3.0-or-later, distributed alongside the project's AGPL/GPL components.
JNI is not a license exception: shipping only a DLL inside the runtime JAR does not remove
the corresponding-source obligations. This repository retains the bridge and dependency
sources; source releases must include `tools/native-audio`, not just Java/Kotlin sources.
No ASIO driver or driver installer is bundled; the user selects an installed ASIO device.

Validation on 2026-12-06: the actual Minecraft `audio-output` capture passed five menu
screenshots and both DirectSound/WASAPI JNI playback checks, including explicit Java GC,
250 ms producer stalls, 4 s of tiny PCM writes, pause/resume, 1 ms tails, and flushing a
paused full queue while its producer is blocked. The independent `check_callback.py`
also passed 350 ms producer stalls and intentional underrun recovery for both backends.
See `tmp/fmusic-captures/jni-audio/fmusic-1834350953668069942/capture.tsv` and
`tmp/native-callback-check-48000.json` in the validation workspace.

ASIO enumeration found Voicemeeter Virtual ASIO. Its 44.1 kHz clock rejected the 48 kHz
stream with ASE_NoClock, recorded as UNAVAILABLE rather than PASS. At 44.1 kHz the stream
opened but its callback progress did not meet the real-time continuity check; the external
Voicemeeter engine was not running. Real ASIO output/latency needs a running compatible
driver/engine and remains unverified on this machine. No driver or global routing settings
were changed to force that check to pass.
