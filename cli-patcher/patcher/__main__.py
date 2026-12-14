"""CLI-интерфейс патчера Driggy."""

from __future__ import annotations

import argparse
import os
import sys

from patches import PATCH_BY_NAME
from .build import build_mod

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(
        prog="driggy",
        description="Сборка личного мода Driggy поверх официального универсального APK TikTok.",
    )
    parser.add_argument("apk", help="Путь к скачанному официальному универсальному APK TikTok")
    parser.add_argument(
        "-o",
        "--out",
        default=os.path.join(ROOT, "build", "driggy.apk"),
        help="Путь для итогового подписанного APK (по умолчанию build/driggy.apk)",
    )
    parser.add_argument(
        "--patches",
        nargs="+",
        choices=sorted(PATCH_BY_NAME.keys()),
        help="Список патчей для применения (по умолчанию включаются все)",
    )
    parser.add_argument("--min-sdk", type=int, default=None, help="Принудительный minSdk для smali/d8")
    parser.add_argument(
        "--allow-missing",
        action="store_true",
        help="Не останавливать сборку, если обязательный патч ничего не нашёл",
    )
    parser.add_argument("--keystore", help="Путь к своему .jks/.keystore для стабильной подписи")
    parser.add_argument("--alias", default="androiddebugkey", help="Alias ключа в keystore")
    parser.add_argument("--store-pass", default="android", help="Пароль хранилища ключей")
    parser.add_argument("--key-pass", default="android", help="Пароль ключа")

    args = parser.parse_args(argv)
    try:
        build_mod(
            apk_path=args.apk,
            out_path=args.out,
            root_dir=ROOT,
            selected_patches=args.patches,
            min_sdk=args.min_sdk,
            allow_missing=args.allow_missing,
            keystore=args.keystore,
            alias=args.alias,
            store_pass=args.store_pass,
            key_pass=args.key_pass,
        )
    except Exception as err:
        print(f"\n[ОШИБКА] {err}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
