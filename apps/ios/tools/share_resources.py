#!/usr/bin/env python3
"""Brings what both apps show from the Android app, its one source: texts, map styles, sample
routes and license texts. Nothing it writes is committed. What is true only of an iPhone stands in
`Texts`, in the same form.

Only the texts the Swift code names are taken, and a name that does not exist stops the build.
"""

import pathlib
import plistlib
import re
import shutil
import sys
import xml.etree.ElementTree as ET

IOS = pathlib.Path(__file__).resolve().parent.parent
MAIN = IOS.parent / "android/app/src/main"
SOURCES = IOS / "Core/Sources/DrawnwayKit"
SHARED = SOURCES / "Shared"
WIDGET = IOS / "Core/Sources/DrawnwayWidget"
APP = IOS / "App"
LANGUAGES = {"en": "values", "pt-BR": "values-pt-rBR", "es": "values-es", "zh-Hans": "values-zh-rCN"}
# What iOS itself shows when it asks, and the text of each in the Android app.
ASKED_BY_IOS = {
    "NSLocationWhenInUseUsageDescription": "permission_location_body",
    "NSCalendarsFullAccessUsageDescription": "calendar_explain",
    "NSMicrophoneUsageDescription": "permission_microphone_body",
    "NSSpeechRecognitionUsageDescription": "permission_speech_body",
}
USED = re.compile(r'\b(?:L|counted)\(\s*"([a-z0-9_]+)"')
CHOSEN = re.compile(r'\b(?:L|counted)\(\s*[^"()]*\?\s*"([a-z0-9_]+)"\s*:\s*"([a-z0-9_]+)"')
# A name that is not written where it is used. Only those of `LISTED` may be.
HIDDEN = re.compile(r'(?<!func )\b(?:L|counted)\((?!\s*(?:"|name\b))[^\n]*')
LISTED = re.compile(r'"((?:terms|privacy)_[a-z0-9_]+)"')
PLACE = re.compile(r"%(\d+\$)?(0\d+)?([sd])")
PLACES = re.compile(r"%(?:\d+\$)?(?:0\d+)?(?:lld|@)")


def plain(text: str) -> str:
    """The text of an Android resource as it is read, with the placeholders of Swift."""
    text = re.sub(r"\s+", " ", text).strip()
    if len(text) > 1 and text[0] == text[-1] == '"':
        text = text[1:-1]
    text = re.sub(r"\\u([0-9a-fA-F]{4})", lambda found: chr(int(found[1], 16)), text)
    text = text.replace("\\n", "\n")
    text = re.sub(r"\n ", "\n", text)
    text = re.sub(r"\\(.)", r"\1", text)
    kinds = {"s": "@", "d": "lld"}
    return PLACE.sub(lambda p: f"%{p[1] or ''}{p[2] or ''}{kinds[p[3]]}", text)


def texts(folder: str, only_fixed: bool = False) -> tuple[dict[str, str], dict[str, dict[str, str]]]:
    """The texts of a language. `only_fixed`: those marked as the same in every language."""
    single, plural = {}, {}
    for file in sorted([*(MAIN / "res" / folder).glob("strings*.xml"), *(IOS / "Texts" / folder).glob("strings*.xml")]):
        for node in ET.parse(file).getroot():
            name = node.get("name")
            if only_fixed and node.get("translatable") != "false":
                continue
            if node.tag == "string":
                single[name] = plain("".join(node.itertext()))
            elif node.tag == "plurals":
                plural[name] = {i.get("quantity"): plain("".join(i.itertext())) for i in node}
    return single, plural


def counted(forms: dict[str, str]) -> dict:
    """A plural as iOS reads it. With more than its count in it, it gives the text to put the values into."""
    if any(len(PLACES.findall(text)) > 1 for text in forms.values()):
        forms = {quantity: text.replace("%", "%%") for quantity, text in forms.items()}
    return {
        "NSStringLocalizedFormatKey": "%#@count@",
        "count": {"NSStringFormatSpecTypeKey": "NSStringPluralRuleType", "NSStringFormatValueTypeKey": "lld", **forms},
    }


def write(path: pathlib.Path, content: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(plistlib.dumps(content, sort_keys=True))


def code_of(folder: pathlib.Path) -> str:
    return "\n".join(f.read_text("utf-8") for f in sorted(folder.glob("**/*.swift")))


def main() -> int:
    code = code_of(SOURCES)
    used = set(USED.findall(code)) | set(LISTED.findall(code)) | {name for two in CHOSEN.findall(code) for name in two}
    on_widget = set(USED.findall(code_of(WIDGET)))
    hidden = [call for call in HIDDEN.findall(code) if not CHOSEN.match(call)]
    if hidden:
        print("Write the name of the text in the call: " + "; ".join(hidden), file=sys.stderr)
        return 1
    for folder in (SHARED, WIDGET / "Shared"):
        if folder.exists():
            shutil.rmtree(folder)
    fixed, _ = texts(LANGUAGES["en"], only_fixed=True)
    for language, folder in LANGUAGES.items():
        single, plural = texts(folder)
        single = fixed | single
        missing = sorted((used | on_widget | set(ASKED_BY_IOS.values())) - single.keys() - plural.keys())
        if missing:
            print(f"No text in {folder} for: {', '.join(missing)}", file=sys.stderr)
            return 1
        home = SHARED / f"{language}.lproj"
        write(home / "Localizable.strings", {k: single[k] for k in used if k in single})
        write(home / "Localizable.stringsdict", {k: counted(plural[k]) for k in used if k in plural})
        write(WIDGET / f"Shared/{language}.lproj/Localizable.strings", {k: single[k] for k in on_widget})
        write(APP / f"{language}.lproj/InfoPlist.strings", {k: single[v] for k, v in ASKED_BY_IOS.items()})
    for folder in ("styles", "samples", "licenses"):
        shutil.copytree(MAIN / "assets" / folder, SHARED / folder)
    print(f"{len(used)} texts in {len(LANGUAGES)} languages")
    return 0


if __name__ == "__main__":
    sys.exit(main())
