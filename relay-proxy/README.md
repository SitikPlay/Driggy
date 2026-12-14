# Driggy Relay Proxy (для обхода блокировки AWS `*.aws.neon.tech` в РФ)

Небольшой прокси-адаптер (без хранения ключей и дублирования логики БД/ИИ) для развёртывания
на Vercel, VPS или другом зарубежном сервере, доступном из РФ без VPN.

## Почему так

- Основной backend (`neon-backend/`) развёрнут на AWS CloudFront (`*.aws.neon.tech`), который
  может отдавать `403` для IP-адресов РФ без VPN.
- Прямой вызов Gemini из российского дата-центра (например, Yandex Cloud `ru-central1`)
  блокируется самим Gemini API по географии.
- Relay принимает запросы Driggy по маршрутам `/health`, `/v1/badges/*`, `/v1/ads/*` и проксирует
  их в `UPSTREAM_URL` (по умолчанию ваш `neon-backend`). Все ключи (`DATABASE_URL`, `AI_API_KEY`,
  `ADMIN_SECRET`) остаются только на основном сервере.

## Вариант 1: Vercel (PowerShell)

```powershell
cd relay-proxy
npx vercel --prod
```

## Вариант 2: Свой VPS (Node 20+) + HTTPS (Nginx/Caddy)

```bash
cd relay-proxy
PORT=8787 node server.mjs
```

Полученный HTTPS-адрес можно указать в `DriggyConfig.DEFAULT_BADGE_API_URL` и пересобрать APK через `:builder`.
