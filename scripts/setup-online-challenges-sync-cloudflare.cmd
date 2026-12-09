@echo off
setlocal
chcp 65001 >nul
where pwsh.exe >nul 2>&1
if %errorlevel%==0 (
  pwsh.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0setup-online-challenges-sync-cloudflare.ps1" %*
) else (
  powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0setup-online-challenges-sync-cloudflare.ps1" %*
)
endlocal
