/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

/**
 * Локальный инспектор активных огоньков (серий в чатах) без дополнительных сетевых запросов.
 * Читает уже загруженные TikTok локальные записи взаимодействий, кэш {@code IStreakService},
 * метаданные {@code Conversation}, {@code IMContactApi} и локальные сообщения в SQLite.
 */
final class StreakInspector {

    private static final String TAG = "DriggyStreakInspector";

    private static final String CLS_I_STREAK_SERVICE = "com.ss.android.ugc.aweme.im.streak.api.IStreakService";
    private static final String CLS_IM_CONTACT_API = "com.ss.android.ugc.aweme.im.contacts.api.IMContactApi";
    private static final String CLS_I_IM_CORE_PROXY = "com.bytedance.ies.im.core.api.proxy.IIMCoreProxyService";

    static final class StreakChatInfo {
        final String convId;
        final int convType;
        final boolean isGroupChat;
        final String peerUid;
        final String displayName;
        final String subtitleHandle;
        final int streakDays;
        final String timeZoneId;
        final long activeStartSec;
        final long activeBeforeSec;
        final long endAtSec;
        final long remindAtSec;
        final long remainingToLoseMs;
        final boolean extendedBySelfToday;
        final boolean extendedByBothToday;
        final boolean extendedByAnyRuleToday;
        final boolean enabled;
        final StreakStore.SavedSticker effectiveSticker;
        final StreakStore.SavedSticker overrideSticker;
        final int remainRestoreCnt;
        final long restoreAvailableTimeSec;

        StreakChatInfo(
                String convId,
                int convType,
                boolean isGroupChat,
                String peerUid,
                String displayName,
                String subtitleHandle,
                int streakDays,
                String timeZoneId,
                long activeStartSec,
                long activeBeforeSec,
                long endAtSec,
                long remindAtSec,
                long remainingToLoseMs,
                boolean extendedBySelfToday,
                boolean extendedByBothToday,
                boolean enabled,
                StreakStore.SavedSticker effectiveSticker,
                StreakStore.SavedSticker overrideSticker,
                int remainRestoreCnt,
                long restoreAvailableTimeSec
        ) {
            this.convId = convId;
            this.convType = convType;
            this.isGroupChat = isGroupChat;
            this.peerUid = peerUid != null ? peerUid : "";
            this.displayName = displayName != null && !displayName.isEmpty() ? displayName : convId;
            this.subtitleHandle = subtitleHandle != null ? subtitleHandle : "";
            this.streakDays = streakDays;
            this.timeZoneId = timeZoneId != null ? timeZoneId : "";
            this.activeStartSec = activeStartSec;
            this.activeBeforeSec = activeBeforeSec;
            this.endAtSec = endAtSec;
            this.remindAtSec = remindAtSec;
            this.remainingToLoseMs = Math.max(0L, remainingToLoseMs);
            this.extendedBySelfToday = extendedBySelfToday;
            this.extendedByBothToday = extendedByBothToday;
            this.extendedByAnyRuleToday = extendedBySelfToday || extendedByBothToday;
            this.enabled = enabled;
            this.effectiveSticker = effectiveSticker;
            this.overrideSticker = overrideSticker;
            this.remainRestoreCnt = remainRestoreCnt;
            this.restoreAvailableTimeSec = restoreAvailableTimeSec;
        }
    }

    static final class Snapshot {
        final boolean supported;
        final String unsupportedReason;
        final String selfUid;
        final long capturedAtMs;
        final List<StreakChatInfo> directChats;
        final List<StreakChatInfo> groupChats;
        final List<StreakChatInfo> allChats;

        Snapshot(
                boolean supported,
                String unsupportedReason,
                String selfUid,
                long capturedAtMs,
                List<StreakChatInfo> directChats,
                List<StreakChatInfo> groupChats
        ) {
            this.supported = supported;
            this.unsupportedReason = unsupportedReason != null ? unsupportedReason : "";
            this.selfUid = selfUid != null ? selfUid : "";
            this.capturedAtMs = capturedAtMs;
            this.directChats = Collections.unmodifiableList(directChats);
            this.groupChats = Collections.unmodifiableList(groupChats);
            List<StreakChatInfo> merged = new ArrayList<StreakChatInfo>(directChats.size() + groupChats.size());
            merged.addAll(directChats);
            merged.addAll(groupChats);
            this.allChats = Collections.unmodifiableList(merged);
        }

        static Snapshot unsupported(String reason) {
            return new Snapshot(
                    false,
                    reason,
                    "",
                    System.currentTimeMillis(),
                    Collections.<StreakChatInfo>emptyList(),
                    Collections.<StreakChatInfo>emptyList()
            );
        }
    }

    private static final class DayWindow {
        final long startMs;
        final long endMs;

        DayWindow(long startMs, long endMs) {
            this.startMs = startMs;
            this.endMs = endMs;
        }
    }

    private static final class ActivityCheck {
        final boolean extendedBySelf;
        final boolean extendedByBoth;

        ActivityCheck(boolean extendedBySelf, boolean extendedByBoth) {
            this.extendedBySelf = extendedBySelf;
            this.extendedByBoth = extendedByBoth;
        }
    }

    private StreakInspector() {}

    static Snapshot inspect(Context context) {
        Context ctx = context != null ? context.getApplicationContext() : AppContext.get();
        StreakRuntimeMeta meta = StreakRuntimeMeta.load(ctx);
        if (!meta.isReadyForInspection()) {
            return Snapshot.unsupported(meta.reason);
        }

        String selfUid = BadgeHook.currentUidForActions();
        if (selfUid == null || selfUid.trim().isEmpty()) {
            selfUid = DriggyConfig.lastSelfUid();
        }
        selfUid = selfUid != null ? selfUid.trim() : "";

        long nowMs = System.currentTimeMillis();
        long selfUidNum = parseLongSafe(selfUid, -1L);
        if (selfUid.isEmpty() || selfUidNum <= 0L) {
            return new Snapshot(
                    true,
                    "",
                    selfUid,
                    nowMs,
                    Collections.<StreakChatInfo>emptyList(),
                    Collections.<StreakChatInfo>emptyList()
            );
        }

        try {
            ClassLoader cl = ctx != null ? ctx.getClassLoader() : StreakInspector.class.getClassLoader();
            Object streakService = resolveCompanionSingleton(
                    cl, CLS_I_STREAK_SERVICE, meta.serviceCompanionField, meta.serviceCompanionGetter
            );
            Object contactApi = resolveCompanionSingleton(
                    cl, CLS_IM_CONTACT_API, meta.contactCompanionField, meta.contactCompanionGetter
            );
            if (streakService == null || contactApi == null) {
                return Snapshot.unsupported("Сервисы огоньков TikTok ещё не инициализированы в текущей сессии.");
            }

            Object imCoreProxy = resolveCompanionSingleton(
                    cl, CLS_I_IM_CORE_PROXY, meta.imCoreCompanionField, meta.imCoreCompanionGetter
            );
            Object socialBizEnum = resolveEnumConstant(cl, meta.imCoreBizEnumClass, meta.imCoreBizEnumField);
            Object convListModel = resolveConvListModel(imCoreProxy, socialBizEnum, meta);
            Object messageDaoCpf = resolveCpf(imCoreProxy, socialBizEnum, meta);
            Object messageOperator = resolveMessageOperator(imCoreProxy, socialBizEnum, meta);
            Object userService = invokeZeroArg(contactApi, meta.contactUserServiceMethod);

            Map<String, String> fallbackDataJsonByConv = new LinkedHashMap<String, String>();
            Set<String> candidateConvIds = collectCandidateConvIds(
                    contactApi, cl, meta, selfUid, selfUidNum, convListModel, fallbackDataJsonByConv
            );

            Method getStreakDataMethod = findMethod2(
                    streakService.getClass(), meta.serviceGetDataMethod, String.class, boolean.class
            );
            if (getStreakDataMethod == null) {
                return Snapshot.unsupported("Не найден метод чтения данных огонька IStreakService.");
            }

            List<StreakChatInfo> direct = new ArrayList<StreakChatInfo>();
            List<StreakChatInfo> groups = new ArrayList<StreakChatInfo>();

            for (String convId : candidateConvIds) {
                if (convId == null || convId.isEmpty()) continue;

                Object streakData = null;
                try {
                    streakData = getStreakDataMethod.invoke(streakService, convId, Boolean.TRUE);
                } catch (Throwable t) {
                    Log.w(TAG, "Ошибка чтения streakData для " + convId, t);
                }

                StreakChatInfo info = buildChatInfo(
                        ctx,
                        selfUid,
                        selfUidNum,
                        nowMs,
                        convId,
                        streakData,
                        fallbackDataJsonByConv.get(convId),
                        meta,
                        streakService,
                        convListModel,
                        userService,
                        messageDaoCpf,
                        messageOperator
                );
                if (info == null) continue;
                if (info.isGroupChat) {
                    groups.add(info);
                } else {
                    direct.add(info);
                }
            }

            Comparator<StreakChatInfo> comparator = new Comparator<StreakChatInfo>() {
                @Override
                public int compare(StreakChatInfo a, StreakChatInfo b) {
                    if (a.extendedByAnyRuleToday != b.extendedByAnyRuleToday) {
                        return a.extendedByAnyRuleToday ? 1 : -1;
                    }
                    int remCmp = Long.compare(a.remainingToLoseMs, b.remainingToLoseMs);
                    if (remCmp != 0) return remCmp;
                    return Integer.compare(b.streakDays, a.streakDays);
                }
            };
            Collections.sort(direct, comparator);
            Collections.sort(groups, comparator);
            return new Snapshot(true, "", selfUid, nowMs, direct, groups);
        } catch (Throwable t) {
            Log.e(TAG, "Сбой инспектора огоньков", t);
            return Snapshot.unsupported("Ошибка чтения локальных огоньков: " + safeMsg(t));
        }
    }

    private static Set<String> collectCandidateConvIds(
            Object contactApi,
            ClassLoader cl,
            StreakRuntimeMeta meta,
            String selfUid,
            long selfUidNum,
            Object convListModel,
            Map<String, String> fallbackJsonByConv
    ) {
        Set<String> result = new LinkedHashSet<String>();
        try {
            Object repo = invokeZeroArg(contactApi, meta.contactInteractionRepoMethod);
            Class<?> enumCls = cl.loadClass(meta.interactionTargetTypeEnum);
            Object[] enumVals = enumCls.getEnumConstants();
            if (repo != null && enumVals != null) {
                Method batchMethod = findMethod2(repo.getClass(), meta.interactionBatchQueryMethod, int.class, List.class);
                if (batchMethod != null) {
                    // Запрашиваем по каждому ненулевому TargetType отдельно (у TikTok лимит 100 на batch),
                    // чтобы USER (1-на-1) и CONVERSATION (группы) не вытесняли друг друга.
                    for (Object ev : enumVals) {
                        if (ev == null) continue;
                        if ("UNKNOWN".equalsIgnoreCase(String.valueOf(ev))) continue;
                        List<Object> oneType = new ArrayList<Object>(1);
                        oneType.add(ev);
                        try {
                            Object listObj = batchMethod.invoke(repo, Integer.valueOf(1), oneType);
                            extractCandidatesFromRecords(listObj, selfUid, selfUidNum, result, fallbackJsonByConv);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "Не удалось опросить UserInteractionRecord", t);
        }

        // Дополнительный источник кандидатов: локальный список бесед TikTok (на случай >100 записей).
        if (convListModel != null) {
            try {
                Method[] methods = convListModel.getClass().getMethods();
                for (Method m : methods) {
                    if (m.getParameterTypes().length == 0 && List.class.isAssignableFrom(m.getReturnType())) {
                        String n = m.getName();
                        if (!"getClass".equals(n)) {
                            // Не вызываем лишних методов с побочными эффектами — проверяем только известные.
                            if ("LJIJJLI".equals(n) || "LJJLJ".equals(n) || "getAllConversationSync".equals(n)) {
                                Object listObj = m.invoke(convListModel);
                                if (listObj instanceof List) {
                                    for (Object conv : (List<?>) listObj) {
                                        String cid = readConvIdFromConversation(conv);
                                        if (cid != null && !cid.isEmpty()) result.add(cid);
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return result;
    }

    private static void extractCandidatesFromRecords(
            Object listObj,
            String selfUid,
            long selfUidNum,
            Set<String> outConvIds,
            Map<String, String> fallbackJsonByConv
    ) {
        if (!(listObj instanceof List)) return;
        for (Object rec : (List<?>) listObj) {
            if (rec == null) continue;
            String recId = readStringFieldOrGetter(rec, "id", "getId");
            String recData = readStringFieldOrGetter(rec, "data", "getData");
            String convId = "";
            if (recData != null && !recData.isEmpty()) {
                try {
                    JSONObject obj = new JSONObject(recData);
                    convId = obj.optString("convId", "").trim();
                } catch (Throwable ignored) {
                }
            }
            if (convId.isEmpty() && recId != null && !recId.isEmpty()) {
                String suffix = ":" + selfUid;
                if (recId.endsWith(suffix) && recId.length() > suffix.length()) {
                    convId = recId.substring(0, recId.length() - suffix.length());
                } else if (recId.startsWith("0:")) {
                    convId = recId;
                } else {
                    long recNum = parseLongSafe(recId, -1L);
                    if (recNum > 0L && selfUidNum > 0L && recNum != selfUidNum) {
                        Object tType = readFieldValue(rec, "targetType");
                        String tName = tType != null ? String.valueOf(tType) : "";
                        if ("USER".equalsIgnoreCase(tName)) {
                            long lo = Math.min(selfUidNum, recNum);
                            long hi = Math.max(selfUidNum, recNum);
                            convId = "0:1:" + lo + ":" + hi;
                        } else {
                            convId = recId;
                        }
                    } else {
                        convId = recId;
                    }
                }
            }
            if (!convId.isEmpty()) {
                outConvIds.add(convId);
                if (recData != null && !recData.isEmpty() && !fallbackJsonByConv.containsKey(convId)) {
                    fallbackJsonByConv.put(convId, recData);
                }
            }
        }
    }

    private static StreakChatInfo buildChatInfo(
            Context ctx,
            String selfUid,
            long selfUidNum,
            long nowMs,
            String convId,
            Object streakData,
            String fallbackJson,
            StreakRuntimeMeta meta,
            Object streakService,
            Object convListModel,
            Object userService,
            Object messageDaoCpf,
            Object messageOperator
    ) {
        int streakDays = 0;
        long activeStartSec = 0L;
        long activeBeforeSec = 0L;
        long endAtSec = 0L;
        long remindAtSec = 0L;
        int convType = convId.contains(":") ? 1 : 2;
        String tzId = "";
        int remainRestoreCnt = 0;
        long restoreAvailSec = 0L;
        List<?> userStreakList = null;

        if (streakData != null) {
            streakDays = readIntField(streakData, "streak", 0);
            activeStartSec = normalizeEpochSeconds(readLongField(streakData, "activeStart", 0L));
            activeBeforeSec = normalizeEpochSeconds(readLongField(streakData, "activeBefore", 0L));
            endAtSec = normalizeEpochSeconds(readLongField(streakData, "endAt", 0L));
            remindAtSec = normalizeEpochSeconds(readLongField(streakData, "remindAt", 0L));
            convType = readIntField(streakData, "convType", convType);
            String parsedTz = readStringField(streakData, "timeZoneId");
            if (parsedTz != null) tzId = parsedTz.trim();
            remainRestoreCnt = readIntField(streakData, "remainRestoreCnt", 0);
            restoreAvailSec = normalizeEpochSeconds(readLongField(streakData, "restoreAvailableTime", 0L));
            Object us = readFieldValue(streakData, "userStreak");
            if (us instanceof List) {
                userStreakList = (List<?>) us;
            }
        } else if (fallbackJson != null && !fallbackJson.isEmpty()) {
            try {
                JSONObject o = new JSONObject(fallbackJson);
                streakDays = o.optInt("streak", 0);
                activeStartSec = normalizeEpochSeconds(o.optLong("activeStart", 0L));
                activeBeforeSec = normalizeEpochSeconds(o.optLong("activeBefore", 0L));
                endAtSec = normalizeEpochSeconds(o.optLong("endAt", 0L));
                remindAtSec = normalizeEpochSeconds(o.optLong("remindAt", 0L));
                convType = o.optInt("convType", convType);
                tzId = o.optString("timeZoneId", "").trim();
                remainRestoreCnt = o.optInt("remainRestoreCnt", 0);
                restoreAvailSec = normalizeEpochSeconds(o.optLong("restoreAvailableTime", 0L));
            } catch (Throwable ignored) {
            }
        }

        // Оставляем строго активные огоньки (не 0 дней и срок endAt ещё не истёк).
        if (streakDays <= 0 || endAtSec <= 0L) {
            return null;
        }
        long endAtMs = endAtSec * 1000L;
        if (nowMs >= endAtMs) {
            return null;
        }

        Object conversation = fetchConversationSync(convListModel, meta.imCoreGetConvSyncMethod, convId);
        int convModelType = conversation != null ? readIntFieldOrGetter(conversation, "conversationType", "getConversationType", -1) : -1;
        boolean isGroupChat = (convModelType == 2) || (convType == 2 && convModelType != 1) || !convId.contains(":");
        if (isGroupChat) {
            return null;
        }

        String peerUid = isGroupChat ? "" : extractPeerUid(convId, conversation, selfUid);
        NamePair names = resolveNames(convId, isGroupChat, peerUid, conversation, userService, meta.contactGetUserMethod);

        DayWindow dayWindow = resolveDayWindow(streakService, meta, tzId, nowMs);
        ActivityCheck activity = checkTodayActivity(
                ctx,
                selfUid,
                selfUidNum,
                peerUid,
                isGroupChat,
                convId,
                tzId,
                dayWindow,
                userStreakList,
                conversation,
                messageDaoCpf,
                messageOperator,
                meta
        );

        boolean enabled = StreakStore.isChatEnabled(ctx, selfUid, convId, isGroupChat);
        StreakStore.SavedSticker overrideSticker = StreakStore.getPerChatSticker(ctx, selfUid, convId);
        StreakStore.SavedSticker effectiveSticker = overrideSticker != null
                ? overrideSticker
                : StreakStore.getGlobalSticker(ctx);

        return new StreakChatInfo(
                convId,
                isGroupChat ? 2 : 1,
                isGroupChat,
                peerUid,
                names.title,
                names.subtitle,
                streakDays,
                tzId,
                activeStartSec,
                activeBeforeSec,
                endAtSec,
                remindAtSec,
                endAtMs - nowMs,
                activity.extendedBySelf,
                activity.extendedByBoth,
                enabled,
                effectiveSticker,
                overrideSticker,
                remainRestoreCnt,
                restoreAvailSec
        );
    }

    private static ActivityCheck checkTodayActivity(
            Context ctx,
            String selfUid,
            long selfUidNum,
            String peerUid,
            boolean isGroupChat,
            String convId,
            String tzId,
            DayWindow window,
            List<?> userStreakList,
            Object conversation,
            Object messageDaoCpf,
            Object messageOperator,
            StreakRuntimeMeta meta
    ) {
        boolean selfExtended = StreakStore.hasSentToday(ctx, selfUid, convId, tzId);
        Set<Long> distinctSendersToday = new HashSet<Long>();
        if (selfExtended && selfUidNum > 0L) {
            distinctSendersToday.add(Long.valueOf(selfUidNum));
        }

        // 1) Проверяем userStreak (uid + timestamp) из StreakData.
        Set<Long> streakUsersToday = new HashSet<Long>();
        if (userStreakList != null) {
            for (Object entry : userStreakList) {
                if (entry == null) continue;
                long uid = readLongField(entry, "uid", -1L);
                long ts = normalizeEpochMillis(readLongField(entry, "timestamp", 0L));
                if (uid > 0L && ts >= window.startMs && ts < window.endMs) {
                    streakUsersToday.add(Long.valueOf(uid));
                    distinctSendersToday.add(Long.valueOf(uid));
                    if (uid == selfUidNum) {
                        selfExtended = true;
                    }
                }
            }
        }
        boolean bothExtended = isGroupChat
                ? streakUsersToday.size() >= 2
                : (streakUsersToday.contains(Long.valueOf(selfUidNum)) && streakUsersToday.size() >= 2);

        // 2) Проверяем lastShowMessage беседы.
        if (conversation != null) {
            Object lastMsg = invokeZeroArg(conversation, "getLastShowMessage");
            inspectSingleMessage(lastMsg, selfUidNum, window, distinctSendersToday);
            if (isSelfValidMsgInWindow(lastMsg, selfUidNum, window)) {
                selfExtended = true;
            }
        }

        // 3) Локальный SQLite-запрос сообщений за сегодня через IIMCoreProxyService (без сети).
        if (!selfExtended || !bothExtended) {
            List<?> queried = queryTodayMessages(
                    convId, selfUid, window, messageDaoCpf, messageOperator, meta
            );
            if (queried != null) {
                for (Object msg : queried) {
                    inspectSingleMessage(msg, selfUidNum, window, distinctSendersToday);
                    if (isSelfValidMsgInWindow(msg, selfUidNum, window)) {
                        selfExtended = true;
                    }
                }
            }
        }

        if (!bothExtended && selfExtended && distinctSendersToday.size() >= 2) {
            if (!isGroupChat && !peerUid.isEmpty()) {
                long peerNum = parseLongSafe(peerUid, -1L);
                if (peerNum > 0L && distinctSendersToday.contains(Long.valueOf(peerNum))) {
                    bothExtended = true;
                }
            } else if (isGroupChat) {
                bothExtended = true;
            }
        }

        return new ActivityCheck(selfExtended, bothExtended);
    }

    private static List<?> queryTodayMessages(
            String convId,
            String selfUid,
            DayWindow window,
            Object cpf,
            Object msgOp,
            StreakRuntimeMeta meta
    ) {
        if (cpf != null && !meta.imCoreCpfQueryMethod.isEmpty()) {
            try {
                Method m = cpf.getClass().getMethod(
                        meta.imCoreCpfQueryMethod,
                        String.class,
                        long.class,
                        List.class,
                        Integer.class,
                        long.class,
                        Integer.class
                );
                Object res = m.invoke(
                        cpf,
                        convId,
                        Long.valueOf(window.startMs),
                        null,
                        Integer.valueOf(1),
                        Long.valueOf(window.endMs),
                        Integer.valueOf(60)
                );
                if (res instanceof List) {
                    return (List<?>) res;
                }
            } catch (Throwable ignored) {
                // Повтор с null в direction (часть DAO реализаций не любит non-null или null types).
                try {
                    Method m = cpf.getClass().getMethod(
                            meta.imCoreCpfQueryMethod,
                            String.class,
                            long.class,
                            List.class,
                            Integer.class,
                            long.class,
                            Integer.class
                    );
                    Object res = m.invoke(
                            cpf,
                            convId,
                            Long.valueOf(window.startMs),
                            Collections.emptyList(),
                            null,
                            Long.valueOf(window.endMs),
                            Integer.valueOf(60)
                    );
                    if (res instanceof List) {
                        return (List<?>) res;
                    }
                } catch (Throwable ignored2) {
                }
            }
        }
        if (msgOp != null && !meta.imCoreMsgQueryMethod.isEmpty()) {
            try {
                Method m = msgOp.getClass().getMethod(
                        meta.imCoreMsgQueryMethod,
                        String.class,
                        long.class,
                        String.class
                );
                Object res = m.invoke(msgOp, convId, Long.valueOf(window.startMs), selfUid);
                if (res instanceof List) {
                    return (List<?>) res;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void inspectSingleMessage(
            Object msg,
            long selfUidNum,
            DayWindow window,
            Set<Long> outSendersToday
    ) {
        if (msg == null) return;
        int deleted = readIntFieldOrGetter(msg, "deleted", "getDeleted", 0);
        if (deleted != 0) return;
        int msgStatus = readIntFieldOrGetter(msg, "msgStatus", "getMsgStatus", 0);
        if (msgStatus == 3) return; // SEND_FAIL
        long createdAtMs = resolveMsgTimeMs(msg);
        if (createdAtMs < window.startMs || createdAtMs >= window.endMs) return;
        long sender = readLongFieldOrGetter(msg, "sender", "getSender", -1L);
        if (sender > 0L) {
            outSendersToday.add(Long.valueOf(sender));
        } else if (callIsSelf(msg, selfUidNum) && selfUidNum > 0L) {
            outSendersToday.add(Long.valueOf(selfUidNum));
        }
    }

    private static boolean isSelfValidMsgInWindow(Object msg, long selfUidNum, DayWindow window) {
        if (msg == null) return false;
        int deleted = readIntFieldOrGetter(msg, "deleted", "getDeleted", 0);
        if (deleted != 0) return false;
        int msgStatus = readIntFieldOrGetter(msg, "msgStatus", "getMsgStatus", 0);
        if (msgStatus == 3) return false;
        long createdAtMs = resolveMsgTimeMs(msg);
        if (createdAtMs < window.startMs || createdAtMs >= window.endMs) return false;
        if (callIsSelf(msg, selfUidNum)) return true;
        long sender = readLongFieldOrGetter(msg, "sender", "getSender", -1L);
        return selfUidNum > 0L && sender == selfUidNum;
    }

    private static long resolveMsgTimeMs(Object msg) {
        long created = normalizeEpochMillis(readLongFieldOrGetter(msg, "createdAt", "getCreatedAt", 0L));
        if (created > 0L) return created;
        return normalizeEpochMillis(readLongFieldOrGetter(msg, "localCreatedAt", "getLocalCreatedAt", 0L));
    }

    private static boolean callIsSelf(Object msg, long selfUidNum) {
        if (msg == null || selfUidNum <= 0L) return false;
        try {
            Method m = msg.getClass().getMethod("isSelf", long.class);
            Object r = m.invoke(msg, Long.valueOf(selfUidNum));
            if (r instanceof Boolean && ((Boolean) r).booleanValue()) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static DayWindow resolveDayWindow(Object streakService, StreakRuntimeMeta meta, String tzId, long nowMs) {
        String effectiveTz = (tzId != null && !tzId.isEmpty()) ? tzId : TimeZone.getDefault().getID();
        if (streakService != null
                && !meta.serviceDayWindowMethod.isEmpty()
                && !meta.rangeStartField.isEmpty()
                && !meta.rangeEndField.isEmpty()) {
            try {
                Method m = streakService.getClass().getMethod(meta.serviceDayWindowMethod, int.class, String.class);
                Object range = m.invoke(streakService, Integer.valueOf(0), effectiveTz);
                if (range != null) {
                    long startMs = normalizeEpochMillis(readLongField(range, meta.rangeStartField, 0L));
                    long endMs = normalizeEpochMillis(readLongField(range, meta.rangeEndField, 0L));
                    if (startMs > 0L && endMs > startMs) {
                        return new DayWindow(startMs, endMs);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        TimeZone tz = TimeZone.getDefault();
        if (effectiveTz != null && !effectiveTz.isEmpty()) {
            try {
                TimeZone candidate = TimeZone.getTimeZone(effectiveTz);
                if (candidate != null) tz = candidate;
            } catch (Throwable ignored) {
            }
        }
        Calendar cal = Calendar.getInstance(tz);
        cal.setTimeInMillis(nowMs);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        long start = cal.getTimeInMillis();
        cal.add(Calendar.DAY_OF_YEAR, 1);
        long end = cal.getTimeInMillis();
        return new DayWindow(start, end);
    }

    private static final class NamePair {
        final String title;
        final String subtitle;

        NamePair(String title, String subtitle) {
            this.title = title;
            this.subtitle = subtitle;
        }
    }

    private static NamePair resolveNames(
            String convId,
            boolean isGroupChat,
            String peerUid,
            Object conversation,
            Object userService,
            String getUserMethod
    ) {
        if (!isGroupChat && !peerUid.isEmpty() && userService != null && !getUserMethod.isEmpty()) {
            try {
                Method m = findMethod2(userService.getClass(), getUserMethod, String.class, String.class);
                if (m != null) {
                    Object imUser = m.invoke(userService, peerUid, null);
                    if (imUser != null) {
                        String remark = readStringField(imUser, "remarkName");
                        String display = readStringFieldOrGetter(imUser, "displayName", "getDisplayName");
                        String nick = readStringFieldOrGetter(imUser, "nickName", "getNickName");
                        String contact = readStringField(imUser, "contactName");
                        String uniqueId = readStringField(imUser, "uniqueId");

                        String title = firstNonEmpty(remark, display, nick, contact);
                        String handle = uniqueId != null && !uniqueId.trim().isEmpty() ? "@" + uniqueId.trim() : "";
                        if (title.isEmpty()) {
                            title = !handle.isEmpty() ? handle : ("Пользователь " + shortId(peerUid));
                        }
                        if (!handle.isEmpty() && title.equals(handle)) {
                            handle = "";
                        }
                        return new NamePair(title, handle);
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        if (conversation != null) {
            String convName = readStringFieldOrGetter(conversation, "name", "getName");
            Object coreInfo = invokeZeroArg(conversation, "getCoreInfo");
            String coreName = coreInfo != null ? readStringFieldOrGetter(coreInfo, "name", "getName") : "";
            String best = firstNonEmpty(convName, coreName);
            if (!best.isEmpty()) {
                return new NamePair(best, isGroupChat ? "Групповой чат" : (!peerUid.isEmpty() ? "ID " + peerUid : ""));
            }
        }

        if (isGroupChat) {
            return new NamePair("Группа " + shortId(convId), "Групповой чат");
        }
        if (!peerUid.isEmpty()) {
            return new NamePair("Пользователь " + shortId(peerUid), "ID " + peerUid);
        }
        return new NamePair("Чат " + shortId(convId), "");
    }

    private static String extractPeerUid(String convId, Object conversation, String selfUid) {
        if (convId != null && convId.contains(":")) {
            String[] parts = convId.split(":");
            for (int i = parts.length - 1; i >= 0; i--) {
                String p = parts[i].trim();
                if (!p.isEmpty() && p.length() >= 4 && !p.equals(selfUid) && !"0".equals(p) && !"1".equals(p)) {
                    if (isDigits(p)) return p;
                }
            }
        }
        if (conversation != null) {
            Object listObj = invokeZeroArg(conversation, "getMemberIds");
            if (listObj instanceof List) {
                for (Object item : (List<?>) listObj) {
                    String s = String.valueOf(item);
                    if (!s.isEmpty() && !s.equals(selfUid) && !"null".equals(s)) {
                        return s;
                    }
                }
            }
            Object membersObj = invokeZeroArg(conversation, "getMembers");
            if (membersObj instanceof List) {
                for (Object member : (List<?>) membersObj) {
                    long u = readLongFieldOrGetter(member, "uid", "getUid", -1L);
                    if (u > 0L && !String.valueOf(u).equals(selfUid)) {
                        return String.valueOf(u);
                    }
                }
            }
        }
        return "";
    }

    private static Object resolveConvListModel(Object imCoreProxy, Object socialBizEnum, StreakRuntimeMeta meta) {
        if (imCoreProxy == null || socialBizEnum == null
                || meta.imCoreConvProxyMethod.isEmpty()
                || meta.imCoreConvListFromProxyMethod.isEmpty()) {
            return null;
        }
        try {
            Method proxyM = imCoreProxy.getClass().getMethod(meta.imCoreConvProxyMethod, socialBizEnum.getClass());
            Object convProxy = proxyM.invoke(imCoreProxy, socialBizEnum);
            if (convProxy == null) return null;
            return invokeZeroArg(convProxy, meta.imCoreConvListFromProxyMethod);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object fetchConversationSync(Object convListModel, String methodName, String convId) {
        if (convListModel == null || methodName == null || methodName.isEmpty() || convId == null) return null;
        try {
            Method m = convListModel.getClass().getMethod(methodName, String.class);
            return m.invoke(convListModel, convId);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object resolveCpf(Object imCoreProxy, Object socialBizEnum, StreakRuntimeMeta meta) {
        if (imCoreProxy == null || socialBizEnum == null
                || meta.imCoreInternalServiceMethod.isEmpty()
                || meta.imCoreCpfField.isEmpty()) {
            return null;
        }
        try {
            Method m = imCoreProxy.getClass().getMethod(meta.imCoreInternalServiceMethod, socialBizEnum.getClass());
            Object internalSvc = m.invoke(imCoreProxy, socialBizEnum);
            if (internalSvc == null) return null;
            return readFieldValue(internalSvc, meta.imCoreCpfField);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object resolveMessageOperator(Object imCoreProxy, Object socialBizEnum, StreakRuntimeMeta meta) {
        if (imCoreProxy == null || socialBizEnum == null || meta.imCoreMsgOperatorMethod.isEmpty()) {
            return null;
        }
        try {
            Method m = imCoreProxy.getClass().getMethod(meta.imCoreMsgOperatorMethod, socialBizEnum.getClass());
            return m.invoke(imCoreProxy, socialBizEnum);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Object resolveCompanionSingleton(
            ClassLoader cl,
            String interfaceClassName,
            String companionFieldName,
            String companionGetterName
    ) {
        if (interfaceClassName == null || interfaceClassName.isEmpty()
                || companionFieldName == null || companionFieldName.isEmpty()
                || companionGetterName == null || companionGetterName.isEmpty()) {
            return null;
        }
        try {
            Class<?> iface = cl.loadClass(interfaceClassName);
            Field cf = findField(iface, companionFieldName);
            if (cf == null) return null;
            cf.setAccessible(true);
            Object companion = cf.get(null);
            if (companion == null) return null;
            Method gm = companion.getClass().getMethod(companionGetterName);
            gm.setAccessible(true);
            return gm.invoke(companion);
        } catch (Throwable t) {
            Log.w(TAG, "Не удалось получить синглтон " + interfaceClassName, t);
            return null;
        }
    }

    private static Object resolveEnumConstant(ClassLoader cl, String enumClassName, String constantName) {
        if (enumClassName == null || enumClassName.isEmpty() || constantName == null || constantName.isEmpty()) {
            return null;
        }
        try {
            Class<?> cls = cl.loadClass(enumClassName);
            Object[] values = cls.getEnumConstants();
            if (values != null) {
                for (Object v : values) {
                    if (v instanceof Enum && constantName.equals(((Enum<?>) v).name())) {
                        return v;
                    }
                    if (constantName.equals(String.valueOf(v))) {
                        return v;
                    }
                }
            }
            Field f = findField(cls, constantName);
            if (f != null) {
                f.setAccessible(true);
                return f.get(null);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static String formatDurationShort(long remainingMs) {
        if (remainingMs <= 0L) return "меньше минуты";
        long totalMin = remainingMs / 60_000L;
        long hours = totalMin / 60L;
        long mins = totalMin % 60L;
        if (hours >= 24L) {
            long days = hours / 24L;
            long remH = hours % 24L;
            return remH > 0L ? (days + " д. " + remH + " ч.") : (days + " д.");
        }
        if (hours > 0L) {
            return mins > 0L ? (hours + " ч. " + mins + " мин.") : (hours + " ч.");
        }
        return Math.max(1L, mins) + " мин.";
    }

    private static String readConvIdFromConversation(Object conv) {
        return conv == null ? "" : readStringFieldOrGetter(conv, "conversationId", "getConversationId");
    }

    private static Object invokeZeroArg(Object target, String methodName) {
        if (target == null || methodName == null || methodName.isEmpty()) return null;
        try {
            Method m = target.getClass().getMethod(methodName);
            m.setAccessible(true);
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method findMethod2(Class<?> cls, String name, Class<?> p0, Class<?> p1) {
        if (cls == null || name == null || name.isEmpty()) return null;
        try {
            Method m = cls.getMethod(name, p0, p1);
            m.setAccessible(true);
            return m;
        } catch (Throwable ignored) {
            for (Method m : cls.getMethods()) {
                if (name.equals(m.getName()) && m.getParameterTypes().length == 2) {
                    m.setAccessible(true);
                    return m;
                }
            }
            return null;
        }
    }

    private static Field findField(Class<?> cls, String name) {
        Class<?> cur = cls;
        while (cur != null && cur != Object.class) {
            try {
                return cur.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
            }
            cur = cur.getSuperclass();
        }
        try {
            return cls.getField(name);
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }

    static Object readFieldValue(Object target, String fieldName) {
        if (target == null || fieldName == null || fieldName.isEmpty()) return null;
        try {
            Field f = findField(target.getClass(), fieldName);
            if (f == null) return null;
            f.setAccessible(true);
            return f.get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String readStringField(Object target, String fieldName) {
        Object val = readFieldValue(target, fieldName);
        return val instanceof String ? (String) val : "";
    }

    private static String readStringFieldOrGetter(Object target, String fieldName, String getterName) {
        Object v = readFieldValue(target, fieldName);
        if (v instanceof String && !((String) v).isEmpty()) return (String) v;
        Object g = invokeZeroArg(target, getterName);
        return g instanceof String ? (String) g : "";
    }

    private static int readIntField(Object target, String fieldName, int def) {
        Object v = readFieldValue(target, fieldName);
        return v instanceof Number ? ((Number) v).intValue() : def;
    }

    private static int readIntFieldOrGetter(Object target, String fieldName, String getterName, int def) {
        Object v = readFieldValue(target, fieldName);
        if (v instanceof Number) return ((Number) v).intValue();
        Object g = invokeZeroArg(target, getterName);
        return g instanceof Number ? ((Number) g).intValue() : def;
    }

    private static long readLongField(Object target, String fieldName, long def) {
        Object v = readFieldValue(target, fieldName);
        return v instanceof Number ? ((Number) v).longValue() : def;
    }

    private static long readLongFieldOrGetter(Object target, String fieldName, String getterName, long def) {
        Object v = readFieldValue(target, fieldName);
        if (v instanceof Number) return ((Number) v).longValue();
        Object g = invokeZeroArg(target, getterName);
        return g instanceof Number ? ((Number) g).longValue() : def;
    }

    private static long normalizeEpochSeconds(long val) {
        if (val <= 0L) return 0L;
        return val > 10_000_000_000L ? (val / 1000L) : val;
    }

    private static long normalizeEpochMillis(long val) {
        if (val <= 0L) return 0L;
        return val < 10_000_000_000L ? (val * 1000L) : val;
    }

    private static long parseLongSafe(String raw, long def) {
        if (raw == null || raw.trim().isEmpty()) return def;
        try {
            return Long.parseLong(raw.trim());
        } catch (Throwable ignored) {
            return def;
        }
    }

    private static String firstNonEmpty(String... values) {
        if (values == null) return "";
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }

    private static String shortId(String s) {
        if (s == null || s.isEmpty()) return "—";
        if (s.length() <= 10) return s;
        return "…" + s.substring(s.length() - 6);
    }

    private static boolean isDigits(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    private static String safeMsg(Throwable t) {
        String m = t != null ? t.getMessage() : null;
        return m != null && !m.trim().isEmpty() ? m.trim() : (t != null ? t.getClass().getSimpleName() : "unknown");
    }
}
