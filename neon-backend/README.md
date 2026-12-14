# Driggy Neon Backend (Functions + Lakebase Postgres + Object Storage + Gemini AI)

Единая серверная функция Driggy внутри проекта **Neon** (`aws-eu-central-1`):
- `GET /v1/badges/snapshot` — read-only снимок каталога значков + `SHA-256` хешей владельцев (`ETag` / `304`).
- `GET /v1/badges/prefix?p=xxxx` — бакетный поиск по первым 4–5 hex-символам `SHA-256`.
- `GET /v1/admin/badges/user?uid=...` *(Bearer `ADMIN_SECRET`)* — список значков и каталог по числовому `uid`.
- `GET /v1/admin/badges/owners` *(Bearer `ADMIN_SECRET`)* — список владельцев значков в базе Neon.
- `POST /v1/admin/badges/grant` и `POST /v1/admin/badges/revoke` *(Bearer `ADMIN_SECRET`)* — выдача и снятие значка пользователю (`{"uid","badge_id"}`).
- `POST /v1/ads/report` — приём вырезанного фрагмента видео MP4 (`start_ms..end_ms`), сохранение в приватный бакет `drg-ad-clips` (Neon Object Storage), разметка через Gemini (поддержка ключей Google AI Studio и Vertex AI Express Mode) и запись обучающего примера в таблицу `ad_samples`.
- `POST /v1/ads/auto-analyze` — автоматический анализ 5–10 ключевых JPEG-кадров и описания ролика для ИИ-пропуска рекламы (с глобальным кэшем результатов в таблице `ad_samples`).
- `GET /v1/ads/segments?aweme_id=...` — чтение подтверждённых рекламных интервалов по ID видео.

## Настройка пароля администратора в облаке Neon (без локальных файлов секретов на ПК)

Хранить `.env.secrets` на ПК не требуется: переменные `ADMIN_SECRET` (любой ваш пароль от 6 символов) и `AI_API_KEY` живут в облаке Neon (`console.neon.tech` → проект **Driggy** → **Functions** → **api** → **Environment variables**) или задаются при деплое без записи в репозиторий/на диск.

## Локальный тест и деплой (PowerShell)

```powershell
cd neon-backend
npm install
npm test

# Привязать проект Neon:
neon link --project-id blue-river-40977147 --branch main

# Обновить функцию (переменные облака Neon сохраняются):
neon functions deploy api --src src/index.ts --wait
neon functions get api
```
