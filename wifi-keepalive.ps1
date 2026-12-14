# WiFi Auto-Reconnect (MikroTik Hotspot Captive Portal Keep-Alive)
# Reads settings & credentials from local config.json (gitignored),
# monitors internet connectivity, reads real session time left from /status,
# and automatically logs back in via /login (PAP & CHAP supported).

$ErrorActionPreference = "SilentlyContinue"
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$ConfigPath = Join-Path $ScriptDir "config.json"
$LogFile = Join-Path $ScriptDir "wifi-keepalive.log"

if (-not (Test-Path $ConfigPath)) {
    $Timestamp = Get-Date -Format "yyyy-MM-dd HH:mm:ss"
    Add-Content -Path $LogFile -Value "[$Timestamp] ERROR: config.json not found. Copy config.example.json to config.json and fill in your credentials." -Encoding UTF8
    exit 1
}

$Config = Get-Content -Path $ConfigPath -Raw -Encoding UTF8 | ConvertFrom-Json

$PortalHost                 = if ($Config.PortalHost) { [string]$Config.PortalHost } else { "192.168.100.1" }
$StatusUrl                  = if ($Config.StatusUrl) { [string]$Config.StatusUrl } else { "http://$PortalHost/status" }
$LoginUrl                   = if ($Config.LoginUrl) { [string]$Config.LoginUrl } else { "http://$PortalHost/login" }
$LogoutUrl                  = if ($Config.LogoutUrl) { [string]$Config.LogoutUrl } else { "http://$PortalHost/logout?" }
$Username                   = [string]$Config.Username
$Password                   = [string]$Config.Password
$CheckIntervalSeconds       = if ($null -ne $Config.CheckIntervalSeconds) { [int]$Config.CheckIntervalSeconds } else { 10 }
$StatusPollIntervalSeconds  = if ($null -ne $Config.StatusPollIntervalSeconds) { [int]$Config.StatusPollIntervalSeconds } else { 60 }
$RefreshBeforeExpirySeconds = if ($null -ne $Config.RefreshBeforeExpirySeconds) { [int]$Config.RefreshBeforeExpirySeconds } else { 120 }
$MaxLogLines                = if ($null -ne $Config.MaxLogLines) { [int]$Config.MaxLogLines } else { 500 }

# Prevent multiple instances from running at the same time
$MutexName = "Global\WiFiAutoReconnect_" + ($PortalHost -replace '[^a-zA-Z0-9]', '_')
$CreatedNew = $false
$Mutex = New-Object System.Threading.Mutex($true, $MutexName, [ref]$CreatedNew)
if (-not $CreatedNew) {
    exit 0
}

function Write-Log {
    param([string]$Message)
    $Timestamp = Get-Date -Format "yyyy-MM-dd HH:mm:ss"
    $Entry = "[$Timestamp] $Message"
    Add-Content -Path $LogFile -Value $Entry -Encoding UTF8

    if ((Test-Path $LogFile) -and ((Get-Item $LogFile).Length -gt 65536)) {
        $Lines = Get-Content -Path $LogFile -Tail $MaxLogLines
        Set-Content -Path $LogFile -Value $Lines -Encoding UTF8
    }
}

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

function ConvertFrom-MikroTikDuration {
    param([string]$DurationText)
    if ([string]::IsNullOrWhiteSpace($DurationText)) { return $null }
    $Text = $DurationText.Trim()
    if ($Text -match '^(?:(\d+)w)?(?:(\d+)d)?(?:(\d+)h)?(?:(\d+)m)?(?:(\d+)s)?$') {
        $Weeks   = if ($Matches[1]) { [int]$Matches[1] } else { 0 }
        $Days    = if ($Matches[2]) { [int]$Matches[2] } else { 0 }
        $Hours   = if ($Matches[3]) { [int]$Matches[3] } else { 0 }
        $Minutes = if ($Matches[4]) { [int]$Matches[4] } else { 0 }
        $Seconds = if ($Matches[5]) { [int]$Matches[5] } else { 0 }
        $Total = ($Weeks * 604800) + ($Days * 86400) + ($Hours * 3600) + ($Minutes * 60) + $Seconds
        if ($Total -gt 0 -or $Text -eq "0s") {
            return $Total
        }
    }
    return $null
}

function Get-SessionTimeLeft {
    try {
        $Resp = Invoke-WebRequest -Uri $StatusUrl -UseBasicParsing -TimeoutSec 5 -ErrorAction Stop
        if ($Resp.Content -match 'Connected\s*/\s*left</td>\s*<td>[^/]+/\s*([^<\s]+)\s*</td>') {
            $RawLeft = $Matches[1].Trim()
            $Seconds = ConvertFrom-MikroTikDuration -DurationText $RawLeft
            if ($null -ne $Seconds) {
                return [PSCustomObject]@{
                    Raw     = $RawLeft
                    Seconds = $Seconds
                }
            }
        }
    } catch {}
    return $null
}

function Test-PortalReachable {
    param([string]$HostName, [int]$Port = 80, [int]$TimeoutMs = 1500)
    try {
        $Client = New-Object System.Net.Sockets.TcpClient
        $Async = $Client.BeginConnect($HostName, $Port, $null, $null)
        $Wait = $Async.AsyncWaitHandle.WaitOne($TimeoutMs, $false)
        if ($Wait -and $Client.Connected) {
            $Client.EndConnect($Async)
            $Client.Close()
            return $true
        }
        $Client.Close()
        return $false
    } catch {
        return $false
    }
}

function Test-InternetOnline {
    try {
        $Resp = Invoke-WebRequest -Uri "http://connectivitycheck.gstatic.com/generate_204" `
            -UseBasicParsing -TimeoutSec 3 -MaximumRedirection 0 -ErrorAction Stop
        if ($Resp.StatusCode -eq 204) {
            return $true
        }
    } catch {
        try {
            $Resp2 = Invoke-WebRequest -Uri "http://www.msftconnecttest.com/connecttest.txt" `
                -UseBasicParsing -TimeoutSec 3 -MaximumRedirection 0 -ErrorAction Stop
            if ($Resp2.StatusCode -eq 200 -and $Resp2.Content -match "Microsoft Connect Test") {
                return $true
            }
        } catch {
            return $false
        }
    }
    return $false
}

function Invoke-MikroTikLogin {
    param([Microsoft.PowerShell.Commands.WebRequestSession]$Session)

    $LoginPage = $null
    try {
        $LoginPage = Invoke-WebRequest -Uri $LoginUrl -WebSession $Session -UseBasicParsing -TimeoutSec 5 -ErrorAction Stop
    } catch {}

    $PasswordToSend = $Password
    if ($LoginPage -and $LoginPage.Content -match "hexMD5\('([^']*)'\s*\+\s*document\.login\.password\.value\s*\+\s*'([^']*)'\)") {
        $ChapId = $Matches[1]
        $ChapChallenge = $Matches[2]
        $PasswordToSend = Get-MikroTikChapHash -ChapIdRaw $ChapId -Pass $Password -ChapChallengeRaw $ChapChallenge
    }

    $Body = @{
        username = $Username
        password = $PasswordToSend
        dst      = ""
        popup    = "true"
    }

    try {
        Invoke-WebRequest -Uri $LoginUrl -Method Post -Body $Body -WebSession $Session -UseBasicParsing -TimeoutSec 5 | Out-Null
    } catch {}
}

function Invoke-PortalReconnect {
    param([switch]$ForceLogoutFirst)

    $Session = New-Object Microsoft.PowerShell.Commands.WebRequestSession

    if ($ForceLogoutFirst) {
        Write-Log "Proactive refresh: logging out via $LogoutUrl"
        try {
            Invoke-WebRequest -Uri $LogoutUrl -WebSession $Session -UseBasicParsing -TimeoutSec 5 | Out-Null
        } catch {}
    }

    Write-Log "Logging in via $LoginUrl"
    Invoke-MikroTikLogin -Session $Session

    Start-Sleep -Seconds 1
    if (Test-InternetOnline) {
        $LeftInfo = Get-SessionTimeLeft
        if ($LeftInfo) {
            Write-Log "Reconnected successfully! New session time left: $($LeftInfo.Raw)"
        } else {
            Write-Log "Reconnected successfully! Internet is online."
        }
        return $true
    }

    if (-not $ForceLogoutFirst) {
        Write-Log "Still offline after login. Trying logout + login..."
        try {
            Invoke-WebRequest -Uri $LogoutUrl -WebSession $Session -UseBasicParsing -TimeoutSec 5 | Out-Null
        } catch {}
        Invoke-MikroTikLogin -Session $Session

        Start-Sleep -Seconds 1
        if (Test-InternetOnline) {
            $LeftInfo = Get-SessionTimeLeft
            if ($LeftInfo) {
                Write-Log "Reconnected successfully after logout + login! New session time left: $($LeftInfo.Raw)"
            } else {
                Write-Log "Reconnected successfully after logout + login!"
            }
            return $true
        }
    }

    Write-Log "Reconnect attempt finished, but internet is still offline. Will retry next cycle."
    return $false
}

Write-Log "=== WiFi Auto-Reconnect started (Check: ${CheckIntervalSeconds}s, StatusPoll: ${StatusPollIntervalSeconds}s, RefreshBeforeExpiry: ${RefreshBeforeExpirySeconds}s) ==="
$WasOnPortalNetwork = $false
$LastStatusPoll = [datetime]::MinValue

try {
    while ($true) {
        $PortalUp = Test-PortalReachable -HostName $PortalHost

        if ($PortalUp) {
            if (-not $WasOnPortalNetwork) {
                $WasOnPortalNetwork = $true
                $LeftInfo = Get-SessionTimeLeft
                $LastStatusPoll = Get-Date
                if ($LeftInfo) {
                    Write-Log "Detected target WiFi network ($PortalHost). Router time left: $($LeftInfo.Raw)"
                } else {
                    Write-Log "Detected target WiFi network ($PortalHost)."
                }
            }

            if (-not (Test-InternetOnline)) {
                Write-Log "Internet disconnected while on WiFi ($PortalHost). Reconnecting..."
                if (Invoke-PortalReconnect) {
                    $LastStatusPoll = Get-Date
                }
            } elseif ($RefreshBeforeExpirySeconds -gt 0) {
                $SinceLastPoll = ((Get-Date) - $LastStatusPoll).TotalSeconds
                if ($SinceLastPoll -ge $StatusPollIntervalSeconds) {
                    $LastStatusPoll = Get-Date
                    $LeftInfo = Get-SessionTimeLeft
                    if ($LeftInfo -and ($LeftInfo.Seconds -le $RefreshBeforeExpirySeconds)) {
                        Write-Log "Router reports $($LeftInfo.Raw) left (<= ${RefreshBeforeExpirySeconds}s). Performing proactive refresh..."
                        if (Invoke-PortalReconnect -ForceLogoutFirst) {
                            $LastStatusPoll = Get-Date
                        }
                    }
                }
            }
        } else {
            if ($WasOnPortalNetwork) {
                Write-Log "Left target WiFi network ($PortalHost). Standing by..."
                $WasOnPortalNetwork = $false
            }
        }

        Start-Sleep -Seconds $CheckIntervalSeconds
    }
} finally {
    $Mutex.ReleaseMutex()
    $Mutex.Dispose()
}
