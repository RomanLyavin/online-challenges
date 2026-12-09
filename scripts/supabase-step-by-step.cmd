@echo off
chcp 65001 >nul
setlocal

REM Открывает нужные страницы Supabase и локальный SQL-файл.
REM Пароли/ключи нигде не вводятся и не сохраняются этим скриптом.

set "PROJECT_REF=feprenzycevqmjvgeicc"
set "BASE=https://supabase.com/dashboard/project/%PROJECT_REF%"
set "ROOT=%~dp0.."
set "SQL=%ROOT%\supabase\migrations\20261209161240_privacy_sync_cleanup.sql"

echo.
echo === Онлайн Челленджи: настройка Supabase (без паролей в скрипте) ===
echo.
echo Открою страницы Supabase в браузере и SQL-файл в Блокноте.
echo Если браузер попросит войти в Supabase - войдите как обычно сами.
echo.
pause

start "" "%BASE%/auth/providers"
start "" "%BASE%/auth/url-configuration"
start "" "%BASE%/sql/new"
start "" "%BASE%/functions"

if exist "%SQL%" (
  start "" notepad "%SQL%"
) else (
  echo Не найден SQL-файл: %SQL%
)

echo.
echo Готово. Дальше делайте по шагам ниже.
echo.
echo [1] Auth Providers (открылось)
echo     - Найдите "Email".
echo     - Включите "Confirm email" (переключатель ON).
echo     - Нажмите Save.
echo.
echo [2] URL Configuration (открылось)
echo     - Site URL: https://romanlyavin.github.io/online-challenges/
echo     - Redirect URLs: добавьте https://romanlyavin.github.io/online-challenges/**
echo       (если есть старый localhost - можно оставить)
echo     - Нажмите Save.
echo.
echo [3] SQL Editor (открылось) + Блокнот с SQL
echo     - В SQL Editor нажмите New query (если пусто).
echo     - Скопируйте весь текст из открытого Блокнота (Ctrl+A, Ctrl+C).
echo     - Вставьте в SQL Editor (Ctrl+V).
echo     - Нажмите Run.
echo     - Должно быть "Success" без ошибок.
echo.
echo [4] Edge Functions (открылось)
echo     - Найдите функцию "web-signup".
echo     - Если она есть: откройте её и удалите (Delete).
echo     - Если её нет: ничего делать не нужно.
echo.
echo После этого напишите мне "готово" - я проверю, что осталось.
echo.
pause
