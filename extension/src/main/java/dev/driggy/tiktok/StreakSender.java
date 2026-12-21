/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Очередь безопасной последовательной отправки стикеров для продления огоньков.
 * Гарантирует ограничение 1 отправка/сутки на чат, паузу между отправками, проверку
 * доступности выбранного стикера без подстановки другого и запасное уведомление при сбое.
 */
final class StreakSender {

    private static final String TAG = "DriggyStreakSender";
    private static final long EXPIRY_NOTIFY_THRESHOLD_MS = 6L * 3600_000L; // за <= 6 ч до сгорания
    private static final long MIN_DELAY_MS = 3200L;
    private static final long MAX_DELAY_MS = 4800L;

    private static final ExecutorService QUEUE_EXEC = Executors.newSingleThreadExecutor();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final SecureRandom RNG = new SecureRandom();
    private static final AtomicBoolean BUSY = new AtomicBoolean(false);
    private static final AtomicBoolean STOP_REQUESTED = new AtomicBoolean(false);

    static final class TestSendProgress {
        final int currentIndex;
        final int totalToSend;
        final int sentCount;
        final int skippedAlreadyExtended;
        final int failedCount;
        final String currentTargetName;
        final String statusMessage;
        final boolean finished;
        final boolean stoppedByUser;

        TestSendProgress(
                int currentIndex,
                int totalToSend,
                int sentCount,
                int skippedAlreadyExtended,
                int failedCount,
                String currentTargetName,
                String statusMessage,
                boolean finished,
                boolean stoppedByUser
        ) {
            this.currentIndex = currentIndex;
            this.totalToSend = totalToSend;
            this.sentCount = sentCount;
            this.skippedAlreadyExtended = skippedAlreadyExtended;
            this.failedCount = failedCount;
            this.currentTargetName = currentTargetName != null ? currentTargetName : "";
            this.statusMessage = statusMessage != null ? statusMessage : "";
            this.finished = finished;
            this.stoppedByUser = stoppedByUser;
        }
    }

    interface ProgressListener {
        void onProgress(TestSendProgress progress);
    }

    private StreakSender() {}

    static boolean isBusy() {
        return BUSY.get();
    }

    static void requestStop() {
        STOP_REQUESTED.set(true);
    }

    /**
     * Проверяет огоньки с высоким риском сгорания без отправки и показывает локальное уведомление-гарантию.
     */
    static void checkExpiryGuaranteeOnly(Context context) {
        Context ctx = context != null ? context.getApplicationContext() : AppContext.get();
        if (ctx == null || !StreakStore.isAutoEnabled(ctx)) return;
        StreakInspector.Snapshot snap = StreakInspector.inspect(ctx);
        if (!snap.supported) return;
        postExpiryWarningsIfNeeded(ctx, snap);
    }

    /**
     * Выполняет плановую или догоняющую (после запуска / будильника / Work/Job) отправку.
     */
    static void runScheduledFromBackground(final Context context, final String triggerSource) {
        final Context ctx = context != null ? context.getApplicationContext() : AppContext.get();
        if (ctx == null) return;
        if (!StreakStore.isConsentGiven(ctx) || !StreakStore.isAutoEnabled(ctx)) {
            return;
        }
        StreakRuntimeMeta meta = StreakRuntimeMeta.load(ctx);
        if (!meta.supported) return;

        if (!BUSY.compareAndSet(false, true)) {
            return;
        }
        STOP_REQUESTED.set(false);
        try {
            StreakInspector.Snapshot snap = StreakInspector.inspect(ctx);
            if (!snap.supported) {
                StreakStore.addLog(ctx, "WARN", "", "Автозапуск (" + triggerSource + ")", snap.unsupportedReason);
                return;
            }
            if (snap.allChats.isEmpty()) {
                return;
            }

            List<StreakInspector.StreakChatInfo> dueChats = new ArrayList<StreakInspector.StreakChatInfo>();
            for (StreakInspector.StreakChatInfo chat : snap.allChats) {
                if (!chat.enabled) continue;
                if (chat.streakDays <= 0 || chat.remainingToLoseMs <= 0L) continue;
                if (chat.extendedByAnyRuleToday) continue;
                if (StreakStore.hasSentToday(ctx, snap.selfUid, chat.convId, chat.timeZoneId)) continue;
                dueChats.add(chat);
            }

            if (dueChats.isEmpty()) {
                postExpiryWarningsIfNeeded(ctx, snap);
                return;
            }

            Map<String, StreakStickerBridge.ResolvedSticker> resolvedCache =
                    new HashMap<String, StreakStickerBridge.ResolvedSticker>();
            boolean missingGlobalWarned = false;

            for (int i = 0; i < dueChats.size(); i++) {
                if (STOP_REQUESTED.get() || !StreakStore.isAutoEnabled(ctx)) {
                    StreakStore.addLog(ctx, "INFO", "", "Система", "Автоотправка остановлена до завершения.");
                    break;
                }
                StreakInspector.StreakChatInfo chat = dueChats.get(i);
                if (!StreakStore.isChatEnabled(ctx, snap.selfUid, chat.convId, chat.isGroupChat)) continue;

                StreakStore.SavedSticker effectiveSticker =
                        StreakStore.resolveEffectiveSticker(ctx, snap.selfUid, chat.convId);
                if (effectiveSticker == null) {
                    StreakStore.addLog(
                            ctx,
                            "WARN",
                            chat.convId,
                            chat.displayName,
                            "Не выбран стикер — пропуск (сработает напоминание)."
                    );
                    if (!missingGlobalWarned) {
                        missingGlobalWarned = true;
                        StreakNotifier.notifyActionNeeded(
                                ctx,
                                "Выберите стикер в Driggy",
                                "Для автоматического продления огоньков сначала выберите стикер в разделе «Огоньки»."
                        );
                    }
                    continue;
                }

                String sKey = effectiveSticker.stableKey();
                StreakStickerBridge.ResolvedSticker resolved = resolvedCache.get(sKey);
                if (resolved == null) {
                    resolved = StreakStickerBridge.resolveLiveStickerForSending(ctx, effectiveSticker);
                    resolvedCache.put(sKey, resolved);
                    if (resolved.status == StreakStickerBridge.ResolveStatus.DELETED_FROM_CATALOG) {
                        StreakStore.markStickerUnavailable(ctx, sKey);
                        StreakStore.addLog(
                                ctx,
                                "ERR",
                                chat.convId,
                                chat.displayName,
                                resolved.detail + " Никакой другой стикер не отправлен."
                        );
                        StreakNotifier.notifyActionNeeded(
                                ctx,
                                "Выберите стикер заново в Driggy",
                                resolved.detail + " Отправка остановлена, откройте «Огоньки» и выберите другой стикер."
                        );
                        continue;
                    } else if (resolved.status == StreakStickerBridge.ResolveStatus.UNAVAILABLE_RUNTIME) {
                        StreakStore.addLog(
                                ctx,
                                "WARN",
                                chat.convId,
                                chat.displayName,
                                "Фоновая проверка/SDK недоступны (" + triggerSource + "): " + resolved.detail
                        );
                        continue;
                    } else {
                        StreakStore.clearStickerUnavailable(ctx, sKey);
                    }
                } else if (resolved.status != StreakStickerBridge.ResolveStatus.AVAILABLE) {
                    StreakStore.addLog(
                            ctx,
                            "ERR",
                            chat.convId,
                            chat.displayName,
                            "Стикер недоступен: " + resolved.detail
                    );
                    continue;
                }

                if (i > 0) {
                    if (!sleepWithCancel(MIN_DELAY_MS + RNG.nextInt((int) (MAX_DELAY_MS - MIN_DELAY_MS + 1)))) {
                        break;
                    }
                }
                if (STOP_REQUESTED.get() || !StreakStore.isAutoEnabled(ctx)) break;

                StreakStickerBridge.SendGuard guard = () -> !STOP_REQUESTED.get()
                        && StreakStore.isAutoEnabled(ctx)
                        && StreakStore.isChatEnabled(ctx, snap.selfUid, chat.convId, chat.isGroupChat)
                        && !StreakStore.hasSentToday(ctx, snap.selfUid, chat.convId, chat.timeZoneId)
                        && BadgeHook.isActiveAccount(snap.selfUid);
                if (!guard.canSend()) continue;
                StreakStickerBridge.SendResult res = StreakStickerBridge.sendResolvedSticker(
                        ctx, chat.convId, resolved.rawStickerObject, guard);
                if (res.errorCode == StreakStickerBridge.SEND_CANCELLED) continue;
                if (res.success) {
                    StreakStore.markSentToday(ctx, snap.selfUid, chat.convId, chat.timeZoneId);
                    StreakStore.addLog(
                            ctx,
                            "OK",
                            chat.convId,
                            chat.displayName,
                            "Автоотправка стикера «" + effectiveSticker.displayTitle() + "» (" + triggerSource + ")."
                    );
                } else {
                    StreakStore.addLog(
                            ctx,
                            "ERR",
                            chat.convId,
                            chat.displayName,
                            "Ошибка отправки: " + res.errorMessage
                    );
                }
            }

            // Повторная инспекция после отправки: гарантийное уведомление, если огонёк всё ещё под угрозой.
            StreakInspector.Snapshot after = StreakInspector.inspect(ctx);
            if (after.supported && StreakStore.isAutoEnabled(ctx) && snap.selfUid.equals(after.selfUid)) {
                postExpiryWarningsIfNeeded(ctx, after);
            }
        } catch (Throwable t) {
            Log.e(TAG, "Сбой планового прогона", t);
            StreakStore.addLog(ctx, "ERR", "", "Система", "Сбой автопрогона: " + safeMsg(t));
        } finally {
            BUSY.set(false);
            STOP_REQUESTED.set(false);
        }
    }

    /**
     * Запускает «Тестовую отправку» по выбранному пользователем списку активных чатов с паузами и остановкой.
     */
    static boolean startTestSend(
            final Context context,
            final List<StreakInspector.StreakChatInfo> selectedTargets,
            final ProgressListener listener
    ) {
        final Context ctx = context != null ? context.getApplicationContext() : AppContext.get();
        if (ctx == null || selectedTargets == null || selectedTargets.isEmpty()) return false;
        if (!BUSY.compareAndSet(false, true)) {
            return false;
        }
        STOP_REQUESTED.set(false);
        QUEUE_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    executeTestSendInternal(ctx, selectedTargets, listener);
                } finally {
                    BUSY.set(false);
                    STOP_REQUESTED.set(false);
                }
            }
        });
        return true;
    }

    private static void executeTestSendInternal(
            Context ctx,
            List<StreakInspector.StreakChatInfo> targets,
            ProgressListener listener
    ) {
        // Свежая локальная проверка, чтобы актуально пропустить уже продлённые сегодня чаты.
        StreakInspector.Snapshot fresh = StreakInspector.inspect(ctx);
        Map<String, StreakInspector.StreakChatInfo> freshByConv = new HashMap<String, StreakInspector.StreakChatInfo>();
        if (fresh.supported) {
            for (StreakInspector.StreakChatInfo c : fresh.allChats) {
                freshByConv.put(c.convId, c);
            }
        }

        List<StreakInspector.StreakChatInfo> queue = new ArrayList<StreakInspector.StreakChatInfo>();
        int skippedCount = 0;

        for (StreakInspector.StreakChatInfo item : targets) {
            if (item == null || item.convId == null) continue;
            StreakInspector.StreakChatInfo cur = freshByConv.get(item.convId);
            if (cur == null) cur = item;
            if (cur.streakDays <= 0 || cur.remainingToLoseMs <= 0L) {
                skippedCount++;
                StreakStore.addLog(ctx, "SKIP", cur.convId, cur.displayName, "Огонёк уже неактивен — пропуск теста.");
                continue;
            }
            if (cur.extendedByAnyRuleToday || StreakStore.hasSentToday(ctx, fresh.selfUid, cur.convId, cur.timeZoneId)) {
                skippedCount++;
                StreakStore.addLog(ctx, "SKIP", cur.convId, cur.displayName, "Сегодня уже продлён — пропуск (антиспам).");
                continue;
            }
            queue.add(cur);
        }

        if (queue.isEmpty()) {
            notifyProgress(listener, new TestSendProgress(
                    0, 0, 0, skippedCount, 0, "",
                    "Все выбранные чаты уже продлены на сегодня (пропущено: " + skippedCount + ").",
                    true, false
            ));
            return;
        }

        int sent = 0;
        int failed = 0;
        Map<String, StreakStickerBridge.ResolvedSticker> resolvedCache =
                new HashMap<String, StreakStickerBridge.ResolvedSticker>();

        for (int i = 0; i < queue.size(); i++) {
            if (STOP_REQUESTED.get()) {
                StreakStore.addLog(ctx, "INFO", "", "Тестовая отправка", "Остановлено пользователем.");
                notifyProgress(listener, new TestSendProgress(
                        i, queue.size(), sent, skippedCount, failed, "",
                        "Остановлено пользователем.", true, true
                ));
                return;
            }

            StreakInspector.StreakChatInfo chat = queue.get(i);
            notifyProgress(listener, new TestSendProgress(
                    i + 1, queue.size(), sent, skippedCount, failed, chat.displayName,
                    "Отправка для " + chat.displayName + "…", false, false
            ));

            StreakStore.SavedSticker effectiveSticker =
                    StreakStore.resolveEffectiveSticker(ctx, fresh.selfUid, chat.convId);
            if (effectiveSticker == null) {
                failed++;
                StreakStore.addLog(ctx, "ERR", chat.convId, chat.displayName, "Стикер не выбран.");
                continue;
            }

            String sKey = effectiveSticker.stableKey();
            StreakStickerBridge.ResolvedSticker resolved = resolvedCache.get(sKey);
            if (resolved == null) {
                resolved = StreakStickerBridge.resolveLiveStickerForSending(ctx, effectiveSticker);
                resolvedCache.put(sKey, resolved);
                if (resolved.status == StreakStickerBridge.ResolveStatus.DELETED_FROM_CATALOG) {
                    StreakStore.markStickerUnavailable(ctx, sKey);
                    StreakNotifier.notifyActionNeeded(
                            ctx,
                            "Выберите стикер заново в Driggy",
                            resolved.detail
                    );
                } else if (resolved.status == StreakStickerBridge.ResolveStatus.AVAILABLE) {
                    StreakStore.clearStickerUnavailable(ctx, sKey);
                }
            }

            if (resolved.status != StreakStickerBridge.ResolveStatus.AVAILABLE) {
                failed++;
                StreakStore.addLog(
                        ctx,
                        "ERR",
                        chat.convId,
                        chat.displayName,
                        resolved.detail + " Никакой другой стикер не отправлен."
                );
                continue;
            }

            StreakStickerBridge.SendResult res = StreakStickerBridge.sendResolvedSticker(
                    ctx, chat.convId, resolved.rawStickerObject,
                    () -> !STOP_REQUESTED.get() && BadgeHook.isActiveAccount(fresh.selfUid));
            if (res.success) {
                sent++;
                StreakStore.markSentToday(ctx, fresh.selfUid, chat.convId, chat.timeZoneId);
                StreakStore.addLog(
                        ctx,
                        "OK",
                        chat.convId,
                        chat.displayName,
                        "Тестовая отправка стикера «" + effectiveSticker.displayTitle() + "»."
                );
            } else {
                failed++;
                StreakStore.addLog(
                        ctx,
                        "ERR",
                        chat.convId,
                        chat.displayName,
                        "Ошибка тестовой отправки: " + res.errorMessage
                );
            }

            if (i < queue.size() - 1) {
                notifyProgress(listener, new TestSendProgress(
                        i + 1, queue.size(), sent, skippedCount, failed, chat.displayName,
                        "Пауза перед следующим чатом…", false, false
                ));
                if (!sleepWithCancel(MIN_DELAY_MS + RNG.nextInt(1400))) {
                    StreakStore.addLog(ctx, "INFO", "", "Тестовая отправка", "Остановлено пользователем во время паузы.");
                    notifyProgress(listener, new TestSendProgress(
                            i + 1, queue.size(), sent, skippedCount, failed, "",
                            "Остановлено пользователем.", true, true
                    ));
                    return;
                }
            }
        }

        notifyProgress(listener, new TestSendProgress(
                queue.size(), queue.size(), sent, skippedCount, failed, "",
                "Готово: отправлено " + sent + ", пропущено " + skippedCount + (failed > 0 ? (", ошибок " + failed) : "") + ".",
                true, false
        ));
    }

    private static void postExpiryWarningsIfNeeded(
            Context ctx,
            StreakInspector.Snapshot snap
    ) {
        List<StreakInspector.StreakChatInfo> atRisk = new ArrayList<StreakInspector.StreakChatInfo>();
        for (StreakInspector.StreakChatInfo chat : snap.allChats) {
            if (!chat.enabled) continue;
            if (chat.extendedByAnyRuleToday) continue;
            if (chat.remainingToLoseMs <= 0L || chat.remainingToLoseMs > EXPIRY_NOTIFY_THRESHOLD_MS) continue;
            if (StreakStore.shouldNotifyExpiring(ctx, snap.selfUid, chat.convId, chat.endAtSec)) {
                atRisk.add(chat);
            }
        }
        if (atRisk.isEmpty()) return;
        if (!StreakNotifier.notifyStreakExpiring(ctx, atRisk)) return;
        for (StreakInspector.StreakChatInfo c : atRisk) {
            StreakStore.markExpiringNotified(ctx, snap.selfUid, c.convId, c.endAtSec);
        }
        StreakStore.addLog(
                ctx,
                "WARN",
                atRisk.get(0).convId,
                atRisk.size() == 1 ? atRisk.get(0).displayName : ("Чатов: " + atRisk.size()),
                "Отправлено напоминание «Огонёк скоро погаснет, откройте чат»."
        );
    }

    private static void notifyProgress(final ProgressListener listener, final TestSendProgress p) {
        if (listener == null) return;
        MAIN_HANDLER.post(new Runnable() {
            @Override
            public void run() {
                listener.onProgress(p);
            }
        });
    }

    private static boolean sleepWithCancel(long totalMs) {
        long deadline = System.currentTimeMillis() + totalMs;
        while (System.currentTimeMillis() < deadline) {
            if (STOP_REQUESTED.get()) return false;
            try {
                Thread.sleep(200L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return !STOP_REQUESTED.get();
    }

    private static String safeMsg(Throwable t) {
        String m = t != null ? t.getMessage() : null;
        return m != null && !m.trim().isEmpty() ? m.trim() : (t != null ? t.getClass().getSimpleName() : "unknown");
    }
}
