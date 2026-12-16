# Driggy — модификация клиента TikTok для Android.
# Copyright (C) 2026 Driggy Contributors
# Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
"""Основной конвейер патчинга официального APK TikTok для Driggy."""

from __future__ import annotations

import os
import re
import shutil
import struct
from typing import Dict, List, Optional, Sequence, Set

from patches import rules_for
from patches.common import PatchRule, apply_rules_to_dir, collect_target_signatures
from .apkzip import ApkArchive
from .toolchain import Toolchain

DEX_FORMAT_TO_MIN_API = {
    "035": 23,
    "037": 24,
    "038": 26,
    "039": 28,
    "040": 30,
    "041": 35,
}


def dex_format(dex_bytes: bytes) -> str:
    if len(dex_bytes) < 8 or not dex_bytes.startswith(b"dex\n"):
        raise ValueError("Файл не является корректным DEX.")
    return dex_bytes[4:7].decode("ascii", "replace")


def next_dex_name(entry_names: Sequence[str]) -> str:
    """Находит следующий свободный номер classesN.dex без разрыва нумерации."""
    used = set()
    for name in entry_names:
        m = re.fullmatch(r"classes(\d*)\.dex", name)
        if m:
            used.add(int(m.group(1) or "1"))
    idx = 2
    while idx in used:
        idx += 1
    return f"classes{idx}.dex"


def _uleb128(data: bytes, offset: int) -> tuple[int, int]:
    result = 0
    shift = 0
    while True:
        byte = data[offset]
        offset += 1
        result |= (byte & 0x7F) << shift
        if (byte & 0x80) == 0:
            return result, offset
        shift += 7


def dex_method_signatures(dex_bytes: bytes) -> Set[str]:
    """Читает таблицу method_ids из DEX-байтов для проверки точек приземления патчей."""
    _strings_size, strings_off = struct.unpack_from("<2I", dex_bytes, 56)
    types_off = struct.unpack_from("<I", dex_bytes, 68)[0]
    protos_off = struct.unpack_from("<I", dex_bytes, 76)[0]
    methods_size, methods_off = struct.unpack_from("<2I", dex_bytes, 88)

    def read_string(idx: int) -> str:
        at = struct.unpack_from("<I", dex_bytes, strings_off + 4 * idx)[0]
        _utf16_len, at = _uleb128(dex_bytes, at)
        end = dex_bytes.index(b"\x00", at)
        return dex_bytes[at:end].decode("utf-8", "replace")

    def read_type(type_idx: int) -> str:
        str_idx = struct.unpack_from("<I", dex_bytes, types_off + 4 * type_idx)[0]
        return read_string(str_idx)

    signatures: Set[str] = set()
    for i in range(methods_size):
        class_idx, proto_idx, name_idx = struct.unpack_from("<HHI", dex_bytes, methods_off + 8 * i)
        owner = read_type(class_idx)
        name = read_string(name_idx)
        ret_idx, params_off = struct.unpack_from("<II", dex_bytes, protos_off + 12 * proto_idx + 4)
        params = ""
        if params_off:
            count = struct.unpack_from("<I", dex_bytes, params_off)[0]
            for p in range(count):
                p_type_idx = struct.unpack_from("<H", dex_bytes, params_off + 4 + 2 * p)[0]
                params += read_type(p_type_idx)
        ret = read_type(ret_idx)
        signatures.add(f"{owner}->{name}({params}){ret}")
    return signatures


def missing_extension_targets(dex_bytes: bytes, rules: Sequence[PatchRule]) -> List[str]:
    defined = dex_method_signatures(dex_bytes)
    return [sig for sig in collect_target_signatures(rules) if sig not in defined]


def build_mod(
    apk_path: str,
    out_path: str,
    root_dir: str,
    selected_patches: Optional[Sequence[str]] = None,
    min_sdk: Optional[int] = None,
    allow_missing: bool = False,
    keystore: Optional[str] = None,
    alias: str = "androiddebugkey",
    store_pass: str = "android",
    key_pass: str = "android",
) -> str:
    if not os.path.isfile(apk_path):
        raise FileNotFoundError(f"APK не найден: {apk_path}")

    rules = rules_for(selected_patches)
    tools = Toolchain(os.path.join(root_dir, "tools"))
    work_dir = os.path.join(root_dir, "work")
    shutil.rmtree(work_dir, ignore_errors=True)
    os.makedirs(work_dir, exist_ok=True)

    print(f"==> Открываю APK: {apk_path}")
    with ApkArchive(apk_path) as apk:
        names = apk.names()
        if not apk.has("AndroidManifest.xml") or not apk.has("classes.dex") or not apk.has("resources.arsc"):
            raise RuntimeError(
                "Нужен универсальный APK (AndroidManifest.xml + classes.dex + resources.arsc), "
                "а не split-bundle (.apkm/.xapk)."
            )

        base_dex_fmt = dex_format(apk.read("classes.dex"))
        resolved_api = min_sdk or DEX_FORMAT_TO_MIN_API.get(base_dex_fmt, 23)
        print(f"    Формат DEX: {base_dex_fmt}, целевой API для инструментов: {resolved_api}")

        print("==> Компиляция Java-расширения Driggy (javac + d8)...")
        repo_root = os.path.dirname(root_dir)
        stubs_candidate = os.path.join(repo_root, "extension", "src", "stubs", "java")
        ext_dex_path = tools.compile_extension_dex(
            sources_dir=os.path.join(repo_root, "extension", "src", "main", "java"),
            work_dir=work_dir,
            min_api=resolved_api,
            stubs_dir=stubs_candidate if os.path.isdir(stubs_candidate) else None,
        )
        with open(ext_dex_path, "rb") as f:
            ext_dex_bytes = f.read()

        ext_fmt = dex_format(ext_dex_bytes)
        if ext_fmt != base_dex_fmt:
            raise RuntimeError(
                f"Несовместимый формат extension DEX ({ext_fmt} != {base_dex_fmt}). "
                f"Укажи --min-sdk вручную."
            )

        missing = missing_extension_targets(ext_dex_bytes, rules)
        if missing:
            raise RuntimeError(
                "В скомпилированном extension DEX отсутствуют целевые методы:\n  "
                + "\n  ".join(missing)
            )

        print("==> Поиск и патчинг нужных DEX-файлов...")
        dex_names = sorted(n for n in names if re.fullmatch(r"classes\d*\.dex", n))
        total_counts: Dict[str, int] = {}

        for dex_name in dex_names:
            dex_bytes = apk.read(dex_name)
            matching_rules = [r for r in rules if r.matches_dex(dex_bytes)]
            if not matching_rules:
                continue

            dex_work = os.path.join(work_dir, dex_name.replace(".dex", ""))
            raw_dex = os.path.join(dex_work, "in.dex")
            smali_dir = os.path.join(dex_work, "smali")
            out_dex = os.path.join(dex_work, "out.dex")
            os.makedirs(dex_work, exist_ok=True)
            with open(raw_dex, "wb") as f:
                f.write(dex_bytes)

            tools.baksmali(raw_dex, smali_dir, api=resolved_api)
            dex_counts = apply_rules_to_dir(smali_dir, matching_rules)
            if dex_counts:
                tools.smali(smali_dir, out_dex, api=resolved_api)
                with open(out_dex, "rb") as f:
                    apk.replace(dex_name, f.read())
                summary = ", ".join(f"{k}={v}" for k, v in sorted(dex_counts.items()))
                print(f"    {dex_name}: {summary}")
                for k, v in dex_counts.items():
                    total_counts[k] = total_counts.get(k, 0) + v

        missing_required = [
            r.label for r in rules if r.required and total_counts.get(r.label, 0) == 0
        ]
        if missing_required and not allow_missing:
            raise RuntimeError(
                "Обязательные правила не нашли ни одной точки в этом APK:\n  "
                + "\n  ".join(missing_required)
                + "\nВероятно, версия TikTok изменила сигнатуры. Запусти с --allow-missing для диагностики."
            )

        ext_name = next_dex_name(apk.names())
        apk.add(ext_name, ext_dex_bytes)
        print(f"    Расширение добавлено как {ext_name}")

        for stale in ("assets/dexopt/baseline.prof", "assets/dexopt/baseline.profm"):
            if apk.has(stale):
                apk.remove(stale)
        dropped_sigs = apk.drop_signature_entries()
        if dropped_sigs:
            print(f"    Удалена старая подпись ({len(dropped_sigs)} файлов в META-INF)")

        os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
        unsigned_apk = os.path.join(work_dir, "driggy-unsigned.apk")
        print("==> Сборка неподписанного APK...")
        apk.write(unsigned_apk)

    print("==> Выравнивание и подпись (uber-apk-signer)...")
    sign_dir = os.path.join(work_dir, "signed")
    signed_apk = tools.sign_apk(unsigned_apk, sign_dir, keystore, alias, store_pass, key_pass)
    shutil.copyfile(signed_apk, out_path)
    print(f"==> Готово: {out_path}")
    return out_path
