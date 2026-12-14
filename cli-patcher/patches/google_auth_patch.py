# Driggy — модификация клиента TikTok для Android.
# Copyright (C) 2026 Driggy Contributors
# Целевой перехват GoogleAuth основан на MargyT (https://git.narez.xyz/narezany/MargyT, @narezany).
# Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
"""Патч совместимости входа в TikTok через Google на переподписанном APK.

Зачем нужен:
Когда APK переподписан личным ключом, его SHA-1 подписи отличается от подписи
официального TikTok, поэтому вход через Google Play Services отклоняется.
В самом TikTok есть штатный запасной вход через браузер (AppAuth + PKCE),
который включается, если `com.bytedance.lobby.google.GoogleAuth.isAvailable()`
возвращает false. Все запросы при этом идут только напрямую в Google и TikTok.
"""

from __future__ import annotations

from typing import List

from .common import ForcedBooleanMethodRule, PatchRule

NAME = "google_auth"
DESCRIPTION = "Переключение входа Google на штатный браузерный AppAuth для переподписанного APK"

RULES: List[PatchRule] = [
    ForcedBooleanMethodRule(
        class_descriptor="Lcom/bytedance/lobby/google/GoogleAuth;",
        method_signature="isAvailable()Z",
        return_value=False,
        label="auth:GoogleAuth.isAvailable=false",
    ),
]
