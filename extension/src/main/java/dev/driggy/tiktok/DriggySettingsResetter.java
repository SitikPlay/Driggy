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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Предпросмотр изменений и сброс настроек по отдельным разделам либо целиком.
 * Не затрагивает аккаунт, секреты, значки, огоньки и согласия пользователя.
 */
public final class DriggySettingsResetter {

    public static final String SECTION_APPEARANCE = "appearance";
    public static final String SECTION_FEED = "feed";
    public static final String SECTION_PLAYBACK = "playback";
    public static final String SECTION_EXTRA = "extra";
    public static final String SECTION_ALL = "all";

    public static final class ResetChange {
        public final String label;
        public final String oldValue;
        public final String newValue;

        public ResetChange(String label, String oldValue, String newValue) {
            this.label = label;
            this.oldValue = oldValue;
            this.newValue = newValue;
        }
    }

    private DriggySettingsResetter() {}

    public static String sectionTitle(String sectionId) {
        if (SECTION_APPEARANCE.equals(sectionId)) return "Оформление";
        if (SECTION_FEED.equals(sectionId)) return "Лента и фильтры";
        if (SECTION_PLAYBACK.equals(sectionId)) return "Скачивание и плеер";
        if (SECTION_EXTRA.equals(sectionId)) return "Дополнительно";
        return "Все настройки Driggy";
    }

    public static List<ResetChange> previewReset(Context context, String sectionId) {
        if (context != null) {
            AppContext.init(context.getApplicationContext() != null ? context.getApplicationContext() : context);
        }
        List<ResetChange> out = new ArrayList<ResetChange>();
        boolean all = SECTION_ALL.equals(sectionId);

        if (all || SECTION_APPEARANCE.equals(sectionId)) {
            if (DriggyConfig.uiThemeMode() != DriggyConfig.THEME_BASE) {
                out.add(new ResetChange(
                        "Тема настроек",
                        themeName(DriggyConfig.uiThemeMode()),
                        themeName(DriggyConfig.THEME_BASE)));
            }
            if (DriggyConfig.amoledDark()) {
                out.add(new ResetChange("Чистый чёрный фон", "Вкл", "Выкл"));
            }
            int defAccentMode = DriggyConfig.defaultAccentModeForDevice();
            if (DriggyConfig.accentMode() != defAccentMode) {
                out.add(new ResetChange(
                        "Источник цвета акцента",
                        accentModeName(DriggyConfig.accentMode()),
                        accentModeName(defAccentMode)));
            }
            if (DriggyConfig.storedAccentColor() != DriggyConfig.DEFAULT_ACCENT) {
                out.add(new ResetChange(
                        "Акцентный цвет",
                        formatColor(DriggyConfig.storedAccentColor()),
                        formatColor(DriggyConfig.DEFAULT_ACCENT)));
            }
            if (!DriggyConfig.FONT_STANDARD.equals(DriggyConfig.fontPreset())
                    || !DriggyConfig.customFontPath().isEmpty()) {
                out.add(new ResetChange(
                        "Шрифт интерфейса",
                        DriggyFontManager.currentFontLabel(),
                        "Стандартный"));
            }
        }

        if (all || SECTION_FEED.equals(sectionId)) {
            addBoolDiff(out, "Скрывать рекламу", DriggyConfig.hideAds(), true);
            addBoolDiff(out, "Скрывать ролики от ИИ", DriggyConfig.hideAiContent(), false);
            addBoolDiff(out, "Скрыть кнопку LIVE", DriggyConfig.hideLive(), false);
            addBoolDiff(out, "Скрывать эфиры в ленте", DriggyConfig.hideTopLiveButton(), false);
            addBoolDiff(out, "Скрывать магазин", DriggyConfig.hideShop(), false);
            addBoolDiff(out, "Скрывать фоторежим", DriggyConfig.hidePhotos(), false);
            addBoolDiff(out, "Скрывать короткие клипы", DriggyConfig.hideShortClips(), false);
            addBoolDiff(out, "Скрывать репосты", DriggyConfig.hideReposts(), false);
            addBoolDiff(out, "Отключить автоперевод речи", DriggyConfig.hideAutoDub(), false);
            addBoolDiff(out, "Кнопка «Сообщить о рекламе»", DriggyConfig.reportAdShare(), false);
            addBoolDiff(out, "Помогать улучшать фильтр рекламы", DriggyConfig.adDatasetContribute(), false);
            if (DriggyConfig.focusLimitMinutes() != 0) {
                out.add(new ResetChange(
                        "Таймер перерыва в ленте",
                        DriggyConfig.focusLimitMinutes() + " мин",
                        "Выкл"));
            }
        }

        if (all || SECTION_PLAYBACK.equals(sectionId)) {
            addBoolDiff(out, "Без водяного знака", DriggyConfig.noWatermark(), true);
            addBoolDiff(out, "Выбор качества перед загрузкой", DriggyConfig.alwaysAllowSave(), true);
            addBoolDiff(out, "Ускорение по удержанию", DriggyConfig.speedLock(), true);
            if (DriggyConfig.speedCancelLevel() != 1) {
                out.add(new ResetChange(
                        "Чувствительность отмены",
                        cancelLevelName(DriggyConfig.speedCancelLevel()),
                        cancelLevelName(1)));
            }
            addBoolDiff(out, "Перемотка на любом видео", DriggyConfig.alwaysSeekbar(), true);
            addBoolDiff(out, "Части видео на полосе перемотки", DriggyConfig.videoChaptersEnabled(), true);
            addBoolDiff(out, "Редактор частей видео", DriggyConfig.chaptersEditorEnabled(), false);
            addBoolDiff(out, "Запуск без звука", DriggyConfig.muteOnLaunch(), false);
            addBoolDiff(out, "Защита от случайного лайка", DriggyConfig.antiAccidentalLike(), false);
            addBoolDiff(out, "Скрыть поиск на паузе", DriggyConfig.hidePauseSearch(), false);
        }

        if (all || SECTION_EXTRA.equals(sectionId)) {
            addBoolDiff(out, "Чистые ссылки", DriggyConfig.cleanShareLinks(), true);
            addBoolDiff(out, "Копировать комментарии", DriggyConfig.copyComments(), true);
            addBoolDiff(out, "Делиться комментарием", DriggyConfig.commentRepost(), true);
            addBoolDiff(out, "Русский голосовой поиск", DriggyConfig.russianVoiceSearch(), false);
            addBoolDiff(out, "Дополнительные эмодзи", DriggyConfig.tiktokNewEmojis(), true);
        }

        if (all) {
            if (!DriggyConfig.isRegionEnabled()
                    || !RegionCatalog.DEFAULT_ISO.equalsIgnoreCase(DriggyConfig.regionIso())) {
                String curReg = DriggyConfig.isRegionEnabled()
                        ? RegionCatalog.findByIso(DriggyConfig.regionIso()).displayName
                        : "Как в телефоне";
                String defReg = RegionCatalog.findByIso(RegionCatalog.DEFAULT_ISO).displayName;
                out.add(new ResetChange("Регион показа ленты", curReg, defReg));
            }
            List<String> favs = DriggyConfig.favoriteSettingIds();
            if (!favs.isEmpty()) {
                out.add(new ResetChange(
                        "Избранные настройки",
                        favs.size() + " шт.",
                        "Пусто"));
            }
        }
        return out;
    }

    public static String formatConfirmationMessage(String sectionId, List<ResetChange> changes) {
        String title = sectionTitle(sectionId);
        if (changes == null || changes.isEmpty()) {
            return "В разделе «" + title + "» все параметры уже стоят по умолчанию.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Следующие настройки («").append(title).append("») вернутся к исходным значениям:\n\n");
        for (ResetChange ch : changes) {
            sb.append("• ").append(ch.label).append(": ")
                    .append(ch.oldValue).append(" → ").append(ch.newValue).append('\n');
        }
        sb.append("\nПароли, номер аккаунта, значки профиля, огоньки и согласия останутся без изменений.");
        return sb.toString();
    }

    public static boolean resetSection(Context context, String sectionId) {
        if (context != null) {
            AppContext.init(context.getApplicationContext() != null ? context.getApplicationContext() : context);
        }
        boolean all = SECTION_ALL.equals(sectionId);
        synchronized (DriggyConfig.class) {
            SharedPreferences sp = DriggyConfig.prefs();
            if (sp == null) return false;
            SharedPreferences.Editor ed = sp.edit();

            if (all || SECTION_APPEARANCE.equals(sectionId)) {
                ed.putInt(DriggyConfig.KEY_UI_THEME_MODE, DriggyConfig.THEME_BASE);
                ed.putBoolean(DriggyConfig.KEY_AMOLED_DARK, false);
                ed.putInt(DriggyConfig.KEY_ACCENT_MODE, DriggyConfig.defaultAccentModeForDevice());
                ed.putInt(DriggyConfig.KEY_ACCENT_COLOR, DriggyConfig.DEFAULT_ACCENT);
                ed.putBoolean(DriggyConfig.KEY_LOADING_SHAPES, false);
                ed.putString(DriggyConfig.KEY_FONT_PRESET, DriggyConfig.FONT_STANDARD);
                ed.remove(DriggyConfig.KEY_CUSTOM_FONT_PATH);
                ed.remove(DriggyConfig.KEY_CUSTOM_FONT_NAME);
            }

            if (all || SECTION_FEED.equals(sectionId)) {
                ed.putBoolean(DriggyConfig.KEY_HIDE_ADS, true);
                ed.putBoolean(DriggyConfig.KEY_HIDE_AI_CONTENT, false);
                ed.putBoolean(DriggyConfig.KEY_HIDE_LIVE, false);
                ed.putBoolean(DriggyConfig.KEY_HIDE_TOP_LIVE, false);
                ed.putBoolean(DriggyConfig.KEY_HIDE_SHOP, false);
                ed.putBoolean(DriggyConfig.KEY_HIDE_PHOTOS, false);
                ed.putBoolean(DriggyConfig.KEY_HIDE_SHORT_CLIPS, false);
                ed.putBoolean(DriggyConfig.KEY_HIDE_REPOSTS, false);
                ed.putBoolean(DriggyConfig.KEY_HIDE_AUTO_DUB, false);
                ed.putBoolean(DriggyConfig.KEY_REPORT_AD_SHARE, false);
                ed.putBoolean(DriggyConfig.KEY_AD_DATASET_CONTRIBUTE, false);
                ed.putInt(DriggyConfig.KEY_FOCUS_LIMIT_MIN, 0);
            }

            if (all || SECTION_PLAYBACK.equals(sectionId)) {
                ed.putBoolean(DriggyConfig.KEY_NO_WATERMARK, true);
                ed.putBoolean(DriggyConfig.KEY_ALWAYS_SAVE, true);
                ed.putBoolean(DriggyConfig.KEY_SPEED_LOCK, true);
                ed.putInt(DriggyConfig.KEY_SPEED_CANCEL_LEVEL, 1);
                ed.putBoolean(DriggyConfig.KEY_ALWAYS_SEEKBAR, true);
                ed.putBoolean(DriggyConfig.KEY_VIDEO_CHAPTERS, true);
                ed.putBoolean(DriggyConfig.KEY_CHAPTERS_EDITOR_ENABLED, false);
                ed.putBoolean(DriggyConfig.KEY_MUTE_ON_START, false);
                ed.putBoolean(DriggyConfig.KEY_ANTI_DOUBLE_LIKE, false);
                ed.putBoolean(DriggyConfig.KEY_HIDE_PAUSE_SEARCH, false);
            }

            if (all || SECTION_EXTRA.equals(sectionId)) {
                ed.putBoolean(DriggyConfig.KEY_CLEAN_SHARE_LINKS, true);
                ed.putBoolean(DriggyConfig.KEY_COPY_COMMENTS, true);
                ed.putBoolean(DriggyConfig.KEY_COMMENT_REPOST, true);
                ed.putBoolean(DriggyConfig.KEY_RUSSIAN_VOICE_SEARCH, false);
                ed.putBoolean(DriggyConfig.KEY_TIKTOK_NEW_EMOJIS, true);
            }

            if (all) {
                ed.putBoolean(DriggyConfig.KEY_REGION_ENABLED, true);
                ed.putString(DriggyConfig.KEY_REGION_COUNTRY, RegionCatalog.DEFAULT_ISO);
                ed.putString(DriggyConfig.KEY_FAVORITE_SETTINGS, "");
            }

            ed.apply();
            DriggyConfig.invalidateFeatureCaches();
            AccentHook.invalidateCache();
            DriggyFontManager.invalidateCache();
        }

        try {
            PlayerHook.resetSkipGuards();
        } catch (Throwable ignored) {
        }
        try {
            PlayerHook.refreshAll();
        } catch (Throwable ignored) {
        }
        try {
            VideoChaptersHelper.refreshSeekBarsUi();
        } catch (Throwable ignored) {
        }
        try {
            DriggySettingsInjector.resetFocusCounter();
        } catch (Throwable ignored) {
        }
        try {
            DriggyUiTheme.notifyThemeChanged();
        } catch (Throwable ignored) {
        }
        return true;
    }

    private static void addBoolDiff(List<ResetChange> out, String label, boolean cur, boolean def) {
        if (cur != def) {
            out.add(new ResetChange(label, cur ? "Вкл" : "Выкл", def ? "Вкл" : "Выкл"));
        }
    }

    private static String themeName(int mode) {
        return mode == DriggyConfig.THEME_MATERIAL_YOU ? "Material You" : "Стандартная";
    }

    private static String accentModeName(int mode) {
        return mode == DriggyConfig.ACCENT_MODE_MATERIAL_YOU ? "Цвета из обоев" : "Свой цвет";
    }

    private static String cancelLevelName(int lvl) {
        if (lvl == 0) return "Меньше";
        if (lvl == 2) return "Больше";
        return "Средне";
    }

    private static String formatColor(int argb) {
        return String.format(Locale.US, "#%06X", 0xFFFFFF & argb);
    }
}
