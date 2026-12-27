# Noor Quran TV - makes a ready pendrive:
#   NoorQuranTV.apk                       (install once on the TV)
#   NoorQuranTV\Mishary_Alafasy\001.mp3 .. 114.mp3   (downloaded here, ~1.7 GB)
#   NoorQuranTV\Yasser_Al_Dosari\001.mp3 .. 114.mp3  (downloaded here, ~1.5 GB)
#   NoorQuranTV\Islam_Sobhi\001.mp3 .. 114.mp3       (copied from a folder on this PC, if you have it)
# Run it again any time: files already on the pendrive are skipped.

$ErrorActionPreference = "Stop"
$ProgressPreference = "SilentlyContinue"
try { [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12 } catch {}
$here = Split-Path -Parent $MyInvocation.MyCommand.Path

function Ask($q, $def) { $a = Read-Host $q; if ([string]::IsNullOrWhiteSpace($a)) { return $def } else { return $a.Trim() } }

# ---------- 1) choose the pendrive ----------
# Many pendrives (SanDisk, Samsung, USB 3.0) tell Windows they are a "fixed disk", not "removable",
# so we look for every drive on a USB cable, plus every removable drive.
$sys = $env:SystemDrive
$found = @{}
try {
  foreach ($disk in @(Get-CimInstance Win32_DiskDrive | Where-Object { $_.InterfaceType -eq "USB" -or $_.PNPDeviceID -like "USBSTOR*" -or $_.MediaType -match "Removable|External" })) {
    foreach ($part in @(Get-CimAssociatedInstance -InputObject $disk -ResultClassName Win32_DiskPartition)) {
      foreach ($ld in @(Get-CimAssociatedInstance -InputObject $part -ResultClassName Win32_LogicalDisk)) { $found[$ld.DeviceID] = $ld }
    }
  }
} catch {}
try { foreach ($ld in @(Get-CimInstance Win32_LogicalDisk -Filter "DriveType=2")) { if ($ld.Size) { $found[$ld.DeviceID] = $ld } } } catch {}
$drives = @($found.Values | Where-Object { $_.DeviceID -ne $sys } | Sort-Object DeviceID)

if ($drives.Count -eq 0) {
  Write-Host "Could not tell which drive is the pendrive." -ForegroundColor Yellow
  Write-Host "All drives on this PC (do NOT choose $sys):"
  $drives = @(Get-CimInstance Win32_LogicalDisk | Where-Object { ($_.DriveType -eq 2 -or $_.DriveType -eq 3) -and $_.DeviceID -ne $sys -and $_.Size })
  if ($drives.Count -eq 0) {
    Write-Host "No drive found. Is the pendrive plugged in and does it show in This PC?" -ForegroundColor Red
    Write-Host "If This PC shows no letter for it: right-click Start > Disk Management > give it a letter / format it (exFAT)." -ForegroundColor Red
    exit 1
  }
}
Write-Host "Drives found:"
foreach ($d in $drives) {
  $free = [math]::Round($d.FreeSpace / 1GB, 1); $size = [math]::Round($d.Size / 1GB, 1)
  Write-Host ("   {0}  {1}  free {2} GB of {3} GB" -f $d.DeviceID, $d.VolumeName, $free, $size)
}
$def = $drives[0].DeviceID.Substring(0,1)
$letter = (Ask "Pendrive letter [$def]" $def).Substring(0,1).ToUpper()
if ("${letter}:" -eq $sys) { Write-Host "$letter`: is the Windows drive. Stopped." -ForegroundColor Red; exit 1 }
$drive = Get-CimInstance Win32_LogicalDisk -Filter "DeviceID='${letter}:'"
if (-not $drive -or -not $drive.Size) { Write-Host "$letter`: not found. Stopped." -ForegroundColor Red; exit 1 }
if (-not ($drives | Where-Object { $_.DeviceID -eq "${letter}:" })) {
  $ok = Ask "$letter`: does not look like a pendrive. Type YES to use it anyway" ""
  if ($ok -ne "YES") { Write-Host "Stopped." ; exit 1 }
}
$root = "${letter}:\"

# ---------- 2) app + folders ----------
$base = Join-Path $root "NoorQuranTV"
$mish = Join-Path $base "Mishary_Alafasy"
$yass = Join-Path $base "Yasser_Al_Dosari"
$sobh = Join-Path $base "Islam_Sobhi"
New-Item -ItemType Directory -Force -Path $mish, $yass, $sobh | Out-Null
foreach ($f in @("NoorQuranTV.apk", "Install-Guide-Tamil-English.txt")) {
  $src = Join-Path $here $f
  if (Test-Path $src) { Copy-Item $src (Join-Path $root $f) -Force; Write-Host "Copied $f" }
}

# ---------- 3) Mishary Alafasy + Yasser Al-Dosari (audio that matches the app's word timing) ----------
function Get-Reciter($name, $dir, $gb, $urlOf) {
  $need = 0
  for ($n = 1; $n -le 114; $n++) { if (-not (Test-Path (Join-Path $dir ("{0:D3}.mp3" -f $n)))) { $need++ } }
  Write-Host ""
  if ($need -eq 0) { Write-Host "${name}: all 114 surahs already on the pendrive."; return }
  $needGB = [math]::Round($need * $gb / 114 + 0.1, 1)
  $a = Ask "Download $name, $need surahs, about $needGB GB? (Enter = yes, N = no)" "Y"
  if ($a -match '^[nN]') { return }
  $freeGB = (Get-CimInstance Win32_LogicalDisk -Filter "DeviceID='${letter}:'").FreeSpace / 1GB
  if ($freeGB -lt $needGB) { Write-Host ("Not enough space for {0}: need about {1} GB, free {2:N1} GB. Skipped." -f $name, $needGB, $freeGB) -ForegroundColor Red; return }
  Write-Host "Downloading $name. Keep the internet on..." -ForegroundColor Yellow
  $wc = New-Object System.Net.WebClient
  for ($n = 1; $n -le 114; $n++) {
    $dst = Join-Path $dir ("{0:D3}.mp3" -f $n)
    if (Test-Path $dst) { continue }
    $url = & $urlOf $n
    $part = "$dst.part"
    $ok = $false
    for ($try = 1; $try -le 4 -and -not $ok; $try++) {
      try {
        $wc.Headers["User-Agent"] = "NoorQuranTV-USB/1.0"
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
}
Get-Reciter "Mishary Alafasy" $mish 1.75 { param($n) "https://download.quranicaudio.com/qdc/mishari_al_afasy/murattal/$n.mp3" }
Get-Reciter "Yasser Al-Dosari" $yass 1.5 { param($n) "https://download.quranicaudio.com/quran/yasser_ad-dussary//{0:D3}.mp3" -f $n }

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
$y = @(Get-ChildItem $yass -Filter "???.mp3").Count
$s = @(Get-ChildItem $sobh -Filter "???.mp3").Count
Write-Host ""
Write-Host "===== Pendrive $letter`: ready =====" -ForegroundColor Green
Write-Host "  Mishary Alafasy : $m / 114 surahs"
Write-Host "  Yasser Al-Dosari: $y / 114 surahs"
Write-Host "  Islam Sobhi     : $s / 114 surahs"
Write-Host "  App             : $(if (Test-Path (Join-Path $root 'NoorQuranTV.apk')) {'NoorQuranTV.apk'} else {'missing'})"
Write-Host "Safely remove the pendrive, then plug it into the TV."
