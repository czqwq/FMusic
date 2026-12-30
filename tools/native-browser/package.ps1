[CmdletBinding()]
param(
    [string] $Runtime = (Join-Path ([System.IO.Path]::GetTempPath()) 'FMusic-browser-build\native\Release'),
    [string] $OutputDir = (Join-Path $PSScriptRoot '..\..\build\browser')
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$root = (Resolve-Path -LiteralPath $Runtime).Path
$files = @('FancyBrowser.exe','FancyBrowser.dll','libcef.dll','chrome_elf.dll',
    'chrome_100_percent.pak','chrome_200_percent.pak','icudtl.dat','resources.pak',
    'v8_context_snapshot.bin','d3dcompiler_47.dll','dxcompiler.dll','vk_swiftshader_icd.json',
    'vk_swiftshader.dll','vulkan-1.dll','CEF-LICENSE.txt','CREDITS.html')
$locales = @(Get-ChildItem -LiteralPath (Join-Path $root 'locales') -Filter '*.pak' -File)
if ($locales.Count -eq 0) { throw 'CEF locales are missing' }
$files += @($locales | ForEach-Object { "locales/$($_.Name)" })
New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null
$zip = Join-Path (Resolve-Path -LiteralPath $OutputDir).Path 'FancyBrowser-win-x64.zip'
$stage = "$zip.$([guid]::NewGuid().ToString('N')).tmp"
$archive = [System.IO.Compression.ZipFile]::Open($stage, [System.IO.Compression.ZipArchiveMode]::Create)
try {
    foreach ($file in $files) {
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
            $archive, (Join-Path $root $file), "win-x64/$file", [System.IO.Compression.CompressionLevel]::Optimal
        ) | Out-Null
    }
} finally {
    $archive.Dispose()
}
Move-Item -LiteralPath $stage -Destination $zip -Force
Get-FileHash -LiteralPath $zip -Algorithm SHA256
