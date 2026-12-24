#!/usr/bin/env python3
"""Fail when a voice pack offered to the project is incomplete, broken or uneven in loudness.

Run from the root of the repository: python3 -I core/tools/check_voice_pack.py pack.zip ...

The clips a language needs are read from docs/voice-packs.md, which a test of the core keeps
equal to what the app says. Clips in OGG are decoded with ffmpeg.
"""
from __future__ import annotations

import array
import io
import json
import math
import re
import shutil
import statistics
import subprocess
import sys
import wave
import zipfile
from pathlib import Path

GUIDE = Path(__file__).resolve().parents[2] / "docs" / "voice-packs.md"
MANIFEST = "voice.json"
MAX_ARCHIVE = 30_000_000
MAX_ENTRIES = 500
MAX_FILE = 2_000_000
MAX_TOTAL = 60_000_000
MAX_MANIFEST = 8_192
MAX_TEXT = 60
MAX_URL = 200
FILE_NAME = re.compile(r"[a-z0-9-]{1,64}\.(ogg|wav)")
# The one clip a pack may leave out.
OPTIONAL = {"announce-then-between"}
# Loudness of the voice in a clip, in dB below full scale, silence left out.
QUIETEST_DB = -32.0
LOUDEST_DB = -9.0
# How far one clip may be from the middle one of its pack.
UNEVEN_DB = 6.0
SILENCE_DB = -50.0
WINDOW_S = 0.05
DECODED_HZ = 16_000


class BadClip(Exception):
    """The audio of a clip cannot be read."""


def needed_clips(guide: str) -> dict[str, dict[str, set[str]]]:
    """The clips of each language, by the section of the guide that lists them."""
    languages: dict[str, dict[str, set[str]]] = {}
    section: set[str] | None = None
    clips: dict[str, set[str]] = {}
    for line in guide.splitlines():
        if language := re.fullmatch(r"### .*\(`([A-Za-z-]+)`\)", line):
            clips = languages.setdefault(language[1].split("-")[0], {})
            section = None
        elif heading := re.fullmatch(r"#### (\w+).*", line):
            section = clips.setdefault(heading[1].lower(), set())
        elif section is not None and (row := re.match(r"\| `([a-z0-9-]+)` \|", line)):
            section.add(row[1])
    return languages


def manifest_errors(raw: bytes) -> tuple[str | None, list[str]]:
    """The language of the pack, and what is wrong with its manifest."""
    if len(raw) > MAX_MANIFEST:
        return None, [f"{MANIFEST} is over {MAX_MANIFEST} bytes"]
    try:
        manifest = json.loads(raw.decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError, RecursionError):
        return None, [f"{MANIFEST} is not JSON in UTF-8"]
    if not isinstance(manifest, dict):
        return None, [f"{MANIFEST} is not an object"]
    errors = []
    if type(manifest.get("format")) is not int or manifest["format"] != 1:
        errors.append("format is not 1")
    for field in ("name", "author", "license"):
        value = manifest.get(field)
        if not isinstance(value, str) or not 1 <= len(value.strip()) <= MAX_TEXT:
            errors.append(f"{field} is not a text of 1 to {MAX_TEXT} characters")
    url = manifest.get("url")
    if url is not None and (not isinstance(url, str) or len(url) > MAX_URL):
        errors.append(f"url is not a text of up to {MAX_URL} characters")
    if any(isinstance(value, (dict, list)) for value in manifest.values()):
        errors.append(f"{MANIFEST} holds an object or a list")
    tag = manifest.get("language")
    language = tag.split("-")[0].lower() if isinstance(tag, str) else None
    if language not in {"en", "pt", "es", "zh"}:
        errors.append("language is not a tag of en, pt, es or zh")
        language = None
    return language, errors


def samples(name: str, raw: bytes) -> tuple[array.array[int], int]:
    """The mono samples of a clip and how many there are in a second."""
    if name.endswith(".wav"):
        try:
            with wave.open(io.BytesIO(raw)) as clip:
                if (clip.getnchannels(), clip.getsampwidth()) != (1, 2):
                    raise BadClip("is not PCM 16 bit mono")
                pcm, rate = clip.readframes(clip.getnframes()), clip.getframerate()
        except (wave.Error, EOFError) as error:
            raise BadClip("is not a WAV with PCM samples") from error
    else:
        pcm, rate = decoded(raw), DECODED_HZ
    read = array.array("h", pcm[: len(pcm) // 2 * 2])
    if sys.byteorder == "big":
        read.byteswap()
    return read, rate


def decoded(raw: bytes) -> bytes:
    # A pack comes from anyone: the decoder is held to one format and reads from no file.
    command = ["ffmpeg", "-v", "error", "-f", "ogg", "-c:a", "vorbis", "-i", "pipe:0"]
    command += ["-f", "s16le", "-ac", "1", "-ar", str(DECODED_HZ), "pipe:1"]
    try:
        run = subprocess.run(command, input=raw, capture_output=True, timeout=20, check=True)
    except (subprocess.CalledProcessError, subprocess.TimeoutExpired) as error:
        raise BadClip("is not OGG Vorbis") from error
    return run.stdout


def loudness(read: array.array[int], rate: int) -> float | None:
    """The loudness of what is said, in dB below full scale. None for a clip with nothing."""
    size = max(int(rate * WINDOW_S), 1)
    powers = []
    for start in range(0, len(read), size):
        window = read[start : start + size]
        power = sum(sample * sample for sample in window) / len(window) / 32_768**2
        if power > 10 ** (SILENCE_DB / 10):
            powers.append(power)
    return 10 * math.log10(sum(powers) / len(powers)) if powers else None


def loudness_errors(levels: dict[str, float | None]) -> list[str]:
    errors = [f"{name}: nothing is heard" for name, level in levels.items() if level is None]
    heard = {name: level for name, level in levels.items() if level is not None}
    if not heard:
        return errors
    middle = statistics.median(heard.values())
    if not QUIETEST_DB <= middle <= LOUDEST_DB:
        errors.append(f"the voice is at {middle:.0f} dB, not {QUIETEST_DB:.0f} to {LOUDEST_DB:.0f}")
    errors += [
        f"{name}: {level - middle:+.0f} dB from the rest of the pack"
        for name, level in heard.items()
        if abs(level - middle) > UNEVEN_DB
    ]
    return errors


def coverage_errors(clips: set[str], needed: dict[str, set[str]]) -> list[str]:
    missing = needed["sentences"] - clips - OPTIONAL
    errors = [f"{clip}: missing" for clip in sorted(missing)]
    distances = [needed["metric"] - clips, needed["imperial"] - clips]
    if all(distances):
        fewest = min(distances, key=len)
        errors.append(f"no whole set of distances, the nearest lacks {', '.join(sorted(fewest))}")
    return errors


def entry_errors(entries: list[zipfile.ZipInfo]) -> list[str]:
    names = [entry.filename for entry in entries]
    errors = [
        f"{name!r}: not a name a pack may hold"
        for name in names
        if name != MANIFEST and not FILE_NAME.fullmatch(name)
    ]
    errors += [f"{e.filename!r}: over {MAX_FILE} bytes" for e in entries if e.file_size > MAX_FILE]
    clips = [name.rsplit(".", 1)[0] for name in names]
    errors += [f"{clip}: comes twice" for clip in sorted({c for c in clips if clips.count(c) > 1})]
    if len(entries) > MAX_ENTRIES or sum(entry.file_size for entry in entries) > MAX_TOTAL:
        errors.append(f"over {MAX_ENTRIES} files or {MAX_TOTAL} bytes unpacked")
    if MANIFEST not in names:
        errors.append(f"no {MANIFEST}")
    return errors


def pack_errors(raw: bytes, languages: dict[str, dict[str, set[str]]]) -> list[str]:
    if len(raw) > MAX_ARCHIVE:
        return [f"over {MAX_ARCHIVE} bytes"]
    try:
        with zipfile.ZipFile(io.BytesIO(raw)) as pack:
            entries = pack.infolist()
            # Nothing is unpacked from an archive that breaks the limits.
            if errors := entry_errors(entries):
                return errors
            language, errors = manifest_errors(pack.read(MANIFEST))
            files = {e.filename: pack.read(e) for e in entries if e.filename != MANIFEST}
    except (zipfile.BadZipFile, NotImplementedError, RuntimeError, EOFError, OSError):
        return ["not a ZIP that can be read"]
    if language is not None:
        errors += coverage_errors({name.rsplit(".", 1)[0] for name in files}, languages[language])
    levels: dict[str, float | None] = {}
    for name, clip in sorted(files.items()):
        try:
            levels[name] = loudness(*samples(name, clip))
        except BadClip as error:
            errors.append(f"{name}: {error}")
    return errors + loudness_errors(levels)


def main(paths: list[str]) -> int:
    languages = needed_clips(GUIDE.read_text(encoding="utf-8"))
    if shutil.which("ffmpeg") is None and paths:
        print("ffmpeg is needed to hear the clips")
        return 2
    failed = False
    for path in paths:
        errors = pack_errors(Path(path).read_bytes(), languages)
        failed |= bool(errors)
        print(f"{path}: {'ok' if not errors else f'{len(errors)} problems'}")
        for error in errors:
            print(f"  {error}")
    return int(failed)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
