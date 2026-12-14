# Пример патча в синтаксисе ReVanced Patcher (Kotlin)

В этой папке оставлен учебный шаблон патча смены региона в стиле `ReVanced Patcher`
(`bytecodePatch` + `dexlib2`):

- `SpoofRegionPatch.kt` — перехват `TelephonyManager` и `SubscriptionManager` в `dev.driggy.tiktok.RegionInterceptor`.

## Примечание про сборку через ReVanced CLI

- Этот `.kt`-файл рассчитан на перенос в официальный шаблон `revanced-patches-template`
  (https://github.com/ReVanced/revanced-patches-template) вместе со скомпилированным `extension/`.
- В официальных проектах ReVanced зависимости `app.revanced:revanced-patcher` скачиваются из
  GitHub Packages и требуют токен GitHub (`gpr.user` / `gpr.key` в `gradle.properties`).
- Для прямой сборки на Windows без GitHub-токенов и Gradle используй встроенный сборщик
  **Driggy** (`.\build.ps1 -Apk path\to\tiktok.apk`).
