# Install WiFi Auto-Reconnect as a background Windows Scheduled Task (runs at logon)
$TaskName = "WiFiAutoReconnect"
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$VbsPath = Join-Path $ScriptDir "run-hidden.vbs"

Write-Host "Installing $TaskName..." -ForegroundColor Cyan

# Remove existing task if present
Unregister-ScheduledTask -TaskName $TaskName -Confirm:$false -ErrorAction SilentlyContinue

$Action = New-ScheduledTaskAction -Execute "wscript.exe" -Argument "`"$VbsPath`""
$Trigger = New-ScheduledTaskTrigger -AtLogOn -User $env:USERNAME
$Settings = New-ScheduledTaskSettingsSet `
    -AllowStartIfOnBatteries `
    -DontStopIfGoingOnBatteries `
    -StartWhenAvailable `
    -ExecutionTimeLimit (New-TimeSpan -Days 0) `
    -RestartCount 999 `
    -RestartInterval (New-TimeSpan -Minutes 1) `
    -MultipleInstances IgnoreNew

Register-ScheduledTask `
    -TaskName $TaskName `
    -Action $Action `
    -Trigger $Trigger `
    -Settings $Settings `
    -Force `
    -Description "Automatically reconnects WiFi captive portal (192.168.100.1) seamlessly in the background." | Out-Null

# Start via Task Scheduler so it runs detached in the background
Start-ScheduledTask -TaskName $TaskName

Write-Host "Done! WiFi Auto-Reconnect is now running silently in the background and will auto-start on login." -ForegroundColor Green
Write-Host "Log file: $(Join-Path $ScriptDir 'wifi-keepalive.log')" -ForegroundColor Gray
