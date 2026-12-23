#!/usr/bin/env python3
"""Fails when the screen would show text that cannot be translated.

Two checks, both on the sources only:

1. Every string of the default language exists in each language the app ships, with the
   same placeholders, and no language has a string the default lacks.
2. No composable is handed a text literal. Text on the screen comes from the string
   resources. A literal made of symbols or of values filled in at run time is fine.

Run from anywhere: python3 -I apps/android/tools/check_ui_text.py
"""

import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

APP = Path(__file__).resolve().parent.parent / "app" / "src" / "main"
LANGUAGES = ("values-pt-rBR", "values-es", "values-zh-rCN")
PLACEHOLDER = re.compile(r"%(\d+\$)?[sd]|%(\d+\$)?0\d+d")
# A literal given to a text composable, or used as what a screen reader says.
LITERAL = re.compile(r'(?:\bText\(\s*(?:text\s*=\s*)?|contentDescription\s*=\s*)"((?:[^"\\]|\\.)*)"')
FILLED = re.compile(r"\$\{[^}]*\}|\$\w+|\\u[0-9a-fA-F]{4}|\\.")


def string_nodes(folder: str) -> list[ET.Element]:
    """The strings of a language, from every file that holds some."""
    files = sorted((APP / "res" / folder).glob("strings*.xml"))
    return [node for file in files for node in ET.parse(file).getroot()]


def strings(folder: str) -> dict[str, str]:
    found = {}
    for node in string_nodes(folder):
        if node.get("translatable") == "false":
            continue
        text = "".join(node.itertext())
        found[f"{node.tag}:{node.get('name')}"] = text
    return found


def placeholders(text: str) -> list[str]:
    return sorted(match.group(0).replace("02", "") for match in PLACEHOLDER.finditer(text))


def check_languages() -> list[str]:
    problems = []
    default = strings("values")
    for language in LANGUAGES:
        translated = strings(language)
        for name in sorted(default.keys() - translated.keys()):
            problems.append(f"{language}: {name} is not translated")
        for name in sorted(translated.keys() - default.keys()):
            problems.append(f"{language}: {name} does not exist in the default language")
        for name in sorted(default.keys() & translated.keys()):
            if name.startswith("plurals:"):
                continue
            if placeholders(default[name]) != placeholders(translated[name]):
                problems.append(f"{language}: {name} has other placeholders than the default")
        problems.extend(check_plurals(language))
    return problems


def plurals(folder: str) -> dict[str, dict[str, str]]:
    """Each plural with its text per quantity."""
    return {
        node.get("name"): {item.get("quantity"): "".join(item.itertext()) for item in node}
        for node in string_nodes(folder)
        if node.tag == "plurals"
    }


def check_plurals(language: str) -> list[str]:
    """Every quantity of a translated plural takes what the default's general form takes.

    A language may have other quantities than the default: Chinese has one, Arabic six.
    """
    problems = []
    default = plurals("values")
    for name, items in sorted(plurals(language).items()):
        expected = default.get(name, {}).get("other")
        if expected is None:
            continue
        for quantity, text in sorted(items.items()):
            if placeholders(text) != placeholders(expected):
                problems.append(f"{language}: plural {name} ({quantity}) has other placeholders than the default")
    return problems


def check_literals() -> list[str]:
    problems = []
    for source in sorted((APP / "kotlin").rglob("*.kt")):
        text = source.read_text(encoding="utf-8")
        # The whole file at once: the text is often on the line after the call.
        for match in LITERAL.finditer(text):
            fixed = FILLED.sub("", match.group(1))
            if sum(character.isalpha() for character in fixed) >= 2:
                number = text.count("\n", 0, match.start(1)) + 1
                problems.append(f"{source.relative_to(APP)}:{number}: text not in the string resources: {match.group(1)!r}")
    return problems


def main() -> int:
    problems = check_languages() + check_literals()
    for problem in problems:
        print(problem)
    if problems:
        return 1
    print("ui text ok")
    return 0


if __name__ == "__main__":
    sys.exit(main())
