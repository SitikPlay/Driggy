package dev.driggy.tiktok;

import android.content.Context;
import android.content.SharedPreferences;
import java.lang.reflect.Proxy;
import java.util.Calendar;
import java.util.HashMap;
import java.util.Map;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

public class SettingsRegressionTest {
    private final SharedPreferences badges = memoryPrefs();
    private final SharedPreferences streaks = memoryPrefs();
    private final Context context = new Context() {
        @Override public SharedPreferences getSharedPreferences(String name, int mode) {
            return name.equals("driggy_prefs") ? badges : streaks;
        }
    };

    @Before public void reset() {
        badges.edit().putBoolean(DriggyConfig.KEY_INITIALIZED, true).apply();
        AppContext.init(context);
        DriggyConfig.invalidateFeatureCaches();
        DriggyConfig.rememberSelfUid("1111");
    }

    private void editOffline() {
        badges.edit().putBoolean("badge_prefs_dirty", true)
                .putLong("badge_prefs_local_ts", 123L)
                .putBoolean(DriggyConfig.KEY_BADGES_ENABLED, false)
                .putString(DriggyConfig.KEY_PRIMARY_BADGE, "tester")
                .putString(DriggyConfig.KEY_HIDDEN_BADGES, "supporter").apply();
    }

    @Test public void freshInstallEnablesBadgeBackupAfterAccountLogin() {
        badges.edit().remove(DriggyConfig.KEY_INITIALIZED).apply();
        DriggyConfig.prefs();
        assertTrue(DriggyConfig.consentBadgeSelfSync());
        DriggyConfig.rememberSelfUid("1111");
        assertTrue(DriggyConfig.canSyncBadgeAccount("1111"));
        assertFalse(DriggyConfig.badgePrefsDirty());
    }

    @Test public void syncRequiresConsentAndMatchingOwner() {
        editOffline();
        assertFalse(DriggyConfig.canSyncBadgeAccount("1111"));
        badges.edit().putBoolean(DriggyConfig.KEY_CONSENT_BADGE_SELF_SYNC, true).apply();
        assertTrue(DriggyConfig.canSyncBadgeAccount("1111"));
        assertFalse(DriggyConfig.canSyncBadgeAccount("2222"));
        badges.edit().putBoolean(DriggyConfig.KEY_CONSENT_BADGE_SELF_SYNC, false).apply();
        assertFalse(DriggyConfig.canSyncBadgeAccount("1111"));
    }

    @Test public void offlineChangesFollowTheirOwnerAcrossSwitches() {
        editOffline();
        DriggyConfig.rememberSelfUid("2222");
        assertEquals("2222", DriggyConfig.badgePrefsOwnerUid());
        assertFalse(DriggyConfig.badgePrefsDirty());
        assertTrue(DriggyConfig.badgesEnabled());
        assertTrue(DriggyConfig.primaryBadgeId().isEmpty());
        assertTrue(DriggyConfig.hiddenBadgeIds().isEmpty());
        DriggyConfig.rememberSelfUid("1111");
        assertTrue(DriggyConfig.badgePrefsDirty());
        assertFalse(DriggyConfig.badgesEnabled());
        assertEquals("tester", DriggyConfig.primaryBadgeId());
        assertTrue(DriggyConfig.hiddenBadgeIds().contains("supporter"));
        assertEquals(123L, DriggyConfig.badgePrefsLocalTimestampMs());
    }

    @Test public void lateResponseCannotClearNewerEditsOrChangeAccount() {
        editOffline();
        badges.edit().putBoolean(DriggyConfig.KEY_CONSENT_BADGE_SELF_SYNC, true).apply();
        DriggyConfig.markBadgePrefsSynced("1111", 122L, 456L);
        assertTrue(DriggyConfig.badgePrefsDirty());
        DriggyConfig.rememberSelfUid("2222");
        DriggyConfig.markBadgePrefsSynced("1111", 123L, 456L);
        assertEquals("2222", DriggyConfig.badgePrefsOwnerUid());
        DriggyConfig.rememberSelfUid("1111");
        DriggyConfig.markBadgePrefsSynced("1111", 123L, 456L);
        assertFalse(DriggyConfig.badgePrefsDirty());
        assertEquals(456L, DriggyConfig.badgePrefsLocalTimestampMs());
    }

    @Test public void planningTomorrowDoesNotMoveTodaysCatchUp() {
        Calendar day = Calendar.getInstance();
        day.clear();
        day.set(2026, Calendar.DECEMBER, 31, 20, 5);
        long now = day.getTimeInMillis();
        streaks.edit().putString("jitter_date", "2026-12-31").putInt("jitter_minutes", 2).apply();
        long next = StreakStore.computeNextScheduledTriggerMs(context, now);
        assertEquals(now - 180_000L, StreakStore.todayScheduledTriggerMs(context, now));
        assertEquals(next, StreakStore.computeNextScheduledTriggerMs(context, now));
        day.add(Calendar.DATE, 1);
        assertEquals(next, StreakStore.todayScheduledTriggerMs(context, day.getTimeInMillis()));
    }

    @Test public void lateJitterDoesNotMoveTheAlarmToTheNextDay() {
        Calendar day = Calendar.getInstance();
        day.clear();
        day.set(2026, Calendar.DECEMBER, 31, 23, 55);
        streaks.edit().putString("jitter_date", "2026-12-31").putInt("jitter_minutes", 12).apply();
        StreakStore.setScheduleTime(context, 23, 55);
        long now = day.getTimeInMillis();
        assertEquals(now + 240_000L, StreakStore.computeNextScheduledTriggerMs(context, now));
    }

    private static SharedPreferences memoryPrefs() {
        Map<String, Object> data = new HashMap<>();
        ClassLoader loader = SettingsRegressionTest.class.getClassLoader();
        return (SharedPreferences) Proxy.newProxyInstance(loader, new Class<?>[]{SharedPreferences.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if (name.equals("getAll")) return new HashMap<>(data);
                    if (name.equals("contains")) return data.containsKey(args[0]);
                    if (name.startsWith("get")) return data.getOrDefault(args[0], args[1]);
                    if (!name.equals("edit")) throw new AssertionError(name);
                    Map<String, Object> pending = new HashMap<>();
                    return Proxy.newProxyInstance(loader, new Class<?>[]{SharedPreferences.Editor.class},
                            (editor, edit, values) -> {
                                String operation = edit.getName();
                                if (operation.equals("apply")) {
                                    pending.forEach((k, v) -> {
                                        if (v == null) data.remove(k);
                                        else data.put(k, v);
                                    });
                                    return null;
                                }
                                if (operation.startsWith("put")) pending.put((String) values[0], values[1]);
                                else if (operation.equals("remove")) pending.put((String) values[0], null);
                                else throw new AssertionError(operation);
                                return editor;
                            });
                });
    }
}
