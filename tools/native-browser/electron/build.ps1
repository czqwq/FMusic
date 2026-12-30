[CmdletBinding()]
param(
    [string] $WorkDir = (Join-Path ([System.IO.Path]::GetTempPath()) 'FMusic-browser-build'),
    [switch] $Package,
    [switch] $Bundle,
    [string] $OutputDir = (Join-Path $PSScriptRoot '../../../build/browser'),
    [ValidateSet('x64', 'arm64')]
    [string] $Architecture = 'x64'
)
$ErrorActionPreference = 'Stop'
$WorkDir = [IO.Path]::GetFullPath($WorkDir)
New-Item -ItemType Directory -Force -Path $WorkDir | Out-Null
function Get-VerifiedArchive([string]$File, [string]$Url, [string]$Hash) {
    $path = Join-Path $WorkDir $File
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
        curl.exe --fail --location --retry 2 --output "$path.part" $Url
        if ($LASTEXITCODE -ne 0) { throw "Download failed: $File" }
        if ((Get-FileHash -LiteralPath "$path.part").Hash -ne $Hash) { throw "Bad SHA256: $File" }
        Move-Item -LiteralPath "$path.part" -Destination $path
    } elseif ((Get-FileHash -LiteralPath $path).Hash -ne $Hash) {
        throw "Bad SHA256: $File"
    }
    return $path
}

$version = '45.8.2'
$Architecture = $Architecture.ToLowerInvariant()
$name = "electron-v$version-win32-$Architecture.zip"
# Pinned to the SHA-256 from the official electron npm package checksums.json.
$hashes = @{
    x64 = '995589212D0DACEB6E37E828DCC565765C343ABA9BF2B7ACBC4F912C8B1BE3B3'
    arm64 = '5D12016A128E277D8F765DACCD6102CEAE349F526B6F77879FB7B75FE8A55E94'
}
$archive = Get-VerifiedArchive $name "https://github.com/electron/electron/releases/download/v$version/$name" $hashes[$Architecture]
$headers = Get-VerifiedArchive 'node-api-headers-1.9.0.tgz' 'https://registry.npmjs.org/node-api-headers/-/node-api-headers-1.9.0.tgz' '6CBFAC49542194AE2C8F1DEE5FA2DC00D66BEC9CBF3B59E3A4E5F16D14EB0D19'
$build = Join-Path $WorkDir "electron-native-$Architecture"
New-Item -ItemType Directory -Force -Path $build | Out-Null
tar.exe -xf $headers -C $build
if ($LASTEXITCODE -ne 0) { throw 'Header extraction failed' }
$platform = if ($Architecture -eq 'arm64') { 'ARM64' } else { 'x64' }
$generator = 'Visual Studio 17 2022'
$vswhere = "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe"
if ((Test-Path -LiteralPath $vswhere) -and
    ((& $vswhere -products '*' -latest -property installationVersion) -like '18.*')) {
    $generator = 'Visual Studio 18 2026'
}
cmake -S $PSScriptRoot -B $build -G $generator -A $platform "-DNAPI=$($build.Replace('\','/'))/package"
if ($LASTEXITCODE -ne 0) { throw 'CMake configure failed' }
cmake --build $build --config Release --target frame
if ($LASTEXITCODE -ne 0) { throw 'Frame module build failed' }

# Always stage from a clean archive. Never include a profile or extra local scripts.
$stage = Join-Path $WorkDir ("stage-" + [guid]::NewGuid().ToString('N'))
$runtime = Join-Path $stage "electron-$Architecture"
$app = Join-Path $runtime 'resources/app'
New-Item -ItemType Directory -Force -Path $app | Out-Null
tar.exe -xf $archive -C $runtime --exclude=resources/default_app.asar
if ($LASTEXITCODE -ne 0) { throw 'Electron extraction failed' }
Copy-Item -LiteralPath "$PSScriptRoot/main.js","$PSScriptRoot/gpu.js","$PSScriptRoot/features.js","$PSScriptRoot/package.json","$build/Release/frame.node","$build/Release/FancyGpu.dll" -Destination $app
Copy-Item -LiteralPath "$build/package/LICENSE" -Destination "$runtime/LICENSE.node-api-headers.txt"
if ($Bundle) {
    $bundleDir = Join-Path $PSScriptRoot "windows-$Architecture"
    New-Item -ItemType Directory -Force -Path $bundleDir | Out-Null
    Copy-Item -LiteralPath "$app/frame.node","$app/FancyGpu.dll","$runtime/LICENSE.node-api-headers.txt" -Destination $bundleDir -Force
    $sums = foreach ($file in 'frame.node','FancyGpu.dll','LICENSE.node-api-headers.txt') {
        (Get-FileHash -LiteralPath "$bundleDir/$file").Hash.ToLowerInvariant() + "  $file`n"
    }
    [IO.File]::WriteAllText("$bundleDir/SHA256SUMS", ($sums -join ''))
}
Write-Output "Runtime: $runtime"
if ($Package) {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null
    $filename = "FancyBrowser-Electron-win-$Architecture.zip"
    $zip = Join-Path (Resolve-Path -LiteralPath $OutputDir).Path $filename
    $temp = "$zip.$([guid]::NewGuid().ToString('N')).tmp"
    [System.IO.Compression.ZipFile]::CreateFromDirectory($stage, $temp)
    Move-Item -LiteralPath $temp -Destination $zip -Force
    $hash = Get-FileHash -LiteralPath $zip
    [IO.File]::WriteAllText("$zip.sha256", $hash.Hash.ToLowerInvariant() + "  $filename`n")
    $hash
}
