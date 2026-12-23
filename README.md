<div align="center">
  <img src="assets-design/driggy-avatar-192.png" alt="Driggy" width="128" />
  <h1>Driggy</h1>
  <p><b>Автономная сборка пропатченного TikTok APK для Android с интерфейсом Material Design 3, локальными настройками и синхронизируемым профилем значков.</b></p>
</div>

**Примечание:** модификация Driggy разработана с помощью нейросети.

---

## Что внутри Driggy

- **Один APK без лишних приложений:** всё собирается на ПК через Gradle-модуль `:builder` сразу в готовый подписанный TikTok APK (`dist/Driggy <версия>.apk`).
- **Меню «Driggy» в настройках TikTok в стиле Material Design 3:** нативный пункт в `SettingContainerActivity` открывает экран `DriggySettingsActivity` (динамические цвета Material You на Android 12+, согласованная светлая/тёмная палитра с проверкой контраста WCAG, кнопки Filled/Tonal/Outlined/Text с целями нажатия от 48dp, встроенные в приложение Dialog, Bottom Sheet и Snackbar без системных `Toast`/`AlertDialog`).
- **Смена региона (230 стран):** каталог независимо сгенерирован из открытых стандартов ISO 3166-1 и ITU-T E.212 (`pbakondy/mcc-mnc-list`, MIT); подменяет `TelephonyManager`, `SubscriptionManager`, `SubscriptionInfo`, `SystemProperties.get` (`gsm.*`) и `Locale.getCountry()` без изменения языка интерфейса, с отдельным экраном выбора и поиска страны `DriggyRegionActivity`.
- **Темы, акцент и загрузка с фигурами:** динамический цвет обоев Android 12+ (Material You, Google LLC), запасной акцент и выбор палитры (`#RRGGBB`), переключение ярлыка приложения и подмена двойного индикатора загрузки TikTok через `LoadingShapesPatch`.
- **Видео, плеер, репост комментариев и лента:** скачивание без водяного знака, снятие запрета на сохранение, постоянная шкала перемотки, закрепление 2x (порог 72 dp), тихий старт, отключение двойного лайка, фильтрация рекламы, LIVE, фото, коротких клипов, репостов, авто-дубляжа и TikTok Shop, а также очистка трекинга ссылок, копирование и **репост комментариев** (`tt_comment_repost` + диалог Driggy).
- **ИИ-разметка и автопропуск рекламы:** кнопка «Сообщить о рекламе» в меню «Поделиться» вырезает фрагмент ролика (`от ... до ... сек`), а **«Автопропуск рекламы (ИИ)»** в разделе «Контроль ленты» автоматически определяет рекламные вставки по ключевым кадрам через ИИ и облачный кэш (`/v1/ads/auto-analyze`, `/v1/ads/segments`) и перематывает интеграцию или перелистывает рекламный ролик. Дополнительно **«Скрывать рекламу»** проверяет `Aweme.isAd`, `isSoftAd`, `AwemeRawAd`, `LinkAdData` и `AwemeCommerceStruct`.
- **Вход через Google всегда активен:** `GoogleAuthFallbackPatch` работает автоматически без отдельного переключателя, обычный вход TikTok (логин/почта/телефон + пароль) не затрагивается.
- **Профиль, настройка значков и отображение везде:** экран **«Профиль и значки»** показывает текущий вошедший аккаунт TikTok, ваш UID, живой предпросмотр активных значков, полный каталог Driggy и персональные настройки отображения (включение/скрытие каждого значка, выбор **главного** значка #1 рядом с ником и отображение в профиле, ленте, видео, комментариях, чатах и LIVE). До **1 января** всем пользователям Driggy автоматически выдаётся значок **«Ранний пользователь»**. Для UID администратора в главном меню Driggy открывается **«Панель администратора»** с вводом серверного пароля (`ADMIN_SECRET`), без файлов секретов на ПК.

---

## Интерфейс Material Design 3 и скриншоты

Компоненты Material Design 3 нарисованы кодом на базе стандартных Android `View`/`Canvas`/`GradientDrawable` в [`DriggyMd3.java`](extension/src/main/java/dev/driggy/tiktok/DriggyMd3.java) вместо XML-тем Material Components (`Theme.Material3`), чтобы избежать конфликтов с темой и урезанным `resources.arsc` оригинального TikTok при компиляции в автономный `extension.dex`.

| Экран / диалог | Светлая тема | Тёмная тема | Описание |
| :--- | :--- | :--- | :--- |
| Главный экран настроек | [`home_md3_light.png`](docs/screenshots/home_md3_light.png) | [`home_md3_dark.png`](docs/screenshots/home_md3_dark.png) | Быстрые функции и разделы Driggy |
| Первый запуск | [`onboarding_md3_light.png`](docs/screenshots/onboarding_md3_light.png) | [`onboarding_md3_dark.png`](docs/screenshots/onboarding_md3_dark.png) | Выбор темы и начальных настроек |
| Оформление | [`subscreen_appearance_md3_light.png`](docs/screenshots/subscreen_appearance_md3_light.png) | [`subscreen_appearance_md3_dark.png`](docs/screenshots/subscreen_appearance_md3_dark.png) | Миниатюры тем, акцент и цвета |
| Лента и фильтры | [`subscreen_feed_md3_light.png`](docs/screenshots/subscreen_feed_md3_light.png) | [`subscreen_feed_md3_dark.png`](docs/screenshots/subscreen_feed_md3_dark.png) | Фильтры ленты и рекламы |
| Огоньки | [`streaks_md3_light.png`](docs/screenshots/streaks_md3_light.png) | [`streaks_md3_dark.png`](docs/screenshots/streaks_md3_dark.png) | Автопродление и время отправки |
| Конфиденциальность | [`privacy_data_md3_light.png`](docs/screenshots/privacy_data_md3_light.png) | [`privacy_data_md3_dark.png`](docs/screenshots/privacy_data_md3_dark.png) | Сетевые данные и удаление |
| Диалог | [`dialog_md3_light.png`](docs/screenshots/dialog_md3_light.png) | [`dialog_md3_dark.png`](docs/screenshots/dialog_md3_dark.png) | Диалог в стиле Material You |
| О Driggy | [`subscreen_about_md3_light.png`](docs/screenshots/subscreen_about_md3_light.png) | [`subscreen_about_md3_dark.png`](docs/screenshots/subscreen_about_md3_dark.png) | Версия и сведения о проекте |

---

## Проверка безопасности и версий при сборке

- Сборщик `:builder` принимает APK и наборы `.apks`, `.apkm`, `.xapk`. Он сверяет сертификат с эталоном официального TikTok (`OFFICIAL_TIKTOK_CERT_SHA256` в `core/src/main/kotlin/dev/driggy/core/TikTokSignature.kt`) и прекращает сборку при несовпадении.
- Основная версия TikTok для сборки Driggy — **48.3.3** (`2024803030`). Версия **48.2.4** также собирается без предупреждения о версии. Для остальных версий, включая ранее проверенные `47.9.3` и `48.1.4`, сборщик выводит предупреждение. В конце сборки проверьте отчёт по каждому патчу.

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

Вариант A — автоматическое скачивание официального APK и сборка релизного APK:
```powershell
cd C:\path\to\Driggy
.\gradlew.bat test
.\gradlew.bat :builder:run --args="--download"
```

Вариант B — сборка из локального файла с установкой сразу на телефон
```powershell
.\gradlew.bat :builder:run --args="--input TikTok_48.3.3_2024803030.apks --install"
```

Готовый подписанный APK сохраняется в:
`dist\Driggy <версия>.apk`

Ключ релиза автоматически создаётся один раз в `work\driggy-release.p12` (не удаляй его, чтобы последующие сборки устанавливались поверх старой без сброса данных). **Перед самой первой установкой** удали официальный TikTok с телефона.

---

## Система значков, ИИ-анализ и локальный кэш

Серверная часть вынесена в отдельные модули [`neon-backend/`](neon-backend/README.md), [`relay-proxy/`](relay-proxy/README.md) и [`badge-api/`](badge-api/README.md):
1. Клиент загружает публичный snapshot значков (`GET /v1/badges/snapshot`) с `ETag` не чаще заданного в [`DriggyConfig.java`](extension/src/main/java/dev/driggy/tiktok/DriggyConfig.java) интервала (по умолчанию `30` минут), кэширует на устройстве и ищет совпадения **строго локально по `SHA-256(uid)`**, не отправляя просматриваемые профили в сеть. До 1 января текущий аккаунт пользователя однократно регистрирует значок `early_user` (`POST /v1/badges/early-user`).
2. Оффлайн-иконки (`64×64` SVG и `128×128` PNG) лежат в [`config/badge_icons/`](config/badge_icons/) (`tester`, `developer`, `supporter`, `early_user`) и упаковываются в `assets/driggy_badges/`. Если API недоступен, клиент работает по локальному кэшу и [`config/badges.json`](config/badges.json) без падений.
3. Инструкция по развёртыванию сервера, прокси и выдаче значков находится в [`neon-backend/README.md`](neon-backend/README.md), [`relay-proxy/README.md`](relay-proxy/README.md) и [`badge-api/README.md`](badge-api/README.md).

---

## О входе через Google («Слишком много попыток»)

В переподписанном APK вход через Google проходит через официальный браузерный экран (Custom Tab AppAuth — сам обход подписи Play Services в `GoogleAuthFallbackPatch` срабатывает корректно).  
Сообщение **«Слишком много попыток»** возвращает **сервер авторизации TikTok (Passport API)** при серии быстрых попыток входа, несовпадении IP-адреса (например, без VPN при активном подменённом регионе) или антифрод-ограничении на свежую установку. Что помогает:
- Подождать 15–60 минут после частых попыток или войти через **почту / логин + пароль** (или код на почту).
- Для браузерного OAuth включить VPN, совпадающий с выбранным в Driggy регионом (либо временно отключить подмену региона в настройках Driggy на момент входа).

---

## Приватность и сетевые адреса

- Внутри пропатченного TikTok **нет** прокси-авторизации (Proof/MargyId), скрытого трекинга или сбора истории просмотров.
- Клиент обращается к штатным серверам **TikTok** и **Google**, вручную при проверке обновлений к **GitHub Releases** (`UpdateChecker.java`, репозиторий [`SitikPlay/Driggy`](https://github.com/SitikPlay/Driggy)) и к **Driggy API** (`https://driggy-api.vercel.app`) для снимка значков, сохранения выбранного главного значка и видимости значков по номеру аккаунта, а также анализа рекламных вставок. При новой установке Driggy восстанавливает настройки значков после входа в тот же аккаунт. Синхронизацию можно отключить и удалить её данные в настройках конфиденциальности. Ключ ИИ (`AI_API_KEY`), пароль администратора (`ADMIN_SECRET`) и строка подключения к БД (`DATABASE_URL`) хранятся строго в переменных окружения сервера.
- Сетевой загрузчик на ПК (`ApkDownloader` в `:builder`) обращается к каталогу `MargyT` (`git.narez.xyz` / `margy.narez.xyz`) только по явному флагу `--download`, после чего проверяет подпись официального APK по SHA-256.

---

## Сообщество

- TikTok: `@driggy.dev`
- Telegram: `@driggytok`

---

## Структура проекта

```text
Driggy/
├── core/                 # Парсинг AXML, объединение split-APK, проверка SHA-256 подписи, dexlib2 + apksig
├── patches/              # 13 патчей, включая голосовой поиск и поддержку огоньков
├── extension/            # Код extension.dex (D8 --min-api 23), UI Material 3, вырезка клипов и клиент API
├── builder/              # CLI-сборщик на ПК для выпуска подписанного TikTok APK (--download / --input / --install)
├── neon-backend/         # Серверный API значков, объектное хранилище клипов (drg-ad-clips) и ИИ-анализ
├── relay-proxy/          # Прокси-релей перед серверным API (`https://driggy-api.vercel.app`)
├── badge-api/            # Альтернативный read-only API значков для Cloudflare Workers + SQL-схема Postgres
├── config/               # Fallback-каталог (badges.json), SVG/PNG иконки (badge_icons/) и 230 регионов (regions.json)
├── docs/screenshots/     # Реальные скриншоты интерфейса Material Design 3 в светлой и тёмной темах
├── assets-design/        # SVG и адаптивные PNG иконки приложения (в т.ч. 3 варианта дизайна в icons/)
├── cli-patcher/          # Вспомогательный Python-сборщик и автотесты
├── LICENSE               # GNU GPL-3.0
├── NOTICE.md             # Атрибуция MargyT (GPL-3.0 + раздел 7) и план пересборки каталога регионов
└── README.md             # Инструкция сборки, настройки и список экранов
```
