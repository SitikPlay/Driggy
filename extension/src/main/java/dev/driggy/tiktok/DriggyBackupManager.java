/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Экспорт и импорт локальных пользовательских настроек Driggy.
 *
 * Приватность и целостность:
 * - экспортирует только локальные параметры (тема, акцент, маскировка иконки, регион, фильтры, плеер, доп. функции);
 * - никогда не включает секреты, токены, номер аккаунта, огоньки и настройки/снимок значков;
 * - проверяет номер схемы и типы всех полей ДО записи и применяет восстановление целиком атомарно.
 */
public final class DriggyBackupManager {

    public static final int CURRENT_SCHEMA_VERSION = 3;
    public static final int MIN_SUPPORTED_SCHEMA_VERSION = 1;
    static final int MAX_BACKUP_BYTES = 512 * 1024;
    private static final String FORMAT_APP_ID = "Driggy";

    public static final class BackupDiffItem {
        public final String label;
        public final String oldValue;
        public final String newValue;

        public BackupDiffItem(String label, String oldValue, String newValue) {
            this.label = label;
            this.oldValue = oldValue;
            this.newValue = newValue;
        }
    }

    static final class BackupData {
        final int schemaVersion;
        final boolean migratedFromOlder;
        final String sourceDriggyVersion;
        final long exportedAtMs;
        final int uiThemeMode;
        final boolean amoledDark;
        final int accentMode;
        final int accentColor;
        final String fontPreset;
        final boolean disguiseAsTikTok;
        final boolean regionEnabled;
        final String regionCountry;
        final List<String> favoriteSettingIds;
        final boolean noWatermark;
        final boolean alwaysSave;
        final boolean alwaysSeekbar;
        final boolean speedLock;
        final int speedCancelLevel;
        final boolean antiDoubleLike;
        final boolean muteOnStart;
        final boolean videoChapters;
        final boolean hideAds;
        final boolean hideShortClips;
        final boolean hideReposts;
        final boolean hideAutoDub;
        final boolean hideLive;
        final boolean hideTopLiveButton;
        final boolean hidePhotos;
        final boolean hideShop;
        final boolean hideAiContent;
        final boolean hidePauseSearch;
        final int focusLimitMin;
        final boolean cleanShareLinks;
        final boolean copyComments;
        final boolean commentRepost;
        final boolean tiktokNewEmojis;

        BackupData(
                int schemaVersion,
                boolean migratedFromOlder,
                String sourceDriggyVersion,
                long exportedAtMs,
                int uiThemeMode,
                boolean amoledDark,
                int accentMode,
                int accentColor,
                String fontPreset,
                boolean disguiseAsTikTok,
                boolean regionEnabled,
                String regionCountry,
                List<String> favoriteSettingIds,
                boolean noWatermark,
                boolean alwaysSave,
                boolean alwaysSeekbar,
                boolean speedLock,
                int speedCancelLevel,
                boolean antiDoubleLike,
                boolean muteOnStart,
                boolean videoChapters,
                boolean hideAds,
                boolean hideShortClips,
                boolean hideReposts,
                boolean hideAutoDub,
                boolean hideLive,
                boolean hideTopLiveButton,
                boolean hidePhotos,
                boolean hideShop,
                boolean hideAiContent,
                boolean hidePauseSearch,
                int focusLimitMin,
                boolean cleanShareLinks,
                boolean copyComments,
                boolean commentRepost,
                boolean tiktokNewEmojis
        ) {
            this.schemaVersion = schemaVersion;
            this.migratedFromOlder = migratedFromOlder;
            this.sourceDriggyVersion = sourceDriggyVersion;
            this.exportedAtMs = exportedAtMs;
            this.uiThemeMode = uiThemeMode;
            this.amoledDark = amoledDark;
            this.accentMode = accentMode;
            this.accentColor = accentColor;
            this.fontPreset = fontPreset != null ? fontPreset : DriggyConfig.FONT_STANDARD;
            this.disguiseAsTikTok = disguiseAsTikTok;
            this.regionEnabled = regionEnabled;
            this.regionCountry = regionCountry;
            this.favoriteSettingIds = favoriteSettingIds != null
                    ? new ArrayList<String>(favoriteSettingIds)
                    : new ArrayList<String>();
            this.noWatermark = noWatermark;
            this.alwaysSave = alwaysSave;
            this.alwaysSeekbar = alwaysSeekbar;
            this.speedLock = speedLock;
            this.speedCancelLevel = speedCancelLevel;
            this.antiDoubleLike = antiDoubleLike;
            this.muteOnStart = muteOnStart;
            this.videoChapters = videoChapters;
            this.hideAds = hideAds;
            this.hideShortClips = hideShortClips;
            this.hideReposts = hideReposts;
            this.hideAutoDub = hideAutoDub;
            this.hideLive = hideLive;
            this.hideTopLiveButton = hideTopLiveButton;
            this.hidePhotos = hidePhotos;
            this.hideShop = hideShop;
            this.hideAiContent = hideAiContent;
            this.hidePauseSearch = hidePauseSearch;
            this.focusLimitMin = focusLimitMin;
            this.cleanShareLinks = cleanShareLinks;
            this.copyComments = copyComments;
            this.commentRepost = commentRepost;
            this.tiktokNewEmojis = tiktokNewEmojis;
        }
    }

    public static final class ParseResult {
        public final boolean ok;
        public final BackupData data;
        public final String errorMessage;

        private ParseResult(boolean ok, BackupData data, String errorMessage) {
            this.ok = ok;
            this.data = data;
            this.errorMessage = errorMessage == null ? "" : errorMessage;
        }

        static ParseResult success(BackupData data) {
            return new ParseResult(true, data, "");
        }

        static ParseResult failure(String errorMessage) {
            return new ParseResult(false, null, errorMessage);
        }
    }

    private DriggyBackupManager() {}

    public static String exportToJson(Context context) {
        if (context != null) {
            AppContext.init(context.getApplicationContext() != null ? context.getApplicationContext() : context);
        }
        DriggyConfig.prefs();
        try {
            JSONObject root = new JSONObject();
            root.put("app", FORMAT_APP_ID);
            root.put("schema_version", CURRENT_SCHEMA_VERSION);
            root.put("driggy_version", DriggyConfig.DRIGGY_RELEASE_VERSION);
            root.put("exported_at_ms", System.currentTimeMillis());

            JSONObject s = new JSONObject();
            s.put(DriggyConfig.KEY_UI_THEME_MODE, DriggyConfig.uiThemeMode());
            s.put(DriggyConfig.KEY_AMOLED_DARK, DriggyConfig.amoledDark());
            s.put(DriggyConfig.KEY_ACCENT_MODE, DriggyConfig.accentMode());
            s.put(DriggyConfig.KEY_ACCENT_COLOR, DriggyConfig.storedAccentColor());
            String exportFont = DriggyConfig.fontPreset();
            if (DriggyConfig.FONT_CUSTOM.equals(exportFont)) {
                exportFont = DriggyConfig.FONT_STANDARD;
            }
            s.put(DriggyConfig.KEY_FONT_PRESET, exportFont);
            s.put(DriggyConfig.KEY_DISGUISE_TIKTOK, DriggyConfig.disguiseAsTikTok());

            s.put(DriggyConfig.KEY_REGION_ENABLED, DriggyConfig.isRegionEnabled());
            s.put(DriggyConfig.KEY_REGION_COUNTRY, DriggyConfig.regionIso());
            s.put(DriggyConfig.KEY_FAVORITE_SETTINGS, joinCsv(DriggyConfig.favoriteSettingIds()));

            s.put(DriggyConfig.KEY_NO_WATERMARK, DriggyConfig.noWatermark());
            s.put(DriggyConfig.KEY_ALWAYS_SAVE, DriggyConfig.alwaysAllowSave());
            s.put(DriggyConfig.KEY_ALWAYS_SEEKBAR, DriggyConfig.alwaysSeekbar());
            s.put(DriggyConfig.KEY_SPEED_LOCK, DriggyConfig.speedLock());
            s.put(DriggyConfig.KEY_SPEED_CANCEL_LEVEL, DriggyConfig.speedCancelLevel());
            s.put(DriggyConfig.KEY_ANTI_DOUBLE_LIKE, DriggyConfig.antiAccidentalLike());
            s.put(DriggyConfig.KEY_MUTE_ON_START, DriggyConfig.muteOnLaunch());
            s.put(DriggyConfig.KEY_VIDEO_CHAPTERS, DriggyConfig.videoChaptersEnabled());
            s.put(DriggyConfig.KEY_HIDE_PAUSE_SEARCH, DriggyConfig.hidePauseSearch());

            s.put(DriggyConfig.KEY_HIDE_ADS, DriggyConfig.hideAds());
            s.put(DriggyConfig.KEY_HIDE_AI_CONTENT, DriggyConfig.hideAiContent());
            s.put(DriggyConfig.KEY_HIDE_LIVE, DriggyConfig.hideLive());
            s.put(DriggyConfig.KEY_HIDE_TOP_LIVE, DriggyConfig.hideTopLiveButton());
            s.put(DriggyConfig.KEY_HIDE_PHOTOS, DriggyConfig.hidePhotos());
            s.put(DriggyConfig.KEY_HIDE_SHORT_CLIPS, DriggyConfig.hideShortClips());
            s.put(DriggyConfig.KEY_HIDE_REPOSTS, DriggyConfig.hideReposts());
            s.put(DriggyConfig.KEY_HIDE_AUTO_DUB, DriggyConfig.hideAutoDub());
            s.put(DriggyConfig.KEY_HIDE_SHOP, DriggyConfig.hideShop());
            s.put(DriggyConfig.KEY_FOCUS_LIMIT_MIN, DriggyConfig.focusLimitMinutes());

            s.put(DriggyConfig.KEY_CLEAN_SHARE_LINKS, DriggyConfig.cleanShareLinks());
            s.put(DriggyConfig.KEY_COPY_COMMENTS, DriggyConfig.copyComments());
            s.put(DriggyConfig.KEY_COMMENT_REPOST, DriggyConfig.commentRepost());
            s.put(DriggyConfig.KEY_TIKTOK_NEW_EMOJIS, DriggyConfig.tiktokNewEmojis());

            root.put("settings", s);
            return root.toString(2);
        } catch (Throwable t) {
            return "{}";
        }
    }

    public static ParseResult parseAndValidate(String rawJson) {
        if (rawJson == null || rawJson.trim().isEmpty()) {
            return ParseResult.failure("Файл резервной копии пуст.");
        }
        if (rawJson.length() > MAX_BACKUP_BYTES) {
            return ParseResult.failure("Файл слишком большой для копии настроек Driggy.");
        }
        String trimmed = rawJson.trim();
        if (!trimmed.startsWith("{")) {
            return ParseResult.failure("Неверный формат файла: ожидается резервная копия Driggy.");
        }
        try {
            JSONObject root = new JSONObject(trimmed);
            String app = root.optString("app", "").trim();
            if (!app.isEmpty() && !FORMAT_APP_ID.equalsIgnoreCase(app)) {
                return ParseResult.failure("Этот файл создан не в Driggy.");
            }
            if (!root.has("schema_version") || root.isNull("schema_version")) {
                return ParseResult.failure("Файл повреждён: отсутствует номер схемы копии.");
            }
            Object rawSchema = root.get("schema_version");
            if (!(rawSchema instanceof Number) || (rawSchema instanceof Double) || (rawSchema instanceof Float)) {
                return ParseResult.failure("Файл повреждён: некорректный номер схемы.");
            }
            int schema = ((Number) rawSchema).intValue();
            if (schema < MIN_SUPPORTED_SCHEMA_VERSION) {
                return ParseResult.failure("Схема копии устарела и не поддерживается.");
            }
            if (schema > CURRENT_SCHEMA_VERSION) {
                return ParseResult.failure("Копия создана в более новой версии Driggy (схема " + schema
                        + "). Обновите приложение, чтобы восстановить её.");
            }

            if (!root.has("settings") || !(root.opt("settings") instanceof JSONObject)) {
                return ParseResult.failure("Файл повреждён: отсутствует блок настроек.");
            }
            JSONObject s = root.getJSONObject("settings");
            if (s.length() == 0) {
                return ParseResult.failure("Файл повреждён: список настроек пуст.");
            }

            boolean allowLegacyMissing = (schema == 1);
            boolean allowV3Optional = (schema < 3);
            int uiThemeMode = readIntStrict(s, DriggyConfig.KEY_UI_THEME_MODE,
                    allowLegacyMissing ? legacyThemeModeFallback(s, DriggyConfig.THEME_BASE) : null,
                    DriggyConfig.THEME_BASE, DriggyConfig.THEME_MATERIAL_YOU, "ui_theme_mode");
            boolean amoledDark = readBoolStrict(s, DriggyConfig.KEY_AMOLED_DARK,
                    allowLegacyMissing ? Boolean.FALSE : null, "amoled_dark");
            int accentMode = readIntStrict(s, DriggyConfig.KEY_ACCENT_MODE,
                    allowLegacyMissing ? Integer.valueOf(DriggyConfig.ACCENT_MODE_MATERIAL_YOU) : null,
                    DriggyConfig.ACCENT_MODE_CUSTOM, DriggyConfig.ACCENT_MODE_MATERIAL_YOU, "accent_mode");
            int accentColor = readAccentColorStrict(s, allowLegacyMissing);
            String fontPreset = readFontPresetStrict(s, allowV3Optional);
            boolean disguise = readBoolStrict(s, DriggyConfig.KEY_DISGUISE_TIKTOK,
                    allowLegacyMissing ? Boolean.FALSE : null, "disguise_as_tiktok");

            boolean regionEnabled = readBoolStrict(s, DriggyConfig.KEY_REGION_ENABLED,
                    allowLegacyMissing ? Boolean.TRUE : null, "region_enabled");
            String regionIso = readRegionIsoStrict(s, regionEnabled, allowLegacyMissing);
            List<String> favoriteIds = readFavoriteIdsStrict(s, allowV3Optional);

            boolean noWatermark = readBoolStrict(s, DriggyConfig.KEY_NO_WATERMARK,
                    allowLegacyMissing ? Boolean.TRUE : null, "no_watermark");
            boolean alwaysSave = readBoolStrict(s, DriggyConfig.KEY_ALWAYS_SAVE,
                    allowLegacyMissing ? Boolean.TRUE : null, "always_save");
            boolean alwaysSeekbar = readBoolStrict(s, DriggyConfig.KEY_ALWAYS_SEEKBAR,
                    allowLegacyMissing ? Boolean.TRUE : null, "always_seekbar");
            boolean speedLock = readBoolStrict(s, DriggyConfig.KEY_SPEED_LOCK,
                    allowLegacyMissing ? Boolean.TRUE : null, "speed_lock");
            int speedCancelLevel = readIntStrict(s, DriggyConfig.KEY_SPEED_CANCEL_LEVEL,
                    allowLegacyMissing ? Integer.valueOf(1) : null, 0, 2, "speed_cancel_level");
            boolean antiDoubleLike = readBoolStrict(s, DriggyConfig.KEY_ANTI_DOUBLE_LIKE,
                    allowLegacyMissing ? Boolean.FALSE : null, "anti_double_like");
            boolean muteOnStart = readBoolStrict(s, DriggyConfig.KEY_MUTE_ON_START,
                    allowLegacyMissing ? Boolean.FALSE : null, "mute_on_start");
            boolean videoChapters = readBoolStrict(s, DriggyConfig.KEY_VIDEO_CHAPTERS,
                    allowLegacyMissing ? Boolean.TRUE : null, "video_chapters");
            boolean hidePauseSearch = readBoolStrict(s, DriggyConfig.KEY_HIDE_PAUSE_SEARCH,
                    allowLegacyMissing ? Boolean.FALSE : null, "hide_pause_search");

            boolean hideAds = readBoolStrict(s, DriggyConfig.KEY_HIDE_ADS,
                    allowLegacyMissing ? Boolean.TRUE : null, "hide_ads");
            boolean hideAi = readBoolStrict(s, DriggyConfig.KEY_HIDE_AI_CONTENT,
                    allowLegacyMissing ? Boolean.FALSE : null, "hide_ai_content");
            boolean hideLive = readBoolStrict(s, DriggyConfig.KEY_HIDE_LIVE,
                    allowLegacyMissing ? Boolean.FALSE : null, "hide_live");
            boolean hideTopLive = readBoolStrict(s, DriggyConfig.KEY_HIDE_TOP_LIVE,
                    allowLegacyMissing ? Boolean.FALSE : null, "hide_top_live_button");
            boolean hidePhotos = readBoolStrict(s, DriggyConfig.KEY_HIDE_PHOTOS,
                    allowLegacyMissing ? Boolean.FALSE : null, "hide_photos");
            boolean hideShort = readBoolStrict(s, DriggyConfig.KEY_HIDE_SHORT_CLIPS,
                    allowLegacyMissing ? Boolean.FALSE : null, "hide_short_clips");
            boolean hideReposts = readBoolStrict(s, DriggyConfig.KEY_HIDE_REPOSTS,
                    allowLegacyMissing ? Boolean.FALSE : null, "hide_reposts");
            boolean hideAutoDub = readBoolStrict(s, DriggyConfig.KEY_HIDE_AUTO_DUB,
                    allowLegacyMissing ? Boolean.FALSE : null, "hide_auto_dub");
            boolean hideShop = readBoolStrict(s, DriggyConfig.KEY_HIDE_SHOP,
                    allowLegacyMissing ? Boolean.FALSE : null, "hide_shop_commerce");
            int focusLimitMin = readIntStrict(s, DriggyConfig.KEY_FOCUS_LIMIT_MIN,
                    allowLegacyMissing ? Integer.valueOf(0) : null, 0, 1440, "focus_limit_min");

            boolean cleanLinks = readBoolStrict(s, DriggyConfig.KEY_CLEAN_SHARE_LINKS,
                    allowLegacyMissing ? Boolean.TRUE : null, "clean_share_links");
            boolean copyComments = readBoolStrict(s, DriggyConfig.KEY_COPY_COMMENTS,
                    allowLegacyMissing ? Boolean.TRUE : null, "copy_comments");
            boolean commentRepost = readBoolStrict(s, DriggyConfig.KEY_COMMENT_REPOST,
                    allowLegacyMissing ? Boolean.TRUE : null, "comment_repost");
            boolean newEmojis = readBoolStrict(s, DriggyConfig.KEY_TIKTOK_NEW_EMOJIS,
                    allowLegacyMissing ? Boolean.TRUE : null, "tiktok_new_emojis");

            String srcVer = root.optString("driggy_version", "").trim();
            long exportedAtMs = root.optLong("exported_at_ms", 0L);

            return ParseResult.success(new BackupData(
                    schema,
                    schema < CURRENT_SCHEMA_VERSION,
                    srcVer,
                    exportedAtMs,
                    uiThemeMode,
                    amoledDark,
                    accentMode,
                    accentColor,
                    fontPreset,
                    disguise,
                    regionEnabled,
                    regionIso,
                    favoriteIds,
                    noWatermark,
                    alwaysSave,
                    alwaysSeekbar,
                    speedLock,
                    speedCancelLevel,
                    antiDoubleLike,
                    muteOnStart,
                    videoChapters,
                    hideAds,
                    hideShort,
                    hideReposts,
                    hideAutoDub,
                    hideLive,
                    hideTopLive,
                    hidePhotos,
                    hideShop,
                    hideAi,
                    hidePauseSearch,
                    focusLimitMin,
                    cleanLinks,
                    copyComments,
                    commentRepost,
                    newEmojis
            ));
        } catch (ValidationException ve) {
            return ParseResult.failure(ve.getMessage());
        } catch (Throwable t) {
            return ParseResult.failure("Не удалось прочитать файл: структура копии повреждена.");
        }
    }

    public static boolean applyBackup(Context context, BackupData data) {
        if (data == null) return false;
        if (context != null) {
            AppContext.init(context.getApplicationContext() != null ? context.getApplicationContext() : context);
        }
        synchronized (DriggyConfig.class) {
            SharedPreferences sp = DriggyConfig.prefs();
            if (sp == null) return false;
            SharedPreferences.Editor ed = sp.edit();
            ed.putBoolean(DriggyConfig.KEY_INITIALIZED, true);
            ed.putInt(DriggyConfig.KEY_UI_THEME_MODE, data.uiThemeMode);
            ed.putBoolean(DriggyConfig.KEY_AMOLED_DARK, data.amoledDark);
            ed.putInt(DriggyConfig.KEY_ACCENT_MODE, data.accentMode);
            ed.putInt(DriggyConfig.KEY_ACCENT_COLOR, data.accentColor);
            ed.putString(DriggyConfig.KEY_FONT_PRESET, data.fontPreset);
            if (!DriggyConfig.FONT_CUSTOM.equals(data.fontPreset)) {
                ed.remove(DriggyConfig.KEY_CUSTOM_FONT_PATH);
                ed.remove(DriggyConfig.KEY_CUSTOM_FONT_NAME);
            }
            ed.putBoolean(DriggyConfig.KEY_DISGUISE_TIKTOK, data.disguiseAsTikTok);

            ed.putBoolean(DriggyConfig.KEY_REGION_ENABLED, data.regionEnabled);
            ed.putString(DriggyConfig.KEY_REGION_COUNTRY, data.regionCountry);
            ed.putString(DriggyConfig.KEY_FAVORITE_SETTINGS, joinCsv(data.favoriteSettingIds));

            ed.putBoolean(DriggyConfig.KEY_NO_WATERMARK, data.noWatermark);
            ed.putBoolean(DriggyConfig.KEY_ALWAYS_SAVE, data.alwaysSave);
            ed.putBoolean(DriggyConfig.KEY_ALWAYS_SEEKBAR, data.alwaysSeekbar);
            ed.putBoolean(DriggyConfig.KEY_SPEED_LOCK, data.speedLock);
            ed.putInt(DriggyConfig.KEY_SPEED_CANCEL_LEVEL, data.speedCancelLevel);
            ed.putBoolean(DriggyConfig.KEY_ANTI_DOUBLE_LIKE, data.antiDoubleLike);
            ed.putBoolean(DriggyConfig.KEY_MUTE_ON_START, data.muteOnStart);
            ed.putBoolean(DriggyConfig.KEY_VIDEO_CHAPTERS, data.videoChapters);
            ed.putBoolean(DriggyConfig.KEY_HIDE_PAUSE_SEARCH, data.hidePauseSearch);

            ed.putBoolean(DriggyConfig.KEY_HIDE_ADS, data.hideAds);
            ed.putBoolean(DriggyConfig.KEY_HIDE_SHORT_CLIPS, data.hideShortClips);
            ed.putBoolean(DriggyConfig.KEY_HIDE_REPOSTS, data.hideReposts);
            ed.putBoolean(DriggyConfig.KEY_HIDE_AUTO_DUB, data.hideAutoDub);
            ed.putBoolean(DriggyConfig.KEY_HIDE_LIVE, data.hideLive);
            ed.putBoolean(DriggyConfig.KEY_HIDE_TOP_LIVE, data.hideTopLiveButton);
            ed.putBoolean(DriggyConfig.KEY_HIDE_PHOTOS, data.hidePhotos);
            ed.putBoolean(DriggyConfig.KEY_HIDE_SHOP, data.hideShop);
            ed.putBoolean(DriggyConfig.KEY_HIDE_AI_CONTENT, data.hideAiContent);
            ed.putInt(DriggyConfig.KEY_FOCUS_LIMIT_MIN, data.focusLimitMin);

            ed.putBoolean(DriggyConfig.KEY_CLEAN_SHARE_LINKS, data.cleanShareLinks);
            ed.putBoolean(DriggyConfig.KEY_COPY_COMMENTS, data.copyComments);
            ed.putBoolean(DriggyConfig.KEY_COMMENT_REPOST, data.commentRepost);
            ed.putBoolean(DriggyConfig.KEY_TIKTOK_NEW_EMOJIS, data.tiktokNewEmojis);
            ed.apply();

            DriggyConfig.invalidateFeatureCaches();
            AccentHook.invalidateCache();
            DriggyFontManager.invalidateCache();
        }
        return true;
    }

    public static boolean applyBackupAndRefreshRuntime(Context context, BackupData data) {
        if (!applyBackup(context, data)) return false;
        try {
            PlayerHook.resetSkipGuards();
            PlayerHook.refreshAll();
        } catch (Throwable ignored) {
        }
        try {
            VideoChaptersHelper.refreshSeekBarsUi();
        } catch (Throwable ignored) {
        }
        if (context != null) {
            try {
                AppIconSwitcher.syncOnStartup(context);
            } catch (Throwable ignored) {
            }
        }
        try {
            DriggyUiTheme.notifyThemeChanged();
        } catch (Throwable ignored) {
        }
        return true;
    }

    public static String buildExportCompositionSummary(Context context) {
        if (context != null) {
            AppContext.init(context.getApplicationContext() != null ? context.getApplicationContext() : context);
        }
        String themeName = DriggyConfig.uiThemeMode() == DriggyConfig.THEME_MATERIAL_YOU
                ? "Material You" : "Стандартная";
        String fontLabel = DriggyConfig.FONT_CUSTOM.equals(DriggyConfig.fontPreset())
                ? "Стандартный (личный файл шрифта остаётся только на телефоне)"
                : DriggyFontManager.presetTitle(DriggyConfig.fontPreset());
        String regName = DriggyConfig.isRegionEnabled()
                ? RegionCatalog.findByIso(DriggyConfig.regionIso()).displayName
                : "Как в телефоне";
        int favCount = DriggyConfig.favoriteSettingIds().size();

        return "В файл версии " + CURRENT_SCHEMA_VERSION + " будут сохранены:\n\n"
                + "• Оформление: " + themeName + ", шрифт — " + fontLabel + "\n"
                + "• Регион показа ленты: " + regName + "\n"
                + "• Скачивание и плеер: 9 параметров\n"
                + "• Фильтры ленты и таймер перерыва: 10 параметров\n"
                + "• Дополнительно: ссылки, комментарии, эмодзи\n"
                + "• Избранные настройки: " + (favCount == 0 ? "пока нет" : (favCount + " шт.")) + "\n\n"
                + "НЕ попадают в файл: пароли, номер аккаунта, значки профиля, огоньки, файл своего шрифта и согласия на отправку данных.";
    }

    public static List<BackupDiffItem> computeImportDiff(Context context, BackupData data) {
        if (context != null) {
            AppContext.init(context.getApplicationContext() != null ? context.getApplicationContext() : context);
        }
        List<BackupDiffItem> diff = new ArrayList<BackupDiffItem>();
        if (data == null) return diff;

        if (DriggyConfig.uiThemeMode() != data.uiThemeMode) {
            diff.add(new BackupDiffItem("Тема настроек",
                    themeName(DriggyConfig.uiThemeMode()), themeName(data.uiThemeMode)));
        }
        if (DriggyConfig.amoledDark() != data.amoledDark) {
            diff.add(new BackupDiffItem("Чистый чёрный фон",
                    boolName(DriggyConfig.amoledDark()), boolName(data.amoledDark)));
        }
        if (DriggyConfig.accentMode() != data.accentMode) {
            diff.add(new BackupDiffItem("Источник цвета",
                    accentModeName(DriggyConfig.accentMode()), accentModeName(data.accentMode)));
        }
        if (DriggyConfig.storedAccentColor() != data.accentColor) {
            diff.add(new BackupDiffItem("Акцентный цвет",
                    formatHex(DriggyConfig.storedAccentColor()), formatHex(data.accentColor)));
        }
        if (!data.fontPreset.equals(DriggyConfig.fontPreset())) {
            diff.add(new BackupDiffItem("Шрифт интерфейса",
                    DriggyFontManager.currentFontLabel(), DriggyFontManager.presetTitle(data.fontPreset)));
        }
        if (DriggyConfig.disguiseAsTikTok() != data.disguiseAsTikTok) {
            diff.add(new BackupDiffItem("Значок приложения",
                    DriggyConfig.disguiseAsTikTok() ? "Как в TikTok" : "Driggy",
                    data.disguiseAsTikTok ? "Как в TikTok" : "Driggy"));
        }

        String curReg = DriggyConfig.isRegionEnabled()
                ? RegionCatalog.findByIso(DriggyConfig.regionIso()).displayName
                : "Как в телефоне";
        String newReg = data.regionEnabled
                ? RegionCatalog.findByIso(data.regionCountry).displayName
                : "Как в телефоне";
        if (DriggyConfig.isRegionEnabled() != data.regionEnabled
                || (data.regionEnabled && !data.regionCountry.equalsIgnoreCase(DriggyConfig.regionIso()))) {
            diff.add(new BackupDiffItem("Регион показа ленты", curReg, newReg));
        }

        addBoolDiff(diff, "Без водяного знака", DriggyConfig.noWatermark(), data.noWatermark);
        addBoolDiff(diff, "Выбор качества перед загрузкой", DriggyConfig.alwaysAllowSave(), data.alwaysSave);
        addBoolDiff(diff, "Перемотка на любом видео", DriggyConfig.alwaysSeekbar(), data.alwaysSeekbar);
        addBoolDiff(diff, "Ускорение по удержанию", DriggyConfig.speedLock(), data.speedLock);
        if (DriggyConfig.speedCancelLevel() != data.speedCancelLevel) {
            diff.add(new BackupDiffItem("Чувствительность отмены",
                    cancelName(DriggyConfig.speedCancelLevel()), cancelName(data.speedCancelLevel)));
        }
        addBoolDiff(diff, "Защита от случайного лайка", DriggyConfig.antiAccidentalLike(), data.antiDoubleLike);
        addBoolDiff(diff, "Запуск без звука", DriggyConfig.muteOnLaunch(), data.muteOnStart);
        addBoolDiff(diff, "Части видео на полосе", DriggyConfig.videoChaptersEnabled(), data.videoChapters);
        addBoolDiff(diff, "Скрыть поиск на паузе", DriggyConfig.hidePauseSearch(), data.hidePauseSearch);

        addBoolDiff(diff, "Скрывать рекламу", DriggyConfig.hideAds(), data.hideAds);
        addBoolDiff(diff, "Скрывать ролики от ИИ", DriggyConfig.hideAiContent(), data.hideAiContent);
        addBoolDiff(diff, "Скрыть кнопку LIVE", DriggyConfig.hideLive(), data.hideLive);
        addBoolDiff(diff, "Скрывать эфиры в ленте", DriggyConfig.hideTopLiveButton(), data.hideTopLiveButton);
        addBoolDiff(diff, "Скрывать фоторежим", DriggyConfig.hidePhotos(), data.hidePhotos);
        addBoolDiff(diff, "Скрывать короткие клипы", DriggyConfig.hideShortClips(), data.hideShortClips);
        addBoolDiff(diff, "Скрывать репосты", DriggyConfig.hideReposts(), data.hideReposts);
        addBoolDiff(diff, "Отключить автоперевод речи", DriggyConfig.hideAutoDub(), data.hideAutoDub);
        addBoolDiff(diff, "Скрывать магазин", DriggyConfig.hideShop(), data.hideShop);
        if (DriggyConfig.focusLimitMinutes() != data.focusLimitMin) {
            diff.add(new BackupDiffItem("Таймер перерыва в ленте",
                    DriggyConfig.focusLimitMinutes() == 0 ? "Выкл" : (DriggyConfig.focusLimitMinutes() + " мин"),
                    data.focusLimitMin == 0 ? "Выкл" : (data.focusLimitMin + " мин")));
        }

        addBoolDiff(diff, "Чистые ссылки", DriggyConfig.cleanShareLinks(), data.cleanShareLinks);
        addBoolDiff(diff, "Копировать комментарии", DriggyConfig.copyComments(), data.copyComments);
        addBoolDiff(diff, "Делиться комментарием", DriggyConfig.commentRepost(), data.commentRepost);
        addBoolDiff(diff, "Дополнительные эмодзи", DriggyConfig.tiktokNewEmojis(), data.tiktokNewEmojis);

        List<String> curFavs = DriggyConfig.favoriteSettingIds();
        if (!curFavs.equals(data.favoriteSettingIds)) {
            diff.add(new BackupDiffItem("Избранные настройки",
                    curFavs.isEmpty() ? "пусто" : (curFavs.size() + " шт."),
                    data.favoriteSettingIds.isEmpty() ? "пусто" : (data.favoriteSettingIds.size() + " шт.")));
        }
        return diff;
    }

    public static String buildImportPreviewSummary(Context context, BackupData data) {
        if (data == null) return "";
        StringBuilder sb = new StringBuilder();
        String dateText = data.exportedAtMs > 0L
                ? new java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault())
                        .format(new java.util.Date(data.exportedAtMs))
                : "Не указана";
        sb.append("Дата создания: ").append(dateText).append('\n');
        sb.append("Версия формата: ").append(data.schemaVersion);
        if (data.migratedFromOlder) {
            sb.append(" (устаревший формат, будет обновлён)");
        }
        if (data.sourceDriggyVersion != null && !data.sourceDriggyVersion.isEmpty()) {
            sb.append("\nВерсия Driggy в файле: ").append(data.sourceDriggyVersion);
        }
        sb.append("\n\n");

        List<BackupDiffItem> diffs = computeImportDiff(context, data);
        if (diffs.isEmpty()) {
            sb.append("Все параметры в этой копии уже совпадают с текущими настройками.\n");
        } else {
            sb.append("Изменятся настройки (").append(diffs.size()).append("):\n");
            for (BackupDiffItem d : diffs) {
                sb.append("• ").append(d.label).append(": ")
                        .append(d.oldValue).append(" → ").append(d.newValue).append('\n');
            }
        }
        sb.append("\nПароли, номер аккаунта, значки, огоньки и согласия не изменятся.");
        return sb.toString();
    }

    public static String buildPreviewSummary(BackupData data) {
        return buildImportPreviewSummary(AppContext.get(), data);
    }

    private static void addBoolDiff(List<BackupDiffItem> out, String label, boolean cur, boolean next) {
        if (cur != next) {
            out.add(new BackupDiffItem(label, boolName(cur), boolName(next)));
        }
    }

    private static String boolName(boolean val) {
        return val ? "Вкл" : "Выкл";
    }

    private static String themeName(int mode) {
        return mode == DriggyConfig.THEME_MATERIAL_YOU ? "Material You" : "Стандартная";
    }

    private static String accentModeName(int mode) {
        return mode == DriggyConfig.ACCENT_MODE_MATERIAL_YOU ? "Цвета из обоев" : "Свой цвет";
    }

    private static String cancelName(int level) {
        if (level == 0) return "Меньше";
        if (level == 2) return "Больше";
        return "Средне";
    }

    private static String formatHex(int color) {
        return String.format(Locale.US, "#%06X", 0xFFFFFF & color);
    }

    private static String joinCsv(List<String> items) {
        if (items == null || items.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(items.get(i));
        }
        return sb.toString();
    }

    private static final class ValidationException extends Exception {
        ValidationException(String message) {
            super(message);
        }
    }

    private static boolean readBoolStrict(
            JSONObject obj,
            String key,
            Boolean legacyFallback,
            String label
    ) throws ValidationException {
        if (!obj.has(key) || obj.isNull(key)) {
            if (legacyFallback != null) return legacyFallback.booleanValue();
            throw new ValidationException("Файл повреждён: отсутствует параметр «" + label + "».");
        }
        Object v = obj.opt(key);
        if (!(v instanceof Boolean)) {
            throw new ValidationException("Файл повреждён: неверный тип параметра «" + label + "».");
        }
        return ((Boolean) v).booleanValue();
    }

    private static int readIntStrict(
            JSONObject obj,
            String key,
            Integer legacyFallback,
            int min,
            int max,
            String label
    ) throws ValidationException {
        if (!obj.has(key) || obj.isNull(key)) {
            if (legacyFallback != null) return legacyFallback.intValue();
            throw new ValidationException("Файл повреждён: отсутствует параметр «" + label + "».");
        }
        Object v = obj.opt(key);
        if (!(v instanceof Number) || (v instanceof Double) || (v instanceof Float)) {
            throw new ValidationException("Файл повреждён: неверный тип параметра «" + label + "».");
        }
        int val = ((Number) v).intValue();
        if (val < min || val > max) {
            throw new ValidationException("Файл повреждён: недопустимое значение «" + label + "».");
        }
        return val;
    }

    private static Integer legacyThemeModeFallback(JSONObject s, int def) throws ValidationException {
        if (s.has("theme_mode") && !s.isNull("theme_mode")) {
            Object raw = s.opt("theme_mode");
            if (raw instanceof Number && !(raw instanceof Double) && !(raw instanceof Float)) {
                int v = ((Number) raw).intValue();
                if (v == DriggyConfig.THEME_BASE || v == DriggyConfig.THEME_MATERIAL_YOU) return v;
            }
            if (raw instanceof String) {
                String txt = ((String) raw).trim().toLowerCase(Locale.ROOT);
                if ("standard".equals(txt) || "base".equals(txt)) return DriggyConfig.THEME_BASE;
                if ("material_you".equals(txt) || "md3".equals(txt)) return DriggyConfig.THEME_MATERIAL_YOU;
            }
            throw new ValidationException("Файл повреждён: некорректное значение «theme_mode».");
        }
        return Integer.valueOf(def);
    }

    private static int readAccentColorStrict(JSONObject s, boolean allowLegacyMissing) throws ValidationException {
        String key = DriggyConfig.KEY_ACCENT_COLOR;
        if ((!s.has(key) || s.isNull(key)) && allowLegacyMissing && s.has("accent_colour")) {
            key = "accent_colour";
        }
        if (!s.has(key) || s.isNull(key)) {
            if (allowLegacyMissing) return DriggyConfig.DEFAULT_ACCENT;
            throw new ValidationException("Файл повреждён: отсутствует цвет акцента.");
        }
        Object raw = s.opt(key);
        if (raw instanceof Number && !(raw instanceof Double) && !(raw instanceof Float)) {
            return 0xFF000000 | (int) (((Number) raw).longValue() & 0x00FFFFFFL);
        }
        if (raw instanceof String && allowLegacyMissing) {
            try {
                String cleanHex = ((String) raw).trim();
                if (cleanHex.startsWith("#")) cleanHex = cleanHex.substring(1);
                if (cleanHex.length() == 6 || cleanHex.length() == 8) {
                    int parsed = (int) Long.parseLong(cleanHex, 16);
                    return 0xFF000000 | (parsed & 0x00FFFFFF);
                }
            } catch (Throwable ignored) {
            }
        }
        throw new ValidationException("Файл повреждён: неверный цвет акцента.");
    }

    private static String readRegionIsoStrict(
            JSONObject s,
            boolean regionEnabled,
            boolean allowLegacyMissing
    ) throws ValidationException {
        if (!s.has(DriggyConfig.KEY_REGION_COUNTRY) || s.isNull(DriggyConfig.KEY_REGION_COUNTRY)) {
            if (allowLegacyMissing) return RegionCatalog.DEFAULT_ISO;
            throw new ValidationException("Файл повреждён: отсутствует код страны региона.");
        }
        Object raw = s.opt(DriggyConfig.KEY_REGION_COUNTRY);
        if (!(raw instanceof String)) {
            throw new ValidationException("Файл повреждён: неверный формат кода региона.");
        }
        String clean = ((String) raw).trim().toLowerCase(Locale.ROOT);
        if (!regionEnabled && clean.isEmpty()) {
            return RegionCatalog.DEFAULT_ISO;
        }
        if (!RegionCatalog.isValidIso(clean)) {
            throw new ValidationException("Файл повреждён: неизвестный код страны «" + clean + "».");
        }
        return clean;
    }

    private static String readFontPresetStrict(JSONObject s, boolean allowMissing) throws ValidationException {
        String key = DriggyConfig.KEY_FONT_PRESET;
        if (!s.has(key) || s.isNull(key)) {
            if (allowMissing) return DriggyConfig.FONT_STANDARD;
            throw new ValidationException("Файл повреждён: отсутствует шрифт интерфейса.");
        }
        Object raw = s.opt(key);
        if (!(raw instanceof String)) {
            throw new ValidationException("Файл повреждён: неверный тип параметра «шрифт».");
        }
        String clean = ((String) raw).trim().toLowerCase(Locale.ROOT);
        if (DriggyConfig.FONT_STANDARD.equals(clean)
                || DriggyConfig.FONT_SERIF.equals(clean)
                || DriggyConfig.FONT_CONDENSED.equals(clean)
                || DriggyConfig.FONT_MONO.equals(clean)) {
            return clean;
        }
        if (allowMissing) {
            return DriggyConfig.FONT_STANDARD;
        }
        throw new ValidationException("Файл повреждён: неизвестный шрифт «" + clean + "».");
    }

    private static List<String> readFavoriteIdsStrict(JSONObject s, boolean allowMissing) throws ValidationException {
        String key = DriggyConfig.KEY_FAVORITE_SETTINGS;
        if (!s.has(key) || s.isNull(key)) {
            if (allowMissing) return new ArrayList<String>();
            throw new ValidationException("Файл повреждён: отсутствует список избранных настроек.");
        }
        Object raw = s.opt(key);
        if (raw instanceof String) {
            return DriggyConfig.parseFavoriteIdsString((String) raw);
        }
        if (raw instanceof org.json.JSONArray) {
            org.json.JSONArray arr = (org.json.JSONArray) raw;
            List<String> out = new ArrayList<String>();
            for (int i = 0; i < arr.length(); i++) {
                Object item = arr.opt(i);
                if (!(item instanceof String)) {
                    throw new ValidationException("Файл повреждён: некорректный элемент избранных настроек.");
                }
                String clean = ((String) item).trim();
                if (!clean.isEmpty() && !out.contains(clean)) {
                    out.add(clean);
                }
            }
            return out;
        }
        throw new ValidationException("Файл повреждён: неверный формат избранных настроек.");
    }
}
