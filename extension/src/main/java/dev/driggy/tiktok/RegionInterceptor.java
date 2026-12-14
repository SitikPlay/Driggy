/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Идея точек перехвата TelephonyManager / SubscriptionManager основана на проекте MargyT
 * (https://git.narez.xyz/narezany/MargyT), Copyright (C) @narezany и авторы MargyT,
 * GNU General Public License v3.0 (GPL-3.0-or-later) с дополнительными условиями раздела 7.
 * Реализация полностью переписана с нуля для Driggy: единый профиль оператора,
 * поддержка SubscriptionInfo, SystemProperties (gsm.*) и Locale.getCountry().
 */
package dev.driggy.tiktok;

import android.os.Build;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;

import java.lang.reflect.Method;
import java.util.Locale;

/**
 * Единый шлюз подмены сетевых и SIM-идентификаторов региона на уровне байткода.
 * Работает локально на основе конфигурации {@link DriggyConfig}; при выключении
 * делегирует вызовы исходным Android API без искажения поведения.
 */
public final class RegionInterceptor {

    private static final int SYNTHETIC_SLOT_ID = 1;
    private static final Object SYS_PROP_LOCK = new Object();

    private static volatile Method propReaderSingle;
    private static volatile Method propReaderDefault;
    private static volatile boolean propLookupFinished;

    private RegionInterceptor() {}

    // ------------------- Внутренние состояния и разбор конфигурации

    private enum CardPolicy {
        DEFER_TO_HARDWARE,
        EMULATE_PRESENT_SIM
    }

    private enum TextAttribute {
        ISO_COUNTRY,
        PLMN_NUMERIC,
        OPERATOR_NAME
    }

    private static CardPolicy decideCardPolicy(TelephonyManager telephony) {
        if (!DriggyConfig.isRegionEnabled()) {
            return CardPolicy.DEFER_TO_HARDWARE;
        }
        return isHardwareSimReady(telephony)
                ? CardPolicy.DEFER_TO_HARDWARE
                : CardPolicy.EMULATE_PRESENT_SIM;
    }

    private static boolean isHardwareSimReady(TelephonyManager telephony) {
        if (telephony == null) {
            return false;
        }
        try {
            if (telephony.hasIccCard()) {
                return true;
            }
            return telephony.getSimState() == TelephonyManager.SIM_STATE_READY;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String pickTextAttribute(DriggyConfig.RegionSettings profile, TextAttribute kind) {
        switch (kind) {
            case ISO_COUNTRY:
                return profile.iso;
            case PLMN_NUMERIC:
                return profile.mccmnc;
            case OPERATOR_NAME:
            default:
                return profile.carrier;
        }
    }

    private static DriggyConfig.RegionSettings activeProfile() {
        DriggyConfig.RegionSettings current = DriggyConfig.region();
        return current != null && current.enabled ? current : null;
    }

    private static int parseMccDigits(String plmn) {
        if (plmn == null || plmn.length() < 3) return -1;
        try {
            return Integer.parseInt(plmn.substring(0, 3));
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static int parseMncDigits(String plmn) {
        if (plmn == null || plmn.length() <= 3) return -1;
        try {
            return Integer.parseInt(plmn.substring(3));
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    // ------------------- Перехваты строковых параметров TelephonyManager

    public static String getSimCountryIso(TelephonyManager telephony) {
        DriggyConfig.RegionSettings override = activeProfile();
        if (override != null) {
            return pickTextAttribute(override, TextAttribute.ISO_COUNTRY);
        }
        return telephony != null ? telephony.getSimCountryIso() : "";
    }

    public static String getNetworkCountryIso(TelephonyManager telephony) {
        DriggyConfig.RegionSettings override = activeProfile();
        if (override != null) {
            return pickTextAttribute(override, TextAttribute.ISO_COUNTRY);
        }
        return telephony != null ? telephony.getNetworkCountryIso() : "";
    }

    public static String getSimOperator(TelephonyManager telephony) {
        DriggyConfig.RegionSettings override = activeProfile();
        if (override != null) {
            return pickTextAttribute(override, TextAttribute.PLMN_NUMERIC);
        }
        return telephony != null ? telephony.getSimOperator() : "";
    }

    public static String getNetworkOperator(TelephonyManager telephony) {
        DriggyConfig.RegionSettings override = activeProfile();
        if (override != null) {
            return pickTextAttribute(override, TextAttribute.PLMN_NUMERIC);
        }
        return telephony != null ? telephony.getNetworkOperator() : "";
    }

    public static String getSimOperatorName(TelephonyManager telephony) {
        DriggyConfig.RegionSettings override = activeProfile();
        if (override != null) {
            return pickTextAttribute(override, TextAttribute.OPERATOR_NAME);
        }
        return telephony != null ? telephony.getSimOperatorName() : "";
    }

    public static String getNetworkOperatorName(TelephonyManager telephony) {
        DriggyConfig.RegionSettings override = activeProfile();
        if (override != null) {
            return pickTextAttribute(override, TextAttribute.OPERATOR_NAME);
        }
        return telephony != null ? telephony.getNetworkOperatorName() : "";
    }

    // ------------------- Состояние SIM-карты и радиомодуля

    public static int getSimState(TelephonyManager telephony) {
        if (decideCardPolicy(telephony) == CardPolicy.EMULATE_PRESENT_SIM) {
            return TelephonyManager.SIM_STATE_READY;
        }
        return telephony != null ? telephony.getSimState() : TelephonyManager.SIM_STATE_UNKNOWN;
    }

    public static int getSimState(TelephonyManager telephony, int slotIndex) {
        if (decideCardPolicy(telephony) == CardPolicy.EMULATE_PRESENT_SIM) {
            return slotIndex == 0 ? TelephonyManager.SIM_STATE_READY : TelephonyManager.SIM_STATE_UNKNOWN;
        }
        return telephony != null ? telephony.getSimState(slotIndex) : TelephonyManager.SIM_STATE_UNKNOWN;
    }

    public static boolean hasIccCard(TelephonyManager telephony) {
        if (decideCardPolicy(telephony) == CardPolicy.EMULATE_PRESENT_SIM) {
            return true;
        }
        return telephony != null && telephony.hasIccCard();
    }

    public static boolean isNetworkRoaming(TelephonyManager telephony) {
        if (activeProfile() != null) {
            return false;
        }
        return telephony != null && telephony.isNetworkRoaming();
    }

    public static int getPhoneCount(TelephonyManager telephony) {
        if (decideCardPolicy(telephony) == CardPolicy.EMULATE_PRESENT_SIM) {
            return 1;
        }
        return telephony != null ? telephony.getPhoneCount() : 0;
    }

    public static int getActiveModemCount(TelephonyManager telephony) {
        if (decideCardPolicy(telephony) == CardPolicy.EMULATE_PRESENT_SIM) {
            return 1;
        }
        return telephony != null ? telephony.getActiveModemCount() : 0;
    }

    public static int getPhoneType(TelephonyManager telephony) {
        if (decideCardPolicy(telephony) == CardPolicy.EMULATE_PRESENT_SIM) {
            return TelephonyManager.PHONE_TYPE_GSM;
        }
        return telephony != null ? telephony.getPhoneType() : TelephonyManager.PHONE_TYPE_NONE;
    }

    public static int getSimCarrierId(TelephonyManager telephony) {
        if (activeProfile() != null) {
            return TelephonyManager.UNKNOWN_CARRIER_ID;
        }
        return telephony != null ? telephony.getSimCarrierId() : TelephonyManager.UNKNOWN_CARRIER_ID;
    }

    // ------------------- Перехваты SubscriptionManager и SubscriptionInfo

    public static int getActiveSubscriptionInfoCount(SubscriptionManager manager) {
        if (activeProfile() != null) {
            return 1;
        }
        return manager != null ? manager.getActiveSubscriptionInfoCount() : 0;
    }

    public static int getDefaultDataSubscriptionId() {
        return activeProfile() != null
                ? SYNTHETIC_SLOT_ID
                : SubscriptionManager.getDefaultDataSubscriptionId();
    }

    public static int getDefaultVoiceSubscriptionId() {
        return activeProfile() != null
                ? SYNTHETIC_SLOT_ID
                : SubscriptionManager.getDefaultVoiceSubscriptionId();
    }

    public static int getDefaultSmsSubscriptionId() {
        return activeProfile() != null
                ? SYNTHETIC_SLOT_ID
                : SubscriptionManager.getDefaultSmsSubscriptionId();
    }

    public static int getActiveDataSubscriptionId() {
        return activeProfile() != null
                ? SYNTHETIC_SLOT_ID
                : SubscriptionManager.getActiveDataSubscriptionId();
    }

    public static String getSubscriptionCountryIso(SubscriptionInfo info) {
        DriggyConfig.RegionSettings override = activeProfile();
        if (override != null) {
            return override.iso;
        }
        CharSequence raw = info != null ? info.getCountryIso() : "";
        return raw != null ? raw.toString() : "";
    }

    public static int getSubscriptionMcc(SubscriptionInfo info) {
        DriggyConfig.RegionSettings override = activeProfile();
        int parsed = override != null ? parseMccDigits(override.mccmnc) : -1;
        if (parsed >= 0) {
            return parsed;
        }
        return info != null ? info.getMcc() : 0;
    }

    public static int getSubscriptionMnc(SubscriptionInfo info) {
        DriggyConfig.RegionSettings override = activeProfile();
        int parsed = override != null ? parseMncDigits(override.mccmnc) : -1;
        if (parsed >= 0) {
            return parsed;
        }
        return info != null ? info.getMnc() : 0;
    }

    public static String getSubscriptionMccString(SubscriptionInfo info) {
        DriggyConfig.RegionSettings override = activeProfile();
        if (override != null && override.mccmnc.length() >= 3) {
            return override.mccmnc.substring(0, 3);
        }
        if (info == null || Build.VERSION.SDK_INT < 29) {
            return "";
        }
        String raw = info.getMccString();
        return raw != null ? raw : "";
    }

    public static String getSubscriptionMncString(SubscriptionInfo info) {
        DriggyConfig.RegionSettings override = activeProfile();
        if (override != null && override.mccmnc.length() > 3) {
            return override.mccmnc.substring(3);
        }
        if (info == null || Build.VERSION.SDK_INT < 29) {
            return "";
        }
        String raw = info.getMncString();
        return raw != null ? raw : "";
    }

    // ------------------- Код страны Locale без изменения языка UI и свойства gsm.*

    public static String getLocaleCountry(Locale locale) {
        DriggyConfig.RegionSettings override = activeProfile();
        if (override != null) {
            return override.iso.toUpperCase(Locale.ROOT);
        }
        return locale != null ? locale.getCountry() : "";
    }

    public static String getSystemProperty(String key) {
        String custom = lookupSpoofedGsmProp(key);
        return custom != null ? custom : queryNativeSystemProperty(key, null);
    }

    public static String getSystemProperty(String key, String fallback) {
        String custom = lookupSpoofedGsmProp(key);
        return custom != null ? custom : queryNativeSystemProperty(key, fallback);
    }

    private static String lookupSpoofedGsmProp(String propKey) {
        if (propKey == null || !propKey.startsWith("gsm.")) {
            return null;
        }
        DriggyConfig.RegionSettings override = activeProfile();
        if (override == null) {
            return null;
        }
        switch (propKey) {
            case "gsm.sim.operator.iso-country":
            case "gsm.operator.iso-country":
                return override.iso;
            case "gsm.sim.operator.numeric":
            case "gsm.operator.numeric":
                return override.mccmnc;
            case "gsm.sim.operator.alpha":
            case "gsm.operator.alpha":
                return override.carrier;
            default:
                return null;
        }
    }

    private static String queryNativeSystemProperty(String propKey, String fallbackValue) {
        ensureSystemPropMethods();
        String safeFallback = fallbackValue != null ? fallbackValue : "";
        try {
            if (fallbackValue == null && propReaderSingle != null) {
                Object val = propReaderSingle.invoke(null, propKey);
                return val instanceof String ? (String) val : "";
            }
            if (propReaderDefault != null) {
                Object val = propReaderDefault.invoke(null, propKey, safeFallback);
                return val instanceof String ? (String) val : safeFallback;
            }
        } catch (Throwable ignored) {
        }
        return safeFallback;
    }

    private static void ensureSystemPropMethods() {
        if (propLookupFinished) return;
        synchronized (SYS_PROP_LOCK) {
            if (propLookupFinished) return;
            try {
                Class<?> sysPropsClass = Class.forName("android.os.SystemProperties");
                propReaderSingle = sysPropsClass.getMethod("get", String.class);
                propReaderDefault = sysPropsClass.getMethod("get", String.class, String.class);
            } catch (Throwable ignored) {
            }
            propLookupFinished = true;
        }
    }
}
