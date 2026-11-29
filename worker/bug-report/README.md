# Cloudflare Worker: отправка сообщений об ошибке

Worker принимает multipart-форму из Android-приложения и веб-версии, создаёт
публичный issue в `RomanLyavin/online-challenges` и коммитит вложения в ветку
`bug-reports` (`reports/<номер issue>/`). Ссылки на файлы добавляются в тело issue.

## Важно

Комментарий и почта для ответа попадают в **публичный** issue и видны всем.
Форма предупреждает об этом. Не отправляйте пароли, токены и приватные данные.

## 1. GitHub App

1. Создайте GitHub App с доступом к репозиторию `RomanLyavin/online-challenges`.
2. Права репозитория: **Issues: Read & write**, **Contents: Read & write**.
3. Сгенерируйте приватный ключ и сохраните его вне репозитория.
4. Запишите **App ID** и **Client ID**. Worker использует Client ID как `iss`
   JWT; если Client ID не задан, используется App ID.
5. Установите App в репозиторий и запишите **Installation ID** (из URL
   установки или ответа `GET /app/installations`).

Если ключ выдан в формате PKCS#1 (`BEGIN RSA PRIVATE KEY`), переведите его в
нешифрованный PKCS#8 (`BEGIN PRIVATE KEY`):

```powershell
openssl pkcs8 -topk8 -nocrypt -in private-key.pem -out private-key.pkcs8.pem
```

Отпечаток ключа при этом не меняется. Если GitHub отвечает `401 A JSON web
token could not be decoded`, проверьте формат ключа и то, что ключ принадлежит
 тому же App, чей Client ID/App ID указан в настройках.

## 2. Локальная разработка

```powershell
npm install
Copy-Item .dev.vars.example .dev.vars
```

Заполните `.dev.vars` своими значениями. Файл `.dev.vars`, `*.pem`,
`node_modules/` и `.wrangler/` игнорируются Git. Запуск: `npm run dev`.

## 3. Публикация

Секреты в облако передаются отдельно (`.dev.vars` при деплое не читается):

```powershell
wrangler secret put GITHUB_APP_ID
wrangler secret put GITHUB_CLIENT_ID
wrangler secret put GITHUB_INSTALLATION_ID
Get-Content -Raw .\private-key.pkcs8.pem | wrangler secret put GITHUB_PRIVATE_KEY
wrangler deploy
```

`GITHUB_OWNER`, `GITHUB_REPO` и `BUG_REPORT_BRANCH` заданы в `wrangler.toml` —
это не секреты. После деплоя Cloudflare покажет публичный адрес вида
`https://<имя-worker>.<поддомен>.workers.dev`. Адрес из Cloudflare Dashboard —
не публичный endpoint.

## 4. Подключение клиентов

Текущий развёрнутый endpoint:
`https://online-challenges-bug-report.trackfix-bug-report.workers.dev`.

Он задан в двух файлах:

- `web/src/lib/bugReportConfig.js` — `BUG_REPORT_ENDPOINT`;
- `app/src/main/res/values/strings.xml` — `bug_report_endpoint`.

Endpoint должен использовать HTTPS: Android и веб-клиент отклоняют остальные
адреса. При переезде Worker обновите оба файла и повторно соберите клиенты.

## 5. Проверка

Локальные проверки без секретов и без обращения к GitHub:

```powershell
npm test
```

После деплоя проверьте три сценария: `OPTIONS` и корректный `POST` с вложением,
отклонённый `POST` с неподходящим расширением/размером, и один настоящий
отчёт. В ответе должен быть `issueUrl`; в issue — комментарий, почта, версия,
раздел, настройки, предупреждение о публичности и ссылка на файл в ветке
`bug-reports`.

Правила валидации одинаковы в трёх частях: `.png`, `.jpg`, `.jpeg`, `.webp`,
`.txt`, `.log`, `.json`, суммарно не более 10 МБ, непустые комментарий и почта,
хотя бы один файл.
