package dev.driggy.tiktok;

import android.content.Context;
import android.content.SharedPreferences;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.*;

public class ReleaseFeaturesTest {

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
        BadgeSyncClient.setTestHooks(null, null);
        BadgeSyncClient.resetSyncState();
        BadgeSyncClient.setAppInForeground(context, true);
    }

    @After
    public void tearDown() {
        BadgeSyncClient.setTestHooks(null, null);
        BadgeSyncClient.resetSyncState();
        BadgeSyncClient.setAppInForeground(context, false);
    }

    // ---- 1. BadgeSyncClient: расписание (30м / 5м), 3 ошибки и сохранённые личные правки ----

    @Test
    public void successfulSyncSchedules30MinAndSkipsUntilDue() {
        final AtomicLong clockMs = new AtomicLong(1_000_000L);
        final AtomicInteger calls = new AtomicInteger(0);
        final String validSnapshot = "{\"badges\":[{\"id\":\"tester\",\"icon\":\"tester\",\"color\":\"#7B57E8\",\"title\":\"Тестер\",\"text\":\"ok\"}],\"assignments\":{},\"prefs\":{}}";

        BadgeSyncClient.setTestHooks(
                (ctx, method, pathAndQuery, payloadBytes, ifNoneMatch, bearerAuth, cTo, rTo, badgeAccount) -> {
                    calls.incrementAndGet();
                    return new BadgeSyncClient.HttpResult(200, validSnapshot, "\"etag-1\"", "https://driggy-api.vercel.app");
                },
                clockMs::get
        );

        BadgeSyncClient.SyncOutcome first = BadgeSyncClient.runSyncBlockingForTest(context, false);
        assertTrue(first.ok);
        assertTrue(first.updated);
        assertEquals(1, calls.get());
        assertEquals(0, BadgeSyncClient.consecutiveFailureCount());
        assertFalse(BadgeSyncClient.shouldShowErrorWarning(context));
        assertTrue(BadgeSyncClient.hasSavedSnapshot(context));
        assertEquals(1_000_000L + 30L * 60_000L, BadgeSyncClient.nextDueTimestampMs());

        // Через 10 минут без force повторного запроса нет.
        clockMs.set(1_000_000L + 10L * 60_000L);
        BadgeSyncClient.SyncOutcome skipped = BadgeSyncClient.runSyncBlockingForTest(context, false);
        assertTrue(skipped.ok);
        assertEquals(1, calls.get());

        // Через 30 минут синхронизация выполняется снова (и получает 304).
        BadgeSyncClient.setTestHooks(
                (ctx, method, pathAndQuery, payloadBytes, ifNoneMatch, bearerAuth, cTo, rTo, badgeAccount) -> {
                    assertEquals("\"etag-1\"", ifNoneMatch);
                    calls.incrementAndGet();
                    return new BadgeSyncClient.HttpResult(304, "", "", "https://driggy-api.vercel.app");
                },
                clockMs::get
        );
        clockMs.set(1_000_000L + 30L * 60_000L);
        BadgeSyncClient.SyncOutcome nextDue = BadgeSyncClient.runSyncBlockingForTest(context, false);
        assertTrue(nextDue.ok);
        assertEquals(2, calls.get());
        assertEquals(1_000_000L + 60L * 60_000L, BadgeSyncClient.nextDueTimestampMs());
    }

    @Test
    public void retriesAfter5MinAndShowsWarningOnlyAfterThreeFailuresNoSnapshot() {
        final AtomicLong clockMs = new AtomicLong(5_000_000L);
        final AtomicInteger calls = new AtomicInteger(0);

        BadgeSyncClient.setTestHooks(
                (ctx, method, pathAndQuery, payloadBytes, ifNoneMatch, bearerAuth, cTo, rTo, badgeAccount) -> {
                    calls.incrementAndGet();
                    throw new IOException("timeout");
                },
                clockMs::get
        );

        // Ошибка 1: предупреждения ещё нет, повтор через 5 минут.
        BadgeSyncClient.SyncOutcome fail1 = BadgeSyncClient.runSyncBlockingForTest(context, false);
        assertFalse(fail1.ok);
        assertEquals(1, BadgeSyncClient.consecutiveFailureCount());
        assertFalse(BadgeSyncClient.shouldShowErrorWarning(context));
        assertEquals(5_000_000L + BadgeSyncClient.RETRY_ON_ERROR_MS, BadgeSyncClient.nextDueTimestampMs());

        // Через 4 минуты повтор ещё не должен срабатывать.
        clockMs.addAndGet(4L * 60_000L);
        BadgeSyncClient.runSyncBlockingForTest(context, false);
        assertEquals(1, calls.get());

        // Ошибка 2 (через +1 мин = 5 мин от fail1): предупреждения ещё нет.
        clockMs.addAndGet(60_000L);
        BadgeSyncClient.SyncOutcome fail2 = BadgeSyncClient.runSyncBlockingForTest(context, false);
        assertFalse(fail2.ok);
        assertEquals(2, BadgeSyncClient.consecutiveFailureCount());
        assertFalse(BadgeSyncClient.shouldShowErrorWarning(context));

        // Ошибка 3 (ещё через 5 мин): показывается точное сообщение без снимка.
        clockMs.addAndGet(BadgeSyncClient.RETRY_ON_ERROR_MS);
        BadgeSyncClient.SyncOutcome fail3 = BadgeSyncClient.runSyncBlockingForTest(context, false);
        assertFalse(fail3.ok);
        assertEquals(3, BadgeSyncClient.consecutiveFailureCount());
        assertTrue(BadgeSyncClient.shouldShowErrorWarning(context));
        assertFalse(BadgeSyncClient.hasSavedSnapshot(context));
        assertEquals(
                "Нет связи с серверами Driggy. Значки временно недоступны",
                BadgeSyncClient.buildProfileErrorMessage(context)
        );
    }

    @Test
    public void warningWithExistingSnapshotKeepsBadgesAndRecoveryResetsCounter() {
        final AtomicLong clockMs = new AtomicLong(2_000_000L);
        final String snapshot = "{\"badges\":[{\"id\":\"tester\",\"icon\":\"tester\",\"color\":\"#7B57E8\",\"title\":\"Тестер\",\"text\":\"ok\"}],\"assignments\":{},\"prefs\":{}}";

        BadgeSyncClient.setTestHooks(
                (ctx, method, pathAndQuery, payloadBytes, ifNoneMatch, bearerAuth, cTo, rTo, badgeAccount) ->
                        new BadgeSyncClient.HttpResult(200, snapshot, "\"v1\"", "https://driggy-api.vercel.app"),
                clockMs::get
        );
        assertTrue(BadgeSyncClient.runSyncBlockingForTest(context, true).ok);
        assertTrue(BadgeSyncClient.hasSavedSnapshot(context));

        // Локальные пользовательские настройки значков.
        DriggyConfig.rememberSelfUid("77778888");
        DriggyConfig.setBadgesEnabled(true);
        DriggyConfig.setPrimaryBadgeId("tester");
        DriggyConfig.setBadgeVisible("developer", false);

        // Имитация 3 последовательных ошибок HTTP 503.
        BadgeSyncClient.setTestHooks(
                (ctx, method, pathAndQuery, payloadBytes, ifNoneMatch, bearerAuth, cTo, rTo, badgeAccount) ->
                        new BadgeSyncClient.HttpResult(503, "down", "", "https://driggy-api.vercel.app"),
                clockMs::get
        );
        for (int i = 0; i < 3; i++) {
            clockMs.addAndGet(35L * 60_000L);
            BadgeSyncClient.SyncOutcome fail = BadgeSyncClient.runSyncBlockingForTest(context, false);
            assertFalse(fail.ok);
        }

        assertTrue(BadgeSyncClient.shouldShowErrorWarning(context));
        assertTrue(BadgeSyncClient.hasSavedSnapshot(context));
        String warnText = BadgeSyncClient.buildProfileErrorMessage(context);
        assertTrue(warnText.contains("временно не загружаются"));
        assertTrue(warnText.contains("сохранённого снимка"));

        // Персональные локальные настройки значков не потеряны при сбое сервера.
        assertEquals("tester", DriggyConfig.primaryBadgeId());
        assertTrue(DriggyConfig.hiddenBadgeIds().contains("developer"));
        assertTrue(DriggyConfig.badgesEnabled());

        // «Повторить сейчас» при восстановлении сервера сбрасывает счётчик и скрывает предупреждение.
        BadgeSyncClient.setTestHooks(
                (ctx, method, pathAndQuery, payloadBytes, ifNoneMatch, bearerAuth, cTo, rTo, badgeAccount) ->
                        new BadgeSyncClient.HttpResult(304, "", "", "https://driggy-api.vercel.app"),
                clockMs::get
        );
        BadgeSyncClient.SyncOutcome recovered = BadgeSyncClient.runSyncBlockingForTest(context, true);
        assertTrue(recovered.ok);
        assertEquals(0, BadgeSyncClient.consecutiveFailureCount());
        assertFalse(BadgeSyncClient.shouldShowErrorWarning(context));
        assertEquals("tester", DriggyConfig.primaryBadgeId());
    }

    @Test
    public void blocksParallelAttemptAndHandlesNetworkRecoveryDebounce() throws Exception {
        assertFalse(BadgeSyncClient.shouldAttemptSync(true, true, 10_000L, 0L));
        assertFalse(BadgeSyncClient.shouldAttemptSync(false, true, 10_000L, 0L));
        assertTrue(BadgeSyncClient.shouldAttemptSync(false, false, 10_000L, 9_000L));
        assertFalse(BadgeSyncClient.shouldAttemptSync(false, false, 10_000L, 12_000L));

        final AtomicLong clockMs = new AtomicLong(10_000_000L);
        final CountDownLatch recoveryLatch = new CountDownLatch(1);
        final AtomicInteger calls = new AtomicInteger(0);
        BadgeSyncClient.setTestHooks(
                (ctx, method, pathAndQuery, payloadBytes, ifNoneMatch, bearerAuth, cTo, rTo, badgeAccount) -> {
                    int n = calls.incrementAndGet();
                    if (n == 2) recoveryLatch.countDown();
                    throw new IOException("offline");
                },
                clockMs::get
        );
        BadgeSyncClient.runSyncBlockingForTest(context, true);
        assertEquals(1, BadgeSyncClient.consecutiveFailureCount());

        // Потеря сети отмечается, а событие восстановления срабатывает корректно после debounce.
        BadgeSyncClient.onNetworkLostEvent();
        clockMs.addAndGet(15_000L);
        BadgeSyncClient.onNetworkAvailableEvent(context);
        assertTrue("Recovery sync should fire after network restored past debounce",
                recoveryLatch.await(3, TimeUnit.SECONDS));
        // Ждём освобождения IN_FLIGHT в EXECUTOR после завершения recovery-задачи.
        long deadline = System.currentTimeMillis() + 3000L;
        while (BadgeSyncClient.isSyncInFlightForTest()) {
            if (System.currentTimeMillis() > deadline) break;
            Thread.sleep(10L);
        }
        assertFalse(BadgeSyncClient.isSyncInFlightForTest());
        assertEquals(2, BadgeSyncClient.consecutiveFailureCount());
    }

    // ---- 2. UpdateChecker: SemVer, предрелизы, ошибки и «Позже» ----

    @Test
    public void versionComparisonAndPrereleaseFilteringWorkCorrectly() {
        assertTrue(UpdateChecker.isVersionNewer("48.3.4", "48.3.3"));
        assertTrue(UpdateChecker.isVersionNewer("v48.10.0", "48.3.9"));
        assertFalse(UpdateChecker.isVersionNewer("48.3.3", "48.3.3"));
        assertFalse(UpdateChecker.isVersionNewer("48.3.2", "48.3.3"));
        assertFalse(UpdateChecker.isVersionNewer("48.4.0-beta.1", "48.3.3"));
        assertTrue(UpdateChecker.isPrereleaseTag("48.4.0-rc1"));
        assertTrue(UpdateChecker.isPrereleaseTag("v48.4.0-alpha"));
        assertFalse(UpdateChecker.isPrereleaseTag("48.3.4"));
    }

    @Test
    public void parseReleasesSkipsDraftsPrereleasesAndHandlesErrors() {
        String mixedJson = "["
                + "{\"tag_name\":\"49.0.0\",\"draft\":true,\"prerelease\":false,\"html_url\":\"https://github.com/SitikPlay/Driggy/releases/tag/49.0.0\"},"
                + "{\"tag_name\":\"48.5.0-beta.2\",\"draft\":false,\"prerelease\":true,\"html_url\":\"https://github.com/SitikPlay/Driggy/releases/tag/48.5.0-beta.2\"},"
                + "{\"tag_name\":\"48.4.0\",\"draft\":false,\"prerelease\":false,\"html_url\":\"https://github.com/SitikPlay/Driggy/releases/tag/48.4.0\"}"
                + "]";
        UpdateChecker.Result res = UpdateChecker.parseReleasesResponse(
                "48.3.4", 200, mixedJson, "https://github.com/SitikPlay/Driggy");
        assertTrue(res.ok);
        assertTrue(res.updateAvailable);
        assertEquals("48.4.0", res.latestTag);
        assertEquals("https://github.com/SitikPlay/Driggy/releases/tag/48.4.0", res.releaseUrl);

        String preOnly = "[{\"tag_name\":\"48.4.0-rc1\",\"draft\":false,\"prerelease\":true}]";
        UpdateChecker.Result preRes = UpdateChecker.parseReleasesResponse(
                "48.3.4", 200, preOnly, "https://github.com/SitikPlay/Driggy");
        assertTrue(preRes.ok);
        assertFalse(preRes.updateAvailable);
        assertTrue(preRes.skippedPrerelease);

        UpdateChecker.Result emptyRes = UpdateChecker.parseReleasesResponse(
                "48.3.4", 200, "   ", "https://github.com/SitikPlay/Driggy");
        assertFalse(emptyRes.ok);
        assertFalse(emptyRes.updateAvailable);

        UpdateChecker.Result errRes = UpdateChecker.parseReleasesResponse(
                "48.3.4", 502, "bad gateway", "https://github.com/SitikPlay/Driggy");
        assertFalse(errRes.ok);
        assertFalse(errRes.updateAvailable);
    }

    @Test
    public void updateCooldownAndLaterDismissalWorkCorrectly() {
        long t0 = 100_000_000L;
        assertTrue(UpdateChecker.shouldAutoCheck(t0, 0L));
        assertFalse(UpdateChecker.shouldAutoCheck(t0 + UpdateChecker.AUTO_CHECK_INTERVAL_MS - 1_000L, t0));
        assertTrue(UpdateChecker.shouldAutoCheck(t0 + UpdateChecker.AUTO_CHECK_INTERVAL_MS, t0));

        assertTrue(UpdateChecker.shouldNotifyAutoUpdate("48.4.0", "", ""));
        assertFalse(UpdateChecker.shouldNotifyAutoUpdate("48.4.0", "", "v48.4.0"));
        assertFalse(UpdateChecker.shouldNotifyAutoUpdate("48.4.0", "48.4.0", ""));
        assertFalse(UpdateChecker.shouldNotifyAutoUpdate("48.3.9", "48.4.0", ""));
        assertTrue(UpdateChecker.shouldNotifyAutoUpdate("48.4.1", "48.4.0", ""));
    }

    // ---- 3. DriggyBackupManager: экспорт без секретов, импорт, миграция v1, ошибки ----

    @Test
    public void exportExcludesSecretsUidStreaksAndBadgeServerPrefs() {
        DriggyConfig.setAdminSecret("super-secret-password");
        DriggyConfig.rememberSelfUid("987654321");
        DriggyConfig.setPrimaryBadgeId("developer");
        DriggyConfig.setBadgeVisible("tester", false);
        DriggyConfig.setConsent(DriggyConfig.KEY_CONSENT_VOICE_SEARCH, true);
        StreakStore.setConsentGiven(context, true);

        DriggyConfig.setUiThemeMode(DriggyConfig.THEME_MATERIAL_YOU);
        DriggyConfig.setAmoledDark(true);
        DriggyConfig.setAccentCustom(0xFF1A73E8);
        DriggyConfig.setRegionCountry("nl");
        DriggyConfig.setFocusLimitMinutes(45);
        DriggyConfig.setBool(DriggyConfig.KEY_HIDE_AI_CONTENT, true);

        String json = DriggyBackupManager.exportToJson(context);
        assertTrue(json.contains("\"schema_version\": " + DriggyBackupManager.CURRENT_SCHEMA_VERSION));
        assertFalse(json.contains("super-secret-password"));
        assertFalse(json.contains("987654321"));
        assertFalse(json.contains("admin_secret"));
        assertFalse(json.contains("primary_badge_id"));
        assertFalse(json.contains("hidden_badge_ids"));
        assertFalse(json.contains("consent_"));
        assertFalse(json.contains("streak"));
    }

    @Test
    public void importRestoresAfterCleanInstallAndPreservesSecretsAndBadges() {
        DriggyConfig.setUiThemeMode(DriggyConfig.THEME_MATERIAL_YOU);
        DriggyConfig.setAmoledDark(true);
        DriggyConfig.setAccentCustom(0xFF2E7D5B);
        DriggyConfig.setRegionCountry("jp");
        DriggyConfig.setFocusLimitMinutes(30);
        DriggyConfig.setSpeedCancelLevel(2);
        DriggyConfig.setBool(DriggyConfig.KEY_HIDE_SHOP, true);
        DriggyConfig.setBool(DriggyConfig.KEY_TIKTOK_NEW_EMOJIS, false);
        String exported = DriggyBackupManager.exportToJson(context);

        // Чистая установка: чистим все prefs, но задаём новый UID и значки.
        prefs.edit().clear().apply();
        streaks.edit().clear().apply();
        DriggyConfig.invalidateFeatureCaches();
        DriggyConfig.rememberSelfUid("55554444");
        DriggyConfig.setPrimaryBadgeId("early_user");

        DriggyBackupManager.ParseResult parsed = DriggyBackupManager.parseAndValidate(exported);
        assertTrue(parsed.errorMessage, parsed.ok);
        assertNotNull(parsed.data);
        String summary = DriggyBackupManager.buildPreviewSummary(parsed.data);
        assertTrue(summary.contains("Material You"));
        assertTrue(summary.contains("Japan") || summary.contains("jp") || summary.contains("Япония"));

        assertTrue(DriggyBackupManager.applyBackup(context, parsed.data));
        assertEquals(DriggyConfig.THEME_MATERIAL_YOU, DriggyConfig.uiThemeMode());
        assertTrue(DriggyConfig.amoledDark());
        assertEquals(DriggyConfig.ACCENT_MODE_CUSTOM, DriggyConfig.accentMode());
        assertEquals(0xFF2E7D5B, DriggyConfig.storedAccentColor());
        assertTrue(DriggyConfig.isRegionEnabled());
        assertEquals("jp", DriggyConfig.regionIso());
        assertEquals(30, DriggyConfig.focusLimitMinutes());
        assertEquals(2, DriggyConfig.speedCancelLevel());
        assertTrue(DriggyConfig.hideShop());
        assertFalse(DriggyConfig.tiktokNewEmojis());
        // Личные данные аккаунта и значки не затронуты импортом.
        assertEquals("55554444", DriggyConfig.lastSelfUid());
        assertEquals("early_user", DriggyConfig.primaryBadgeId());
    }

    @Test
    public void oldSchemaV1BackupMigratesSafely() {
        String v1Json = "{"
                + "\"app\":\"driggy\","
                + "\"schema_version\":1,"
                + "\"settings\":{"
                + "\"ui_theme_mode\":1,"
                + "\"region_enabled\":true,"
                + "\"region_country\":\"de\","
                + "\"hide_ads\":true,"
                + "\"accent_colour\":\"#1A73E8\""
                + "}"
                + "}";
        DriggyBackupManager.ParseResult res = DriggyBackupManager.parseAndValidate(v1Json);
        assertTrue(res.errorMessage, res.ok);
        assertNotNull(res.data);
        assertTrue(res.data.migratedFromOlder);
        assertEquals(1, res.data.schemaVersion);
        assertEquals(DriggyConfig.THEME_MATERIAL_YOU, res.data.uiThemeMode);
        assertEquals("de", res.data.regionCountry);
        assertEquals(0xFF1A73E8, res.data.accentColor);

        assertTrue(DriggyBackupManager.applyBackup(context, res.data));
        assertEquals("de", DriggyConfig.regionIso());
        assertFalse(DriggyConfig.hideAiContent());
    }

    @Test
    public void corruptAndInvalidBackupsAreRejectedAtomicallyWithoutPartialMutation() {
        DriggyConfig.setRegionCountry("us");
        DriggyConfig.setFocusLimitMinutes(15);

        String[] badPayloads = new String[]{
                "",
                "{not-json",
                "{\"app\":\"other_mod\",\"schema_version\":2,\"settings\":{}}",
                "{\"app\":\"driggy\",\"schema_version\":999,\"settings\":{}}",
                "{\"app\":\"driggy\",\"schema_version\":2,\"settings\":{\"ui_theme_mode\":\"wrong\"}}",
                "{\"app\":\"driggy\",\"schema_version\":2,\"settings\":{\"region_enabled\":true,\"region_country\":\"xx\"}}"
        };
        for (String payload : badPayloads) {
            DriggyBackupManager.ParseResult bad = DriggyBackupManager.parseAndValidate(payload);
            assertFalse("Expected failure for: " + payload, bad.ok);
            assertNull(bad.data);
            assertFalse(bad.errorMessage.isEmpty());
        }

        // Также проверяем строгую проверку типов в v2: строка вместо boolean.
        String valid = DriggyBackupManager.exportToJson(context);
        String brokenType = valid.replace("\"hide_ads\": true", "\"hide_ads\": \"yes\"")
                .replace("\"hide_ads\": false", "\"hide_ads\": \"yes\"");
        DriggyBackupManager.ParseResult typeErr = DriggyBackupManager.parseAndValidate(brokenType);
        assertFalse(typeErr.ok);

        // Состояние настроек осталось полностью нетронутым.
        assertEquals("us", DriggyConfig.regionIso());
        assertEquals(15, DriggyConfig.focusLimitMinutes());
    }

    private static SharedPreferences memoryPrefs() {
        final Map<String, Object> data = new HashMap<String, Object>();
        ClassLoader loader = ReleaseFeaturesTest.class.getClassLoader();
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
