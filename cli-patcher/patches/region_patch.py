# Driggy — модификация клиента TikTok для Android.
# Copyright (C) 2026 Driggy Contributors
# Концепция перехвата TelephonyManager/SubscriptionManager опирается на MargyT
# (https://git.narez.xyz/narezany/MargyT, @narezany).
# Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
"""Патч смены региона приложения Driggy (TelephonyManager + SubscriptionManager).

Что делает патч:
- Перехватывает вызовы Android TelephonyManager и SubscriptionManager в байткоде TikTok
  и перенаправляет их в `dev.driggy.tiktok.RegionInterceptor`.
- Параметры региона (ISO, MCC+MNC, оператор) берутся локально из файла на телефоне:
  `/sdcard/Android/data/com.zhiliaoapp.musically/files/driggy.properties`
  благодаря чему регион можно менять в любое время без пересборки APK и без интернета.
- Справочник из 230 стран (ITU-T E.212 / ISO 3166-1) хранится локально в `RegionCatalog.java` и `config/regions.json`.
"""

from __future__ import annotations

from typing import List

from .common import PatchRule, StaticCallRule, VirtualCallRule

TELEPHONY = "Landroid/telephony/TelephonyManager;"
SUBSCRIPTIONS = "Landroid/telephony/SubscriptionManager;"
INTERCEPTOR = "Ldev/driggy/tiktok/RegionInterceptor;"

NAME = "region"
DESCRIPTION = "Локальная подмена страны SIM и оператора (MCC/MNC) через driggy.properties"

RULES: List[PatchRule] = [
    VirtualCallRule(TELEPHONY, "getSimCountryIso", "()Ljava/lang/String;",
                    INTERCEPTOR, "getSimCountryIso", f"({TELEPHONY})Ljava/lang/String;",
                    "region:getSimCountryIso", required=True),
    VirtualCallRule(TELEPHONY, "getNetworkCountryIso", "()Ljava/lang/String;",
                    INTERCEPTOR, "getNetworkCountryIso", f"({TELEPHONY})Ljava/lang/String;",
                    "region:getNetworkCountryIso", required=True),
    VirtualCallRule(TELEPHONY, "getSimOperator", "()Ljava/lang/String;",
                    INTERCEPTOR, "getSimOperator", f"({TELEPHONY})Ljava/lang/String;",
                    "region:getSimOperator"),
    VirtualCallRule(TELEPHONY, "getNetworkOperator", "()Ljava/lang/String;",
                    INTERCEPTOR, "getNetworkOperator", f"({TELEPHONY})Ljava/lang/String;",
                    "region:getNetworkOperator"),
    VirtualCallRule(TELEPHONY, "getSimOperatorName", "()Ljava/lang/String;",
                    INTERCEPTOR, "getSimOperatorName", f"({TELEPHONY})Ljava/lang/String;",
                    "region:getSimOperatorName"),
    VirtualCallRule(TELEPHONY, "getNetworkOperatorName", "()Ljava/lang/String;",
                    INTERCEPTOR, "getNetworkOperatorName", f"({TELEPHONY})Ljava/lang/String;",
                    "region:getNetworkOperatorName"),

    # Методы состояния SIM-карты и модема (важно для устройств без физической SIM)
    VirtualCallRule(TELEPHONY, "getSimState", "()I",
                    INTERCEPTOR, "getSimState", f"({TELEPHONY})I",
                    "region:getSimState"),
    VirtualCallRule(TELEPHONY, "getSimState", "(I)I",
                    INTERCEPTOR, "getSimState", f"({TELEPHONY}I)I",
                    "region:getSimState(slot)"),
    VirtualCallRule(TELEPHONY, "hasIccCard", "()Z",
                    INTERCEPTOR, "hasIccCard", f"({TELEPHONY})Z",
                    "region:hasIccCard"),
    VirtualCallRule(TELEPHONY, "isNetworkRoaming", "()Z",
                    INTERCEPTOR, "isNetworkRoaming", f"({TELEPHONY})Z",
                    "region:isNetworkRoaming"),
    VirtualCallRule(TELEPHONY, "getPhoneCount", "()I",
                    INTERCEPTOR, "getPhoneCount", f"({TELEPHONY})I",
                    "region:getPhoneCount"),
    VirtualCallRule(TELEPHONY, "getActiveModemCount", "()I",
                    INTERCEPTOR, "getActiveModemCount", f"({TELEPHONY})I",
                    "region:getActiveModemCount"),
    VirtualCallRule(TELEPHONY, "getPhoneType", "()I",
                    INTERCEPTOR, "getPhoneType", f"({TELEPHONY})I",
                    "region:getPhoneType"),
    VirtualCallRule(TELEPHONY, "getSimCarrierId", "()I",
                    INTERCEPTOR, "getSimCarrierId", f"({TELEPHONY})I",
                    "region:getSimCarrierId"),

    # SubscriptionManager (многосимочные API Android)
    VirtualCallRule(SUBSCRIPTIONS, "getActiveSubscriptionInfoCount", "()I",
                    INTERCEPTOR, "getActiveSubscriptionInfoCount", f"({SUBSCRIPTIONS})I",
                    "region:getActiveSubscriptionInfoCount"),
    StaticCallRule(SUBSCRIPTIONS, "getDefaultDataSubscriptionId", "()I",
                   INTERCEPTOR, "getDefaultDataSubscriptionId", "()I",
                   "region:getDefaultDataSubscriptionId"),
    StaticCallRule(SUBSCRIPTIONS, "getDefaultVoiceSubscriptionId", "()I",
                   INTERCEPTOR, "getDefaultVoiceSubscriptionId", "()I",
                   "region:getDefaultVoiceSubscriptionId"),
    StaticCallRule(SUBSCRIPTIONS, "getDefaultSmsSubscriptionId", "()I",
                   INTERCEPTOR, "getDefaultSmsSubscriptionId", "()I",
                   "region:getDefaultSmsSubscriptionId"),
    StaticCallRule(SUBSCRIPTIONS, "getActiveDataSubscriptionId", "()I",
                   INTERCEPTOR, "getActiveDataSubscriptionId", "()I",
                   "region:getActiveDataSubscriptionId"),
]
