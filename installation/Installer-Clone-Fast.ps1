# Installe Clone Fast sur un ou plusieurs téléphones Android branchés en USB à ce PC.
#
# Pourquoi un câble ? Google Play Protect bloque l'installation, depuis le téléphone lui-même,
# des applications hors Play Store qui demandent l'accès aux SMS. Une installation faite
# depuis un ordinateur (ADB) n'est pas concernée par ce blocage.
#
# Usage : double-cliquez sur Installer-Clone-Fast.bat, ou dans PowerShell :
#   .\Installer-Clone-Fast.ps1                    choix du téléphone à l'écran
#   .\Installer-Clone-Fast.ps1 -Serial ABC123     un téléphone précis (numéro donné par « adb devices »)
#   .\Installer-Clone-Fast.ps1 -Apk C:\CloneFast.apk   utiliser un APK déjà téléchargé
#   .\Installer-Clone-Fast.ps1 -SansAutorisations      ne pas pré-accorder les autorisations
param(
    [string]$Serial,
    [string]$Apk,
    [switch]$SansAutorisations
)

$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = [Text.Encoding]::UTF8 } catch {} # accents corrects dans la console
$ProgressPreference = "SilentlyContinue" # Invoke-WebRequest est très lent avec la barre de progression
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$Package = "fr.clonefast.app"
$ApkUrl = "https://github.com/faridmax/Clone_Fast/releases/latest/download/CloneFast.apk"
$PlatformToolsUrl = "https://dl.google.com/android/repository/platform-tools-latest-windows.zip"
$Dir = $PSScriptRoot

function Write-Step($text) { Write-Host ""; Write-Host "» $text" -ForegroundColor Cyan }
function Stop-WithError($text) {
    Write-Host ""
    Write-Host $text -ForegroundColor Red
    exit 1
}

# ------------------------------------------------------------------ 1. ADB
function Find-Adb {
    $candidates = @(
        (Join-Path $Dir "platform-tools\adb.exe"),
        (Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe")
    )
    if ($env:ANDROID_HOME) { $candidates += (Join-Path $env:ANDROID_HOME "platform-tools\adb.exe") }
    $inPath = Get-Command adb.exe -ErrorAction SilentlyContinue
    if ($inPath) { $candidates = @($inPath.Source) + $candidates }
    foreach ($c in $candidates) { if ($c -and (Test-Path $c)) { return $c } }
    return $null
}

Write-Step "Recherche de l'outil ADB"
$adb = Find-Adb
if (-not $adb) {
    Write-Host "ADB (outil officiel de Google, environ 7 Mo) n'est pas installé sur ce PC."
    $answer = Read-Host "Le télécharger depuis dl.google.com dans ce dossier ? (O/N)"
    if ($answer -notmatch '^[oOyY]') { Stop-WithError "Installation annulée : ADB est nécessaire." }
    $zip = Join-Path $Dir "platform-tools.zip"
    Invoke-WebRequest -Uri $PlatformToolsUrl -OutFile $zip -UseBasicParsing
    Expand-Archive -Path $zip -DestinationPath $Dir -Force
    Remove-Item $zip
    $adb = Join-Path $Dir "platform-tools\adb.exe"
}
Write-Host "ADB : $adb"

# ------------------------------------------------------------------ 2. APK
Write-Step "Préparation de l'application"
if (-not $Apk) {
    $Apk = Join-Path $Dir "CloneFast.apk"
    if (-not (Test-Path $Apk)) {
        Write-Host "Téléchargement de la dernière version depuis GitHub…"
        try { Invoke-WebRequest -Uri $ApkUrl -OutFile $Apk -UseBasicParsing }
        catch { Stop-WithError "Téléchargement impossible. Vérifiez la connexion Internet, ou placez CloneFast.apk à côté de ce script." }
    }
}
if (-not (Test-Path $Apk)) { Stop-WithError "APK introuvable : $Apk" }
Write-Host ("APK : {0} ({1:N1} Mo)" -f $Apk, ((Get-Item $Apk).Length / 1MB))

# ------------------------------------------------------------------ 3. Téléphone
function Get-Devices {
    # Lignes « numéro<TAB>état ». Les en-têtes et lignes vides sont ignorées.
    & $adb devices -l 2>$null | Select-Object -Skip 1 | Where-Object { $_ -match '^\S+\s+\S+' } | ForEach-Object {
        $parts = $_ -split '\s+'
        $model = if ($_ -match 'model:(\S+)') { $Matches[1] -replace '_', ' ' } else { "" }
        [pscustomobject]@{ Serial = $parts[0]; State = $parts[1]; Model = $model }
    }
}

Write-Step "Recherche du téléphone"
& $adb start-server *> $null
$devices = @()
for ($i = 0; $i -lt 60; $i++) {
    $devices = @(Get-Devices)
    if ($Serial) { $devices = @($devices | Where-Object { $_.Serial -eq $Serial }) }
    $ready = @($devices | Where-Object { $_.State -eq "device" })
    if ($ready.Count -gt 0 -and $ready.Count -eq $devices.Count) { break }
    if ($i -eq 0) {
        if ($devices | Where-Object { $_.State -eq "unauthorized" }) {
            Write-Host "Sur le téléphone, touchez « Autoriser » dans la fenêtre « Autoriser le débogage USB ? »." -ForegroundColor Yellow
        } else {
            Write-Host "Aucun téléphone prêt. Sur le téléphone :" -ForegroundColor Yellow
            Write-Host "  1. Paramètres › À propos du téléphone › touchez 7 fois « Numéro de build »"
            Write-Host "  2. Paramètres › Système › Options pour les développeurs › activez « Débogage USB »"
            Write-Host "  3. Branchez le câble, puis touchez « Autoriser » sur le téléphone"
            Write-Host "En attente (2 minutes maximum)…"
        }
    }
    Start-Sleep -Seconds 2
}
$devices = @($devices | Where-Object { $_.State -eq "device" })
if ($devices.Count -eq 0) { Stop-WithError "Aucun téléphone autorisé n'a été détecté." }

if ($devices.Count -gt 1 -and -not $Serial) {
    Write-Host "Plusieurs téléphones sont branchés :"
    for ($i = 0; $i -lt $devices.Count; $i++) {
        Write-Host ("  {0}. {1}  {2}" -f ($i + 1), $devices[$i].Model, $devices[$i].Serial)
    }
    $choice = Read-Host "Numéro du téléphone (T = tous)"
    if ($choice -notmatch '^[tT]$') {
        $n = 0
        if (-not [int]::TryParse($choice, [ref]$n) -or $n -lt 1 -or $n -gt $devices.Count) { Stop-WithError "Choix invalide." }
        $devices = @($devices[$n - 1])
    }
}

# ------------------------------------------------------------------ 4. Installation
$failed = 0
foreach ($d in $devices) {
    $name = if ($d.Model) { "$($d.Model) ($($d.Serial))" } else { $d.Serial }
    Write-Step "Installation sur $name"
    $flags = @("-r")
    if (-not $SansAutorisations) { $flags += "-g" } # accorde d'avance contacts, SMS, agenda, journal d'appels
    $out = (& $adb -s $d.Serial install @flags $Apk 2>&1 | Out-String)
    if ($out -match "INSTALL_FAILED_UPDATE_INCOMPATIBLE") {
        Write-Host "Une autre version de Clone Fast (signée différemment) est déjà installée." -ForegroundColor Yellow
        $answer = Read-Host "La désinstaller puis réinstaller ? (O/N)"
        if ($answer -match '^[oOyY]') {
            & $adb -s $d.Serial uninstall $Package | Out-Null
            $out = (& $adb -s $d.Serial install @flags $Apk 2>&1 | Out-String)
        }
    }
    if ($out -notmatch "Success") {
        Write-Host $out.Trim()
        Write-Host "Échec de l'installation sur $name." -ForegroundColor Red
        $failed++
        continue
    }
    if (-not $SansAutorisations) {
        # « Accès à tous les fichiers » ne fait pas partie des autorisations accordées par -g.
        & $adb -s $d.Serial shell appops set $Package MANAGE_EXTERNAL_STORAGE allow 2>&1 | Out-Null
    }
    & $adb -s $d.Serial shell am start -n "$Package/.MainActivity" 2>&1 | Out-Null
    Write-Host "Clone Fast est installé et ouvert sur $name." -ForegroundColor Green
}

Write-Host ""
if ($failed -gt 0) { Stop-WithError "$failed installation(s) en échec." }
Write-Host "Terminé. Débranchez le câble : le transfert se fait ensuite par le Wi-Fi." -ForegroundColor Green
Write-Host "Pensez à désactiver le débogage USB une fois le transfert fini."
