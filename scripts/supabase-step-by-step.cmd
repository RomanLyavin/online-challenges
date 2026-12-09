@echo off
setlocal

REM Opens Supabase pages + local SQL + instructions. No passwords/keys.

set "PROJECT_REF=feprenzycevqmjvgeicc"
set "BASE=https://supabase.com/dashboard/project/%PROJECT_REF%"
set "ROOT=%~dp0.."
set "SQL=%ROOT%\supabase\migrations\20261209161240_privacy_sync_cleanup.sql"
set "TXT=%~dp0supabase-step-by-step.txt"

echo.
echo Opening Supabase pages and instructions...
echo (If browser asks to login to Supabase - login yourself.)
echo.

start "" "%BASE%/auth/providers"
start "" "%BASE%/auth/url-configuration"
start "" "%BASE%/sql/new"
start "" "%BASE%/functions"

if exist "%TXT%" start "" notepad "%TXT%"
if exist "%SQL%" start "" notepad "%SQL%"

echo Done. Follow the steps in the opened text file.
echo.
pause
