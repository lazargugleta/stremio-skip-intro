from argparse import Namespace
import random
import unittest

from tools.scan_times import chapters, match_season, repeated, snap


class ScanTests(unittest.TestCase):
    def test_shifted_opening_and_quiet_boundaries(self):
        rng = random.Random(9)
        shared = [rng.getrandbits(32) for _ in range(200)]
        items = []
        for n in (31, 81):
            values = [rng.getrandbits(32) for _ in range(n)] + shared + [rng.getrandbits(32) for _ in range(50)]
            items.append(dict(id=str(n), duration=300, edges=[0], segments=[],
                              windows={"intro": dict(start=0, values=values, quiet=[5, 11, 30, 36])}))
        match_season(items, Namespace(max_intro=120, max_credits=300, minimum=15, percent=25))
        self.assertEqual([(s["segments"][0]["start"], s["segments"][0]["end"]) for s in items], [(5, 30), (11, 36)])
        self.assertEqual(snap(91, [5, 30]), 91)

    def test_rejects_silence_short_clips_and_unrelated_audio(self):
        rng = random.Random(12)
        a = [rng.getrandbits(32) for _ in range(800)]
        b = [rng.getrandbits(32) for _ in range(800)]
        for left, right in [([42] * 500, [42] * 500), (a, a[:80]), (a, b)]:
            self.assertFalse(list(repeated(left, right, 15, 120)))

    def test_explicit_chapters(self):
        rows = [dict(start_time="10", end_time="28", tags={"title": "[SponsorBlock] Sponsor"}),
                dict(start_time="28", end_time="350", tags={"title": "OP"})]
        self.assertEqual(list(chapters({"chapters": rows}, 350)), [dict(type="commercial", start=10, end=28)])
