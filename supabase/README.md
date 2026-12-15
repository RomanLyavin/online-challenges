# Supabase: настройка для 1.6.x

Регистрация в приложении и на сайте идёт через Supabase Auth с подтверждением
по почте: оставьте **Confirm email = ON**. Письма содержат код и ссылку.

## 1. Таблица реакций

Выполните `migrations/20261127000000_checkin_reactions.sql` в **SQL Editor**
или через `supabase db push`. Проверка политик — `tests/checkin_reactions_rls_test.sql`
(команды `supabase test new checkin_reactions_rls`, `supabase test db`).

RLS-политики разрешают всем читать счётчики и только автору — создавать, менять
и удалять свою реакцию. В базе хранится одна реакция на пару
`(checkin_id, user_id)`; идентификатор отметки имеет вид
`"<challengeId>|<userCode>|<date>"` и вычисляется одинаково в Android и вебе.

## 2. Подтверждение email кодом

Android-приложение подтверждает почту кодом/ссылкой из письма Supabase. Веб
с версии 1.6.9 и новее регистрирует пользователя через Supabase Auth (`signUp`)
с подтверждением по почте: письмо содержит код и ссылку — так же, как в
приложении.

Если настраиваете письма, шаблоны должны содержать **и код, и ссылку** (`{{ .Token }}` и `{{ .ConfirmationURL }}`).

В **Authentication → Email Templates** замените шаблоны:

### Confirm signup

Тема: `Код подтверждения Онлайн челленджей`

```html
<h2>Подтверждение регистрации</h2>
<p>Ваш код: <strong>{{ .Token }}</strong></p>
<p>Код действует один час. Введите его на сайте или в приложении.</p>
<p><a href="{{ .ConfirmationURL }}">Подтвердить по ссылке</a></p>
```

### Magic Link / OTP (для сброса пароля в вебе)

Тема: `Восстановление пароля Онлайн челленджей`

```html
<h2>Восстановление пароля</h2>
<p>Ваш код: <strong>{{ .Token }}</strong></p>
<p>Введите код на странице сброса пароля.</p>
<p><a href="{{ .ConfirmationURL }}">Сбросить по ссылке</a></p>
```

### Reset password

Тема: `Новый пароль Онлайн челленджей`

```html
<h2>Новый пароль</h2>
<p>Ваш код: <strong>{{ .Token }}</strong></p>
<p>Введите код и новый пароль на странице восстановления.</p>
<p><a href="{{ .ConfirmationURL }}">Сменить пароль по ссылке</a></p>
```

### Change email address

Тема: `Подтверждение нового email`

```html
<h2>Подтверждение нового email</h2>
<p>Новый адрес: {{ .NewEmail }}</p>
<p>Ваш код: <strong>{{ .Token }}</strong></p>
<p><a href="{{ .ConfirmationURL }}">Подтвердить по ссылке</a></p>
```

### Reauthentication

Тема: `Код подтверждения Онлайн челленджей`

```html
<p>Ваш код: <strong>{{ .Token }}</strong></p>
```

## 3. Таблица участия в челленджах (1.6.1)

Для кнопки «Присоединиться» на сайте выполните
`migrations/20261127010000_challenge_participants.sql` в **SQL Editor**.
RLS разрешает всем читать список участников, а добавлять/удалять запись —
только авторизованному пользователю от своего имени.

## 4. Web check-ins и цвет графика

Выполните `migrations/20261210170000_challenge_checkins.sql` в **SQL Editor**
или через `supabase db push`. Миграция создаёт:

- `public.participant_settings` + `chart_color`, `participant_code`, `user_id`;
- `public.challenge_checkins`;
- `public.challenge_checkin_confirmations`;
- публичный bucket `challenge-checkins` для JPEG/PNG/WebP/HEIC/HEIF, лимит 40 МБ;
- RLS: check-in/confirmation только для участника, confirmation только чужих
  результатов, право менять свои записи; фото загружает/меняет/удаляет только
  владелец внутри папки `<user_id>/...`, читать публичные URL можно всем.

В настройках профиля пользователь выбирает цвет `#RRGGBB` (по умолчанию
`#2563eb`); график использует его для своего `participant_code`.

## 5. URL

В **Authentication → URL Configuration**:

- Site URL: `https://romanlyavin.github.io/online-challenges/`
- Redirect URLs: тот же адрес, `https://romanlyavin.github.io/online-challenges/*`
  и `com.onlinechallenges.app://auth`.

Ссылки из писем для Android по-прежнему открывают приложение через
`com.onlinechallenges.app://auth`; веб использует коды и потому не зависит от
deep link на компьютере.

Секретный ключ (`service_role`) в приложение и на сайт не добавляется.
Используется только publishable key (`sb_publishable_...`).

## 6. Миграция 1.6.17 и баг-репорты через Supabase Edge Function

Выполните `migrations/20261215090000_checkin_privacy_hardening.sql` в SQL Editor
(или `supabase db push`): она добавляет серверный отзыв подтверждений при
изменении отметки, валидацию отметок/подтверждений/участия, ограничение длины
`checkin_id` в реакциях и уникальность `participant_code` (чтение `user_id`
чужих строк в `participant_settings` закрыто для `authenticated`).

Cloudflare Worker баг-репортов недоступен из России, поэтому форма отправляет
отчёты в Supabase Edge Function `supabase/functions/bug-report/index.ts`:
`POST https://feprenzycevqmjvgeicc.supabase.co/functions/v1/bug-report`
(заголовки `apikey`/`Authorization` с publishable key передаются клиентами).

Деплой функции:

1. В **Edge Functions** создайте функцию `bug-report` и вставьте
   `supabase/functions/bug-report/index.ts` (или `supabase functions deploy bug-report`).
2. В **Edge Functions → Secrets** задайте:
   - `GITHUB_APP_ID` (или `GITHUB_CLIENT_ID`), `GITHUB_INSTALLATION_ID`,
     `GITHUB_PRIVATE_KEY` (PKCS#8 PEM, тем же GitHub App, что использовался Worker'ом);
   - опционально `GITHUB_OWNER=RomanLyavin`, `GITHUB_REPO=online-challenges`,
     `BUG_REPORT_BRANCH=bug-reports`, `ALLOWED_ORIGIN=https://romanlyavin.github.io`.
3. Проверьте отправку формы в Android/web: создаётся issue, вложения коммитятся
   в ветку `bug-reports`. Секреты GitHub App в приложение и на сайт не попадают.
4. Старый Cloudflare Worker `online-challenges-sync` приложением больше не
   используется; Worker баг-репортов можно оставить как резервный или удалить.
