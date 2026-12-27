#!/usr/bin/env python3
"""Audit SilcoNG string resources across all 13 app languages.

Every English key must exist, non-empty, in every values-* locale,
with exactly the same format placeholders (%1$s, %1$d, ...). Strings
identical to English are reported (proper names like Aether/WARP/
Psiphon and units are expected there) but do not fail the audit.

Usage: python3 scripts/check_i18n.py [res-dir]
Exit code 1 when a key is missing/empty or placeholders differ.
"""
import glob
import os
import re
import sys
import xml.etree.ElementTree as ET

RES = sys.argv[1] if len(sys.argv) > 1 else os.path.join(
    os.path.dirname(__file__), "..", "V2rayNG", "app", "src", "main", "res")
LOCALES = ["values", "values-fa", "values-ar", "values-az", "values-bn",
           "values-bqi-rIR", "values-ps", "values-pt-rBR", "values-pt-rPT",
           "values-ru", "values-vi", "values-zh-rCN", "values-zh-rTW"]


def load(locale):
    path = os.path.join(RES, locale, "strings.xml")
    root = ET.parse(path).getroot()
    return {e.get("name"): "".join(e.itertext())
            for e in root if e.tag == "string"}


def placeholders(text):
    return sorted(re.findall(r"%\d+\$[a-zA-Z]|%%|%[a-zA-Z]", text))


# Escapes aapt accepts inside a <string> value. Anything else after a
# backslash (and any bare apostrophe left over once escapes are consumed,
# e.g. the "\\'" produced by double-escaping) fails resource compilation
# with "Invalid unicode escape sequence in string".
VALID_ESCAPES = set("nt'\"\\@?")


def bad_escapes(text):
    problems = []
    quoted = text.startswith('"') and text.endswith('"') and len(text) > 1
    i = 0
    while i < len(text):
        ch = text[i]
        if ch == "\\":
            nxt = text[i + 1] if i + 1 < len(text) else ""
            if nxt == "u":
                if not re.fullmatch(r"[0-9a-fA-F]{4}", text[i + 2:i + 6]):
                    problems.append(text[i:i + 6])
                i += 6
                continue
            if nxt not in VALID_ESCAPES:
                problems.append("\\" + nxt)
            i += 2
            continue
        if ch == "'" and not quoted:
            problems.append("bare '")
        i += 1
    return problems


def main():
    en = load("values")
    failures = 0
    print(f"EN keys: {len(en)}")
    for locale in LOCALES:
        strings = load(locale)
        bad_esc = [k for k, v in strings.items() if bad_escapes(v)]
        if bad_esc:
            failures += len(bad_esc)
            print(f"{locale}: bad_escapes={len(bad_esc)}")
            for k in bad_esc[:20]:
                print(f"  bad_escape {k}: {bad_escapes(strings[k])}")
        if locale == "values":
            continue
        missing = [k for k in en if k not in strings]
        extra = [k for k in strings if k not in en]
        empty = [k for k in en if k in strings and not strings[k].strip()]
        bad_ph = [k for k in en if k in strings
                  and placeholders(strings[k]) != placeholders(en[k])]
        same = [k for k in en if strings.get(k) == en[k]
                and re.search(r"[A-Za-z]{3,}", en[k])]
        print(f"{locale}: keys={len(strings)} missing={len(missing)} "
              f"extra={len(extra)} empty={len(empty)} "
              f"bad_placeholders={len(bad_ph)} same_as_en={len(same)}")
        for label, keys in (("missing", missing), ("extra", extra),
                            ("empty", empty), ("bad_placeholders", bad_ph)):
            if keys:
                failures += len(keys)
                print(f"  {label}: {keys[:20]}")
    if failures:
        print(f"FAIL: {failures} problem(s)")
        return 1
    print("OK: all locales complete, placeholders intact")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
