# WiFi Auto-Reconnect (MikroTik Hotspot Captive Portal)

Lightweight Windows background script (hidden, zero console popups) that keeps a MikroTik Hotspot captive portal WiFi session alive automatically.

## Features
- **Network-aware**: Only activates when the configured portal gateway (e.g. `192.168.100.1`) is reachable.
- **Real router time tracking**: Reads the actual remaining session time from `/status` and refreshes proactively before expiry (default: 2 minutes before timeout).
- **Instant disconnect recovery**: Checks internet connectivity every 10 seconds and automatically logs back in if disconnected.
- **PAP & CHAP support**: Works with both plain HTTP PAP and MD5 CHAP MikroTik Hotspot login pages.
- **One-click manual refresh**: Includes `refresh-now.bat` to reset your session timer on demand.
- **Auto-start & Auto-restart**: Installs as a Windows Scheduled Task (no admin rights required).

## Setup
1. Copy `config.example.json` to `config.json`.
2. Open `config.json` and fill in your portal URL and credentials:
   ```json
   {
     "PortalHost": "192.168.100.1",
     "StatusUrl": "http://192.168.100.1/status",
     "LoginUrl": "http://192.168.100.1/login",
     "LogoutUrl": "http://192.168.100.1/logout?",
     "Username": "YOUR_USERNAME",
     "Password": "YOUR_PASSWORD",
     "CheckIntervalSeconds": 10,
     "StatusPollIntervalSeconds": 60,
     "RefreshBeforeExpirySeconds": 120,
     "MaxLogLines": 500
   }
   ```
   > `config.json` and `*.log` are listed in `.gitignore` so your credentials are never committed.
3. Double-click **`install.bat`** to register the background Windows Scheduled Task and start it immediately.
4. *(Optional)* Double-click **`refresh-now.bat`** anytime you want to manually reset your session timer.

## Uninstall
Double-click **`uninstall.bat`** to stop the background process and remove the Scheduled Task.
