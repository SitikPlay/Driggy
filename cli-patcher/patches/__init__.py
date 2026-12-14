"""Реестр всех доступных патчей Driggy."""

from __future__ import annotations

from typing import Dict, List, Sequence

from . import google_auth_patch, region_patch
from .common import PatchRule

PATCH_MODULES = (
    region_patch,
    google_auth_patch,
)

PATCH_BY_NAME: Dict[str, object] = {mod.NAME: mod for mod in PATCH_MODULES}


def rules_for(selected: Sequence[str] | None = None) -> List[PatchRule]:
    if not selected:
        modules = PATCH_MODULES
    else:
        modules = []
        for name in selected:
            if name not in PATCH_BY_NAME:
                known = ", ".join(PATCH_BY_NAME)
                raise ValueError(f"Неизвестный патч '{name}'. Доступны: {known}")
            modules.append(PATCH_BY_NAME[name])
    out: List[PatchRule] = []
    for mod in modules:
        out.extend(mod.RULES)
    return out
