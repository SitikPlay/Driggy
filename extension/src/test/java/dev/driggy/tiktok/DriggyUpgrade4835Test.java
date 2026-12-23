package dev.driggy.tiktok;

import android.content.Context;
import android.content.SharedPreferences;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.*;

public class DriggyUpgrade4835Test {

    @Rule
    public final TemporaryFolder tempDir = new TemporaryFolder();

    private File filesDir;
    private SharedPreferences prefs;
    private SharedPreferences streaks;
    private Context context;

    @Before
    public void setUp() throws Exception {
        filesDir = tempDir.newFolder("files");
        prefs = memoryPrefs();
        streaks = memoryPrefs();
        prefs.edit().putBoolean(DriggyConfig.KEY_INITIALIZED, true).apply();
        context = new Context() {
            @Override
            public SharedPreferences getSharedPreferences(String name, int mode) {
                return "driggy_prefs".equals(name) ? prefs : streaks;
            }

            @Override
            public File getFilesDir() {
                return filesDir;
            }
        };
        AppContext.init(context);
        DriggyConfig.invalidateFeatureCaches();
        DriggyFontManager.invalidateCache();
        DriggyFontManager.consumeFallbackNotice();
        DriggyUndoManager.clear();
        DriggyUndoManager.setClockForTest(null);
        DriggyChangelog.resetSessionFlagForTest();
    }

    @After
    public void tearDown() {
        DriggyUndoManager.clear();
        DriggyUndoManager.setClockForTest(null);
    }

    // ---- 1. Поиск по настройкам (заголовки + описания + целевой highlightId для автоскролла) ----

    @Test
    public void searchMatchesTitlesAndDescriptionsWithTargetHighlightIds() {
        List<DriggySettingsActivity.SearchEntry> index = DriggySettingsActivity.buildStaticSearchIndex(false);
        assertTrue(index.size() >= 25);

        // Запрос только по слову из описания («логотипа» / «свайпа» / «12 секунд»)
        List<DriggySettingsActivity.SearchEntry> logoMatches =
                DriggySettingsActivity.filterSearchEntries(index, "логотипа");
        assertEquals(1, logoMatches.size());
        assertEquals("no_watermark", logoMatches.get(0).highlightId);

        List<DriggySettingsActivity.SearchEntry> voiceMatches =
                DriggySettingsActivity.filterSearchEntries(index, "12 секунд");
        assertEquals(1, voiceMatches.size());
        assertEquals("voice_ru", voiceMatches.get(0).highlightId);

        List<DriggySettingsActivity.SearchEntry> fontMatches =
                DriggySettingsActivity.filterSearchEntries(index, "засечками");
        assertFalse(fontMatches.isEmpty());

        List<DriggySettingsActivity.SearchEntry> changelogMatches =
                DriggySettingsActivity.filterSearchEntries(index, "изменилось");
        assertEquals(1, changelogMatches.size());
        assertEquals("whats_new", changelogMatches.get(0).highlightId);
    }

    // ---- 2. Экран «Что изменилось» после обновления ----

    @Test
    public void changelogShowsOnceOnUpgradeAndNotOnCleanInstall() {
        // Чистая установка (онбординг ещё не пройден) -> не показываем диалог обновления.
        prefs.edit().remove(DriggyConfig.KEY_INITIALIZED).apply();
        DriggyConfig.invalidateFeatureCaches();
        DriggyConfig.prefs();
        assertFalse(DriggyChangelog.shouldShowAfterUpdate(context));

        // Имитация обновления поверх установленной версии (48.3.4):
        // prefs инициализированы и онбординг пройден, но last_seen_changelog_version ещё от прошлой версии.
        prefs.edit()
                .putBoolean(DriggyConfig.KEY_INITIALIZED, true)
                .putBoolean(DriggyConfig.KEY_ONBOARDING_COMPLETED, true)
                .remove(DriggyConfig.KEY_LAST_SEEN_CHANGELOG_VERSION)
                .apply();
        assertTrue(DriggyChangelog.shouldShowAfterUpdate(context));

        DriggyChangelog.markSeen(context);
        assertFalse(DriggyChangelog.shouldShowAfterUpdate(context));

        String summary = DriggyChangelog.buildSummaryText();
        assertTrue(summary.contains(DriggyConfig.DRIGGY_RELEASE_VERSION));
        assertTrue(summary.contains("Предпросмотр темы"));
        assertTrue(summary.contains("Шрифт") || summary.contains("шрифт"));
    }

    // ---- 3 & 4. Проверка резервной копии (состав экспорта, дата/версия/список изменений, защита от битых файлов) ----

    @Test
    public void backupExportCompositionAndImportDiffListWorkCorrectly() {
        DriggyConfig.setUiThemeMode(DriggyConfig.THEME_MATERIAL_YOU);
        DriggyConfig.setFontPreset(DriggyConfig.FONT_SERIF);
        DriggyConfig.setRegionCountry("de");
        DriggyConfig.setFavoriteSettingIds(Arrays.asList("hide_ads", "ui_font"));

        String composition = DriggyBackupManager.buildExportCompositionSummary(context);
        assertTrue(composition.contains("Material You"));
        assertTrue(composition.contains("С засечками"));
        assertTrue(composition.contains("НЕ попадают в файл"));
        assertTrue(composition.contains("пароли"));

        String json = DriggyBackupManager.exportToJson(context);
        DriggyBackupManager.ParseResult parsed = DriggyBackupManager.parseAndValidate(json);
        assertTrue(parsed.errorMessage, parsed.ok);
        assertEquals(DriggyBackupManager.CURRENT_SCHEMA_VERSION, parsed.data.schemaVersion);
        assertFalse(parsed.data.migratedFromOlder);
        assertEquals(DriggyConfig.FONT_SERIF, parsed.data.fontPreset);
        assertEquals(Arrays.asList("hide_ads", "ui_font"), parsed.data.favoriteSettingIds);

        // Меняем текущие настройки после экспорта, чтобы проверить diff перед импортом
        DriggyConfig.setUiThemeMode(DriggyConfig.THEME_BASE);
        DriggyConfig.setFontPreset(DriggyConfig.FONT_MONO);
        DriggyConfig.setRegionCountry("jp");
        DriggyConfig.setBool(DriggyConfig.KEY_HIDE_ADS, false);
        DriggyConfig.setFavoriteSettingIds(Arrays.asList("region"));

        List<DriggyBackupManager.BackupDiffItem> diffs =
                DriggyBackupManager.computeImportDiff(context, parsed.data);
        assertTrue(diffs.size() >= 4);

        String importSummary = DriggyBackupManager.buildImportPreviewSummary(context, parsed.data);
        assertTrue(importSummary.contains("Дата создания:"));
        assertTrue(importSummary.contains("Версия формата: 3"));
        assertTrue(importSummary.contains("Изменятся настройки"));
        assertTrue(importSummary.contains("Шрифт интерфейса"));
        assertTrue(importSummary.contains("Избранные настройки"));

        // Применяем и убеждаемся, что повторный предпросмотр показывает 0 отличий.
        assertTrue(DriggyBackupManager.applyBackup(context, parsed.data));
        assertTrue(DriggyBackupManager.computeImportDiff(context, parsed.data).isEmpty());
        String noDiffSummary = DriggyBackupManager.buildImportPreviewSummary(context, parsed.data);
        assertTrue(noDiffSummary.contains("совпадают с текущими"));
    }

    @Test
    public void backupRejectsCorruptFontPresetOrFavoritesWithoutMutatingPrefs() {
        DriggyConfig.setFontPreset(DriggyConfig.FONT_CONDENSED);
        String valid = DriggyBackupManager.exportToJson(context);

        String badFont = valid.replace("\"condensed\"", "\"comic_broken\"");
        DriggyBackupManager.ParseResult res1 = DriggyBackupManager.parseAndValidate(badFont);
        assertFalse(res1.ok);
        assertNull(res1.data);

        String badFavType = valid.replace("\"favorite_setting_ids\": \"\"", "\"favorite_setting_ids\": 42");
        DriggyBackupManager.ParseResult res2 = DriggyBackupManager.parseAndValidate(badFavType);
        assertFalse(res2.ok);

        assertEquals(DriggyConfig.FONT_CONDENSED, DriggyConfig.fontPreset());
    }

    // ---- 5. Сброс одного раздела и общий сброс ----

    @Test
    public void sectionResetAffectsOnlyTargetSectionAndGlobalResetPreservesIdentity() {
        DriggyConfig.rememberSelfUid("88990011");
        DriggyConfig.setPrimaryBadgeId("developer");
        DriggyConfig.setConsent(DriggyConfig.KEY_CONSENT_AD_REPORT, true);

        DriggyConfig.setUiThemeMode(DriggyConfig.THEME_MATERIAL_YOU);
        DriggyConfig.setAmoledDark(true);
        DriggyConfig.setFontPreset(DriggyConfig.FONT_SERIF);
        DriggyConfig.setBool(DriggyConfig.KEY_HIDE_ADS, false);
        DriggyConfig.setBool(DriggyConfig.KEY_NO_WATERMARK, false);
        DriggyConfig.setBool(DriggyConfig.KEY_CLEAN_SHARE_LINKS, false);
        DriggyConfig.setRegionCountry("de");
        DriggyConfig.setFavoriteSettingIds(Arrays.asList("region", "hide_ads"));

        List<DriggySettingsResetter.ResetChange> appPreview =
                DriggySettingsResetter.previewReset(context, DriggySettingsResetter.SECTION_APPEARANCE);
        assertTrue(appPreview.size() >= 3);
        String confirmMsg = DriggySettingsResetter.formatConfirmationMessage(
                DriggySettingsResetter.SECTION_APPEARANCE, appPreview);
        assertTrue(confirmMsg.contains("Тема настроек"));
        assertTrue(confirmMsg.contains("Шрифт интерфейса"));

        assertTrue(DriggySettingsResetter.resetSection(context, DriggySettingsResetter.SECTION_APPEARANCE));
        assertEquals(DriggyConfig.THEME_BASE, DriggyConfig.uiThemeMode());
        assertFalse(DriggyConfig.amoledDark());
        assertEquals(DriggyConfig.FONT_STANDARD, DriggyConfig.fontPreset());
        // Другие разделы не затронуты:
        assertFalse(DriggyConfig.hideAds());
        assertFalse(DriggyConfig.noWatermark());
        assertFalse(DriggyConfig.cleanShareLinks());
        assertEquals("de", DriggyConfig.regionIso());
        assertEquals(2, DriggyConfig.favoriteSettingIds().size());

        // Общий сброс сбрасывает все пользовательские настройки, не трогая аккаунт, значки и согласия.
        assertTrue(DriggySettingsResetter.resetSection(context, DriggySettingsResetter.SECTION_ALL));
        assertTrue(DriggyConfig.hideAds());
        assertTrue(DriggyConfig.noWatermark());
        assertTrue(DriggyConfig.cleanShareLinks());
        assertEquals(RegionCatalog.DEFAULT_ISO, DriggyConfig.regionIso());
        assertTrue(DriggyConfig.favoriteSettingIds().isEmpty());
        assertEquals("88990011", DriggyConfig.lastSelfUid());
        assertEquals("developer", DriggyConfig.primaryBadgeId());
        assertTrue(DriggyConfig.consentAdReport());
    }

    // ---- 6. Пользовательские шрифты: валидация, предпросмотр, применение и откат при поломке ----

    @Test
    public void customFontValidationRejectsJunkAcceptsValidSfntAndRecoversIfDeleted() throws Exception {
        // Битые файлы отклоняются без изменения настройки.
        assertFalse(DriggyFontManager.validateFontBytes("not a font json {}".getBytes(StandardCharsets.UTF_8), "bad.ttf").ok);
        assertFalse(DriggyFontManager.validateFontBytes(new byte[32], "tiny.ttf").ok);

        byte[] truncatedHeader = new byte[200];
        truncatedHeader[1] = 1; // 0x00010000
        truncatedHeader[5] = 4; // 4 tables, но таблица пустая с непечатными символами
        assertFalse(DriggyFontManager.validateFontBytes(truncatedHeader, "broken.ttf").ok);

        byte[] validTtf = buildMinimalValidSfnt("Driggy Test Sans");
        DriggyFontManager.ValidationResult okVal = DriggyFontManager.validateFontBytes(validTtf, "custom.ttf");
        assertTrue(okVal.errorMessage, okVal.ok);
        assertEquals("Driggy Test Sans", okVal.extractedName);

        // Предпросмотр и применение через staged flow
        DriggyFontManager.PreviewStageResult staged = DriggyFontManager.prepareCustomFontPreview(
                context,
                new ByteArrayInputStream(validTtf),
                "custom.ttf",
                null
        );
        assertTrue(staged.errorMessage, staged.ok);
        assertEquals("Driggy Test Sans", staged.displayName);
        assertTrue(DriggyFontManager.applyPreparedCustomFont(context, staged));

        assertEquals(DriggyConfig.FONT_CUSTOM, DriggyConfig.fontPreset());
        assertEquals("Driggy Test Sans", DriggyConfig.customFontName());
        File savedFont = new File(DriggyConfig.customFontPath());
        assertTrue(savedFont.isFile());

        // Здоровый файл проходит проверку без отката.
        assertTrue(DriggyFontManager.ensureStoredCustomFontHealthy(context, file -> file.length() > 128));

        // Имитируем удаление или порчу файла на диске: шрифт мягко откатывается к стандартному без падения.
        assertTrue(savedFont.delete());
        assertFalse(DriggyFontManager.ensureStoredCustomFontHealthy(context, file -> true));
        assertEquals(DriggyConfig.FONT_STANDARD, DriggyConfig.fontPreset());
        assertTrue(DriggyConfig.customFontPath().isEmpty());
        assertFalse(DriggyFontManager.consumeFallbackNotice().isEmpty());

        // Имитация битого содержимого сохранённого файла.
        DriggyFontManager.PreviewStageResult staged2 = DriggyFontManager.prepareCustomFontPreview(
                context, new ByteArrayInputStream(validTtf), "custom.ttf", null);
        assertTrue(DriggyFontManager.applyPreparedCustomFont(context, staged2));
        try (FileOutputStream fos = new FileOutputStream(DriggyConfig.customFontPath(), false)) {
            fos.write("CORRUPT".getBytes(StandardCharsets.UTF_8));
        }
        assertFalse(DriggyFontManager.ensureStoredCustomFontHealthy(context, file -> true));
        assertEquals(DriggyConfig.FONT_STANDARD, DriggyConfig.fontPreset());
    }

    // ---- 7. Избранные настройки ----

    @Test
    public void favoritesPersistToggleCleanlyAndTolerateDeletedIds() {
        assertFalse(DriggyConfig.isFavoriteSetting("region"));
        assertTrue(DriggyConfig.toggleFavoriteSetting("region"));
        assertTrue(DriggyConfig.toggleFavoriteSetting("hide_ads"));
        assertTrue(DriggyConfig.isFavoriteSetting("region"));

        DriggyConfig.invalidateFeatureCaches();
        assertEquals(Arrays.asList("region", "hide_ads"), DriggyConfig.favoriteSettingIds());

        // Повторное переключение убирает пункт
        assertFalse(DriggyConfig.toggleFavoriteSetting("region"));
        assertEquals(Arrays.asList("hide_ads"), DriggyConfig.favoriteSettingIds());

        // Симулируем старый/удалённый идентификатор после обновления и пустые сегменты
        prefs.edit().putString(DriggyConfig.KEY_FAVORITE_SETTINGS, " ,deleted_feature_v9,ui_font,, ").apply();
        DriggyConfig.invalidateFeatureCaches();
        List<String> loaded = DriggyConfig.favoriteSettingIds();
        assertEquals(Arrays.asList("deleted_feature_v9", "ui_font"), loaded);
    }

    // ---- 8. Быстрая отмена («Отменить»): восстановление связанных параметров + таймер ----

    @Test
    public void undoRestoresCoupledThemeFontAndCustomFileAndExpiresAfterWindow() throws Exception {
        final AtomicLong fakeClock = new AtomicLong(10_000L);
        DriggyUndoManager.setClockForTest(fakeClock::get);

        // Настраиваем исходное сложное состояние: Material You + AMOLED + custom accent + свой .ttf шрифт
        DriggyConfig.setUiThemeMode(DriggyConfig.THEME_MATERIAL_YOU);
        DriggyConfig.setAmoledDark(true);
        DriggyConfig.setAccentCustom(0xFF1A73E8);
        DriggyConfig.setBool(DriggyConfig.KEY_HIDE_ADS, false);
        byte[] validTtf = buildMinimalValidSfnt("Initial Custom");
        DriggyFontManager.PreviewStageResult staged = DriggyFontManager.prepareCustomFontPreview(
                context, new ByteArrayInputStream(validTtf), "init.ttf", null);
        assertTrue(DriggyFontManager.applyPreparedCustomFont(context, staged));

        // Захватываем снимок ПЕРЕД сбросом оформления
        DriggyUndoManager.StateSnapshot before = DriggyUndoManager.StateSnapshot.capture(context);
        assertTrue(DriggySettingsResetter.resetSection(context, DriggySettingsResetter.SECTION_APPEARANCE));
        DriggyUndoManager.record(context, "Сброс оформления", before);

        assertEquals(DriggyConfig.THEME_BASE, DriggyConfig.uiThemeMode());
        assertFalse(DriggyConfig.amoledDark());
        assertEquals(DriggyConfig.FONT_STANDARD, DriggyConfig.fontPreset());
        assertTrue(DriggyUndoManager.hasActiveUndo());

        // Прошло 3 секунды (пользователь мог уже перейти на другой экран) — отмена всё ещё активна!
        fakeClock.addAndGet(3000L);
        assertTrue(DriggyUndoManager.hasActiveUndo());
        assertTrue(DriggyUndoManager.undo(context));

        // Всё связанное состояние, включая свой файл шрифта, восстановлено целиком.
        assertEquals(DriggyConfig.THEME_MATERIAL_YOU, DriggyConfig.uiThemeMode());
        assertTrue(DriggyConfig.amoledDark());
        assertEquals(DriggyConfig.ACCENT_MODE_CUSTOM, DriggyConfig.accentMode());
        assertEquals(0xFF1A73E8, DriggyConfig.storedAccentColor());
        assertEquals(DriggyConfig.FONT_CUSTOM, DriggyConfig.fontPreset());
        assertEquals("Initial Custom", DriggyConfig.customFontName());
        assertTrue(new File(DriggyConfig.customFontPath()).isFile());
        assertFalse(DriggyConfig.hideAds());
        assertFalse(DriggyUndoManager.hasActiveUndo());

        // Истечение окна отмены после смены темы -> отмена больше не должна срабатывать.
        DriggyUndoManager.StateSnapshot beforeTheme = DriggyUndoManager.StateSnapshot.capture(context);
        DriggyConfig.setUiThemeMode(DriggyConfig.THEME_BASE);
        DriggyUndoManager.record(context, "Тема: Стандартная", beforeTheme);
        fakeClock.addAndGet(DriggyUndoManager.UNDO_WINDOW_MS + 100L);
        assertFalse(DriggyUndoManager.hasActiveUndo());
        assertFalse(DriggyUndoManager.undo(context));
        assertEquals(DriggyConfig.THEME_BASE, DriggyConfig.uiThemeMode());
    }

    // ---- Вспомогательный минимальный валидный SFNT (.ttf) с таблицами head, maxp, cmap, name ----

    private static byte[] buildMinimalValidSfnt(String fullFontName) {
        byte[] asciiName = fullFontName.getBytes(StandardCharsets.US_ASCII);
        int numTables = 4;
        int dirEnd = 12 + numTables * 16; // 76
        int headOff = dirEnd;             // 76, len 54
        int headLen = 54;
        int maxpOff = headOff + headLen;  // 130, len 16
        int maxpLen = 16;
        int cmapOff = maxpOff + maxpLen;  // 146, len 16
        int cmapLen = 16;
        int nameOff = cmapOff + cmapLen;  // 162
        int nameHeaderAndRec = 6 + 12;    // 18 bytes
        int nameLen = nameHeaderAndRec + asciiName.length;
        int totalLen = Math.max(192, nameOff + nameLen);

        byte[] out = new byte[totalLen];
        // SFNT version 0x00010000
        writeU32(out, 0, 0x00010000);
        writeU16(out, 4, numTables);

        writeTableRecord(out, 12, "head", headOff, headLen);
        writeTableRecord(out, 28, "maxp", maxpOff, maxpLen);
        writeTableRecord(out, 44, "cmap", cmapOff, cmapLen);
        writeTableRecord(out, 60, "name", nameOff, nameLen);

        // 'name' table: format=0, count=1, stringOffset=18
        writeU16(out, nameOff, 0);
        writeU16(out, nameOff + 2, 1);
        writeU16(out, nameOff + 4, nameHeaderAndRec);
        // Record 0: platformID=1 (Mac Roman), encoding=0, lang=0, nameID=4 (Full name), len, offset=0
        writeU16(out, nameOff + 6, 1);
        writeU16(out, nameOff + 8, 0);
        writeU16(out, nameOff + 10, 0);
        writeU16(out, nameOff + 12, 4);
        writeU16(out, nameOff + 14, asciiName.length);
        writeU16(out, nameOff + 16, 0);
        System.arraycopy(asciiName, 0, out, nameOff + nameHeaderAndRec, asciiName.length);
        return out;
    }

    private static void writeTableRecord(byte[] dst, int pos, String tag, int off, int len) {
        byte[] tb = tag.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(tb, 0, dst, pos, 4);
        writeU32(dst, pos + 8, off);
        writeU32(dst, pos + 12, len);
    }

    private static void writeU16(byte[] b, int off, int val) {
        b[off] = (byte) ((val >>> 8) & 0xFF);
        b[off + 1] = (byte) (val & 0xFF);
    }

    private static void writeU32(byte[] b, int off, int val) {
        b[off] = (byte) ((val >>> 24) & 0xFF);
        b[off + 1] = (byte) ((val >>> 16) & 0xFF);
        b[off + 2] = (byte) ((val >>> 8) & 0xFF);
        b[off + 3] = (byte) (val & 0xFF);
    }

    private static SharedPreferences memoryPrefs() {
        final Map<String, Object> data = new HashMap<String, Object>();
        ClassLoader loader = DriggyUpgrade4835Test.class.getClassLoader();
        return (SharedPreferences) Proxy.newProxyInstance(loader, new Class<?>[]{SharedPreferences.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if (name.equals("getAll")) return new HashMap<String, Object>(data);
                    if (name.equals("contains")) return data.containsKey(args[0]);
                    if (name.equals("getStringSet")) {
                        Object v = data.get(args[0]);
                        return v instanceof Set ? new HashSet<String>((Set<String>) v) : (Set<String>) args[1];
                    }
                    if (name.startsWith("get")) return data.getOrDefault(args[0], args[1]);
                    if (!name.equals("edit")) throw new AssertionError(name);
                    final Map<String, Object> pending = new HashMap<String, Object>();
                    final boolean[] cleared = new boolean[]{false};
                    return Proxy.newProxyInstance(loader, new Class<?>[]{SharedPreferences.Editor.class},
                            (editor, edit, values) -> {
                                String operation = edit.getName();
                                if (operation.equals("apply") || operation.equals("commit")) {
                                    if (cleared[0]) data.clear();
                                    pending.forEach((k, v) -> {
                                        if (v == null) data.remove(k);
                                        else data.put(k, v);
                                    });
                                    return operation.equals("commit") ? Boolean.TRUE : null;
                                }
                                if (operation.equals("clear")) {
                                    cleared[0] = true;
                                    pending.clear();
                                } else if (operation.startsWith("put")) {
                                    pending.put((String) values[0], values[1]);
                                } else if (operation.equals("remove")) {
                                    pending.put((String) values[0], null);
                                } else {
                                    throw new AssertionError(operation);
                                }
                                return editor;
                            });
                });
    }
}
