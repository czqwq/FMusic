"""Verify an offline FancyBrowser package and stage only its native dependencies."""

import argparse
import hashlib
import os
from pathlib import Path
import shutil
import struct
import subprocess
import tarfile
import tempfile
import zipfile


SOURCE = Path(__file__).resolve().parent / "electron"
LICENSE = "LICENSE.node-api-headers.txt"
PROBE = """
const [addon, file, platform, arch] = process.argv.slice(1)
if (process.platform !== platform || process.arch !== arch) throw Error('Wrong Electron platform')
const bridge = require(addon)
const required = ['open', 'readCommands', 'publish']
if (platform === 'win32') required.push('publishTexture', 'resetTexture')
for (const name of required) if (typeof bridge[name] !== 'function') throw Error('Missing ' + name)
bridge.open(file)
bridge.publish(2, 1, Buffer.from([1, 2, 3, 4, 5, 6, 7, 8]))
console.log('Electron', process.versions.electron, process.platform, process.arch)
"""


def checksum(file):
    with file.open("rb") as stream:
        return f"{hashlib.file_digest(stream, 'sha256').hexdigest()}  {file.name}\n"


def check_gpu(file, arch):
    dll = file.read_bytes()
    offset = struct.unpack_from("<I", dll, 60)[0]
    machine = {"x64": 0x8664, "arm64": 0xAA64}[arch]
    if dll[:2] != b"MZ" or dll[offset:offset + 6] != struct.pack("<4sH", b"PE\0\0", machine):
        raise ValueError(f"Incorrect DLL architecture for {arch}")
    for method in ("abi", "open", "lock", "unlock", "close"):
        if f"Java_com_Lilith_FMusic_fancy_browser_BrowserGpu_{method}\0".encode() not in dll:
            raise ValueError(f"Missing GPU JNI entry point {method}")


def verify(root, platform, arch, output):
    runtime = root / f"electron-{arch}"
    exe = {"windows": "electron.exe", "linux": "electron", "macos": "Electron.app/Contents/MacOS/Electron"}
    app = runtime / ("app" if platform == "macos" else "resources/app")
    if (runtime / "resources/default_app.asar").exists():
        raise ValueError("Unexpected default Electron app")
    for name in ("LICENSE", "LICENSES.chromium.html", LICENSE):
        if not (runtime / name).stat().st_size:
            raise ValueError(f"Empty license file {name}")
    for name in ("gpu.js", "features.js", "main.js", "package.json"):
        if (app / name).read_bytes() != (SOURCE / name).read_bytes():
            raise ValueError(f"Stale app file {name}")

    frame = root / "probe.frame"
    with frame.open("wb") as stream:
        stream.truncate(64 + 1920 * 1080 * 4)
    target = {"windows": "win32", "linux": "linux", "macos": "darwin"}[platform]
    subprocess.run(
        [runtime / exe[platform], "-e", PROBE, app / "frame.node", frame, target, arch],
        env=dict(os.environ, ELECTRON_RUN_AS_NODE="1"), input=b"", check=True, timeout=30,
    )
    with frame.open("rb") as stream:
        data = stream.read(72)
    if struct.unpack_from("<III", data) != (2, 2, 1) or data[64:] != bytes(range(1, 9)):
        raise ValueError("Incorrect frame header or pixel data")

    files = [app / "frame.node"]
    if platform == "windows":
        check_gpu(app / "FancyGpu.dll", arch)
        files.append(app / "FancyGpu.dll")
    files.append(runtime / LICENSE)
    output.mkdir(parents=True, exist_ok=False)
    for file in files:
        shutil.copyfile(file, output / file.name)
    (output / "SHA256SUMS").write_bytes("".join(map(checksum, files)).encode())


def verify_installer(platform, arch, cache, native):
    """Use the freshly built bridge and the same official archive, without downloading or starting a game."""
    java = SOURCE.parents[2] / "src/main/java/com/Lilith/FMusic/fancy/browser"
    system = {"windows": "win32", "linux": "linux", "macos": "darwin"}[platform]
    archives = list(cache.glob(f"electron-v*-{system}-{arch}.zip"))
    if len(archives) != 1:
        raise ValueError(f"Expected one original Electron ZIP for {platform}-{arch}")
    with tempfile.TemporaryDirectory() as folder:
        classes = Path(folder).resolve()
        resources = classes / "fmusic-browser"
        bridge = resources / f"{platform}-{arch}"
        bridge.mkdir(parents=True)
        for name in ("main.js", "features.js", "gpu.js", "package.json"):
            shutil.copyfile(SOURCE / name, resources / name)
        shutil.copyfile(native / LICENSE, resources / LICENSE)
        shutil.copyfile(native / "frame.node", bridge / "frame.node")
        if platform == "windows":
            shutil.copyfile(native / "FancyGpu.dll", bridge / "FancyGpu.dll")
        subprocess.run(["javac", "--release", "8", "-proc:none", "-encoding", "UTF-8", "-d", classes,
                        java / "BrowserInstaller.java", java / "BrowserProcess.java",
                        SOURCE.parent / "BrowserInstallerSmoke.java"], check=True)
        subprocess.run(["java", f"-Djava.io.tmpdir={classes}", "-cp", classes,
                        "BrowserInstallerSmoke", archives[0].resolve()], check=True, timeout=300)


def main():
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("platform", choices=("linux", "macos", "windows"))
    args.add_argument("arch", choices=("x64", "arm64"))
    args.add_argument("packages", type=Path)
    args.add_argument("output", type=Path)
    args.add_argument("--installer-cache", type=Path, help="Directory with the original Electron ZIP for installer checks")
    options = args.parse_args()
    system = {"windows": "win", "linux": "linux", "macos": "darwin"}[options.platform]
    extension = "zip" if system == "win" else "tar.gz"
    package = options.packages / f"FancyBrowser-Electron-{system}-{options.arch}.{extension}"
    line = checksum(package)
    if package.with_name(package.name + ".sha256").read_text() != line:
        raise ValueError("Runtime package checksum mismatch")
    print(line, end="", flush=True)
    with tempfile.TemporaryDirectory() as folder:
        if extension == "zip":
            with zipfile.ZipFile(package) as archive:
                archive.extractall(folder)
        else:
            with tarfile.open(package, "r:gz") as archive:
                archive.extractall(folder, filter="data")
        verify(Path(folder).resolve(), options.platform, options.arch, options.output)
    if options.installer_cache:
        verify_installer(options.platform, options.arch, options.installer_cache, options.output)


if __name__ == "__main__":
    main()
