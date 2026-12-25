#!/usr/bin/env python3
"""Convert the iOS `Localizable.strings` and `Localizable.stringsdict` files into Android string resources.

Usage:
    python3 tools/android-strings/convert_strings.py            # rewrite the generated strings.xml files and keys.json
    python3 tools/android-strings/convert_strings.py --check    # exit 1 when the committed files differ from the conversion

The iOS key is the English text. The Android name is derived from it deterministically (snake_case, a hash suffix on
collisions), so a key renamed on iOS renames the resource on Android. Russian is the default locale (`values/`), as on
iOS; English and Polish go to `values-en/` and `values-pl/`. A key without a translation in a locale takes the key
itself, which is what `AppLanguage.text` returns on iOS. `keys.json` records the mapping iOS key → Android name.

A key with plural forms in `Localizable.stringsdict` becomes a `<plurals>` resource of the same name instead of a
`<string>`; the iOS plural categories are the Android quantities.

The reader module has its own, smaller resource files: `reader_keys.json` lists its resource names with the iOS key
each one is translated from, and `android/reader/src/main/res/values*/strings.xml` are generated from that list.

Only the standard library is used.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import plistlib
import re
import sys
from pathlib import Path

REPOSITORY = Path(__file__).resolve().parents[2]
IOS_STRINGS = {
    "ru": REPOSITORY / "App/ru.lproj/Localizable.strings",
    "en": REPOSITORY / "App/en.lproj/Localizable.strings",
    "pl": REPOSITORY / "App/pl.lproj/Localizable.strings",
}
IOS_PLURALS = {locale: path.with_suffix(".stringsdict") for locale, path in IOS_STRINGS.items()}
DEFAULT_LOCALE = "ru"
RESOURCES = REPOSITORY / "android/app/src/main/res"
READER_RESOURCES = REPOSITORY / "android/reader/src/main/res"
KEYS_FILE = Path(__file__).resolve().parent / "keys.json"
READER_KEYS_FILE = Path(__file__).resolve().parent / "reader_keys.json"
PLURAL_QUANTITIES = ("zero", "one", "two", "few", "many", "other")
MAX_NAME_LENGTH = 60
HASH_LENGTH = 8
JAVA_KEYWORDS = {
    "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const", "continue", "default", "do",
    "double", "else", "enum", "extends", "final", "finally", "float", "for", "goto", "if", "implements", "import",
    "instanceof", "int", "interface", "long", "native", "new", "package", "private", "protected", "public", "return",
    "short", "static", "strictfp", "super", "switch", "synchronized", "this", "throw", "throws", "transient", "try",
    "void", "volatile", "while", "true", "false", "null",
}
# Names of `androidx.compose.ui`: its `values-ru/` would win over the Russian text of the app, which is in `values/`.
# `RussianStringsTest` of the app fails when another library takes a name.
LIBRARY_NAMES = {"in_progress", "selected"}

ENTRY = re.compile(r'"((?:[^"\\]|\\.)*)"\s*=\s*"((?:[^"\\]|\\.)*)"\s*;')
BLOCK_COMMENT = re.compile(r"/\*.*?\*/", re.DOTALL)
LINE_COMMENT = re.compile(r"^\s*//.*$", re.MULTILINE)
ESCAPE = re.compile(r"\\(.)")
# printf-style specifier as `String(format:)` understands it: %[index$][flags][width][.precision][length]type.
# The space flag is not recognised so that "50 % off" stays literal text.
SPECIFIER = re.compile(r"%(?:(\d+)\$)?([-+0#]*)(\d*)(\.\d+)?(?:hh|h|ll|l|q|L|z|t|j)?([@dDiuUxXoOfeEgGaAcCsSp%])")
IOS_TYPES = {"@": "s", "d": "d", "D": "d", "i": "d", "u": "d", "U": "d", "x": "x", "X": "X", "o": "o", "O": "o",
             "f": "f", "e": "e", "E": "E", "g": "g", "G": "G", "a": "a", "A": "A", "c": "c", "C": "c", "s": "s", "S": "s", "p": "x"}


def parse_strings(text: str) -> dict[str, str]:
    """Return key → value for a `.strings` file; later duplicates win, as in Foundation."""
    text = LINE_COMMENT.sub("", BLOCK_COMMENT.sub("", text))
    entries: dict[str, str] = {}
    for key, value in ENTRY.findall(text):
        entries[unescape(key)] = unescape(value)
    return entries


def parse_plurals(data: bytes) -> dict[str, dict[str, str]]:
    """Return key → {category: format} for a `.stringsdict`; the one `%#@variable@` of each key is the plural."""
    plurals: dict[str, dict[str, str]] = {}
    for key, entry in plistlib.loads(data).items():
        variables = [name for name, value in entry.items() if isinstance(value, dict)]
        if len(variables) != 1:
            raise ValueError(f"{key!r}: one plural variable expected, found {variables}")
        rule = entry[variables[0]]
        if rule.get("NSStringFormatSpecTypeKey") != "NSStringPluralRuleType":
            raise ValueError(f"{key!r}: not a plural rule")
        forms = {category: rule[category] for category in PLURAL_QUANTITIES if category in rule}
        if "other" not in forms:
            raise ValueError(f"{key!r}: the 'other' form is required")
        plurals[key] = forms
    return plurals


def unescape(value: str) -> str:
    replacements = {"n": "\n", "t": "\t", "r": "\r", '"': '"', "\\": "\\", "'": "'"}
    return ESCAPE.sub(lambda match: replacements.get(match.group(1), match.group(1)), value)


def android_name(key: str) -> str:
    """snake_case identifier from the English key: letters and digits kept, everything else collapsed into `_`."""
    name = re.sub(r"[^a-z0-9]+", "_", key.lower()).strip("_")
    if len(name) > MAX_NAME_LENGTH:
        name = name[:MAX_NAME_LENGTH].rsplit("_", 1)[0] if "_" in name[:MAX_NAME_LENGTH] else name[:MAX_NAME_LENGTH]
    if not name:
        name = "s"
    if name[0].isdigit():
        name = f"n_{name}"
    if name in JAVA_KEYWORDS or name in LIBRARY_NAMES:
        name = f"{name}_"
    return name


def key_hash(key: str) -> str:
    return hashlib.sha1(key.encode("utf-8")).hexdigest()[:HASH_LENGTH]


def assign_names(keys: list[str]) -> dict[str, str]:
    """Every key gets a name; keys that would share one all get a hash suffix, whatever their order."""
    groups: dict[str, list[str]] = {}
    for key in keys:
        groups.setdefault(android_name(key), []).append(key)
    names: dict[str, str] = {}
    for name, group in groups.items():
        if len(group) == 1:
            names[group[0]] = name
        else:
            for key in group:
                names[key] = f"{name}_{key_hash(key)}"
    if len(set(names.values())) != len(names):
        raise ValueError("Android names still collide after hashing")
    return names


def convert_format(value: str) -> str:
    """`%d`/`%@` → `%1$d`/`%1$s` by order of appearance; explicit `%2$@` positions are kept; `%%` stays."""
    counter = 0

    def replace(match: re.Match[str]) -> str:
        nonlocal counter
        index, flags, width, precision, kind = match.groups()
        if kind == "%":
            return "%%"
        if index is None:
            counter += 1
            index = str(counter)
        return f"%{index}${flags}{width}{precision or ''}{IOS_TYPES[kind]}"

    return SPECIFIER.sub(replace, value)


def escape_android(value: str) -> str:
    """Escape for the text of an Android `<string>`; quoted when leading, trailing or double spaces must survive."""
    text = value.replace("\\", "\\\\").replace('"', '\\"').replace("'", "\\'")
    text = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    text = text.replace("\n", "\\n").replace("\t", "\\t").replace("\r", "")
    if text.startswith("@") or text.startswith("?"):
        text = "\\" + text
    if text != text.strip() or "  " in text:
        text = f'"{text}"'
    return text


def render(
    locale: str,
    names: dict[str, str],
    translations: dict[str, str],
    plurals: dict[str, dict[str, str]] | None = None,
    source: str = "App/*.lproj/Localizable.strings",
) -> str:
    """The resource file of one locale: a `<plurals>` for every key in [plurals], a `<string>` for the rest."""
    plurals = plurals or {}
    lines = [
        '<?xml version="1.0" encoding="utf-8"?>',
        f"<!-- Generated by tools/android-strings/convert_strings.py from {source}. Do not edit:",
        f"     change the iOS strings and run the script. Locale: {locale}. -->",
        # Generated names can coincide with strings that libraries mark private (Compose's `in_progress`): lint notes it.
        '<resources xmlns:tools="http://schemas.android.com/tools" tools:ignore="PrivateResource">',
    ]
    for key in sorted(names, key=lambda item: names[item]):
        if key in plurals:
            lines.append(f'    <plurals name="{names[key]}">')
            for quantity in PLURAL_QUANTITIES:
                if quantity in plurals[key]:
                    form = escape_android(convert_format(plurals[key][quantity]))
                    lines.append(f'        <item quantity="{quantity}">{form}</item>')
            lines.append("    </plurals>")
        else:
            value = translations.get(key, key)
            lines.append(f'    <string name="{names[key]}">{escape_android(convert_format(value))}</string>')
    lines.append("</resources>")
    return "\n".join(lines) + "\n"


def folder(locale: str) -> str:
    return "values" if locale == DEFAULT_LOCALE else f"values-{locale}"


def convert() -> dict[Path, str]:
    """Return every output file with its content."""
    tables = {locale: parse_strings(path.read_text(encoding="utf-8")) for locale, path in IOS_STRINGS.items()}
    plurals = {
        locale: parse_plurals(path.read_bytes()) if path.exists() else {} for locale, path in IOS_PLURALS.items()
    }
    keys = sorted({key for table in tables.values() for key in table} | {key for table in plurals.values() for key in table})
    names = assign_names(keys)
    outputs: dict[Path, str] = {}
    for locale, table in tables.items():
        outputs[RESOURCES / folder(locale) / "strings.xml"] = render(locale, names, table, plurals[locale])
    outputs[KEYS_FILE] = json.dumps(names, ensure_ascii=False, indent=2, sort_keys=True) + "\n"
    reader = json.loads(READER_KEYS_FILE.read_text(encoding="utf-8"))
    for name, key in reader.items():
        if key not in names:
            raise ValueError(f"reader_keys.json: {name!r} refers to {key!r}, which is not an iOS key")
    reader_names = {key: name for name, key in reader.items()}
    if len(reader_names) != len(reader):
        raise ValueError("reader_keys.json: two resources share one iOS key")
    for locale, table in tables.items():
        outputs[READER_RESOURCES / folder(locale) / "strings.xml"] = render(
            locale, reader_names, table, plurals[locale], source="App/*.lproj/Localizable.strings through reader_keys.json"
        )
    return outputs


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n", 1)[0])
    parser.add_argument("--check", action="store_true", help="verify the committed files instead of writing them")
    options = parser.parse_args(argv)
    outputs = convert()
    stale = [path for path, content in outputs.items() if not path.exists() or path.read_text(encoding="utf-8") != content]
    if options.check:
        for path in stale:
            print(f"out of date: {path.relative_to(REPOSITORY)}", file=sys.stderr)
        if stale:
            print("Run python3 tools/android-strings/convert_strings.py and commit the result.", file=sys.stderr)
        return 1 if stale else 0
    for path, content in outputs.items():
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")
    print(f"{len(outputs) - 1} locales, {len(json.loads(outputs[KEYS_FILE]))} strings, {len(stale)} files changed")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
