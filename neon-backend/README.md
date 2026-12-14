# Driggy Neon Backend (Functions + Lakebase Postgres + Object Storage + Gemini AI)

Единая серверная функция Driggy внутри проекта **Neon** (`aws-eu-central-1`):
- `GET /v1/badges/snapshot` — read-only снимок каталога значков + `SHA-256` хешей владельцев (`ETag` / `304`).
- `GET /v1/badges/prefix?p=xxxx` — бакетный поиск по первым 4–5 hex-символам `SHA-256`.
- `POST /v1/ads/report` — приём вырезанного фрагмента видео MP4 (`start_ms..end_ms`), сохранение в приватный бакет `drg-ad-clips` (Neon Object Storage), разметка через Gemini (поддержка ключей Google AI Studio и Vertex AI Express Mode) и запись обучающего примера в таблицу `ad_samples`.
- `GET /v1/ads/segments?aweme_id=...` — чтение подтверждённых рекламных интервалов по ID видео.

## Локальный тест и деплой (PowerShell)

```powershell
cd neon-backend
npm install
npm test

# Привязать проект Neon и выгрузить переменные в gitignored .env:
neon link --project-id blue-river-40977147 --branch main

# В локальный .env добавьте (не коммитьте!):
# AI_API_KEY=...
# ADMIN_SECRET=...

neon deploy --env .env
neon functions get api
```
