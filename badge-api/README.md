# Driggy Badge API (Neon Postgres + Cloudflare Workers)

Тонкий read-only сервис значков для клиента **Driggy**, построенный поверх **Neon (Postgres)** и **Cloudflare Workers**.

---

## Почему выбран Cloudflare Workers

1. **Бесплатный тариф без засыпания (100 000 запросов/сутки)** и задержка холодного старта менее 5 мс — приложение не ждёт пробуждения контейнера при старте TikTok.
2. **Прямая работа с Neon без TCP-сокетов:** официальный драйвер `@neondatabase/serverless` обращается к Neon по HTTPS `fetch` внутри Worker.
3. **Удобное HTTP-кэширование `ETag` на краю сети** и явное отключение логов/телеметрии (`[observability] enabled = false` в [wrangler.toml](wrangler.toml)).

---

## Архитектура приватности (протокол без раскрытия UID)

* **Что хранится в Neon:** исключительно две таблицы (`badges` и `user_badges`: `uid`, `badge_id`, `granted_at`). Никаких имён, IP, идентификаторов устройств, истории просмотров и логов.
* **Почему клиент берёт snapshot с SHA-256 + `ETag`:**
  - При текущем масштабе (до ~10 000 выданных значков) маршрут `GET /v1/badges/snapshot` отдаёт весь каталог + карту `sha256(uid) -> [badge_id]` (обычно единицы или десятки КБ в gzip).
  - Клиент запускает обновление в фоне не чаще раза в `N` минут (`DriggyConfig`, по умолчанию `30` минут) с заголовком `If-None-Match`. При отсутствии изменений сервер отвечает `304 Not Modified`.
  - Поиск значков при прокрутке ленты идёт **строго на устройстве**: клиент сам считает `SHA-256(uid)` просматриваемого профиля и сверяет с локальным кэшем — сервер никогда не узнаёт, чьи профили смотрит пользователь.
* **Когда база вырастет (20 000+ владельцев):** в API уже готов маршрут `GET /v1/badges/prefix?p=xxxx` (по префиксу из 4–5 hex-символов `SHA-256` с индексным поиском по выражению `idx_user_badges_uid_sha256`), чтобы при необходимости загружать только бакет (в среднем ~1/65536 от базы при 4 символах) без раскрытия точного UID.

---

## Шаг 1. Создание базы в Neon (Postgres)

1. Откройте [Neon Console](https://console.neon.tech) и создайте бесплатный проект (например, `driggy-badges`).
2. Перейдите в **SQL Editor** и выполните содержимое файла [sql/001_init.sql](sql/001_init.sql). Будут созданы таблицы `badges`, `user_badges`, функциональный индекс `idx_user_badges_uid_sha256` и 4 базовых значка:
   - `tester` (`супер-мега-дупер-ультра-мупер купер-тестер`)
   - `developer` (`Разработчик`)
   - `supporter` (`Поддержка`)
   - `early_user` (`Ранний пользователь`)
3. На дашборде Neon нажмите **Connect**, скопируйте строку подключения `postgresql://...` (Pooled или Direct, с `?sslmode=require`) — она понадобится на следующем шаге **только** в качестве секрета Worker, в репозиторий её не сохраняйте.

---

## Шаг 2. Деплой функции в Cloudflare Workers

Требуется установленный Node.js (18+) и аккаунт Cloudflare (бесплатный тариф).

В Windows **PowerShell**:

```powershell
cd badge-api
npm install

# Вход в Cloudflare через браузер
npx wrangler login

# Секреты (хранятся только в шифрованном окружении Cloudflare Workers, не в файле/коде):
npx wrangler secret put DATABASE_URL
# Вставьте строку подключения postgresql://... из Neon и нажмите Enter

npx wrangler secret put ADMIN_SECRET
# Придумайте длинный случайный пароль (>= 24 символов) для выдачи значков

# Публикация Worker
npm run deploy
```

После `npm run deploy` Wrangler выведет адрес вашего API, например `https://driggy-badge-api.<ваш-субдомен>.workers.dev`.

---

## Шаг 3. Подключение адреса в Driggy

Укажите выданный базовый URL Worker (без слэша на конце) в `DriggyConfig.DEFAULT_BADGE_API_URL` в [DriggyConfig.java](../extension/src/main/java/dev/driggy/tiktok/DriggyConfig.java) и пересоберите APK (клиент сохранит данные в локальный кэш и будет сверять ETag каждые 30 минут).

Если адрес не задан или API недоступен, TikTok работает в штатном режиме по локальному кэшу/встроенным иконкам без падений.

---

## Шаг 4. Выдача и снятие значка через PowerShell

Секреты в коде указывать не нужно: передайте админ-пароль через переменную окружения `$env:DRIGGY_ADMIN_SECRET` (или скрипт запросит его интерактивно с маскированием ввода).

```powershell
cd badge-api\scripts

# Задайте секрет только для текущей сессии PowerShell:
$env:DRIGGY_ADMIN_SECRET = "ВАШ_ADMIN_SECRET"

# Выдать значок тестера публичному TikTok UID:
.\manage-badges.ps1 `
  -ApiUrl "https://driggy-badge-api.<ваш-субдомен>.workers.dev" `
  -Action grant `
  -Uid "7703223534797898774" `
  -BadgeId "tester"

# Отозвать значок:
.\manage-badges.ps1 `
  -ApiUrl "https://driggy-badge-api.<ваш-субдомен>.workers.dev" `
  -Action revoke `
  -Uid "7703223534797898774" `
  -BadgeId "tester"

# Проверить публичный snapshot:
.\manage-badges.ps1 `
  -ApiUrl "https://driggy-badge-api.<ваш-субдомен>.workers.dev" `
  -Action snapshot
```

Либо напрямую одной командой PowerShell (`Invoke-RestMethod`):

```powershell
$body = @{ uid = "7703223534797898774"; badge_id = "tester" } | ConvertTo-Json
Invoke-RestMethod -Method Post `
  -Uri "https://driggy-badge-api.<ваш-субдомен>.workers.dev/v1/admin/badges/grant" `
  -Headers @{ Authorization = "Bearer $env:DRIGGY_ADMIN_SECRET"; "Content-Type" = "application/json" } `
  -Body $body
```

---

## Локальное тестирование Worker

```powershell
cd badge-api
npm test
```
