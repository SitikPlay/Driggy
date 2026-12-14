#!/usr/bin/env python3
"""Генератор независимого каталога регионов Driggy из открытых стандартов.

Источник MCC/MNC: ITU-T E.212 / открытый MIT-датасет pbakondy/mcc-mnc-list
(https://github.com/pbakondy/mcc-mnc-list, Copyright (c) 2016 Peter Bakondy, MIT).
"""

from __future__ import annotations

import json
import os
import re
import urllib.request

DATASET_URL = "https://raw.githubusercontent.com/pbakondy/mcc-mnc-list/master/mcc-mnc-list.json"

FEATURED_ORDER = [
    "nl", "us", "gb", "de", "fr", "es", "it", "se", "pl",
    "ua", "kz", "ru", "by", "tr", "jp", "kr", "in", "cn",
    "br", "mx", "ca", "au",
]

SHORT_COUNTRY_NAMES = {
    "us": "United States",
    "ru": "Russia",
    "tw": "Taiwan",
    "vn": "Vietnam",
    "bo": "Bolivia",
    "ir": "Iran",
    "kp": "North Korea",
    "md": "Moldova",
    "sy": "Syria",
    "tz": "Tanzania",
    "ve": "Venezuela",
    "ps": "Palestine",
    "cd": "DR Congo",
    "cg": "Congo",
    "ci": "Cote d'Ivoire",
}

JAVA_HEADER = """/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Каталог регионов сгенерирован независимо по стандартам ISO 3166-1 alpha-2
 * и ITU-T E.212 на основе открытого MIT-датасета pbakondy/mcc-mnc-list
 * (Copyright (c) 2016 Peter Bakondy, MIT License; см. NOTICE.md).
 */
package dev.driggy.tiktok;

/**
 * Built-in catalog of {count} regions (ISO 3166-1 alpha-2, MCC+MNC, carrier name)
 * compiled from open ITU-T E.212 / ISO 3166-1 data.
 */
public final class RegionCatalog {{

    public static final class RegionEntry {{
        public final String iso;
        public final String mccmnc;
        public final String carrier;
        public final String displayName;

        public RegionEntry(String iso, String mccmnc, String carrier, String displayName) {{
            this.iso = iso;
            this.mccmnc = mccmnc;
            this.carrier = carrier;
            this.displayName = displayName;
        }}
    }}

    public static final String DEFAULT_ISO = "nl";

    public static final RegionEntry[] ENTRIES = {{
{entries}
    }};

    private RegionCatalog() {{}}

    public static RegionEntry findByIso(String iso) {{
        if (iso != null) {{
            String normalized = iso.trim().toLowerCase(java.util.Locale.ROOT);
            for (RegionEntry entry : ENTRIES) {{
                if (entry.iso.equals(normalized)) {{
                    return entry;
                }}
            }}
        }}
        for (RegionEntry entry : ENTRIES) {{
            if (entry.iso.equals(DEFAULT_ISO)) {{
                return entry;
            }}
        }}
        return ENTRIES[0];
    }}

    public static String flagEmoji(String iso) {{
        if (iso == null) return "";
        String clean = iso.trim().toUpperCase(java.util.Locale.ROOT);
        if (clean.length() != 2) return "";
        char c1 = clean.charAt(0);
        char c2 = clean.charAt(1);
        if (c1 < 'A' || c1 > 'Z' || c2 < 'A' || c2 > 'Z') return "";
        int first = 0x1F1E6 + (c1 - 'A');
        int second = 0x1F1E6 + (c2 - 'A');
        return new String(Character.toChars(first)) + new String(Character.toChars(second));
    }}

    public static String buildCheatSheet() {{
        StringBuilder out = new StringBuilder();
        out.append("# Driggy Region Codes (ISO -> MCC+MNC | Carrier | Country)\\n\\n");
        for (RegionEntry e : ENTRIES) {{
            out.append(e.iso).append(" = ").append(e.mccmnc)
               .append(" | ").append(e.carrier)
               .append(" | ").append(e.displayName).append('\\n');
        }}
        return out.toString();
    }}
}}
"""


def java_escape(value: str) -> str:
    return value.replace("\\", "\\\\").replace('"', "'").strip()


def clean_country_name(iso: str, raw_name: str) -> str:
    if iso in SHORT_COUNTRY_NAMES:
        return SHORT_COUNTRY_NAMES[iso]
    cleaned = re.sub(r"\s*\([^)]*\)$", "", raw_name).strip()
    return java_escape(cleaned or raw_name)


def clean_carrier_name(raw_carrier: str) -> str:
    # Remove slash/comma alternates and redundant parenthetical operator notes
    short = raw_carrier.split("/")[0].split(",")[0].strip()
    short = re.sub(r"\s*\([^)]*\)$", "", short).strip()
    return java_escape(short or raw_carrier)


def main() -> None:
    req = urllib.request.Request(DATASET_URL, headers={"User-Agent": "Driggy-RegionBuilder/1.0"})
    raw = json.loads(urllib.request.urlopen(req, timeout=30).read().decode("utf-8"))

    by_iso: dict[str, tuple[tuple[int, int, int, int, int, int], dict[str, str]]] = {}

    for rec in raw:
        if rec.get("type") != "National":
            continue
        raw_cc = str(rec.get("countryCode") or "").strip().lower()
        cc_parts = [p.strip() for p in raw_cc.split("/") if p.strip()]
        if not cc_parts:
            continue
        # Only take the primary ISO code from shared territories like AU/CC/CX
        cc = cc_parts[0]
        if not re.fullmatch(r"[a-z]{2}", cc) or cc in {"xx", "aq", "xa", "xp"}:
            continue

        mcc = str(rec.get("mcc") or "").strip()
        mnc = str(rec.get("mnc") or "").strip()
        if not (re.fullmatch(r"\d{3}", mcc) and re.fullmatch(r"\d{2,3}", mnc)):
            continue

        raw_carrier = str(rec.get("brand") or rec.get("operator") or "").strip()
        raw_name = str(rec.get("countryName") or "").strip()
        if not raw_carrier or not raw_name:
            continue

        carrier = clean_carrier_name(raw_carrier)
        name = clean_country_name(cc, raw_name)
        status = str(rec.get("status") or "").strip().lower()
        bands = str(rec.get("bands") or "")

        score = (
            2 if status == "operational" else (1 if status == "unknown" else 0),
            1 if int(mnc) > 0 else 0,
            1 if ("5G" in bands or "LTE" in bands) else 0,
            1 if len(carrier) <= 20 else 0,
            len(bands),
            -int(mnc),
        )
        entry = {
            "iso": cc,
            "mcc": mcc,
            "mnc": mnc,
            "mccmnc": mcc + mnc,
            "carrier": carrier,
            "name": name,
        }
        if cc not in by_iso or score > by_iso[cc][0]:
            by_iso[cc] = (score, entry)

    order_map = {iso: idx for idx, iso in enumerate(FEATURED_ORDER)}
    ordered = [
        v[1]
        for v in sorted(
            by_iso.values(),
            key=lambda item: (order_map.get(item[1]["iso"], 9999), item[1]["name"].lower(), item[1]["iso"]),
        )
    ]

    payload = {
        "format_version": 2,
        "_source": "ITU-T E.212 & ISO 3166-1 alpha-2 (generated from pbakondy/mcc-mnc-list, MIT License)",
        "_license": "MIT (pbakondy/mcc-mnc-list); Driggy catalog generated independently",
        "default_iso": "nl",
        "count": len(ordered),
        "regions": ordered,
    }

    script_dir = os.path.dirname(os.path.abspath(__file__))
    cli_root = os.path.dirname(script_dir)
    repo_root = os.path.dirname(cli_root)

    for rel in (os.path.join(repo_root, "config", "regions.json"), os.path.join(cli_root, "config", "regions.json")):
        with open(rel, "w", encoding="utf-8") as f:
            json.dump(payload, f, ensure_ascii=False, indent=2)
            f.write("\n")

    java_lines = [
        f'        new RegionEntry("{e["iso"]}", "{e["mccmnc"]}", "{e["carrier"]}", "{e["name"]}"),'
        for e in ordered
    ]
    java_path = os.path.join(
        repo_root, "extension", "src", "main", "java", "dev", "driggy", "tiktok", "RegionCatalog.java"
    )
    with open(java_path, "w", encoding="utf-8") as f:
        f.write(JAVA_HEADER.format(count=len(ordered), entries="\n".join(java_lines)))

    print(f"Generated {len(ordered)} independent open-standard regions.")


if __name__ == "__main__":
    main()
