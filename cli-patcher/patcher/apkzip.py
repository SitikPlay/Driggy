# Driggy — модификация клиента TikTok для Android.
# Copyright (C) 2026 Driggy Contributors
#
# Переупаковка APK вдохновлена проектом MargyT (https://git.narez.xyz/narezany/MargyT),
# Copyright (C) @narezany и авторы MargyT, GNU GPL-3.0-or-later с доп. условиями раздела 7.
# Реализация для архивного CLI-патчера переписана с нуля на стандартной библиотеке zipfile.

"""Утилита пересборки APK на базе stdlib zipfile с выравниванием STORED-записей."""

from __future__ import annotations

import os
import zipfile
from typing import Dict, List, Optional

STORED = zipfile.ZIP_STORED
DEFLATED = zipfile.ZIP_DEFLATED
SIGNATURE_SUFFIXES = (".SF", ".RSA", ".DSA", ".EC")


class ApkZipError(Exception):
    pass


class ApkArchive:
    """Читает записи APK через zipfile.ZipFile и записывает пересобранный выровненный APK."""

    def __init__(self, path: str) -> None:
        self.path = path
        self._reader = zipfile.ZipFile(path, "r")
        self._order: List[str] = []
        self._modes: Dict[str, int] = {}
        self._overrides: Dict[str, bytes] = {}
        self._removed: set[str] = set()

        for info in self._reader.infolist():
            self._order.append(info.filename)
            self._modes[info.filename] = info.compress_type

    def __enter__(self) -> "ApkArchive":
        return self

    def __exit__(self, *_exc) -> None:
        self.close()

    def close(self) -> None:
        self._reader.close()

    def names(self) -> List[str]:
        return [name for name in self._order if name not in self._removed]

    def has(self, name: str) -> bool:
        return name in self._modes and name not in self._removed

    def read(self, name: str) -> bytes:
        if not self.has(name):
            raise KeyError(name)
        if name in self._overrides:
            return self._overrides[name]
        return self._reader.read(name)

    def replace(self, name: str, data: bytes, method: Optional[int] = None) -> None:
        if not self.has(name):
            raise KeyError(name)
        self._overrides[name] = data
        if method is not None:
            self._modes[name] = method

    def add(self, name: str, data: bytes, method: int = DEFLATED) -> None:
        if name not in self._modes:
            self._order.append(name)
        self._removed.discard(name)
        self._overrides[name] = data
        self._modes[name] = method

    def remove(self, name: str) -> None:
        if name in self._modes:
            self._removed.add(name)
            self._overrides.pop(name, None)

    def drop_signature_entries(self) -> List[str]:
        removed: List[str] = []
        for name in list(self.names()):
            upper = name.upper()
            if upper == "META-INF/MANIFEST.MF" or (
                upper.startswith("META-INF/") and upper.endswith(SIGNATURE_SUFFIXES)
            ):
                self.remove(name)
                removed.append(name)
        return removed

    def write(self, out_path: str) -> None:
        parent = os.path.dirname(os.path.abspath(out_path))
        if parent:
            os.makedirs(parent, exist_ok=True)
        with open(out_path, "wb") as stream:
            with zipfile.ZipFile(stream, "w", allowZip64=False) as out_zip:
                for name in self.names():
                    payload = self.read(name)
                    compress_mode = self._modes[name]
                    src_info = self._reader.NameToInfo.get(name)

                    zinfo = zipfile.ZipInfo(
                        filename=name,
                        date_time=src_info.date_time if src_info else (1980, 1, 1, 0, 0, 0),
                    )
                    zinfo.compress_type = compress_mode
                    if src_info is not None:
                        zinfo.external_attr = src_info.external_attr
                    if compress_mode == STORED:
                        align = 4096 if name.endswith(".so") else 4
                        name_bytes = name.encode("utf-8")
                        header_pos = stream.tell()
                        # Заголовок LFH = 30 байт + длина имени; выравниваем начало данных нулевым extra-полем.
                        pad = (- (header_pos + 30 + len(name_bytes))) % align
                        zinfo.extra = b"\x00" * pad

                    out_zip.writestr(zinfo, payload, compress_type=compress_mode, compresslevel=9)
