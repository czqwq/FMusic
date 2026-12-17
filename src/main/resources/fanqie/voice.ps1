$ErrorActionPreference='Stop'
$env:TEMP=$env:TMP=(Get-Location).Path
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$tts=[Windows.Media.SpeechSynthesis.SpeechSynthesizer,Windows.Media.SpeechSynthesis,ContentType=WindowsRuntime]::new()
$tts.Voice=[Windows.Media.SpeechSynthesis.SpeechSynthesizer]::AllVoices | Where-Object DisplayName -eq "Microsoft $Voice" | Select-Object -First 1
$await=[System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { $_.Name -eq 'AsTask' -and $_.IsGenericMethod -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' } | Select-Object -First 1
function Read-FanqiePage([string]$path) {
 $client=New-Object System.Net.WebClient
 $client.Encoding=[Text.Encoding]::UTF8
 $client.Headers['User-Agent']='Mozilla/5.0'
 try { $client.DownloadString("https://fanqienovel.com/$path") } finally { $client.Dispose() }
}
$map=@{}
foreach($pair in [regex]::Matches($FontMap,'(\d{5}): "(.)"')){
 $map[[char][int]$pair.Groups[1].Value]=$pair.Groups[2].Value
}
try {
  $id=$Item
  $html=Read-FanqiePage "reader/$id"
  $body=[regex]::Match($html,'(?s)<div class="muye-reader-content[^"]*">.*?</div>').Value
  $lines=foreach($para in [regex]::Matches($body,'(?s)<p[^>]*>(.*?)</p>')){
   [Net.WebUtility]::HtmlDecode(($para.Groups[1].Value -replace '<[^>]*>',''))
  }
  $speech=[regex]::Replace(($lines -join [Environment]::NewLine),'[\uE000-\uF8FF]',{param($match) $map[[char]$match.Value]})
  if($speech.Length -lt 50){throw "No public text for $id"}
  $base=Join-Path (Get-Location).Path "cache\$id"
  if($Voice -ne "Huihui"){ $base+="-$Voice" }
  try {
   $op=$tts.SynthesizeTextToStreamAsync($speech)
   $task=$await.MakeGenericMethod([Windows.Media.SpeechSynthesis.SpeechSynthesisStream]).Invoke($null,@($op))
   $stream=$task.GetAwaiter().GetResult()
   $inputStream=[IO.WindowsRuntimeStreamExtensions]::AsStreamForRead($stream)
   $out=[IO.File]::Create("$base.tmp.wav")
   try { $inputStream.CopyTo($out) } finally { $out.Dispose(); $inputStream.Dispose() }
   Move-Item -LiteralPath "$base.tmp.wav" -Destination "$base.wav" -Force
  } finally { Remove-Item -LiteralPath "$base.tmp.wav" -ErrorAction SilentlyContinue }
} finally { $tts.Dispose() }
