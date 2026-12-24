#!/usr/bin/env python3
"""Run from the root of the repository: python3 -I core/tools/test_check_voice_pack.py"""
import array
import importlib.util
import io
import json
import math
import unittest
import wave
import zipfile
from pathlib import Path

# In isolated mode the folder of the script is not searched for modules.
SPEC = importlib.util.spec_from_file_location("check", Path(__file__).with_name("check_voice_pack.py"))
check = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(check)

LANGUAGES = check.needed_clips(check.GUIDE.read_text(encoding="utf-8"))
MANIFEST = {"format": 1, "name": "Calm", "language": "pt-BR", "author": "Someone", "license": "CC0-1.0"}
RATE = 8_000


def tone(level: float = 0.1) -> bytes:
    wide = level * math.sqrt(2) * 32_767
    said = (int(wide * math.sin(at / 3)) for at in range(RATE // 5))
    out = io.BytesIO()
    with wave.open(out, "wb") as clip:
        clip.setparams((1, 2, RATE, 0, "NONE", ""))
        clip.writeframes(array.array("h", [0] * RATE + list(said)).tobytes())
    return out.getvalue()


def pack(manifest=MANIFEST, without=(), more=None) -> bytes:
    needed = LANGUAGES["pt"]
    files = {f"{clip}.wav": TONE for clip in needed["sentences"] | needed["metric"]}
    files |= {"voice.json": json.dumps(manifest).encode()} | (more or {})
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as archive:
        for name, raw in files.items():
            if name not in without:
                archive.writestr(name, raw)
    return out.getvalue()


TONE = tone()


def errors(**changes) -> list[str]:
    return check.pack_errors(pack(**changes), LANGUAGES)


class VoicePackTest(unittest.TestCase):
    def test_the_guide_lists_the_clips_of_four_languages(self):
        self.assertEqual(set(LANGUAGES), {"en", "pt", "es", "zh"})
        for clips in LANGUAGES.values():
            self.assertEqual(set(clips), {"sentences", "metric", "imperial"})
            self.assertTrue(all(len(section) > 20 for section in clips.values()))

    def test_a_whole_pack_passes(self):
        self.assertEqual(errors(), [])
        self.assertEqual(errors(without=["announce-then-between.wav"]), [])

    def test_an_incomplete_pack_is_refused(self):
        self.assertEqual(errors(without=["action-left.wav"]), ["action-left: missing"])
        [distances] = errors(without=["meters-100.wav"])
        self.assertIn("meters-100", distances)
        self.assertEqual(errors(without=["voice.json"]), ["no voice.json"])

    def test_a_manifest_that_breaks_a_rule_is_refused(self):
        for change in ({"format": 2}, {"format": True}, {"license": ""}, {"name": "x" * 61}, {"url": 5}, {"more": []}):
            self.assertEqual(len(errors(manifest=MANIFEST | change)), 1, change)
        self.assertEqual(errors(manifest=MANIFEST | {"language": "fr"}), ["language is not a tag of en, pt, es or zh"])

    def test_a_name_out_of_place_is_refused(self):
        for name in ("../action-left.wav", "clips/action-left.wav", "other.mp3", "action-left.ogg"):
            self.assertEqual(len(errors(more={name: TONE})), 1, name)

    def test_a_clip_louder_than_the_rest_or_silent_or_broken_is_told(self):
        [loud] = errors(more={"action-left.wav": tone(0.5)})
        self.assertIn("+14 dB", loud)
        self.assertEqual(errors(more={"action-left.wav": tone(0.0)}), ["action-left.wav: nothing is heard"])
        self.assertEqual(errors(more={"action-left.wav": b"RIFF"}), ["action-left.wav: is not a WAV with PCM samples"])

    def test_what_is_no_archive_is_refused(self):
        self.assertEqual(check.pack_errors(b"PK", LANGUAGES), ["not a ZIP that can be read"])


if __name__ == "__main__":
    unittest.main()
