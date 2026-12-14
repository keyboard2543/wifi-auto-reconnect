# One-click manual session reset to get a fresh session (PAP & CHAP supported)
# Reads settings & credentials from local config.json (gitignored).

$ErrorActionPreference = "SilentlyContinue"
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$ConfigPath = Join-Path $ScriptDir "config.json"

if (-not (Test-Path $ConfigPath)) {
    Write-Host "ERROR: config.json not found!" -ForegroundColor Red
    Write-Host "Please copy config.example.json to config.json and fill in your credentials." -ForegroundColor Yellow
    Start-Sleep -Seconds 5
    exit 1
}

$Config = Get-Content -Path $ConfigPath -Raw -Encoding UTF8 | ConvertFrom-Json
$PortalHost = if ($Config.PortalHost) { [string]$Config.PortalHost } else { "192.168.100.1" }
$StatusUrl  = if ($Config.StatusUrl) { [string]$Config.StatusUrl } else { "http://$PortalHost/status" }
$LoginUrl   = if ($Config.LoginUrl) { [string]$Config.LoginUrl } else { "http://$PortalHost/login" }
$LogoutUrl  = if ($Config.LogoutUrl) { [string]$Config.LogoutUrl } else { "http://$PortalHost/logout?" }
$Username   = [string]$Config.Username
$Password   = [string]$Config.Password

function ConvertFrom-OctalEscape {
    param([string]$InputText)
    $Bytes = New-Object System.Collections.Generic.List[byte]
    $i = 0
    while ($i -lt $InputText.Length) {
        if ($InputText[$i] -eq '\' -and ($i + 3) -lt $InputText.Length -and $InputText.Substring($i + 1, 3) -match '^[0-7]{3}$') {
            $Bytes.Add([Convert]::ToByte($InputText.Substring($i + 1, 3), 8))
            $i += 4
        } else {
            $Bytes.Add([byte][char]$InputText[$i])
            $i += 1
        }
    }
    return $Bytes.ToArray()
}

function Get-MikroTikChapHash {
    param([string]$ChapIdRaw, [string]$Pass, [string]$ChapChallengeRaw)
    $IdBytes = ConvertFrom-OctalEscape -InputText $ChapIdRaw
    $PassBytes = [System.Text.Encoding]::ASCII.GetBytes($Pass)
    $ChallengeBytes = ConvertFrom-OctalEscape -InputText $ChapChallengeRaw

    $Combined = New-Object byte[] ($IdBytes.Length + $PassBytes.Length + $ChallengeBytes.Length)
    [Array]::Copy($IdBytes, 0, $Combined, 0, $IdBytes.Length)
    [Array]::Copy($PassBytes, 0, $Combined, $IdBytes.Length, $PassBytes.Length)
    [Array]::Copy($ChallengeBytes, 0, $Combined, $IdBytes.Length + $PassBytes.Length, $ChallengeBytes.Length)

    $Md5 = [System.Security.Cryptography.MD5]::Create()
    $HashBytes = $Md5.ComputeHash($Combined)
    $Md5.Dispose()
    return ([BitConverter]::ToString($HashBytes) -replace '-', '').ToLower()
}

function Get-TimeLeft {
    try {
        $Resp = Invoke-WebRequest -Uri $StatusUrl -UseBasicParsing -TimeoutSec 5 -ErrorAction Stop
        if ($Resp.Content -match 'Connected\s*/\s*left</td>\s*<td>[^/]+/\s*([^<\s]+)\s*</td>') {
            return $Matches[1].Trim()
        }
    } catch {}
    return $null
}

$Before = Get-TimeLeft
if ($Before) {
    Write-Host "Current time left : $Before" -ForegroundColor Yellow
} else {
    Write-Host "Current status    : Offline or not logged in" -ForegroundColor Yellow
}

Write-Host "Refreshing session..." -ForegroundColor Cyan
$Session = New-Object Microsoft.PowerShell.Commands.WebRequestSession

# 1. Logout
try { Invoke-WebRequest -Uri $LogoutUrl -WebSession $Session -UseBasicParsing -TimeoutSec 5 | Out-Null } catch {}

# 2. Fetch login page (check if CHAP is used) and submit credentials
$LoginPage = $null
try { $LoginPage = Invoke-WebRequest -Uri $LoginUrl -WebSession $Session -UseBasicParsing -TimeoutSec 5 -ErrorAction Stop } catch {}

$PasswordToSend = $Password
if ($LoginPage -and $LoginPage.Content -match "hexMD5\('([^']*)'\s*\+\s*document\.login\.password\.value\s*\+\s*'([^']*)'\)") {
    $PasswordToSend = Get-MikroTikChapHash -ChapIdRaw $Matches[1] -Pass $Password -ChapChallengeRaw $Matches[2]
}

$Body = @{
    username = $Username
    password = $PasswordToSend
    dst      = ""
    popup    = "true"
}
try { Invoke-WebRequest -Uri $LoginUrl -Method Post -Body $Body -WebSession $Session -UseBasicParsing -TimeoutSec 5 | Out-Null } catch {}

Start-Sleep -Seconds 1
$After = Get-TimeLeft
if ($After) {
    Write-Host "New time left     : $After" -ForegroundColor Green
} else {
    Write-Host "Refresh failed! Could not verify new session." -ForegroundColor Red
}

Start-Sleep -Seconds 3
