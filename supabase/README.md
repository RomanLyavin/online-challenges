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

## 2. Подтверждение email: SMTP и шаблоны писем

### Важно про бесплатный тариф Supabase

Встроенная почта Supabase без своего SMTP — только тестовая:

- письма отправляются **только на адреса участников организации (Team)**;
  остальным — ошибка `email_address_not_authorized`;
- лимит — **2 письма в час** на проект;
- пока не настроен свой SMTP, раздел **Authentication → Email Templates**
  недоступен для редактирования, а письмо по умолчанию содержит только ссылку
  (без кода `{{ .Token }}`).

Поэтому для публичной регистрации и сброса пароля нужно подключить свой SMTP:
**Authentication → SMTP Settings** (Project Settings → Auth → SMTP). Это
доступно и на бесплатном тарифе Supabase; подойдёт бесплатный тариф любого
SMTP-провайдера (Brevo, Resend, MailerSend и т. п. — проверьте актуальные лимиты
и подтвердите домен/адрес отправителя). После сохранения SMTP лимит писем —
30/час (настраивается), письма уходят любым адресам, а шаблоны становятся
доступны в **Authentication → Email Templates** (либо их можно обновить через
Management API: `PATCH https://api.supabase.com/v1/projects/<ref>/config/auth`,
поля `mailer_templates_*_content`).

Если свой SMTP настроить нельзя, остаётся только отключить **Confirm email**
(регистрация без подтверждения почты; письма и сброс пароля по почте работать
не будут) — для реальных пользователей это не рекомендуется.

### Шаблоны

Android-приложение принимает и код, и ссылку из письма. Веб подтверждает почту
по ссылке (`emailRedirectTo` — адрес сайта). Если шаблоны содержат **и код, и
ссылку** (`{{ .Token }}` и `{{ .ConfirmationURL }}`), работают оба способа; если
только ссылку — пользователь подтверждает почту переходом по ссылке (на Android
письмо нужно открыть на том же телефоне, где установлено приложение).

Сброс пароля на сайте использует ссылку из шаблона **Reset Password**
(`{{ .ConfirmationURL }}`): сайт вызывает `resetPasswordForEmail` с
`redirectTo = адрес сайта`, ловит событие `PASSWORD_RECOVERY`/`type=recovery`
и показывает форму установки нового пароля. Убедитесь, что в шаблоне Reset
Password есть ссылка `{{ .ConfirmationURL }}`, а адрес сайта добавлен в
Redirect URLs.

В **Authentication → Email Templates** (после настройки SMTP) замените шаблоны:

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

Затем обязательно выполните `migrations/20261215120000_participant_settings_save_rpc.sql`:
она создаёт RPC `save_participant_chart_color(p_participant_code, p_chart_color)`
для сохранения цвета графика от имени `auth.uid()` (без прямого upsert в таблицу,
который после закрытия `user_id` даёт `permission denied for table participant_settings`).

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
