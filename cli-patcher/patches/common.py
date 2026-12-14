# Driggy — модификация клиента TikTok для Android.
# Copyright (C) 2026 Driggy Contributors
# Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
"""Общие структуры и движок правил для модульных патчей Driggy.

Каждый патч описывает перехват методов на уровне smali-сигнатур,
поэтому не зависит от обфусцированных имён классов, пока сохраняются
системные классы Android и публичные модели входа.
"""

from __future__ import annotations

import os
import re
from dataclasses import dataclass
from typing import Dict, List, Optional, Protocol, Sequence


class PatchRule(Protocol):
    label: str
    required: bool

    def matches_dex(self, dex_bytes: bytes) -> bool: ...
    def apply_to_smali(self, text: str, counts: Dict[str, int]) -> str: ...
    def target_signature(self) -> Optional[str]: ...


@dataclass(frozen=True)
class VirtualCallRule:
    """Перенаправляет invoke-virtual(/range) в static-метод перехватчика.

    Регистр получателя (this) автоматически становится первым аргументом
    static-метода, поэтому перенумерация регистров в smali не требуется.
    """
    owner: str
    method: str
    orig_desc: str
    target_class: str
    target_method: str
    target_desc: str
    label: str
    required: bool = False

    def matches_dex(self, dex_bytes: bytes) -> bool:
        return self.owner.encode() in dex_bytes and self.method.encode() in dex_bytes

    def target_signature(self) -> str:
        return f"{self.target_class}->{self.target_method}{self.target_desc}"

    def apply_to_smali(self, text: str, counts: Dict[str, int]) -> str:
        if self.owner not in text or self.method not in text:
            return text
        pattern = re.compile(
            r"invoke-virtual(/range)? (\{[^}]*\}), %s->%s%s"
            % (re.escape(self.owner), re.escape(self.method), re.escape(self.orig_desc))
        )
        replacement = r"invoke-static\1 \2, %s->%s%s" % (
            self.target_class,
            self.target_method,
            self.target_desc,
        )
        updated, hits = pattern.subn(replacement, text)
        if hits:
            counts[self.label] = counts.get(self.label, 0) + hits
        return updated


@dataclass(frozen=True)
class StaticCallRule:
    """Перенаправляет invoke-static(/range) в static-метод перехватчика."""
    owner: str
    method: str
    orig_desc: str
    target_class: str
    target_method: str
    target_desc: str
    label: str
    required: bool = False

    def matches_dex(self, dex_bytes: bytes) -> bool:
        return self.owner.encode() in dex_bytes and self.method.encode() in dex_bytes

    def target_signature(self) -> str:
        return f"{self.target_class}->{self.target_method}{self.target_desc}"

    def apply_to_smali(self, text: str, counts: Dict[str, int]) -> str:
        if self.owner not in text or self.method not in text:
            return text
        pattern = re.compile(
            r"invoke-static(/range)? (\{[^}]*\}), %s->%s%s"
            % (re.escape(self.owner), re.escape(self.method), re.escape(self.orig_desc))
        )
        replacement = r"invoke-static\1 \2, %s->%s%s" % (
            self.target_class,
            self.target_method,
            self.target_desc,
        )
        updated, hits = pattern.subn(replacement, text)
        if hits:
            counts[self.label] = counts.get(self.label, 0) + hits
        return updated


@dataclass(frozen=True)
class ForcedBooleanMethodRule:
    """Заменяет тело boolean-метода на возврат фиксированного true/false."""
    class_descriptor: str
    method_signature: str
    return_value: bool
    label: str
    required: bool = False

    def matches_dex(self, dex_bytes: bytes) -> bool:
        return self.class_descriptor.encode() in dex_bytes

    def target_signature(self) -> None:
        return None

    def apply_to_smali(self, text: str, counts: Dict[str, int]) -> str:
        first_line = text.split("\n", 1)[0]
        if self.class_descriptor not in first_line:
            return text
        pattern = re.compile(
            r"(?ms)^(\.method[^\n]*\b%s)\n.*?^\.end method"
            % re.escape(self.method_signature)
        )
        const_val = "0x1" if self.return_value else "0x0"

        def _replace(match: re.Match[str]) -> str:
            header = match.group(1)
            return (
                f"{header}\n"
                f"    .registers 2\n"
                f"    const/4 v0, {const_val}\n"
                f"    return v0\n"
                f".end method"
            )

        updated, hits = pattern.subn(_replace, text)
        if hits:
            counts[self.label] = counts.get(self.label, 0) + hits
        return updated


def apply_rules_to_dir(smali_root: str, rules: Sequence[PatchRule]) -> Dict[str, int]:
    """Применяет список правил ко всем .smali файлам в каталоге."""
    counts: Dict[str, int] = {}
    for dirpath, _dirs, files in os.walk(smali_root):
        for filename in files:
            if not filename.endswith(".smali"):
                continue
            path = os.path.join(dirpath, filename)
            with open(path, "r", encoding="utf-8") as handle:
                original = handle.read()
            current = original
            for rule in rules:
                current = rule.apply_to_smali(current, counts)
            if current != original:
                with open(path, "w", encoding="utf-8") as handle:
                    handle.write(current)
    return counts


def collect_target_signatures(rules: Sequence[PatchRule]) -> List[str]:
    """Возвращает все сигнатуры методов в extension DEX, на которые ссылаются правила."""
    seen: List[str] = []
    for rule in rules:
        sig = rule.target_signature()
        if sig and sig not in seen:
            seen.append(sig)
    return seen
