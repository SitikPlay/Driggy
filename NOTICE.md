# Лицензионное уведомление и атрибуция (NOTICE)

Проект **Driggy** распространяется под лицензией **GNU General Public License v3.0 or later (`GPL-3.0-or-later`)** (полный текст см. в файле [LICENSE](LICENSE)).

---

## 1. Атрибуция проекта MargyT и условия раздела 7 GPLv3

В основе ряда модулей и справочных данных **Driggy** лежит открытый проект **MargyT**:

- Репозиторий: <https://git.narez.xyz/narezany/MargyT>
- Автор проекта: **@narezany** (`Copyright (C) narezany and contributors`)
- Участники и сторонний код, указанные в самом MargyT: **@tremorttcuz / @ttcuz** (интеграция в настройки TikTok и ряд патчей).
- Лицензия MargyT (с версии 1.24 и далее): **GNU GPL-3.0** с дополнительными условиями по разделу 7 (`ADDITIONAL-TERMS.md`). Код, внесённый до 0.23.2, изначально публиковался под MIT.

Согласно требованиям GPL-3.0 и `ADDITIONAL-TERMS.md` (раздел 7):
1. **Driggy является независимой производной модификацией (форком)** и **не** создаётся, не поддерживается и не одобряется автором MargyT. Ответственность за работу сборок Driggy несут авторы Driggy, а не `@narezany`.
2. Уведомления об авторах MargyT (`@narezany`, `@ttcuz`), ссылка на оригинальный репозиторий и сведения о лицензии сохранены как в данном файле и заголовках исходного кода, так и непосредственно на главном экране настроек внутри приложения (**«Настройки Driggy»** → раздел «Регион и система» / **«О приложении Driggy»**).
3. Фирменные наименования **"Margy"**, **"MargyT"** и оригинальная иконка MargyT исключены из прав на товарное использование по разделу 7(e) и **не используются** в Driggy в качестве собственного бренда. Проект носит имя **Driggy**, использует собственные пакеты (`dev.driggy.*`) и собственные иконки.
4. Все производные и модифицированные компоненты распространяются открыто на условиях **GPL-3.0-or-later** с сохранением указанных условий атрибуции (при распространении бинарных или исходных сборок необходимо также сохранять раздел уведомлений внутри настроек без сокрытия и уменьшения).

---

## 2. Классификация файлов и происхождения кода в Driggy

### А. Заимствования и внешние открытые источники
- `config/regions.json`, `cli-patcher/config/regions.json`, `extension/src/main/java/dev/driggy/tiktok/RegionCatalog.java` — каталог **230 стран** (ISO 3166-1 alpha-2, `MCC`, `MNC`, основной оператор), **сгенерирован независимо** с помощью [`cli-patcher/scripts/generate_regions.py`](cli-patcher/scripts/generate_regions.py) по стандартам **ITU-T Recommendation E.212** и **ISO 3166-1** из открытого датасета [`pbakondy/mcc-mnc-list`](https://github.com/pbakondy/mcc-mnc-list) (`Copyright (c) 2016 Peter Bakondy`, лицензия **MIT**). Таблица регионов MargyT полностью исключена.
- `builder/src/main/kotlin/dev/driggy/builder/ApkDownloader.kt` — содержит опциональный загрузчик APK из каталога MargyT для ПК-утилиты сборки (активируется **только по явному выбору пользователя**).

### Б. Модули на основе идей/архитектуры перехвата MargyT (переписаны на этапе 1)
Нижеперечисленные файлы опираются на найденные в MargyT точки перехвата методов TikTok (`dexlib2` вместо Python `dexpatch.py` или схожие hook-интерфейсы), однако их логика и структура переписаны заново для кодовой базы Driggy:

- **Расширение (`extension/src/main/java/dev/driggy/tiktok/`)**:
  - `RegionInterceptor.java` *(по мотивам `Region.java` + собственные проверки `gsm.*` / `Locale` / `SubscriptionInfo`)*
  - `DownloadHook.java` и `WatermarkHook.java` *(по мотивам `Download.java` и `Watermark.java`)*
  - `LoadingHook.java` *(по мотивам `Loading.java`: общий целевой поиск `PorterDuffXfermode` + `setProgressBarInfo`; реализация заменена на zero-allocation `ProbeCanvas` и кривые Безье)*
  - `PlayerHook.java` *(по мотивам `Seekbar.java`; управление 2x и отключение двойного лайка `IDiggComponentAbility` реализованы независимо)*
  - `FlagsHook.java` *(по мотивам `Flags.java`: общие флаги скорости 2x, рекламы и маппинг `SettingsManager`; добавлены независимые флаги паузы и магазина)*
  - `DriggyComposeRow.java` и `DriggySettingsInjector.java` *(архитектура Compose-инъекции и lifecycle-хука по мотивам `SettingsCell.java` / `SettingsRow.java` / `@ttcuz`, переписаны на `BridgeSpec` + `FunctionAdapter`; таймер фокуса и тихий старт — независимые)*
  - `PrivacyHook.java` *(идея очистки ссылок и меню комментариев по мотивам `ShareLinks.java` / `Comments.java`; реализовано полностью офлайн через `android.net.Uri` без сетевых запросов)*
  - `FeedHook.java` *(базовые фильтры `FeedItemList` / `SearchMixFeedList` / LIVE / фото по мотивам `Feed.java` + независимые фильтры длительности, репостов и авто-дубляжа)*
  - `DriggyThemeSkin.java` *(по мотивам `Skin.java`; чтение фона переписано без снятия bitmap-скриншотов)*
  - `BadgeHook.java` *(по мотивам `Badge.java` / `Badges.java`: zero-width маркеры и формат `badges.json`; дополнено 5-символьным base-4 кодированием, векторным щитом и локальным инспектором UID)*
  - `AccentHook.java` *(базовая идея подмены `0xFFFE2C55` и обоев по мотивам `Accent.java` / `Palette.java`; расширена независимо для Compose-палитр, `TuxIconDrawable`, `TuxAlertBadgeLayout`, переключателей и Lottie)*
  - `AppIconSwitcher.java` *(переключение `<activity-alias>` по мотивам `Launcher.java`)*
- **Патчи байткода (`patches/src/main/kotlin/dev/driggy/patches/`)**:
  - `SpoofRegionPatch.kt`, `GoogleAuthFallbackPatch.kt`, `DownloadNoWatermarkPatch.kt`, `BadgesPatch.kt`, `LoadingShapesPatch.kt`, `ComposeSettingsRowPatch.kt`, `PlayerEnhancementsPatch.kt`, `PrivacyAndCommentsPatch.kt`, `FeedFilterPatch.kt`, `AccentColorPatch.kt` *(написаны на Kotlin + `dexlib2` с использованием отпечатков вместо Python `dexpatch.py`; многие целевые сигнатуры TikTok пересекаются с MargyT)*.
- **ПК-утилита (`cli-patcher/`)**:
  - `cli-patcher/patcher/apkzip.py` *(полностью переписан с нуля на стандартном модуле `zipfile` вместо ручного разбора ZIP)*, `cli-patcher/patches/region_patch.py`, `cli-patcher/patches/google_auth_patch.py`.

### В. Независимо написанные компоненты Driggy
- `core/` (`ApkBuilder.kt`, `ArscMerger.kt`, `AxmlEditor.kt`, `DexPatcher.kt`, `DriggyPatchEngine.kt`, `Fingerprint.kt`, `MinimalX509Builder.kt`, `SplitApkMerger.kt`, `TikTokSignature.kt`)
- `builder/` (`Main.kt`, `BadgeAssetsLoader.kt`)
- `extension/` собственные модули конфигурации и UI (`DriggyConfig.java`, `AppContext.java`, `DriggyInitProvider.java`, `DriggyMd3.java`, `DriggyRegionActivity.java`, `DriggySettingsActivity.java`)
- `patches/` (`DriggyPatches.kt`, `PatchHelpers.kt`)

---

## 3. Независимые модули Driggy (профиль, значки Neon и ИИ-разметка рекламы)

- В расширении клиента (`extension/`) используется единый встроенный API через Vercel-релей (`https://driggy-api.vercel.app` → сервер Neon Function) только для read-only снимка значков (сравнение по SHA-256 от UID выполняется локально) и добровольной отправки пользователем вырезанного фрагмента видео через кнопку **«Сообщить о рекламе»** в меню «Поделиться».
- Никаких схем авторизации `Proof`/`MargyId`, телеметрии устройства или скрытых сборов данных нет.
- Официальный APK TikTok в данный репозиторий не включён и не распространяется.
- Название и дизайн-система **Material You / Material 3** являются собственностью корпорации **Google LLC (Google Corporation)** и реализуются локально в рамках рекомендаций Android UI.
