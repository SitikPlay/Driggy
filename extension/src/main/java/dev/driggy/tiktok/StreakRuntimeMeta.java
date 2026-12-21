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

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

/**
 * Читает разрешённые при патчинге контракты огоньков и стикеров из `assets/driggy_runtime.properties`.
 */
final class StreakRuntimeMeta {

    private static final String TAG = "DriggyStreaksMeta";
    private static final String RUNTIME_ASSET = "driggy_runtime.properties";

    private static volatile StreakRuntimeMeta cached;

    final boolean supported;
    final String reason;

    final String serviceCompanionField;
    final String serviceCompanionGetter;
    final String serviceGetDataMethod;
    final String serviceDayWindowMethod;
    final String rangeStartField;
    final String rangeEndField;

    final String contactCompanionField;
    final String contactCompanionGetter;
    final String contactUserServiceMethod;
    final String contactGetUserMethod;
    final String contactInteractionRepoMethod;
    final String interactionBatchQueryMethod;
    final String interactionTargetTypeEnum;

    final String imCoreCompanionField;
    final String imCoreCompanionGetter;
    final String imCoreBizEnumClass;
    final String imCoreBizEnumField;
    final String imCoreInternalServiceMethod;
    final String imCoreCpfField;
    final String imCoreCpfQueryMethod;
    final String imCoreConvProxyMethod;
    final String imCoreConvListFromProxyMethod;
    final String imCoreGetConvSyncMethod;
    final String imCoreMsgOperatorMethod;
    final String imCoreMsgQueryMethod;
    final String imCoreMsgClass;
    final String imCoreConvCoreInfoClass;
    final String imCoreConvMemberClass;
    final String imCoreConvTypeEnumClass;

    final String stickerCompanionField;
    final String stickerCompanionGetter;
    final String stickerCompanionAltGetter;
    final String stickerStoreToRepoMethod;
    final String stickerRecentHolderField;
    final String stickerRecentFlowField;
    final String stickerResourceUnwrapMethod;
    final String stickerSendItemMethod;
    final int stickerSendItemParamCount;
    final String stickerSendSetMethod;
    final int stickerSendSetParamCount;
    final String stickerCallbackInterface;
    final String stickerEnterMethodInterface;
    final String stickerCbSuccessMethod;
    final String stickerCbFailMethod;

    private StreakRuntimeMeta(Properties p) {
        this.supported = "true".equalsIgnoreCase(prop(p, "streaks.supported", "false"));
        this.reason = prop(
                p,
                "streaks.reason",
                "Версия TikTok не содержит метаданных автопродления огоньков — пересоберите APK с патчем streaks."
        );

        this.serviceCompanionField = prop(p, "streaks.service.companionField", "");
        this.serviceCompanionGetter = prop(p, "streaks.service.companionGetter", "");
        this.serviceGetDataMethod = prop(p, "streaks.service.getDataMethod", "");
        this.serviceDayWindowMethod = prop(p, "streaks.service.dayWindowMethod", "");
        this.rangeStartField = prop(p, "streaks.range.startField", "");
        this.rangeEndField = prop(p, "streaks.range.endField", "");

        this.contactCompanionField = prop(p, "streaks.contact.companionField", "");
        this.contactCompanionGetter = prop(p, "streaks.contact.companionGetter", "");
        this.contactUserServiceMethod = prop(p, "streaks.contact.userServiceMethod", "");
        this.contactGetUserMethod = prop(p, "streaks.contact.getUserMethod", "");
        this.contactInteractionRepoMethod = prop(p, "streaks.contact.interactionRepoMethod", "");
        this.interactionBatchQueryMethod = prop(p, "streaks.interaction.batchQueryMethod", "");
        this.interactionTargetTypeEnum = prop(p, "streaks.interaction.targetTypeEnum", "");

        this.imCoreCompanionField = prop(p, "streaks.imcore.companionField", "");
        this.imCoreCompanionGetter = prop(p, "streaks.imcore.companionGetter", "");
        this.imCoreBizEnumClass = prop(p, "streaks.imcore.bizEnumClass", "");
        this.imCoreBizEnumField = prop(p, "streaks.imcore.bizEnumField", "TIKTOK_SOCIAL_IM");
        this.imCoreInternalServiceMethod = prop(p, "streaks.imcore.internalServiceMethod", "");
        this.imCoreCpfField = prop(p, "streaks.imcore.cpfField", "");
        this.imCoreCpfQueryMethod = prop(p, "streaks.imcore.cpfQueryMethod", "");
        this.imCoreConvProxyMethod = prop(p, "streaks.imcore.convProxyMethod", "");
        this.imCoreConvListFromProxyMethod = prop(p, "streaks.imcore.convListFromProxyMethod", "");
        this.imCoreGetConvSyncMethod = prop(p, "streaks.imcore.getConvSyncMethod", "");
        this.imCoreMsgOperatorMethod = prop(p, "streaks.imcore.msgOperatorMethod", "");
        this.imCoreMsgQueryMethod = prop(p, "streaks.imcore.msgQueryMethod", "");
        this.imCoreMsgClass = prop(p, "streaks.imcore.msgClass", "");
        this.imCoreConvCoreInfoClass = prop(p, "streaks.imcore.convCoreInfoClass", "");
        this.imCoreConvMemberClass = prop(p, "streaks.imcore.convMemberClass", "");
        this.imCoreConvTypeEnumClass = prop(p, "streaks.imcore.convTypeEnumClass", "");

        this.stickerCompanionField = prop(p, "streaks.sticker.companionField", "");
        this.stickerCompanionGetter = prop(p, "streaks.sticker.companionGetter", "");
        this.stickerCompanionAltGetter = prop(p, "streaks.sticker.companionAltGetter", "");
        this.stickerStoreToRepoMethod = prop(p, "streaks.sticker.storeToRepoMethod", "");
        this.stickerRecentHolderField = prop(p, "streaks.sticker.recentHolderField", "");
        this.stickerRecentFlowField = prop(p, "streaks.sticker.recentFlowField", "");
        this.stickerResourceUnwrapMethod = prop(p, "streaks.sticker.resourceUnwrapMethod", "");
        this.stickerSendItemMethod = prop(p, "streaks.sticker.sendItemMethod", "");
        this.stickerSendItemParamCount = parseInt(prop(p, "streaks.sticker.sendItemParamCount", "13"), 13);
        this.stickerSendSetMethod = prop(p, "streaks.sticker.sendSetMethod", "");
        this.stickerSendSetParamCount = parseInt(prop(p, "streaks.sticker.sendSetParamCount", "12"), 12);
        this.stickerCallbackInterface = prop(p, "streaks.sticker.callbackInterface", "");
        this.stickerEnterMethodInterface = prop(p, "streaks.sticker.enterMethodInterface", "");
        this.stickerCbSuccessMethod = prop(p, "streaks.sticker.cbSuccessMethod", "");
        this.stickerCbFailMethod = prop(p, "streaks.sticker.cbFailMethod", "");
    }

    static StreakRuntimeMeta load(Context context) {
        StreakRuntimeMeta existing = cached;
        if (existing != null) return existing;
        Context c = context != null ? context.getApplicationContext() : AppContext.get();
        Properties props = new Properties();
        if (c != null) {
            try (InputStream is = c.getAssets().open(RUNTIME_ASSET);
                 InputStreamReader r = new InputStreamReader(is, StandardCharsets.UTF_8)) {
                props.load(r);
            } catch (Throwable t) {
                Log.w(TAG, "Не найден assets/" + RUNTIME_ASSET + ": " + t.getMessage());
            }
        }
        StreakRuntimeMeta parsed = new StreakRuntimeMeta(props);
        cached = parsed;
        return parsed;
    }

    boolean isReadyForInspection() {
        return supported
                && !serviceCompanionField.isEmpty()
                && !serviceGetDataMethod.isEmpty()
                && !contactCompanionField.isEmpty()
                && !contactInteractionRepoMethod.isEmpty()
                && !interactionBatchQueryMethod.isEmpty();
    }

    boolean isReadyForStickerSending() {
        return supported
                && !stickerCompanionField.isEmpty()
                && !stickerCompanionGetter.isEmpty()
                && !stickerStoreToRepoMethod.isEmpty()
                && !stickerSendItemMethod.isEmpty()
                && !stickerSendSetMethod.isEmpty()
                && !stickerCallbackInterface.isEmpty()
                && !stickerEnterMethodInterface.isEmpty()
                && !stickerCbSuccessMethod.isEmpty()
                && !stickerCbFailMethod.isEmpty();
    }

    private static String prop(Properties p, String key, String def) {
        String raw = p.getProperty(key);
        return raw == null ? def : raw.trim();
    }

    private static int parseInt(String raw, int fallback) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (Throwable ignored) {
            return fallback;
        }
    }
}
