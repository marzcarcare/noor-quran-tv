# Noor Quran TV - makes a ready pendrive:
#   NoorQuranTV.apk                       (install once on the TV)
#   NoorQuranTV\Mishary_Alafasy\001.mp3 .. 114.mp3   (downloaded here, ~1.7 GB)
#   NoorQuranTV\Islam_Sobhi\001.mp3 .. 114.mp3       (copied from a folder on this PC, if you have it)
# Run it again any time: files already on the pendrive are skipped.

$ErrorActionPreference = "Stop"
$ProgressPreference = "SilentlyContinue"
try { [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12 } catch {}
$here = Split-Path -Parent $MyInvocation.MyCommand.Path

function Ask($q, $def) { $a = Read-Host $q; if ([string]::IsNullOrWhiteSpace($a)) { return $def } else { return $a.Trim() } }

# ---------- 1) choose the pendrive ----------
$drives = @(Get-CimInstance Win32_LogicalDisk -Filter "DriveType=2")
if ($drives.Count -eq 0) {
  Write-Host "No pendrive found. Plug it in and run Make-USB.bat again." -ForegroundColor Red
  exit 1
}
Write-Host "Pendrives found:"
foreach ($d in $drives) {
  $free = [math]::Round($d.FreeSpace / 1GB, 1); $size = [math]::Round($d.Size / 1GB, 1)
  Write-Host ("   {0}  {1}  free {2} GB of {3} GB" -f $d.DeviceID, $d.VolumeName, $free, $size)
}
$def = $drives[0].DeviceID.Substring(0,1)
$letter = (Ask "Pendrive letter [$def]" $def).Substring(0,1).ToUpper()
$drive = $drives | Where-Object { $_.DeviceID -eq "${letter}:" }
if (-not $drive) { Write-Host "$letter`: is not a pendrive. Stopped." -ForegroundColor Red; exit 1 }
$root = "${letter}:\"

# ---------- 2) app + folders ----------
$base = Join-Path $root "NoorQuranTV"
$mish = Join-Path $base "Mishary_Alafasy"
$sobh = Join-Path $base "Islam_Sobhi"
New-Item -ItemType Directory -Force -Path $mish, $sobh | Out-Null
foreach ($f in @("NoorQuranTV.apk", "Install-Guide-Tamil-English.txt")) {
  $src = Join-Path $here $f
  if (Test-Path $src) { Copy-Item $src (Join-Path $root $f) -Force; Write-Host "Copied $f" }
}

# ---------- 3) Mishary Alafasy (audio that matches the app's word timing) ----------
$need = 0
for ($n = 1; $n -le 114; $n++) { if (-not (Test-Path (Join-Path $mish ("{0:D3}.mp3" -f $n)))) { $need++ } }
if ($need -gt 0) {
  $freeGB = (Get-CimInstance Win32_LogicalDisk -Filter "DeviceID='${letter}:'").FreeSpace / 1GB
  $needGB = [math]::Round($need * 1.75 / 114 + 0.1, 1)
  if ($freeGB -lt $needGB) { Write-Host ("Not enough space: need about {0} GB, free {1:N1} GB." -f $needGB, $freeGB) -ForegroundColor Red; exit 1 }
  Write-Host ""
  Write-Host "Downloading Mishary Alafasy: $need surahs (about $needGB GB). Keep the internet on..." -ForegroundColor Yellow
  $wc = New-Object System.Net.WebClient
  $wc.Headers.Add("User-Agent", "NoorQuranTV-USB/1.0")
  for ($n = 1; $n -le 114; $n++) {
    $dst = Join-Path $mish ("{0:D3}.mp3" -f $n)
    if (Test-Path $dst) { continue }
    $url = "https://download.quranicaudio.com/qdc/mishari_al_afasy/murattal/$n.mp3"
    $part = "$dst.part"
    $ok = $false
    for ($try = 1; $try -le 4 -and -not $ok; $try++) {
      try {
        $wc.DownloadFile($url, $part)
        if ((Get-Item $part).Length -gt 10000) { Move-Item $part $dst -Force; $ok = $true }
      } catch {
        Write-Host "   surah $n failed (try $try): $($_.Exception.Message)" -ForegroundColor DarkYellow
        Start-Sleep -Seconds (3 * $try)
      }
    }
    if ($ok) { Write-Host ("   [{0,3}/114] surah {0} done" -f $n) }
    else { if (Test-Path $part) { Remove-Item $part -Force }; Write-Host "   surah $n NOT downloaded - run Make-USB.bat again later" -ForegroundColor Red }
  }
} else { Write-Host "Mishary Alafasy: all 114 surahs already on the pendrive." }

# ---------- 4) Islam Sobhi (from a folder on this PC) ----------
$have = @(Get-ChildItem $sobh -Filter *.mp3 -ErrorAction SilentlyContinue).Count
Write-Host ""
Write-Host "Islam Sobhi: $have surahs on the pendrive now."
$from = Ask "Folder on this PC with Islam Sobhi mp3 files (Enter = skip)" ""
if ($from -and (Test-Path $from)) {
  $copied = 0
  foreach ($f in Get-ChildItem $from -Filter *.mp3) {
    if ($f.BaseName -match '^\D*?(\d{1,3})') {
      $n = [int]$Matches[1]
      if ($n -ge 1 -and $n -le 114) {
        $dst = Join-Path $sobh ("{0:D3}.mp3" -f $n)
        if (-not (Test-Path $dst)) { Copy-Item $f.FullName $dst; $copied++ }
      }
    }
  }
  Write-Host "Copied $copied Islam Sobhi files (named 001.mp3 ... 114.mp3)."
}

# ---------- 5) summary ----------
$m = @(Get-ChildItem $mish -Filter "???.mp3").Count
$s = @(Get-ChildItem $sobh -Filter "???.mp3").Count
Write-Host ""
Write-Host "===== Pendrive $letter`: ready =====" -ForegroundColor Green
Write-Host "  Mishary Alafasy : $m / 114 surahs"
Write-Host "  Islam Sobhi     : $s / 114 surahs"
Write-Host "  App             : $(if (Test-Path (Join-Path $root 'NoorQuranTV.apk')) {'NoorQuranTV.apk'} else {'missing'})"
Write-Host "Safely remove the pendrive, then plug it into the TV."
