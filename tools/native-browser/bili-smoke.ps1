# Windows-only offline fixture. Samples is the "Validated directory" from smoke.ps1.
param(
    [Parameter(Mandatory=$true)][string]$Runtime,
    [Parameter(Mandatory=$true)][string]$Samples,
    [switch]$Gpu,
    [string]$WorkDir = (Join-Path ([System.IO.Path]::GetTempPath()) 'FancyBrowser-test')
)
$ErrorActionPreference = 'Stop'
$runtimePath = (Resolve-Path -LiteralPath $Runtime).Path
$run = Join-Path $WorkDir ([guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $run -Force | Out-Null
$testRuntime = Join-Path $run 'electron-x64'
Copy-Item -LiteralPath $runtimePath -Destination $testRuntime -Recurse
foreach ($file in 'video.webm','video.mp4','converted.webm','v.mp4','a.mp4') {
    Copy-Item -LiteralPath (Join-Path $Samples $file) -Destination $run
}
# The production runtime has no flag or page-accessible way to enable the adapter on other sites.
$script = [System.IO.File]::ReadAllText("$PSScriptRoot/electron/main.js")
$marker = 'function biliPage(url) {'
if (!$script.Contains($marker)) { throw 'Bilibili adapter not found' }
$fixture = $script.Replace($marker, "$marker if (new URL(url).hostname === '127.0.0.1' && new URL(url).pathname === '/bili') return true")
[System.IO.File]::WriteAllText("$testRuntime/resources/app/main.js", $fixture)
foreach ($file in 'gpu.js','features.js') {
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot "electron/$file") -Destination "$testRuntime/resources/app/$file"
}
javac --release 8 -encoding UTF-8 -d $run "$PSScriptRoot/../../src/main/java/com/Lilith/FMusic/fancy/browser/BrowserProcess.java" "$PSScriptRoot/BrowserSmoke.java" "$PSScriptRoot/BrowserDocumentPipSmoke.java"
if ($LASTEXITCODE -ne 0) { throw 'Java smoke test build failed' }
java '-Dstdout.encoding=UTF-8' '-Dfixture.bili=true' -cp $run BrowserSmoke $testRuntime $run
if ($LASTEXITCODE -ne 0) { throw 'Bilibili fixture failed' }
java '-Dstdout.encoding=UTF-8' -cp $run BrowserDocumentPipSmoke $testRuntime $run
if ($LASTEXITCODE -ne 0) { throw 'Native Document PiP fixture failed' }
if ($Gpu) {
    java '-Dstdout.encoding=UTF-8' '-Dfixture.gpu=true' -cp $run BrowserDocumentPipSmoke $testRuntime $run
    if ($LASTEXITCODE -ne 0) { throw 'Native Document PiP GPU restore fixture failed' }
}
Write-Output "Validated directory: $run"
