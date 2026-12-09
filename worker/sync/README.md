# Worker синхронизации Online Challenges

Cloudflare Worker как единственная точка записи и чтения данных синхронизации,
чтобы внутри Android APK не нужно было нести GitHub token.

## API

- `GET /health` — публичный статус.
- `GET /v1/file?path=data/v2/checkIns/2026-12-09.json` — `{ contentBase64, sha }` или 404.
- `PUT /v1/file` — тело `{ path, contentBase64, message, sha? }`.
  Совпадение `sha` — условие транзакции; расхождение 409 (или «sha … supplied» → 409),
  новый файл без `sha` — 422.
- `DELETE /v1/file` — тело `{ path, message }`. Разрешён только `data/private/*.enc`.
- `X-Sync-Key` — общий секрет приложения; сравнение с утечкой длины (без раннего выхода).

Ответы: `200`, `400`, `401`, `404`, `405`, `409`, `413`, `422`, `429`, `500`.

## Конфигурация (wrangler / .dev.vars)

```bash
npx wrangler secret put SYNC_KEY
npx wrangler secret put GITHUB_APP_ID
npx wrangler secret put GITHUB_PRIVATE_KEY   # PKCS8 PEM
npx wrangler secret put GITHUB_INSTALLATION_ID
npx wrangler deploy --env production
```

[vars] по умолчанию: `GITHUB_OWNER=RomanLyavin`, `GITHUB_REPO=online-challenges`, `SYNC_BRANCH=main`.

Плюс Cloudflare Rate Limiting binding (`SYNC_RATE_LIMITER`, 600/60с) и `SYNC_DELETE_LIMITER` (10/60с).

## Безопасность

- allowlist путей: JSON-бакеты `data/*.json`, `data/v2/{challenges,profiles,checkIns,confirmations}/*.json`,
  зашифрованные приватные бандлы `data/private/*.enc`, медиа `confirmations/`, `avatars/`, `catalog/icons/`.
- запрет path traversal (`..`, `//`, управляющие символы, ведущий `/`).
- лимит тела 50 МБ, проверка сигнатур `jpg/png/webp/mp4` и JSON parse для `.json`.
- commit message не длиннее 200 символов.
- логи не содержат тел запросов и секретов.
- `DELETE` только для зашифрованных private-бандлов.

## Тесты

```bash
npm test
```

Тесты покрывают health, авторизацию, path traversal, PUT/GET/DELETE, конфликт SHA, rate limit, CORS, валидацию.
