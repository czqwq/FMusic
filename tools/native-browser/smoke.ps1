param(
    [Parameter(Mandatory=$true)][string]$Runtime,
    [string]$WorkDir = (Join-Path ([System.IO.Path]::GetTempPath()) 'FancyBrowser-test')
)
$ErrorActionPreference = 'Stop'
$runtimePath = (Resolve-Path -LiteralPath $Runtime).Path
$run = Join-Path $WorkDir ([guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $run -Force | Out-Null
$inputArgs = @('-nostdin','-v','error','-f','lavfi','-i','testsrc2=size=320x180:rate=24',
    '-f','lavfi','-i','anullsrc=r=48000:cl=stereo','-t','4','-threads','2')
ffmpeg @inputArgs -c:v libvpx-vp9 -deadline realtime -cpu-used 8 -c:a libopus "$run/video.webm"
if ($LASTEXITCODE -ne 0) { throw 'VP9/Opus sample failed' }
ffmpeg @inputArgs -c:v libx264 -preset ultrafast -movflags +faststart -c:a aac "$run/video.mp4"
if ($LASTEXITCODE -ne 0) { throw 'H.264/AAC sample failed' }
foreach ($track in @('v','a')) {
    ffmpeg -nostdin -v error -i "$run/video.mp4" -map "0:$track" -c copy -movflags +empty_moov+default_base_moof -frag_duration 1000000 "$run/$track.mp4"
    if ($LASTEXITCODE -ne 0) { throw "Fragmented MP4 failed: $track" }
}
ffmpeg -nostdin -v error -i "$run/video.mp4" -threads 2 -c:v libvpx-vp9 -deadline realtime -cpu-used 8 -c:a libopus "$run/converted.webm"
if ($LASTEXITCODE -ne 0) { throw 'Local MP4 to WebM transcode failed' }
javac --release 8 -encoding UTF-8 -d $run "$PSScriptRoot/../../src/main/java/com/Lilith/FMusic/fancy/browser/BrowserProcess.java" "$PSScriptRoot/BrowserSmoke.java"
if ($LASTEXITCODE -ne 0) { throw 'Java smoke test build failed' }
java '-Dstdout.encoding=UTF-8' -cp $run BrowserSmoke $runtimePath $run
if ($LASTEXITCODE -ne 0) { throw 'Browser integration test failed' }
Write-Output "Validated directory: $run"
Write-Output "Validated sample: $run/converted.webm"
