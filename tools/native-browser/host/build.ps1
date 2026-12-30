# Windows x64, Visual Studio 2022 Desktop development with C++, CMake 3.24+
[CmdletBinding()]
param(
    [string] $WorkDir = (Join-Path ([System.IO.Path]::GetTempPath()) 'FMusic-browser-build')
)

$ErrorActionPreference = 'Stop'
$WorkDir = [IO.Path]::GetFullPath($WorkDir)
$sdkRoot = Join-Path $WorkDir 'cef-sdk'
$build = Join-Path $WorkDir 'native'
$package = 'cef_binary_156.0.35+gee5e2fa+chromium-156.0.8078.149_windows64'
$digest = 'F6D9C8254B390ADCF5747D3FDF1D09E245A435C0DBB07831D9A46979848195EE'
$sdk = Join-Path $sdkRoot $package
$archive = "$sdk.tar.xz"

New-Item -ItemType Directory -Force -Path $sdkRoot | Out-Null
if (-not (Test-Path -LiteralPath $archive -PathType Leaf)) {
    $url = 'https://cef-builds.spotifycdn.com/' + [uri]::EscapeDataString("$package.tar.xz")
    curl.exe --fail --location --retry 3 --output "$archive.part" $url
    if ($LASTEXITCODE -ne 0) { throw "CEF download failed ($LASTEXITCODE)" }
    if ((Get-FileHash -LiteralPath "$archive.part" -Algorithm SHA256).Hash -ne $digest) {
        throw "Unexpected CEF archive hash for $archive.part"
    }
    Move-Item -LiteralPath "$archive.part" -Destination $archive
} elseif ((Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash -ne $digest) {
    throw "Unexpected CEF archive hash for $archive"
}
if (-not (Test-Path -LiteralPath "$sdk/.extracted-$digest")) {
    Push-Location -LiteralPath $sdkRoot
    try {
        cmake -E tar xf $archive
        if ($LASTEXITCODE -ne 0) { throw 'CEF extraction failed' }
        New-Item -ItemType File -Path "$sdk/.extracted-$digest" | Out-Null
    } finally {
        Pop-Location
    }
}
cmake -S $PSScriptRoot -B $build -G 'Visual Studio 17 2022' -A x64 "-DCEF_ROOT=$($sdk.Replace('\','/'))"
if ($LASTEXITCODE -ne 0) { throw 'CMake configure failed' }
cmake --build $build --config Release --target FancyBrowser
if ($LASTEXITCODE -ne 0) { throw 'Native browser build failed' }
Write-Output (Join-Path $build 'Release\FancyBrowser.exe')
