<div align="center">
  <img src="assets-design/driggy-avatar-192.png" alt="Driggy" width="128" />
  <h1>Driggy</h1>
  <p><b>Автономная сборка пропатченного TikTok APK для Android с интерфейсом Material Design 3, локальными настройками и синхронизируемым профилем значков.</b></p>
</div>

---

## Что внутри Driggy

- **Один APK без лишних приложений:** всё собирается на ПК через Gradle-модуль `:builder` сразу в готовый подписанный TikTok APK (`dist/driggy-tiktok-<версия>.apk`).
- **Меню «Driggy» в настройках TikTok в стиле Material Design 3:** нативный пункт в `SettingContainerActivity` открывает экран `DriggySettingsActivity` (динамические цвета Material You на Android 12+, согласованная светлая/тёмная палитра с проверкой контраста WCAG, кнопки Filled/Tonal/Outlined/Text с целями нажатия от 48dp, встроенные в приложение Dialog, Bottom Sheet и Snackbar без системных `Toast`/`AlertDialog`).
- **Смена региона (230 стран):** каталог независимо сгенерирован из открытых стандартов ISO 3166-1 и ITU-T E.212 (`pbakondy/mcc-mnc-list`, MIT); подменяет `TelephonyManager`, `SubscriptionManager`, `SubscriptionInfo`, `SystemProperties.get` (`gsm.*`) и `Locale.getCountry()` без изменения языка интерфейса, с отдельным экраном выбора и поиска страны `DriggyRegionActivity`.
- **Темы, акцент и загрузка с фигурами:** динамический цвет обоев Android 12+ (Material You, Google LLC), запасной акцент и выбор палитры (`#RRGGBB`), переключение ярлыка приложения и подмена двойного индикатора загрузки TikTok через `LoadingShapesPatch`.
- **Видео, плеер, репост комментариев и лента:** скачивание без водяного знака, снятие запрета на сохранение, постоянная шкала перемотки, закрепление 2x (порог 72 dp), тихий старт, отключение двойного лайка, фильтрация рекламы, LIVE, фото, коротких клипов, репостов, авто-дубляжа и TikTok Shop, а также очистка трекинга ссылок, копирование и **репост комментариев** (`tt_comment_repost` + диалог Driggy).
- **ИИ-разметка и автопропуск рекламы:** кнопка «Сообщить о рекламе» в меню «Поделиться» вырезает фрагмент ролика (`от ... до ... сек`), а **«Автопропуск рекламы (ИИ)»** в разделе «Контроль ленты» автоматически определяет рекламные вставки по ключевым кадрам через Gemini + кэш Neon (`/v1/ads/auto-analyze`, `/v1/ads/segments`) и перематывает интеграцию или перелистывает рекламный ролик. Дополнительно **«Скрывать рекламу»** проверяет `Aweme.isAd`, `isSoftAd`, `AwemeRawAd`, `LinkAdData` и `AwemeCommerceStruct`.
- **Вход через Google всегда активен:** `GoogleAuthFallbackPatch` работает автоматически без отдельного переключателя, обычный вход TikTok (логин/почта/телефон + пароль) не затрагивается.
- **Профиль, настройка значков и отображение везде (Neon Postgres):** экран **«Профиль и значки»** показывает текущий вошедший аккаунт TikTok, ваш UID, живой предпросмотр активных значков, полный каталог Driggy и персональные настройки отображения (включение/скрытие каждого значка, выбор **главного** значка #1 рядом с ником и отображение в профиле, ленте, видео, комментариях, чатах и LIVE). Для UID администратора в главном меню Driggy открывается единая **«Панель администратора»** с вводом пароля (`ADMIN_SECRET` из облака Neon, без файлов секретов на ПК).

---

## Интерфейс Material Design 3 и скриншоты

Компоненты Material Design 3 нарисованы кодом на базе стандартных Android `View`/`Canvas`/`GradientDrawable` в [`DriggyMd3.java`](extension/src/main/java/dev/driggy/tiktok/DriggyMd3.java) вместо XML-тем Material Components (`Theme.Material3`), чтобы избежать конфликтов с темой и урезанным `resources.arsc` оригинального TikTok при компиляции в автономный `extension.dex`.

| Экран / диалог | Светлая тема | Тёмная тема | Описание |
| :--- | :--- | :--- | :--- |
| Главный экран настроек («Регион», «Профиль», разделы) | [`01-settings-main-light.png`](docs/screenshots/01-settings-main-light.png) | [`02-settings-main-dark.png`](docs/screenshots/02-settings-main-dark.png) | Карточки настроек M3 Expressive и строки навигации от 48dp |
| Выбор региона с поиском (230 стран) | [`03-region-picker-light.png`](docs/screenshots/03-region-picker-light.png) | [`04-region-picker-dark.png`](docs/screenshots/04-region-picker-dark.png) | Полноэкранный список `DriggyRegionActivity` с поиском по стране, ISO, MCC/MNC |
| Раздел «Профиль и значки» | [`05-badges-list-light.png`](docs/screenshots/05-badges-list-light.png) | [`06-badges-list-dark.png`](docs/screenshots/06-badges-list-dark.png) | Карточка текущего UID/аккаунта, настройка значков, выбор главного и полный каталог |
| Диалог значка (Material 3 Dialog) | [`07-badge-dialog-light.png`](docs/screenshots/07-badge-dialog-light.png) | [`08-badge-dialog-dark.png`](docs/screenshots/08-badge-dialog-dark.png) | Крупная иконка 64×64/128×128, название, описание и акцентная Filled-кнопка «Закрыть» |
| Раздел «О приложении» и лицензия | [`11-about-light.png`](docs/screenshots/11-about-light.png) | [`12-about-dark.png`](docs/screenshots/12-about-dark.png) | Версия сборки, проверка релизов GitHub, открытые стандарты (ISO/ITU) и условия GPL-3.0 |

---

## Проверка безопасности и версий при сборке

- Перед патчингом `:builder` объединяет `.apkm` / `.xapk` (если передан bundle) и **обязательно** сверяет сертификат APK с эталоном официального TikTok (`OFFICIAL_TIKTOK_CERT_SHA256` в `core/src/main/kotlin/dev/driggy/core/TikTokSignature.kt`). Если подпись не совпадает — сборка прекращается.
- Официально проверенная версия в `DriggyPatchEngine`: **`47.9.3`** (также протестировано на **`48.1.4`** с автоподбором отпечатков `dexlib2`). Другие версии разрешаются с предупреждением и подробным отчётом, если какой-либо отпечаток изменился.

---

## Как собрать готовый TikTok APK на Windows (PowerShell)

### 1. Требования
- **JDK 17 или новее** (например, JDK 21):
  ```powershell
  winget install EclipseAdoptium.Temurin.21.JDK
  java -version
  ```
- **Android SDK** (`platforms\android-XX\android.jar` для компиляции `extension.dex`, и `platform-tools\adb.exe` для установки по USB).

### 2. Настройка `local.properties`
В корне `Driggy\` укажи путь к Android SDK:
```properties
sdk.dir=C\:\\Users\\YOUR_NAME\\AppData\\Local\\Android\\Sdk
```

### 3. Сборка и установка через Gradle (PowerShell)

Вариант A — автоматическое скачивание проверенного `TikTok 47.9.3` и сборка APK:
```powershell
cd C:\path\to\Driggy
.\gradlew.bat test
.\gradlew.bat :builder:run --args="--download"
```

Вариант B — сборка из своего локального файла (`.apk`, `.apkm` или `.xapk`) с установкой сразу на телефон:
```powershell
.\gradlew.bat :builder:run --args="--input path\to\TikTok.apk --install"
```

Готовый подписанный APK сохраняется в:
`dist\driggy-tiktok-<версия>.apk`

Ключ релиза автоматически создаётся один раз в `work\driggy-release.p12` (не удаляй его, чтобы последующие сборки устанавливались поверх старой без сброса данных). **Перед самой первой установкой** удали официальный TikTok с телефона.

---

## Система значков и обучение ИИ (Neon + Vercel Relay + локальный кэш)

Основной сервер значков и ИИ-разметки работает на **Neon Functions + Neon Postgres + Neon Object Storage** ([`neon-backend/`](neon-backend/README.md)), а для стабильного доступа из РФ без VPN перед ним развёрнут лёгкий прокси [`relay-proxy/`](relay-proxy/README.md) (`https://driggy-api.vercel.app`). При необходимости можно также развернуть альтернативный read-only API значков на **Cloudflare Workers + Neon** из [`badge-api/`](badge-api/README.md):
1. Клиент загружает публичный snapshot значков (`GET /v1/badges/snapshot`) с `ETag` не чаще заданного в [`DriggyConfig.java`](extension/src/main/java/dev/driggy/tiktok/DriggyConfig.java) интервала (по умолчанию `30` минут), кэширует на устройстве и ищет совпадения **строго локально по `SHA-256(uid)`**, не отправляя просматриваемые профили и свои данные в сеть.
2. Оффлайн-иконки (`64×64` SVG и `128×128` PNG) лежат в [`config/badge_icons/`](config/badge_icons/) (`tester`, `developer`, `supporter`, `early_user`) и упаковываются в `assets/driggy_badges/`. Если API недоступен, клиент работает по локальному кэшу и [`config/badges.json`](config/badges.json) без падений.
3. Инструкция по развёртыванию базы в Neon, деплою `neon-backend` / `relay-proxy` и админ-выдаче значков находится в [`neon-backend/README.md`](neon-backend/README.md), [`relay-proxy/README.md`](relay-proxy/README.md) и [`badge-api/README.md`](badge-api/README.md).

---

## О входе через Google («Слишком много попыток»)

В переподписанном APK вход через Google проходит через официальный браузерный экран (Custom Tab AppAuth — сам обход подписи Play Services в `GoogleAuthFallbackPatch` срабатывает корректно).  
Сообщение **«Слишком много попыток»** возвращает **сервер авторизации TikTok (Passport API)** при серии быстрых попыток входа, несовпадении IP-адреса (например, без VPN при активном подменённом регионе) или антифрод-ограничении на свежую установку. Что помогает:
- Подождать 15–60 минут после частых попыток или войти через **почту / логин + пароль** (или код на почту).
- Для браузерного OAuth включить VPN, совпадающий с выбранным в Driggy регионом (либо временно отключить подмену региона в настройках Driggy на момент входа).

---

## Приватность и сетевые адреса

- Внутри пропатченного TikTok **нет** прокси-авторизации (Proof/MargyId), скрытого трекинга или сбора истории просмотров.
- Клиент обращается только к штатным серверам **TikTok** и **Google**, вручную при проверке обновлений к **GitHub Releases** (`UpdateChecker.java`, репозиторий [`SitikPlay/Driggy`](https://github.com/SitikPlay/Driggy)) и к встроенному релею **Driggy API** (`https://driggy-api.vercel.app` → **Neon Function API**) для синхронизации read-only снимка значков и добровольной отправки вырезанных фрагментов по кнопке «Сообщить о рекламе». Ключ Gemini `AI_API_KEY` и строка подключения `DATABASE_URL` хранятся строго в переменных окружения сервера Neon.
- Сетевой загрузчик на ПК (`ApkDownloader` в `:builder`) обращается к каталогу `MargyT` (`git.narez.xyz` / `margy.narez.xyz`) только по явному флагу `--download`, после чего проверяет подпись официального APK по SHA-256.

---

## Структура проекта

```text
Driggy/
├── core/                 # Парсинг AXML, объединение split-APK, проверка SHA-256 подписи, dexlib2 + apksig
├── patches/              # 11 байткод-патчей на отпечатках (включая ShareAdPatch и Google Auth)
├── extension/            # Код extension.dex (D8 --min-api 23), UI Material 3, вырезка клипов и Neon API
├── builder/              # CLI-сборщик на ПК для выпуска подписанного TikTok APK (--download / --input / --install)
├── neon-backend/         # Neon Functions + Neon Object Storage (drg-ad-clips) + Gemini анализ и база значков
├── relay-proxy/          # Vercel / Node прокси-релей (`https://driggy-api.vercel.app`) перед Neon Function API
├── badge-api/            # Альтернативный read-only API значков для Cloudflare Workers + Neon SQL-схема
├── config/               # Fallback-каталог (badges.json), SVG/PNG иконки (badge_icons/) и 230 регионов (regions.json)
├── docs/screenshots/     # Реальные скриншоты интерфейса Material Design 3 в светлой и тёмной темах
├── assets-design/        # SVG и адаптивные PNG иконки приложения (в т.ч. 3 варианта дизайна в icons/)
├── cli-patcher/          # Вспомогательный Python-сборщик и автотесты
├── LICENSE               # GNU GPL-3.0
├── NOTICE.md             # Атрибуция MargyT (GPL-3.0 + раздел 7) и план пересборки каталога регионов
└── README.md             # Инструкция сборки, настройки и список экранов
```
